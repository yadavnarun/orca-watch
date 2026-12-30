package dev.orcawatch.orca

import org.json.JSONObject

/** Live status snapshot for one agent session from `agentSession.subscribeStatus`. */
data class SessionLiveStatus(
    val sessionId: String,
    val awaitsQuestion: AsyncQuestion?,
    val asyncQuestionsSkippedThrough: String?,
    val usageLimitContinue: UsageLimitContinue?,
    val rewindBlockedReason: String? = null,
)

/**
 * Tracks live per-session status per host via `agentSession.subscribeStatus`.
 * Orca exposes no mobile unsubscribe RPC for this stream, so [stop] forgets locally.
 */
class SessionStatusFeed(
    private val client: OrcaClient,
    private val onChange: () -> Unit,
) {
    private val calls = HashMap<String?, String>()
    private val generations = HashMap<String?, Int>()
    private var nextGeneration = 0
    private val byHost = HashMap<String?, LinkedHashMap<String, SessionLiveStatus>>()

    fun start(host: Host) {
        if (STATUS_FEED !in host.capabilities || host.id in calls) return
        val gen = ++nextGeneration
        generations[host.id] = gen
        var callId: String? = null
        var endedBeforeReturn = false
        val issued = client.call(
            "agentSession.subscribeStatus",
            JSONObject(),
            host.id,
            onError = {
                val id = callId
                if (id == null) {
                    if (generations[host.id] == gen) {
                        endedBeforeReturn = true
                        generations.remove(host.id)
                        if (byHost.remove(host.id) != null) onChange()
                    }
                } else if (calls[host.id] == id) {
                    calls.remove(host.id)
                    generations.remove(host.id)
                    if (byHost.remove(host.id) != null) onChange()
                }
            },
        ) { event ->
            val id = callId
            if (id == null) {
                if (endedBeforeReturn || generations[host.id] != gen) return@call
            } else if (calls[host.id] != id) {
                return@call
            }
            if (event.optString("type") == "end") {
                if (id == null) {
                    endedBeforeReturn = true
                    generations.remove(host.id)
                } else {
                    calls.remove(host.id)
                    generations.remove(host.id)
                }
                if (byHost.remove(host.id) != null) onChange()
                return@call
            }
            if (applyEvent(host.id, event)) onChange()
        }
        if (endedBeforeReturn || generations[host.id] != gen) {
            if (!endedBeforeReturn) client.forget(issued)
        } else {
            callId = issued
            calls[host.id] = issued
        }
    }

    internal fun hasActiveCall(hostId: String?): Boolean = hostId in calls

    fun removeHost(hostId: String?) {
        generations.remove(hostId)
        calls.remove(hostId)?.let(client::forget)
        if (byHost.remove(hostId) != null) onChange()
    }

    fun retainHosts(activeIds: Set<String?>) {
        val staleGens = generations.keys.filter { it !in activeIds }
        staleGens.forEach { generations.remove(it) }
        val staleCalls = calls.keys.filter { it !in activeIds }
        staleCalls.forEach { hostId ->
            calls.remove(hostId)?.let(client::forget)
        }
        val staleHosts = byHost.keys.filter { it !in activeIds }
        var removed = false
        staleHosts.forEach { hostId ->
            if (byHost.remove(hostId) != null) removed = true
        }
        if (removed) onChange()
    }

    fun stop() {
        generations.clear()
        calls.values.forEach(client::forget)
        calls.clear()
        byHost.clear()
    }

    fun statusOf(hostId: String?, sessionId: String): SessionLiveStatus? = byHost[hostId]?.get(sessionId)

    internal fun sessionCount(hostId: String?): Int = byHost[hostId]?.size ?: 0

    internal fun applyEvent(hostId: String?, event: JSONObject): Boolean = when (event.optString("type")) {
        "snapshot" -> {
            val next = newSessionMap()
            val sessions = event.optJSONArray("sessions")
            if (sessions != null) {
                for (i in 0 until sessions.length()) {
                    if (next.size >= MAX_SESSIONS) break
                    val status = parseStatus(sessions.optJSONObject(i)) ?: continue
                    next.remove(status.sessionId)
                    next[status.sessionId] = status
                }
            }
            val previous = byHost[hostId].orEmpty()
            if (previous == next) {
                false
            } else {
                if (next.isEmpty()) byHost.remove(hostId) else byHost[hostId] = next
                true
            }
        }
        "status" -> {
            val status = parseStatus(event.optJSONObject("session")) ?: return false
            val map = byHost.getOrPut(hostId) { newSessionMap() }
            val previous = map[status.sessionId]
            // Re-insert so the most recently seen session stays at the tail and the oldest is evicted past MAX_SESSIONS.
            map.remove(status.sessionId)
            map[status.sessionId] = status
            previous != status
        }
        "removed" -> {
            val ids = event.optJSONArray("sessionIds") ?: return false
            val map = byHost[hostId] ?: return false
            var changed = false
            for (i in 0 until ids.length()) {
                val id = (ids.opt(i) as? String)?.takeIf(String::isNotBlank) ?: continue
                if (map.remove(id) != null) changed = true
            }
            if (map.isEmpty()) byHost.remove(hostId)
            changed
        }
        "end" -> {
            generations.remove(hostId)
            calls.remove(hostId)
            byHost.remove(hostId)?.isNotEmpty() == true
        }
        else -> false
    }

    private fun parseStatus(json: JSONObject?): SessionLiveStatus? {
        if (json == null) return null
        val sessionId = json.text("sessionId") ?: return null
        val skippedThrough = json.text("asyncQuestionsSkippedThrough")
        val awaitsQuestion = json.optJSONObject("awaitsQuestion")?.let { aq ->
            val itemId = aq.text("itemId") ?: return@let null
            if (itemId == skippedThrough) return@let null
            val text = aq.text("text")?.takeSurrogateSafe(MAX_TEXT_LENGTH) ?: return@let null
            AsyncQuestion(itemId, text)
        }
        return SessionLiveStatus(
            sessionId = sessionId,
            awaitsQuestion = awaitsQuestion,
            asyncQuestionsSkippedThrough = skippedThrough,
            usageLimitContinue = UsageLimitContinue.parse(json.optJSONObject("usageLimitContinue")),
            rewindBlockedReason = json.text("rewindBlockedReason")?.takeSurrogateSafe(MAX_TEXT_LENGTH),
        )
    }

    private fun newSessionMap(): LinkedHashMap<String, SessionLiveStatus> =
        object : LinkedHashMap<String, SessionLiveStatus>(16, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SessionLiveStatus>?): Boolean =
                size > MAX_SESSIONS
        }

    private fun String.takeSurrogateSafe(maxChars: Int): String {
        if (length <= maxChars) return this
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(this[end - 1])) end--
        return substring(0, end)
    }

    companion object {
        const val STATUS_FEED = "agent-session.status-feed.v1"
        internal const val MAX_SESSIONS = 256
        private const val MAX_TEXT_LENGTH = 128
    }
}
