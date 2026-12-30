package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Client capability advertising complete out-of-band approval/question reads. */
const val CURRENT_REQUESTS_CAPABILITY = "agent-session.current-requests.v1"

internal const val CURRENT_REQUESTS_FIRST_RETRY_MS = 750L
internal const val CURRENT_REQUESTS_MAX_RETRY_MS = 30_000L
internal const val CURRENT_REQUESTS_MAX_RESTARTS = 8

private const val MAX_SAFE_LONG_IN_DOUBLE = 9_007_199_254_740_991.0
private val CURRENT_REQUEST_KINDS = setOf("approval", "question")
private val PERMANENT_RPC_ERROR_CODES = setOf("method_not_found", "method_not_supported", "invalid_argument")
private val FINAL_JOURNAL_REFUSAL_REASONS = setOf("journalCorrupt", "journalWrittenByNewerOrca")

/** Wire marker identifying the current operational approval/question projection for a session epoch. */
internal data class CurrentRequestsMarker(
    val contract: String,
    val sessionId: String,
    val epoch: String,
    val publisher: String,
    val revision: Long,
    val owner: String,
    val version: String,
) {
    companion object {
        fun parse(json: JSONObject?): CurrentRequestsMarker? {
            if (json == null) return null
            val contract = json.nonBlankString("contract") ?: return null
            if (contract != CURRENT_REQUESTS_CAPABILITY) return null
            val sessionId = json.nonBlankString("sessionId") ?: return null
            val epoch = json.nonBlankString("epoch") ?: return null
            val publisher = json.nonBlankString("publisher") ?: return null
            val revision = json.nonNegativeLong("revision") ?: return null
            val owner = json.nonBlankString("owner") ?: return null
            val version = json.nonBlankString("version") ?: return null
            return CurrentRequestsMarker(
                contract = contract,
                sessionId = sessionId,
                epoch = epoch,
                publisher = publisher,
                revision = revision,
                owner = owner,
                version = version,
            )
        }
    }
}

/** One chunk (or restart directive) returned by `agentSession.currentRequests`. */
internal data class CurrentRequestsPiece(
    val marker: CurrentRequestsMarker,
    val json: String,
    val nextCursor: Int?,
    val restart: Boolean,
) {
    companion object {
        fun parse(json: JSONObject?): CurrentRequestsPiece? {
            if (json == null) return null
            val marker = CurrentRequestsMarker.parse(json.optJSONObject("marker")) ?: return null
            val chunk = json.rawString("json") ?: return null
            val nextCursor = if (!json.has("nextCursor") || json.isNull("nextCursor")) {
                null
            } else {
                json.nonNegativeInt("nextCursor") ?: return null
            }
            val restart = (json.opt("restart") as? Boolean) == true
            return CurrentRequestsPiece(
                marker = marker,
                json = chunk,
                nextCursor = nextCursor,
                restart = restart,
            )
        }
    }
}

/** Authority and latest complete items for a session's current-requests projection. */
internal data class CurrentRequestsState(
    val items: List<JSONObject>? = null,
    val marker: CurrentRequestsMarker? = null,
    val authority: CurrentRequestsMarker? = null,
    val failed: Boolean = false,
) {
    val awaitingAuthority: Boolean get() = marker != null && authority == null && !failed
    val retained: Boolean get() = awaitingAuthority && items == null
}

/** True for errors that will not clear on retry for `agentSession.currentRequests`. */
internal fun isPermanentCurrentRequestsRefusal(error: RpcError): Boolean {
    if (error.code in PERMANENT_RPC_ERROR_CODES) return true
    if (error.refusalCode == "agent_session_journal_unreadable" &&
        error.refusalReason in FINAL_JOURNAL_REFUSAL_REASONS
    ) {
        return true
    }
    return error.refusalCode == "structured_agent_session_unsupported" &&
        error.refusalReason == "clientCapabilityMissing"
}

/**
 * Parses and qualifies `event.currentRequests` against [sessionId] and the frame's own epoch.
 * Supports top-level `cursor.epoch`, Orca wire `batch.cursor.epoch`, and `page.epoch`.
 */
internal fun qualifyRequestMarker(event: JSONObject, sessionId: String): CurrentRequestsMarker? {
    if (event.nonBlankString("type") == "end") return null
    if (event.has("sessionId") && event.nonBlankString("sessionId") != sessionId) return null
    val marker = CurrentRequestsMarker.parse(event.optJSONObject("currentRequests")) ?: return null
    if (marker.sessionId != sessionId) return null
    val frameEpoch = when {
        event.has("batch") && !event.isNull("batch") ->
            event.optJSONObject("batch")?.optJSONObject("cursor")?.nonBlankString("epoch")
        event.has("cursor") && !event.isNull("cursor") ->
            event.optJSONObject("cursor")?.nonBlankString("epoch")
        event.has("page") && !event.isNull("page") ->
            event.optJSONObject("page")?.nonBlankString("epoch")
        else -> null
    } ?: return null
    return marker.takeIf { it.epoch == frameEpoch }
}

/**
 * Single-flight chunked reader mirroring Orca's `createAgentSessionCurrentRequestsReader` and
 * `agent-session-current-requests.ts` ownership/retention semantics.
 */
internal class CurrentRequestsReader(
    private val read: (params: JSONObject, onError: (RpcError) -> Unit, onResult: (JSONObject) -> Unit) -> (() -> Unit),
    private val scheduleRetry: (delayMs: Long, work: () -> Unit) -> (() -> Unit),
    private val onChanged: () -> Unit,
) {
    var state: CurrentRequestsState = CurrentRequestsState()
        private set

    private var generation = 0
    private var nextReadId = 0
    private var activeReadId = 0
    private var nextRetryId = 0
    private var activeRetryId = 0
    private var inFlight = false
    private var cancelRead: (() -> Unit)? = null
    private var cancelRetry: (() -> Unit)? = null
    private var activeEpoch: String? = null
    private var attempt = 0

    fun onOpeningFrame(
        sessionId: String,
        epoch: String?,
        qualifiedMarker: CurrentRequestsMarker?,
        sameJournal: Boolean,
        retainable: Boolean,
    ) {
        cancelHandlesAndBump()
        attempt = 0
        activeEpoch = epoch
        val marker = qualifiedMarker?.takeIf { isEligibleForFrame(it, sessionId, epoch) }
        if (marker == null) {
            val next = CurrentRequestsState(items = null, marker = null, authority = null, failed = false)
            val changed = next != state
            state = next
            if (changed) onChanged()
            return
        }
        val nextItems: List<JSONObject>? = if (sameJournal && retainable) null else emptyList()
        state = CurrentRequestsState(items = nextItems, marker = marker, authority = null, failed = false)
        onChanged()
        startRead(generation, marker, cursor = 0, buffer = StringBuilder(), restarts = 0)
    }

    fun onBatch(
        sessionId: String,
        epoch: String?,
        qualifiedMarker: CurrentRequestsMarker?,
        epochChanged: Boolean,
        fenceChanged: Boolean,
    ) {
        if (epoch != null) {
            activeEpoch = epoch
        } else if (epochChanged) {
            activeEpoch = null
        }
        val marker = qualifiedMarker?.takeIf { isEligibleForFrame(it, sessionId, epoch) }
        if (marker == null) {
            if ((epochChanged || fenceChanged) && (state.marker != null || state.authority != null)) {
                cancelHandlesAndBump()
                attempt = 0
                state = CurrentRequestsState(items = emptyList(), marker = null, authority = null, failed = false)
                onChanged()
            }
            return
        }
        if (state.marker?.version == marker.version) {
            return
        }
        val prior = state.marker ?: state.authority
        if (prior != null && prior.publisher == marker.publisher && marker.revision <= prior.revision) {
            return
        }
        cancelHandlesAndBump()
        attempt = 0
        val sameOwner = !epochChanged &&
            !fenceChanged &&
            prior != null &&
            prior.publisher == marker.publisher &&
            prior.owner == marker.owner &&
            prior.epoch == marker.epoch &&
            prior.sessionId == marker.sessionId
        state = CurrentRequestsState(
            items = if (sameOwner) state.items else emptyList(),
            marker = marker,
            authority = if (sameOwner) state.authority else null,
            failed = false,
        )
        onChanged()
        startRead(generation, marker, cursor = 0, buffer = StringBuilder(), restarts = 0)
    }

    fun invalidate() {
        cancelHandlesAndBump()
    }

    fun reset() {
        invalidate()
        attempt = 0
        activeEpoch = null
        state = CurrentRequestsState(items = null, marker = null, authority = null, failed = false)
    }

    fun retryNow() {
        val desired = state.marker ?: return
        if (inFlight || cancelRetry == null) return
        if (state.authority?.version == desired.version) return
        attempt = 0
        activeRetryId = 0
        val retryHandle = cancelRetry
        cancelRetry = null
        retryHandle?.invoke()
        startRead(generation, desired, cursor = 0, buffer = StringBuilder(), restarts = 0)
    }

    private fun startRead(
        gen: Int,
        desired: CurrentRequestsMarker,
        cursor: Int,
        buffer: StringBuilder,
        restarts: Int,
    ) {
        if (gen != generation || state.marker?.version != desired.version) return
        val params = JSONObject()
            .put("sessionId", desired.sessionId)
            .put("version", desired.version)
        if (cursor > 0) {
            params.put("cursor", cursor)
        }
        val readId = ++nextReadId
        var finished = false
        activeReadId = readId
        inFlight = true
        val handle = read(
            params,
            { error ->
                if (!finished) {
                    finished = true
                    if (activeReadId == readId) {
                        activeReadId = 0
                        inFlight = false
                        cancelRead = null
                    }
                    handleError(gen, desired, error)
                }
            },
            { result ->
                if (!finished) {
                    finished = true
                    if (activeReadId == readId) {
                        activeReadId = 0
                        inFlight = false
                        cancelRead = null
                    }
                    handleResult(gen, desired, cursor, buffer, restarts, result)
                }
            },
        )
        if (!finished) {
            if (activeReadId == readId && gen == generation) {
                cancelRead = handle
            } else {
                handle()
            }
        }
    }

    private fun handleResult(
        gen: Int,
        desired: CurrentRequestsMarker,
        cursor: Int,
        buffer: StringBuilder,
        restarts: Int,
        result: JSONObject,
    ) {
        if (gen != generation || state.marker?.version != desired.version) return
        val piece = CurrentRequestsPiece.parse(result) ?: run {
            failContractViolation()
            return
        }
        if (piece.restart) {
            val replacement = piece.marker
            val validReplacement = replacement.contract == CURRENT_REQUESTS_CAPABILITY &&
                replacement.sessionId == desired.sessionId &&
                replacement.version != desired.version &&
                !(replacement.publisher == desired.publisher && replacement.revision <= desired.revision) &&
                (activeEpoch == null || replacement.epoch == activeEpoch)
            if (!validReplacement || restarts >= CURRENT_REQUESTS_MAX_RESTARTS) {
                failContractViolation()
                return
            }
            val sameOwner = replacement.publisher == desired.publisher &&
                replacement.owner == desired.owner &&
                replacement.epoch == desired.epoch &&
                replacement.sessionId == desired.sessionId
            val next = CurrentRequestsState(
                items = if (sameOwner) state.items else emptyList(),
                marker = replacement,
                authority = if (sameOwner) state.authority else null,
                failed = false,
            )
            val changed = next != state
            state = next
            if (changed) onChanged()
            startRead(gen, replacement, cursor = 0, buffer = StringBuilder(), restarts = restarts + 1)
            return
        }
        if (piece.marker.version != desired.version ||
            piece.marker.owner != desired.owner ||
            piece.marker.epoch != desired.epoch ||
            piece.marker.sessionId != desired.sessionId
        ) {
            failContractViolation()
            return
        }
        buffer.append(piece.json)
        val nextCursor = piece.nextCursor
        if (nextCursor != null) {
            if (nextCursor <= cursor || piece.json.isEmpty()) {
                failContractViolation()
                return
            }
            startRead(gen, desired, cursor = nextCursor, buffer = buffer, restarts = restarts)
            return
        }
        val items = parseCurrentRequestsArray(buffer.toString()) ?: run {
            failContractViolation()
            return
        }
        if (activeEpoch != null && desired.epoch != activeEpoch) return
        attempt = 0
        state = CurrentRequestsState(items = items, marker = desired, authority = desired)
        onChanged()
    }

    private fun handleError(
        gen: Int,
        desired: CurrentRequestsMarker,
        error: RpcError,
    ) {
        if (gen != generation || state.marker?.version != desired.version) return
        if (isPermanentCurrentRequestsRefusal(error)) {
            state = CurrentRequestsState(
                items = emptyList(),
                marker = state.marker,
                authority = null,
                failed = true,
            )
            onChanged()
            return
        }
        if (state.retained) {
            state = state.copy(items = emptyList())
            onChanged()
        }
        val delayMs = minOf(
            CURRENT_REQUESTS_MAX_RETRY_MS,
            CURRENT_REQUESTS_FIRST_RETRY_MS shl minOf(attempt, 10),
        )
        attempt += 1
        val retryId = ++nextRetryId
        var fired = false
        activeRetryId = retryId
        val handle = scheduleRetry(delayMs) {
            if (!fired) {
                fired = true
                if (activeRetryId == retryId) {
                    activeRetryId = 0
                    cancelRetry = null
                }
                if (gen == generation && state.marker?.version == desired.version && !inFlight) {
                    startRead(gen, desired, cursor = 0, buffer = StringBuilder(), restarts = 0)
                }
            }
        }
        if (!fired) {
            if (activeRetryId == retryId && gen == generation) {
                cancelRetry = handle
            } else {
                handle()
            }
        }
    }

    private fun failContractViolation() {
        attempt = 0
        state = CurrentRequestsState(
            items = emptyList(),
            marker = state.marker,
            authority = null,
            failed = true,
        )
        onChanged()
    }

    private fun cancelHandlesAndBump() {
        generation += 1
        activeReadId = 0
        activeRetryId = 0
        inFlight = false
        val readHandle = cancelRead
        val retryHandle = cancelRetry
        cancelRead = null
        cancelRetry = null
        retryHandle?.invoke()
        readHandle?.invoke()
    }

    private fun isEligibleForFrame(
        marker: CurrentRequestsMarker,
        sessionId: String,
        epoch: String?,
    ): Boolean = marker.contract == CURRENT_REQUESTS_CAPABILITY &&
        marker.sessionId == sessionId &&
        (epoch == null || marker.epoch == epoch)
}

private fun parseCurrentRequestsArray(rawJson: String): List<JSONObject>? {
    val trimmed = rawJson.trim()
    if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return null
    val array = try {
        JSONArray(trimmed)
    } catch (_: JSONException) {
        return null
    }
    val items = ArrayList<JSONObject>(array.length())
    for (i in 0 until array.length()) {
        val item = array.opt(i) as? JSONObject ?: return null
        val body = item.optJSONObject("body") ?: return null
        val kind = body.nonBlankString("kind") ?: return null
        if (kind !in CURRENT_REQUEST_KINDS) return null
        val resolutionState = body.optJSONObject("resolution")?.nonBlankString("state") ?: return null
        if (resolutionState != "pending") return null
        items.add(item)
    }
    return items
}

private fun JSONObject.nonBlankString(name: String): String? {
    if (!has(name) || isNull(name)) return null
    return (opt(name) as? String)?.takeIf { it.isNotBlank() }
}

private fun JSONObject.rawString(name: String): String? {
    if (!has(name) || isNull(name)) return null
    return opt(name) as? String
}

private fun JSONObject.nonNegativeLong(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Int -> raw.toLong().takeIf { it >= 0L }
        is Short -> raw.toLong().takeIf { it >= 0L }
        is Byte -> raw.toLong().takeIf { it >= 0L }
        is Long -> raw.takeIf { it >= 0L }
        is BigInteger -> raw.takeIf { it.signum() >= 0 && it.bitLength() <= 63 }?.toLong()
        is BigDecimal -> try {
            raw.longValueExact().takeIf { it >= 0L }
        } catch (_: ArithmeticException) {
            null
        }
        is Double -> raw.takeIf {
            it.isFinite() && it >= 0.0 && it <= MAX_SAFE_LONG_IN_DOUBLE && Math.rint(it) == it
        }?.toLong()
        is Float -> raw.toDouble().takeIf {
            it.isFinite() && it >= 0.0 && it <= MAX_SAFE_LONG_IN_DOUBLE && Math.rint(it) == it
        }?.toLong()
        else -> null
    }
}

private fun JSONObject.nonNegativeInt(name: String): Int? =
    nonNegativeLong(name)?.takeIf { it <= Int.MAX_VALUE.toLong() }?.toInt()
