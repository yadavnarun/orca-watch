package dev.orcawatch.orca

import android.util.Log
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * One encrypted connection to Orca, carrying any number of calls: straight to the computer, or through
 * Orca's relay when given a [pass]. The relay passes on what it can't read.
 * Replies and [onFailure] run through [post]. After [onFailure] the client is finished.
 */
class OrcaClient(
    private val offer: PairingOffer,
    private val post: (() -> Unit) -> Unit,
    private val onFailure: (String) -> Unit,
    socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val pass: RelayPass? = null,
    connectMs: Long = 10_000,
    private val callTimeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS,
) {
    private class Reply(
        val onError: (RpcError) -> Unit,
        val onResult: (JSONObject) -> Unit,
        var timeout: ScheduledFuture<*>? = null,
        var readyResult: JSONObject? = null,
    ) {
        var isPendingSubSentinel: Boolean = false
        var terminated: Boolean = false
    }

    private val http = BASE_HTTP.newBuilder()
        .socketFactory(socketFactory)
        .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
        .build()
    private val session = E2eeSession(offer.hostPublicKey, pass?.route?.hostId)
    private val hello = session.hello()
    private val replies = HashMap<String, Reply>()
    private var timeouts: ScheduledExecutorService? = null
    private var socket: WebSocket? = null
    @Volatile private var stage = if (pass == null) Stage.HELLO else Stage.RELAY
    private var asking: Call? = null
    private var nextId = 0
    @Volatile private var closed = false

    private enum class Stage { RELAY, HELLO, AUTH, READY }

    private var onReady: () -> Unit = {}

    @Synchronized
    fun connect(onReady: () -> Unit) {
        if (closed) return
        this.onReady = onReady
        if (pass == null) dial(Request.Builder().url(offer.endpoint).build()) else findCell(pass)
    }

    @Synchronized
    private fun dial(request: Request) {
        if (!closed) socket = http.newWebSocket(request, Listener())
    }

    /** The relay has many servers; its director knows which one this computer is on now. */
    private fun findCell(pass: RelayPass) {
        val body = JSONObject().put("v", 1).put("relayHostId", pass.route.hostId).put("resumeToken", pass.token)
        val request = Request.Builder().url("${pass.route.directorUrl}/v1/resolve").post(body.toString().toRequestBody(JSON)).build()
        asking = http.newCall(request).also { it.enqueue(object : Callback {
            // The last server known may still be the right one.
            override fun onFailure(call: Call, e: IOException) {
                synchronized(this@OrcaClient) { if (asking === call) asking = null }
                if (call.isCanceled() || closed) return
                dialRelay(pass, pass.route.cellUrl)
            }

            override fun onResponse(call: Call, response: Response) {
                synchronized(this@OrcaClient) { if (asking === call) asking = null }
                if (call.isCanceled() || closed) {
                    response.close()
                    return
                }
                val cell = response.use {
                    if (!it.isSuccessful) return fail(resolveFailureMessage(it.code))
                    try {
                        JSONObject(it.peekBody(MAX_ANSWER).string()).getString("cellUrl")
                    } catch (_: JSONException) {
                        return fail(NOT_ON_RELAY)
                    } catch (_: IOException) {
                        pass.route.cellUrl
                    }
                }
                val plain = pass.route.directorUrl.startsWith("http:")
                if (RelayRoute.isOrigin(cell, plain)) dialRelay(pass, cell) else fail(NOT_ON_RELAY)
            }
        }) }
    }

    private fun dialRelay(pass: RelayPass, cell: String) = dial(
        Request.Builder().url("$cell/v1/connect/${pass.route.hostId}")
            .header("Authorization", "Bearer ${pass.token}")
            .header("x-orca-e2ee-hello", url64(hello.toByteArray()))
            .build(),
    )

    /**
     * Calls [method] on this computer, or on the server [host] it is connected to.
     * Returns an id for [forget]; a streaming method keeps calling [onResult] until then.
     */
    fun call(
        method: String,
        params: JSONObject? = null,
        host: String? = null,
        onError: (String) -> Unit = ::fail,
        onResult: (JSONObject) -> Unit,
    ): String = callDetailed(
        method = method,
        params = params,
        host = host,
        onError = { onError(it.message) },
        onResult = onResult,
    )

    /**
     * Calls [method] with an arbitrary JSON parameter value (such as a bare string for
     * `ui.recordFeatureInteraction`), or omits `params` when null.
     */
    internal fun callWithParam(
        method: String,
        params: Any?,
        host: String? = null,
        onError: (String) -> Unit = ::fail,
        onResult: (JSONObject) -> Unit,
    ): String = callDetailedWithParam(
        method = method,
        params = params,
        host = host,
        onError = { onError(it.message) },
        onResult = onResult,
    )

    @Synchronized
    internal fun callDetailed(
        method: String,
        params: JSONObject? = null,
        host: String? = null,
        onError: (RpcError) -> Unit = { fail(it.message) },
        onResult: (JSONObject) -> Unit,
    ): String = callDetailedWithParam(
        method = method,
        params = params,
        host = host,
        onError = onError,
        onResult = onResult,
    )

    @Synchronized
    internal fun callDetailedWithParam(
        method: String,
        params: Any?,
        host: String? = null,
        onError: (RpcError) -> Unit = { fail(it.message) },
        onResult: (JSONObject) -> Unit,
    ): String {
        val id = "watch-${nextId++}"
        val ws = socket
        if (closed || ws == null) {
            post { onError(RpcError.transport("Lost the connection to Orca")) }
            return id
        }
        if (stage != Stage.READY) {
            post { onError(RpcError.transport("Still connecting to Orca")) }
            return id
        }
        val reply = Reply(onError, onResult)
        val request = JSONObject().put("id", id).put("method", method)
        if (params != null) request.put("params", params)
        if (host != null) request.put("executionHost", host)
        if (method.startsWith("orchestration.")) request.put("orchestrationContractVersion", 1)
        val plaintext = request.toString()
        if (exceedsUtf8Limit(plaintext, MAX_PLAINTEXT_FRAME_BYTES)) {
            post { onError(RpcError.transport(REQUEST_TOO_LARGE)) }
            return id
        }
        val estimatedSealedBytes = estimateSealedFrameLength(plaintext)
        if (estimatedSealedBytes > MAX_SEALED_FRAME_BYTES) {
            post { onError(RpcError.transport(REQUEST_TOO_LARGE)) }
            return id
        }
        if (estimatedSealedBytes.toLong() > MAX_OUTBOUND_QUEUE_BYTES - ws.queueSize()) {
            post { onError(RpcError.transport("Connection is busy. Try again.")) }
            return id
        }
        val sealed = try {
            session.sealText(plaintext)
        } catch (_: OrcaProtocolException) {
            post { onError(RpcError.transport("Lost the connection to Orca")) }
            return id
        }
        replies[id] = reply
        if (!ws.send(sealed)) {
            replies.remove(id)
            post { onError(RpcError.transport("Lost the connection to Orca")) }
            fail("Lost the connection to Orca")
            return id
        }
        val timeoutMs = timeoutFor(method)
        if (timeoutMs > 0 && !isStreaming(method)) {
            reply.timeout = timeoutExecutor().schedule({ expire(id, reply) }, timeoutMs, TimeUnit.MILLISECONDS)
        }
        return id
    }

    private fun timeoutExecutor(): ScheduledExecutorService =
        timeouts ?: ScheduledThreadPoolExecutor(1) { r ->
            Thread(r, "orca-timeout").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }.also { timeouts = it }

    @Synchronized
    internal fun schedule(delayMs: Long, work: () -> Unit): () -> Unit {
        if (closed) return {}
        val cancelled = AtomicBoolean(false)
        val future = timeoutExecutor().schedule(
            {
                if (!closed && !cancelled.get()) {
                    post { if (!closed && !cancelled.get()) work() }
                }
            },
            delayMs.coerceAtLeast(0L),
            TimeUnit.MILLISECONDS,
        )
        return {
            cancelled.set(true)
            future.cancel(false)
        }
    }

    private fun expire(id: String, reply: Reply) {
        val dropped = synchronized(this) {
            if (closed || replies[id] !== reply) return@synchronized false
            replies.remove(id)
            true
        }
        if (dropped) post { reply.onError(RpcError.transport(TIMED_OUT)) }
    }

    @Synchronized
    fun forget(id: String) {
        replies.remove(id)?.timeout?.cancel(false)
    }

    /**
     * Replaces an in-flight subscription callback with a one-shot sentinel that invokes
     * [onReadyUnsubscribe] once a frame carrying a non-blank `subscriptionId` arrives, then
     * removes itself from [replies]. If a ready `subscriptionId` already arrived before the
     * queued delivery ran, invokes [onReadyUnsubscribe] directly without installing a sentinel.
     */
    internal fun cancelPendingSubscription(rpcId: String, onReadyUnsubscribe: (JSONObject) -> Unit) {
        val readyToUnsubscribe: JSONObject? = synchronized(this) {
            val existing = replies.remove(rpcId) ?: return
            existing.timeout?.cancel(false)
            existing.timeout = null
            if (closed) return
            val ready = existing.readyResult
            if (ready != null) {
                ready
            } else if (existing.terminated) {
                return
            } else {
                val fired = AtomicBoolean(false)
                lateinit var sentinel: Reply
                sentinel = Reply(
                    onError = { forget(rpcId) },
                    onResult = { frame ->
                        val subId = (frame.opt("subscriptionId") as? String)?.trim()?.ifEmpty { null }
                        if (subId != null && fired.compareAndSet(false, true)) {
                            try {
                                onReadyUnsubscribe(frame)
                            } finally {
                                forget(rpcId)
                            }
                        } else if (frame.optString("type") == "end") {
                            forget(rpcId)
                        }
                    },
                )
                sentinel.isPendingSubSentinel = true
                sentinel.timeout = timeoutExecutor().schedule(
                    {
                        synchronized(this) {
                            if (!closed && replies[rpcId] === sentinel) {
                                replies.remove(rpcId)
                            }
                        }
                    },
                    PENDING_SUB_SENTINEL_TIMEOUT_MS,
                    TimeUnit.MILLISECONDS,
                )
                replies[rpcId] = sentinel
                null
            }
        }
        if (readyToUnsubscribe != null) {
            post { if (!closed) onReadyUnsubscribe(readyToUnsubscribe) }
        }
    }

    fun close() = close(abrupt = false)

    @Synchronized
    fun close(abrupt: Boolean) {
        if (closed) return
        closed = true
        replies.values.forEach { it.timeout?.cancel(false) }
        replies.clear()
        timeouts?.shutdownNow()
        timeouts = null
        asking?.cancel()
        asking = null
        val ws = socket
        socket = null
        if (ws != null) {
            if (abrupt || stage != Stage.READY) {
                runCatching { ws.cancel() }
            } else if (!ws.close(NORMAL_CLOSE, null)) {
                runCatching { ws.cancel() }
            }
        }
    }

    private fun fail(why: String) {
        synchronized(this) {
            if (closed) return
            close()
        }
        post { onFailure(why) }
    }

    /** Hands one reply to its caller, unless the caller has stopped waiting for it. */
    private fun deliver(id: String, reply: Reply, last: Boolean, message: JSONObject) = post {
        val wanted = synchronized(this) {
            if (closed) return@synchronized false
            val current = if (last) replies.remove(id) else replies[id]
            if (current === reply) {
                if (last || !reply.isPendingSubSentinel) {
                    reply.timeout?.cancel(false)
                    reply.timeout = null
                }
                true
            } else {
                false
            }
        }
        if (wanted) {
            try {
                val raw = message.opt("result")
                val result = when (raw) {
                    is JSONObject -> raw
                    is JSONArray -> JSONObject().put("items", raw)
                    else -> JSONObject().put("value", raw ?: JSONObject.NULL)
                }
                if (!message.optBoolean("ok")) {
                    reply.onError(RpcError.parse(message.optJSONObject("error")))
                } else {
                    reply.onResult(result)
                }
            } catch (_: org.json.JSONException) {
                synchronized(this) { if (replies[id] === reply) replies.remove(id)?.timeout?.cancel(false) }
                reply.onError(RpcError.transport("Orca sent something the watch does not understand"))
            } catch (e: OrcaProtocolException) {
                synchronized(this) { if (replies[id] === reply) replies.remove(id)?.timeout?.cancel(false) }
                reply.onError(RpcError.transport(e.message.orEmpty()))
            }
        }
    }

    @Synchronized
    private fun receive(webSocket: WebSocket, text: String) {
        if (closed || socket !== webSocket) return
        if (text.length > MAX_INBOUND_FRAME_BYTES) {
            throw OrcaProtocolException(RESPONSE_TOO_LARGE)
        }
        when (stage) {
            Stage.RELAY -> {
                if (exceedsUtf8Limit(text, MAX_INBOUND_FRAME_BYTES)) {
                    throw OrcaProtocolException(RESPONSE_TOO_LARGE)
                }
                val answer = JSONObject(text)
                if (answer.optString("type") != "relay-hello") throw OrcaProtocolException(NOT_ON_RELAY)
                if (!answer.optBoolean("ok")) throw OrcaProtocolException(refusal(answer.optInt("code")))
                stage = Stage.HELLO
                // Newer relays have passed it on already, from the header.
                if (!answer.optBoolean("e2eeHelloForwarded")) webSocket.send(hello)
            }
            Stage.HELLO -> {
                if (exceedsUtf8Limit(text, MAX_INBOUND_FRAME_BYTES)) {
                    throw OrcaProtocolException(RESPONSE_TOO_LARGE)
                }
                session.acceptReady(text)
                stage = Stage.AUTH
                val auth = JSONObject().put("type", "e2ee_auth").put("v", 2)
                    .put("transcriptHashB64", session.transcriptHashB64).put("deviceToken", offer.deviceToken)
                webSocket.send(session.sealText(auth.toString()))
            }
            Stage.AUTH -> {
                val reply = JSONObject(session.openText(text))
                if (reply.optString("type") != "e2ee_authenticated" || reply.optString("transcriptHashB64") != session.transcriptHashB64) {
                    val code = if (reply.optString("type") == "e2ee_error") {
                        reply.optJSONObject("error")?.text("code")?.trim()
                    } else {
                        null
                    }
                    throw OrcaProtocolException(authFailureMessage(code))
                }
                stage = Stage.READY
                val capabilities = JSONObject().put("clientCapabilities", JSONArray(CAPABILITIES))
                call("runtime.clientCapabilities.update", capabilities) { onReady() }
            }
            Stage.READY -> {
                val reply = JSONObject(session.openText(text))
                val id = reply.optString("id")
                val waiting = replies[id] ?: return
                val last = !reply.optBoolean("ok") || !reply.optBoolean("streaming")
                if (reply.optBoolean("ok")) {
                    val result = reply.optJSONObject("result")
                    val subId = (result?.opt("subscriptionId") as? String)?.trim()?.ifEmpty { null }
                    if (subId != null && waiting.readyResult == null) {
                        waiting.readyResult = result
                    }
                }
                if (last) {
                    waiting.terminated = true
                    waiting.timeout?.cancel(false)
                    waiting.timeout = null
                }
                deliver(id, waiting, last = last, reply)
            }
        }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(this@OrcaClient) {
                if (closed || socket !== webSocket) return
                // Older relays read the pass from here instead of the header.
                webSocket.send(if (pass == null) hello else JSONObject().put("type", "relay-auth").put("v", 1).put("mode", "connect").put("credential", pass.token).toString())
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) = guarded { receive(webSocket, text) }

        // Nothing the watch asks for arrives as binary, but each frame still uses up a counter.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = guarded {
            synchronized(this@OrcaClient) {
                if (closed || socket !== webSocket) return@guarded
                if (stage != Stage.READY) throw OrcaProtocolException("Unexpected binary message")
                if (bytes.size > MAX_INBOUND_FRAME_BYTES) throw OrcaProtocolException(RESPONSE_TOO_LARGE)
                session.openBinary(bytes.toByteArray())
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            synchronized(this@OrcaClient) {
                if (closed || socket !== webSocket) return
            }
            val why = when {
                reason == "signed-out" -> "Your computer is signed out of Orca"
                else -> closeReason(code) ?: if (pass != null && code in REFUSALS) refusal(code) else lost()
            }
            fail(why)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            synchronized(this@OrcaClient) {
                if (closed || socket !== webSocket) return
            }
            Log.w("OrcaWatch", "socket failed: ${t.javaClass.simpleName} ${response?.code ?: ""}")
            fail(lost())
        }

        private fun guarded(work: () -> Unit) {
            try {
                work()
            } catch (e: OrcaProtocolException) {
                fail(e.message.orEmpty())
            } catch (_: org.json.JSONException) {
                fail("Orca sent something the watch does not understand")
            }
        }

        private fun lost() = when {
            stage == Stage.READY -> "Lost the connection to Orca"
            pass != null -> "Can't reach Orca. Is the watch online?"
            else -> "Can't reach Orca. Is the watch on the same Wi-Fi?"
        }
    }

    private fun timeoutFor(method: String): Long = timeoutForMethod(method, callTimeoutMs)

    internal companion object {
        private const val NORMAL_CLOSE = 1000
        private const val MAX_ANSWER = 16L * 1024
        private const val MAX_PLAINTEXT_FRAME_BYTES = 786_304
        private const val MAX_SEALED_FRAME_BYTES = 1_048_576
        internal const val MAX_INBOUND_FRAME_BYTES = 12 * 1024 * 1024
        internal const val PENDING_SUB_SENTINEL_TIMEOUT_MS = 60_000L
        internal const val MAX_OUTBOUND_QUEUE_BYTES = 4L * 1024 * 1024
        private const val REQUEST_TOO_LARGE = "Request is too large for Orca"
        private const val RESPONSE_TOO_LARGE = "Orca sent a message that is too large"
        internal const val DEFAULT_CALL_TIMEOUT_MS = 30_000L
        internal const val PR_ACTION_CALL_TIMEOUT_MS = 60_000L
        internal const val SLOW_CALL_TIMEOUT_MS = 90_000L
        internal const val MEDIUM_SLOW_CALL_TIMEOUT_MS = 120_000L
        internal const val WORKTREE_CALL_TIMEOUT_MS = 180_000L
        internal const val COMMAND_CALL_TIMEOUT_MS = 195_000L
        internal const val LONG_GIT_CALL_TIMEOUT_MS = 600_000L
        internal const val MANAGED_SERVER_UPDATE_CALL_TIMEOUT_MS = 900_000L
        private const val TIMED_OUT = "Orca took too long to answer"
        private val JSON = "application/json".toMediaType()
        private val BASE_HTTP = OkHttpClient.Builder()
            // A redirect must not carry the pass to somewhere else.
            .followRedirects(false)
            .pingInterval(120, TimeUnit.SECONDS)
            .build()

        internal fun isStreaming(method: String): Boolean =
            method.endsWith(".subscribe") ||
                method.endsWith("Subscribe") ||
                method == "session.tabs.subscribeAll" ||
                method == "agentSession.subscribeStatus" ||
                method == "agentSession.subscribeAvailability"

        internal fun exceedsUtf8Limit(text: String, maxBytes: Int): Boolean {
            if (text.length > maxBytes) return true
            if (text.length <= maxBytes / 3) return false
            var bytes = 0
            var i = 0
            val len = text.length
            while (i < len) {
                val ch = text[i]
                val add = when {
                    ch.code <= 0x7F -> 1
                    ch.code <= 0x7FF -> 2
                    Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(text[i + 1]) -> {
                        i++
                        4
                    }
                    else -> 3
                }
                if (add > maxBytes - bytes) return true
                bytes += add
                i++
            }
            return false
        }

        internal fun utf8ByteCount(text: String): Int {
            var bytes = 0L
            var i = 0
            val len = text.length
            while (i < len) {
                val ch = text[i]
                val add = when {
                    ch.code <= 0x7F -> 1L
                    ch.code <= 0x7FF -> 2L
                    Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(text[i + 1]) -> {
                        i++
                        4L
                    }
                    else -> 3L
                }
                bytes += add
                i++
            }
            require(bytes <= Int.MAX_VALUE) { "UTF-8 byte count overflows Int" }
            return bytes.toInt()
        }

        internal fun estimateSealedFrameLength(plaintext: String): Int =
            E2eeSession.estimateSealedTextLength(utf8ByteCount(plaintext))

        internal const val AUTH_REGISTRY_UNAVAILABLE = "Orca is temporarily unavailable. Try again."
        internal const val AUTH_REJECTED = "Orca no longer accepts this watch. Pair it again."
        internal const val RELAY_MOVED = "Orca moved to another relay. Reconnecting…"

        internal fun authFailureMessage(errorCode: String?): String =
            if (errorCode == "registry_unavailable") AUTH_REGISTRY_UNAVAILABLE else AUTH_REJECTED

        internal fun resolveFailureMessage(statusCode: Int): String =
            if (statusCode == 401) PASS_ENDED else NOT_ON_RELAY

        private const val PASS_ENDED = "The watch's away access has ended. Open the app at home to renew it."
        private const val NOT_ON_RELAY = "Your computer isn't on Orca's relay now. Is it awake, and signed in to Orca?"

        /** Why the relay hangs up: a bad pass, computer not there, lost, moved, too much, restarting. */
        private val REFUSALS = setOf(4401, 4404, 4408, 4409, 4429, 4503)

        internal fun refusal(code: Int) = when (code) {
            4401 -> PASS_ENDED
            4404 -> NOT_ON_RELAY
            4409 -> RELAY_MOVED
            else -> "Orca's relay is busy. Try again."
        }

        /** Orca opens chats only to a client that says it can show them, and which agents' chats. */
        private val CAPABILITIES = listOf(
            "agent-session.structured.v1",
            "agent-session.structured.claude.v1",
            "agent-session.structured.registered-agents.v1",
            "agent-session.structured.pi-dialogs.v1",
            "agent-session.turn-item.v1",
            "agent-session.current-requests.v1",
            "agent.launch.v2",
            "agent.launch.tab-closed.v1",
            "orchestration.person-approvals.v1",
        )
    }
}

private val MANAGED_SERVER_UPDATE_METHODS = setOf(
    "managedServer.update",
)

private val LONG_GIT_METHODS = setOf(
    "git.commit",
    "git.completeMerge",
    "git.fetch",
    "git.pull",
    "git.fastForward",
    "git.push",
    "git.rebaseFromBase",
    "git.forkSync",
    "agentSession.restartContinue",
    "agentSession.restartLaunchSettled",
    "worktree.create",
)

private val COMMAND_METHODS = setOf(
    "agentSession.conversationCommand",
    "agentSession.rewind",
)

private val WORKTREE_METHODS = setOf(
    "worktree.set",
    "ssh.connect",
)

private val MEDIUM_SLOW_METHODS = setOf(
    "bots.tools.problems",
    "mcpServers.problems",
    "agentSession.delete",
    "agentCliUpdate.check",
    "agentCliUpdate.run",
    "accounts.list",
)

private val SLOW_METHODS = setOf(
    "aiVault.listSessions",
    "aiVault.searchSessions",
    "files.search",
    "git.generateCommitMessage",
    "git.generatePullRequestFields",
    "hostedReview.create",
    "hostedReview.createStacked",
    "agentSession.accountUsage",
    "agentSession.mcp",
    "preflight.refreshAgents",
)

private val PR_ACTION_METHODS = setOf(
    "github.mergePR",
    "github.rerunPRChecks",
    "github.prFileContents",
    "github.project.listAccessible",
    "github.project.viewTable",
    "github.project.resolveRef",
    "github.project.listLabelsBySlug",
    "github.project.listAssignableUsersBySlug",
    "github.project.updateItemField",
    "github.project.clearItemField",
    "github.project.updateIssueBySlug",
    "github.project.addIssueCommentBySlug",
    "github.project.updatePullRequestBySlug",
    "git.discoverCommitMessageModels",
    "mcpServers.sessions.restart",
    "worktree.resolvePrBase",
    "worktree.resolveMrBase",
    "gitlab.updateMR",
    "gitlab.listAssignableUsers",
    "gitlab.updateMRReviewers",
    "updater.install",
    "preflight.check",
    "preflight.detectAgents",
    "preflight.detectRemoteAgents",
    "agentSession.modelCatalog",
    "aiVault.prepareSessionHandoffPrompt",
    "bots.sendRunAgain",
    "github.project.listIssueTypesBySlug",
    "github.project.updateIssueTypeBySlug",
    "github.project.updateIssueCommentBySlug",
    "github.updatePR",
    "github.addPRReviewComment",
    "aiVault.prepareSessionResume",
    "github.addPRReviewCommentReply",
    "bots.share.status",
    "markdown.saveTab",
    "agentSession.create",
    "agentSession.ensure",
    "agentSession.close",
    "session.tabs.createTerminal",
    "session.tabs.close",
    "orcaAccount.selectOrg",
    "google.status",
    "bots.github.state",
    "bots.github.users",
    "bots.github.setDefaultBot",
    "bots.linear.state",
    "bots.linear.members",
    "bots.linear.setDefaultBot",
    "bots.slack.state",
    "bots.slack.members",
    "bots.composio.status",
    "bots.composio.apps",
    "bots.composio.app",
    "bots.composio.connections",
    "bots.composio.eventsStatus",
    "bots.composio.checkLimit",
    "bots.share.view",
    "bots.share.review",
    "mcpServers.copy",
    "browser.back",
    "browser.forward",
    "browser.reload",
    "browser.goto",
    "browser.tabCreate",
    "repo.create",
    "terminal.wait",
)

/** Returns the RPC timeout budget for [method], honoring any non-default [defaultMs] override. */
internal fun timeoutForMethod(
    method: String,
    defaultMs: Long = OrcaClient.DEFAULT_CALL_TIMEOUT_MS,
): Long = when {
    defaultMs != OrcaClient.DEFAULT_CALL_TIMEOUT_MS -> defaultMs
    method in MANAGED_SERVER_UPDATE_METHODS -> OrcaClient.MANAGED_SERVER_UPDATE_CALL_TIMEOUT_MS
    method in LONG_GIT_METHODS -> OrcaClient.LONG_GIT_CALL_TIMEOUT_MS
    method in COMMAND_METHODS -> OrcaClient.COMMAND_CALL_TIMEOUT_MS
    method in WORKTREE_METHODS -> OrcaClient.WORKTREE_CALL_TIMEOUT_MS
    method in MEDIUM_SLOW_METHODS -> OrcaClient.MEDIUM_SLOW_CALL_TIMEOUT_MS
    method in SLOW_METHODS -> OrcaClient.SLOW_CALL_TIMEOUT_MS
    method in PR_ACTION_METHODS -> OrcaClient.PR_ACTION_CALL_TIMEOUT_MS
    else -> OrcaClient.DEFAULT_CALL_TIMEOUT_MS
}

/** Maps known WebSocket close codes to short watch-friendly disconnect messages. */
internal fun closeReason(code: Int): String? = when (code) {
    1009 -> "Message was too large for Orca"
    1012 -> "Orca is restarting. Try again in a moment."
    1013 -> "Orca is busy. Try again."
    4409 -> OrcaClient.RELAY_MOVED
    4410 -> "Orca closed this connection cleanly. Try again."
    else -> null
}

private const val DEFAULT_RPC_ERROR = "Orca refused the request"
private const val MAX_RPC_ERROR_LENGTH = 180
private val IPC_PREFIX_REGEX = Regex("^Error invoking remote method '[^']+':\\s*")
private val JS_ERROR_PREFIX_REGEX = Regex("^(?:ZodError|TypeError|RangeError|Error):\\s*")
private val TRUNCATED_JSON_START_REGEX = Regex("^\\[\\s*\\{|^\\{\\s*\"")
private val JSON_MESSAGE_REGEX = Regex("\"message\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"")
private val STACK_FRAME_SPLIT_REGEX = Regex("\\r?\\n\\s+at\\s+")
private val CONTROL_CHARS_REGEX = Regex("[\\u0000-\\u001F\\u007F]+")
private val WHITESPACE_REGEX = Regex("\\s+")
private val ENOENT_REGEX = Regex("^ENOENT\\b")
private val SNAKE_CASE_REGEX = Regex("^[a-z][a-z0-9]*(?:_[a-z0-9]+)+$")

private val RPC_ERROR_CODES = mapOf(
    "method_not_found" to "Update Orca on this computer to use this",
    "remote_runtime_unavailable" to "That computer isn't reachable right now",
    "remote_update_version_mismatch" to "That update version changed. Refresh and try again.",
    "runtime_unavailable" to "That computer isn't reachable right now",
    "unauthorized" to "Orca no longer accepts this watch",
    "forbidden" to "This action isn't allowed from the watch",
    "timeout" to "Orca took too long to answer",
    "bots_disabled" to "Bots are turned off in Orca",
    "selector_not_found" to "That workspace is no longer open",
    "file_too_large" to "File is too large for the watch",
    "git_diff_too_large" to "Diff is too large to show here",
    "approval_not_open" to "Already answered",
    "approval_requires_person" to "Answer this in Orca",
    "item_changed" to "Item changed — refresh and try again",
    "managed_server_update_option_not_allowed" to "That update option isn't allowed from the watch",
    "file_not_found" to "File not found",
    "shared_bot_phone_refused" to "Team sharing is turned off in Orca",
    "shared_bot_unknown" to "That shared agent is no longer available",
    "shared_bot_host_offline" to "That agent's computer is offline",
    "renderer_unavailable" to "Open this document in Orca",
    "tab_not_found" to "That tab is no longer open",
    "run_not_found" to "That run is no longer available",
    "bot_not_found" to "That bot is no longer available",
    "not_an_image" to "That file isn't an image",
    "invalid_tab_order" to "Couldn't reorder tabs. Refresh and try again.",
    "mcp_server_not_command" to "That MCP server doesn't run a command",
    "target_group_not_found" to "Tab group changed — refresh and try again",
    "bot_offer_already_answered" to "That offer was already answered",
    "binary_file" to "Can't preview a binary file on the watch",
    "terminal_not_found" to "That terminal is no longer open",
    "conflict" to "File changed on computer — refresh and try again",
    "not_utf8" to "File isn't UTF-8 text",
    "unsupported_preview" to "This markdown tab is read-only",
    "unsupported_untitled" to "This markdown tab is read-only",
    "unsupported_tab" to "This markdown tab is read-only",
    "session_tab_close_canceled" to "Couldn't close that tab",
    "session_tab_close_failed" to "Couldn't close that tab",
    "session_tab_close_timeout" to "Couldn't close that tab",
    "session_tabs_inventory_unstable" to "Tabs are still loading. Try again.",
    "pairing_context_unavailable" to "Direct endpoints aren't available here",
    "googleAccountsChanged" to "Google accounts changed — refresh and try again",
    "browser_unavailable" to "Browser isn't available on this computer",
    "browser_no_tab" to "No browser tab open",
    "browser_tab_not_found" to "Browser tab is closed",
    "browser_tab_closed" to "Browser tab is closed",
    "browser_expected_url_mismatch" to "Page changed — refresh and try again",
    "browser_navigation_failed" to "Couldn't load that page",
    "browser_timeout" to "Browser took too long to answer",
    "file_write_refused" to "File write wasn't allowed",
    "terminal_handle_stale" to "Terminal restarted — reopen it",
    "terminal_exited" to "Terminal already exited",
    "voice_model_unknown" to "Speech model not found",
    "voice_dictation_unavailable" to "Dictation isn't available on this computer",
)

/** Structured RPC error metadata paired with watch-friendly [message] text. */
internal data class RpcError(
    val code: String?,
    val message: String,
    val refusalCode: String?,
    val refusalReason: String?,
) {
    companion object {
        fun transport(message: String): RpcError =
            RpcError(code = null, message = message, refusalCode = null, refusalReason = null)

        fun parse(error: JSONObject?): RpcError {
            val refusal = error?.optJSONObject("data")?.optJSONObject("refusal")
            return RpcError(
                code = error?.text("code")?.trim()?.ifEmpty { null },
                message = humanizeRpcError(error),
                refusalCode = refusal?.text("code")?.trim()?.ifEmpty { null },
                refusalReason = refusal?.optJSONObject("details")?.text("reason")?.trim()?.ifEmpty { null },
            )
        }
    }
}

/** Formats an Orca RPC error object into short, readable text without leaking JSON or stack traces. */
internal fun humanizeRpcError(error: JSONObject?): String {
    val code = error?.text("code")?.trim()?.takeIf { it.isNotEmpty() }
    val raw = error?.text("message")
    return cleanRpcError(raw, code, depth = 0)
}

private fun cleanRpcError(raw: String?, code: String?, depth: Int): String {
    val stripped = raw
        ?.trim()
        ?.replace(IPC_PREFIX_REGEX, "")
        ?.trimStart()
        ?.replace(JS_ERROR_PREFIX_REGEX, "")
        ?.trim()
        .orEmpty()

    if (depth == 0) {
        if (isPassthroughRpcToken(stripped)) return stripped
        if (code != null && isPassthroughRpcToken(code)) return code
    }
    if (stripped.isEmpty()) return fallbackRpcError(code)

    if (stripped.startsWith("[")) {
        val parsed = try {
            JSONArray(stripped)
        } catch (_: JSONException) {
            null
        }
        if (parsed != null) {
            if (depth >= 2) return fallbackRpcError(code)
            val extracted = extractZodIssueMessage(parsed) ?: return fallbackRpcError(code)
            return cleanRpcError(extracted, code, depth + 1)
        }
    } else if (stripped.startsWith("{")) {
        val parsed = try {
            JSONObject(stripped)
        } catch (_: JSONException) {
            null
        }
        if (parsed != null) {
            if (depth >= 2) return fallbackRpcError(code)
            val nestedText = parsed.text("message") ?: parsed.text("error")
            if (nestedText != null) return cleanRpcError(nestedText, code, depth + 1)
            val nestedObj = parsed.optJSONObject("error")
            if (nestedObj != null) {
                val inner = nestedObj.text("message") ?: nestedObj.text("error")
                return if (inner != null) cleanRpcError(inner, code, depth + 1) else fallbackRpcError(code)
            }
            return fallbackRpcError(code)
        }
    }

    if (TRUNCATED_JSON_START_REGEX.containsMatchIn(stripped)) {
        val match = JSON_MESSAGE_REGEX.find(stripped)?.groupValues?.get(1)
        val unescaped = match?.let(::unescapeJsonString)?.takeIf { it.isNotBlank() }
        return if (unescaped != null && depth < 2) cleanRpcError(unescaped, code, depth + 1) else fallbackRpcError(code)
    }

    val firstLine = stripped
        .split(STACK_FRAME_SPLIT_REGEX, limit = 2)
        .first()
        .lineSequence()
        .firstOrNull { it.isNotBlank() }
        .orEmpty()
    val collapsed = firstLine
        .replace(CONTROL_CHARS_REGEX, " ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()
    if (collapsed.isEmpty()) return fallbackRpcError(code)
    if (isPassthroughRpcToken(collapsed)) return collapsed
    if (ENOENT_REGEX.containsMatchIn(collapsed)) return "File not found"
    mapRpcToken(collapsed)?.let { return capRpcError(it) }
    return capRpcError(collapsed)
}

private fun extractZodIssueMessage(array: JSONArray): String? {
    for (i in 0 until array.length()) {
        val issue = array.optJSONObject(i) ?: continue
        val msg = issue.text("message")?.trim() ?: continue
        if (msg == "Invalid input" || msg == "Required") {
            val path = issue.optJSONArray("path")
            if (path != null && path.length() > 0) {
                val leaf = path.opt(path.length() - 1)
                val field = if (leaf != null && leaf != JSONObject.NULL) leaf.toString().trim().takeIf { it.isNotEmpty() } else null
                if (field != null) return "Invalid $field"
            }
        }
        return msg
    }
    return null
}

private fun isPassthroughRpcToken(token: String): Boolean =
    token.startsWith("look_now_") ||
        token.startsWith("tidy_now_") ||
        token == "agent_session_operation_unknown" ||
        token == "agent_launch_tab_closed"

private fun mapRpcToken(token: String): String? {
    RPC_ERROR_CODES[token]?.let { return it }
    if (SNAKE_CASE_REGEX.matches(token)) {
        return token.replace('_', ' ').replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
        }
    }
    return null
}

private fun fallbackRpcError(code: String?): String =
    code?.let(::mapRpcToken)?.let(::capRpcError) ?: DEFAULT_RPC_ERROR

private fun capRpcError(text: String): String =
    if (text.length > MAX_RPC_ERROR_LENGTH) text.take(MAX_RPC_ERROR_LENGTH - 1).trimEnd() + "…" else text

private fun unescapeJsonString(value: String): String = buildString(value.length) {
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '\\' && i + 1 < value.length) {
            when (val next = value[i + 1]) {
                '"' -> append('"')
                '\\' -> append('\\')
                'n' -> append(' ')
                'r' -> append(' ')
                't' -> append(' ')
                else -> append(next)
            }
            i += 2
        } else {
            append(c)
            i += 1
        }
    }
}
