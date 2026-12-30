package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** Orca's relay as one computer reaches it: where to ask, where it was last found, and its name there. */
data class RelayRoute(val directorUrl: String, val cellUrl: String, val hostId: String) {
    fun toJson(): JSONObject = JSONObject().put("directorUrl", directorUrl).put("cellUrl", cellUrl).put("relayHostId", hostId)

    companion object {
        /** [plain] also allows http, which only a test stand-in uses: the watch's token travels to these addresses. */
        fun parse(json: JSONObject, plain: Boolean): RelayRoute {
            val route = RelayRoute(json.getString("directorUrl"), json.getString("cellUrl"), json.getString("relayHostId"))
            if (!isOrigin(route.directorUrl, plain) || !isOrigin(route.cellUrl, plain) || !HOST_ID.matches(route.hostId)) {
                throw OrcaProtocolException("Orca sent a bad relay address")
            }
            return route
        }

        fun isOrigin(url: String, plain: Boolean): Boolean {
            if (url.isEmpty() || url.length > PAIRING_RELAY_URL_MAX_CHARACTERS) return false
            return try {
                val uri = URI(url)
                val scheme = uri.scheme
                val host = uri.host
                val port = uri.port
                val defaultPort = if (scheme == "https") 443 else 80
                (scheme == "https" || plain && scheme == "http") &&
                    host != null &&
                    '%' !in host &&
                    host == host.lowercase(Locale.ROOT) &&
                    uri.userInfo == null &&
                    (port == -1 || (port in 1..65535 && port != defaultPort)) &&
                    url == "$scheme://$host${if (port != -1) ":$port" else ""}"
            } catch (_: URISyntaxException) {
                false
            }
        }

        private const val PAIRING_RELAY_URL_MAX_CHARACTERS = 2048
        private val HOST_ID = Regex("[A-Za-z0-9_-]{16}")
    }
}

/** Lets the watch in through the relay until [expiresAt]. [token] is a secret: never log or show it. */
class RelayPass(val route: RelayRoute, val token: String, val expiresAt: Long) {
    val hash: String get() = hashOf(token)

    fun with(route: RelayRoute = this.route, expiresAt: Long = this.expiresAt) = RelayPass(route, token, expiresAt)

    override fun toString() = "RelayPass(${route.cellUrl})"

    companion object {
        /** Orca stores this and never sees the token itself. */
        fun hashOf(token: String): String = url64(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))
    }
}

/** What the watch keeps about the relay. [pending] is written before Orca hears of it, so a lost reply can't lose the pass. */
class RelayMemory(val pass: RelayPass? = null, val pending: Pending? = null, val lastHash: String? = null) {
    class Pending(val token: String, val requestId: String)

    fun toJson(): JSONObject = JSONObject()
        .put("route", pass?.route?.toJson()).put("token", pass?.token).put("expiresAt", pass?.expiresAt)
        .put("pendingToken", pending?.token).put("pendingId", pending?.requestId).put("lastHash", lastHash)

    companion object {
        fun parse(text: String, plain: Boolean): RelayMemory = try {
            val json = JSONObject(text)
            val pass = try {
                json.text("token")?.let {
                    val expiresAt = json.exactNonNegativeLong("expiresAt") ?: throw JSONException("invalid expiresAt")
                    RelayPass(RelayRoute.parse(json.getJSONObject("route"), plain), it, expiresAt)
                }
            } catch (_: JSONException) {
                null
            } catch (_: OrcaProtocolException) {
                null
            }
            val pending = json.text("pendingToken")?.let { t -> json.text("pendingId")?.let { Pending(t, it) } }
            val lastHash = (json.opt("lastHash") as? String)?.takeIf { LAST_HASH.matches(it) }
            RelayMemory(pass = pass, pending = pending, lastHash = lastHash)
        } catch (_: JSONException) {
            RelayMemory()
        }

        private val LAST_HASH = Regex("^[A-Za-z0-9_-]{43}$")
    }
}

/** Gets, renews and drops the watch's pass to the relay, over a connection that is already trusted. */
class RelaySetup(
    private val client: OrcaClient,
    private val memoryProvider: () -> RelayMemory,
    private val plain: Boolean,
    private val save: (RelayMemory) -> Unit,
    private val canCommit: () -> Boolean = { true },
    private val onSave: ((RelayMemory) -> Boolean)? = null,
) {
    private var snapshot: RelayMemory? = null
    private var inFlight = false
    private var installing = false
    private val installWaiters = ArrayList<Pair<(String) -> Unit, () -> Unit>>()

    constructor(
        client: OrcaClient,
        memory: RelayMemory,
        plain: Boolean,
        save: (RelayMemory) -> Unit,
    ) : this(client, { memory }, plain, save) {
        snapshot = memory
    }

    private val memory: RelayMemory
        get() = snapshot ?: memoryProvider()

    /** Asks Orca for a pass. Needs a direct connection, as at home. */
    fun turnOn(onError: (String) -> Unit, onDone: () -> Unit) = install(memory.pass?.hash ?: memory.lastHash, onError, onDone)

    /** Puts off the pass's end, and learns where the relay now is. A failure costs nothing: the old pass still holds. */
    fun renew(direct: Boolean, now: Long, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        val pass = memory.pass ?: return
        if (direct) {
            if (pass.expiresAt - now < RENEW_MS) install(pass.hash, onError = onError, onDone = onDone)
            return
        }
        if (inFlight) return
        inFlight = true
        val confirmReqId = newId("confirm")
        client.call(
            "pairing.getEndpoints",
            JSONObject().put("resumeConfirmReqId", confirmReqId),
            onError = { inFlight = false },
        ) { result ->
            var confirmedDone = false
            var saveFailed = false
            try {
                val confirmed = result.optJSONObject("resumeConfirmation")
                val route = result.optJSONObject("relay")?.let { RelayRoute.parse(it, plain) }
                val fresh = memory
                val currentPass = fresh.pass
                if (
                    canCommit() &&
                    confirmed != null &&
                    confirmed.opt("reqId") == confirmReqId &&
                    route?.hostId == pass.route.hostId &&
                    confirmed.optString("acceptedAs") == "current" &&
                    currentPass != null &&
                    currentPass.hash == pass.hash
                ) {
                    val expiresAt = confirmed.exactNonNegativeLong("resumeExpiresAt")
                        ?: throw JSONException("invalid resumeExpiresAt")
                    if (keep(RelayMemory(currentPass.with(route, expiresAt), fresh.pending, fresh.lastHash))) {
                        confirmedDone = true
                    } else {
                        saveFailed = true
                    }
                }
            } catch (_: JSONException) {
                // Keep the existing pass if the server sent unexpected metadata.
            } catch (_: OrcaProtocolException) {
                // Keep the existing pass if the server sent an unusable relay URL.
            } finally {
                inFlight = false
            }
            if (confirmedDone) {
                onDone()
            } else if (saveFailed) {
                onError("Could not save renewed away access")
            }
        }
    }

    private fun install(replaces: String?, onError: (String) -> Unit, onDone: () -> Unit) {
        if (installing) {
            installWaiters.add(onError to onDone)
            return
        }
        if (inFlight) {
            onError("Away access is already updating. Try again.")
            return
        }
        inFlight = true
        installing = true
        installWaiters.add(onError to onDone)
        val finishError = { why: String ->
            val waiters = installWaiters.toList()
            installWaiters.clear()
            installing = false
            inFlight = false
            waiters.forEach { it.first(why) }
        }
        val finishDone = {
            val waiters = installWaiters.toList()
            installWaiters.clear()
            installing = false
            inFlight = false
            if (canCommit()) waiters.forEach { it.second() } else waiters.forEach { it.first("Away access is off") }
        }
        runInstall(replaces, finishError, finishDone)
    }

    private fun runInstall(replaces: String?, onError: (String) -> Unit, onDone: () -> Unit) {
        if (!canCommit()) {
            onError("Away access is off")
            return
        }
        val current = memory
        val pending = current.pending ?: RelayMemory.Pending(newToken(), newId("watch"))
        if (!keep(RelayMemory(current.pass, pending, current.lastHash))) {
            onError("Could not save away access request")
            return
        }
        endpoints(pending, onError) { route, expiresAt ->
            if (!canCommit()) return@endpoints onError("Away access is off")
            if (expiresAt != null) return@endpoints finish(route, pending, expiresAt, onError, onDone)
            val ask = JSONObject().put("reqId", pending.requestId).put("newResumeTokenHash", RelayPass.hashOf(pending.token)).put("expectedCurrentHash", replaces)
            val refused = { why: String ->
                if (!canCommit()) {
                    onError("Away access is off")
                } else {
                    handleProvisionRefused(replaces, why, onError) {
                        runInstall(null, onError, onDone)
                    }
                }
            }
            client.call("pairing.provisionRelay", ask, onError = refused) {
                // Only what Orca says it has stored counts, not the reply to the request.
                endpoints(pending, onError) { now, stored ->
                    if (!canCommit()) {
                        onError("Away access is off")
                    } else if (stored == null) {
                        onError("Orca did not keep the watch's pass. Try again.")
                    } else {
                        finish(now, pending, stored, onError, onDone)
                    }
                }
            }
        }
    }

    internal fun handleProvisionRefused(
        replaces: String?,
        why: String,
        onError: (String) -> Unit,
        onRetryWithoutHash: () -> Unit,
    ) {
        when {
            isTransientRelayError(why) -> onError(why)
            replaces != null && isStaleRelayHashError(why) -> {
                // This request is spent. Orca may have forgotten the old pass, so the next one stands alone.
                val latest = memory
                if (!keep(RelayMemory(latest.pass, null, latest.lastHash))) {
                    onError("Could not clear old away access request")
                    return
                }
                onRetryWithoutHash()
            }
            replaces != null -> onError(why)
            else -> {
                val latest = memory
                if (!keep(RelayMemory(latest.pass, null, latest.lastHash))) {
                    onError("Could not clear old away access request")
                    return
                }
                onError(why)
            }
        }
    }

    /** Where the relay is, and until when [pending] is good if Orca has it already. */
    private fun endpoints(pending: RelayMemory.Pending, onError: (String) -> Unit, onResult: (RelayRoute, Long?) -> Unit) {
        client.call("pairing.getEndpoints", JSONObject().put("installReqId", pending.requestId), onError = { why ->
            val lower = why.lowercase()
            onError(
                if ("method_not_found" in lower || "update orca" in lower) {
                    "This Orca can't be reached from away. Update it first."
                } else {
                    why
                },
            )
        }) { result ->
            val relay = result.optJSONObject("relay")
            if (relay == null) {
                onError("Sign in to Orca on your computer first")
            } else {
                try {
                    val status = result.optJSONObject("installStatus")?.takeIf {
                        it.optString("state") == "committed" && it.opt("reqId") == pending.requestId
                    }
                    val storedExpiresAt = status?.optJSONObject("result")?.takeIf { it.has("resumeExpiresAt") && !it.isNull("resumeExpiresAt") }?.let {
                        it.exactNonNegativeLong("resumeExpiresAt") ?: throw JSONException("invalid resumeExpiresAt")
                    }
                    onResult(RelayRoute.parse(relay, plain), storedExpiresAt)
                } catch (e: OrcaProtocolException) {
                    onError(e.message ?: "Orca sent a bad relay address")
                } catch (_: JSONException) {
                    onError("Orca sent an unreadable relay response")
                }
            }
        }
    }

    internal fun finish(
        route: RelayRoute,
        pending: RelayMemory.Pending,
        expiresAt: Long,
        onError: (String) -> Unit = {},
        onDone: () -> Unit,
    ) {
        if (canCommit()) {
            if (!keep(RelayMemory(RelayPass(route, pending.token, expiresAt)))) {
                installing = false
                inFlight = false
                onError("Could not save away access pass")
                return
            }
            if (canCommit()) {
                onDone()
                return
            }
        }
        installing = false
        inFlight = false
        onError("Away access is off")
    }

    private fun keep(next: RelayMemory): Boolean {
        if (onSave != null) {
            val ok = onSave.invoke(next)
            if (ok && snapshot != null) snapshot = next
            return ok
        }
        if (snapshot != null) snapshot = next
        save(next)
        return true
    }

    companion object {
        /** As Orca's phone app does: a week before the end. */
        const val RENEW_MS = 7 * 86_400_000L

        private fun random(bytes: Int) = url64(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
        private fun newToken() = random(32)
        private fun newId(what: String) = "$what-${random(16)}"
    }
}

internal fun isTransientRelayError(why: String): Boolean {
    val lower = why.lowercase(Locale.ROOT)
    return "lost the connection" in lower ||
        "took too long" in lower ||
        "timeout" in lower ||
        "not reachable" in lower ||
        "isn't reachable" in lower ||
        "timed out" in lower ||
        "connection is busy" in lower ||
        "orca is busy" in lower ||
        "relay is busy" in lower ||
        "orca is restarting" in lower
}

internal fun isStaleRelayHashError(why: String): Boolean {
    val lower = why.lowercase()
    if ("invalid" in lower || "must be" in lower || "regex" in lower || "expected a string" in lower) {
        return false
    }
    return "current_hash_mismatch" in lower ||
        "current hash mismatch" in lower ||
        "expectedcurrenthash mismatch" in lower ||
        "expected current hash" in lower ||
        "expected hash" in lower ||
        "stale pass" in lower ||
        "already replaced" in lower ||
        "credential conflict" in lower
}

private const val MAX_SAFE_LONG = 9_007_199_254_740_991L
private const val MAX_SAFE_LONG_IN_DOUBLE = 9_007_199_254_740_991.0
private const val MAX_EXACT_FLOAT = 16_777_216f

private fun JSONObject.exactNonNegativeLong(name: String): Long? = when (val raw = opt(name)) {
    is Long -> raw.takeIf { it in 0L..MAX_SAFE_LONG }
    is Int -> raw.takeIf { it >= 0 }?.toLong()
    is Short -> raw.takeIf { it >= 0 }?.toLong()
    is Byte -> raw.takeIf { it >= 0 }?.toLong()
    is BigInteger -> try {
        raw.longValueExact().takeIf { it in 0L..MAX_SAFE_LONG }
    } catch (_: ArithmeticException) {
        null
    }
    is BigDecimal -> try {
        raw.longValueExact().takeIf { it in 0L..MAX_SAFE_LONG }
    } catch (_: ArithmeticException) {
        null
    }
    is Double -> raw.takeIf {
        it.isFinite() && it >= 0.0 && Math.rint(it) == it && it <= MAX_SAFE_LONG_IN_DOUBLE
    }?.toLong()
    is Float -> raw.takeIf {
        it.isFinite() && it >= 0f && Math.rint(it.toDouble()) == it.toDouble() && it <= MAX_EXACT_FLOAT
    }?.toLong()
    else -> null
}

internal fun url64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
