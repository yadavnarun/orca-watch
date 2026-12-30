package dev.orcawatch.orca

import org.json.JSONObject

const val AGENT_AVAILABILITY_PHONE_CAP = "agent-session.availability.phone.v1"

private const val MAX_AGENTS = 128
private const val MAX_REASON_LENGTH = 64

/** Capability flags advertised for one registered agent by `agentSession.agents`. */
data class RegisteredAgentCapabilities(
    val rewind: Boolean,
    val compact: Boolean,
    val threadGoal: Boolean,
    val mcpServers: Boolean,
    val contextUsage: Boolean,
    val imagePrompts: Boolean,
    val steering: String?,
    val approvalEnforcement: String?,
)

/** One entry from `agentSession.agents`. */
data class RegisteredAgentInfo(
    val agent: String,
    val capabilities: RegisteredAgentCapabilities,
    val managedRuntime: Boolean = false,
) {
    companion object {
        fun parseList(json: JSONObject): List<RegisteredAgentInfo> {
            val array = json.optJSONArray("agents") ?: return emptyList()
            val result = mutableListOf<RegisteredAgentInfo>()
            val seen = HashSet<String>()
            val limit = minOf(array.length(), MAX_AGENTS)
            for (i in 0 until limit) {
                val row = array.optJSONObject(i) ?: continue
                val agent = row.text("agent")?.trim() ?: continue
                val caps = row.optJSONObject("capabilities") ?: continue
                if (!seen.add(agent)) continue
                result.add(
                    RegisteredAgentInfo(
                        agent = agent,
                        capabilities = RegisteredAgentCapabilities(
                            rewind = (caps.opt("rewind") as? Boolean) == true,
                            compact = (caps.opt("compact") as? Boolean) == true,
                            threadGoal = (caps.opt("threadGoal") as? Boolean) == true,
                            mcpServers = (caps.opt("mcpServers") as? Boolean) == true,
                            contextUsage = (caps.opt("contextUsage") as? Boolean) == true,
                            imagePrompts = (caps.opt("imagePrompts") as? Boolean) == true,
                            steering = if (caps.text("steering")?.trim() == "inject") "inject" else "queue",
                            approvalEnforcement = if (caps.text("approvalEnforcement")?.trim() == "provider") "provider" else "orca",
                        ),
                        managedRuntime = (row.opt("managedRuntime") as? Boolean) == true,
                    ),
                )
            }
            return result
        }
    }
}

/** Health entry for one agent from `agentSession.subscribeAvailability`. */
data class AgentAvailabilityEntry(
    val agent: String,
    val state: String,
    val reason: String? = null,
    val chatProgram: String? = null,
)

/**
 * Tracks live per-agent availability snapshots per host via `agentSession.subscribeAvailability`.
 * Orca exposes no mobile unsubscribe RPC for this stream, so [stop] forgets locally.
 */
class AgentAvailabilityFeed(
    private val client: OrcaClient,
    private val onChange: () -> Unit,
) {
    private val calls = HashMap<String?, String>()
    private val generations = HashMap<String?, Int>()
    private var nextGeneration = 0
    private val byHost = HashMap<String?, LinkedHashMap<String, AgentAvailabilityEntry>>()

    fun start(host: Host) {
        if (AGENT_AVAILABILITY_PHONE_CAP !in host.capabilities || host.id in calls) return
        val gen = ++nextGeneration
        generations[host.id] = gen
        var callId: String? = null
        var endedBeforeReturn = false
        val issued = client.call(
            "agentSession.subscribeAvailability",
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
            if (applyFrame(host.id, event)) onChange()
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

    fun entriesOf(hostId: String?): List<AgentAvailabilityEntry> =
        byHost[hostId]?.values?.toList().orEmpty()

    internal fun applyFrame(hostId: String?, event: JSONObject): Boolean = when (event.optString("type")) {
        "availability" -> {
            val agents = event.optJSONArray("agents") ?: return false
            val next = LinkedHashMap<String, AgentAvailabilityEntry>()
            val limit = minOf(agents.length(), MAX_AGENTS)
            for (i in 0 until limit) {
                val entry = parseEntry(agents.optJSONObject(i)) ?: continue
                if (entry.agent !in next) next[entry.agent] = entry
            }
            val previous = byHost[hostId].orEmpty()
            if (previous == next) {
                false
            } else {
                if (next.isEmpty()) byHost.remove(hostId) else byHost[hostId] = next
                true
            }
        }
        "end" -> {
            generations.remove(hostId)
            calls.remove(hostId)
            byHost.remove(hostId)?.isNotEmpty() == true
        }
        else -> false
    }

    private fun parseEntry(json: JSONObject?): AgentAvailabilityEntry? {
        if (json == null) return null
        val agent = json.text("agent")?.trim() ?: return null
        val rawState = json.text("state")?.trim() ?: return null
        val state = when (rawState) {
            "available", "refused", "unknown" -> rawState
            else -> "unknown"
        }
        val reason = if (state == "refused") {
            json.text("reason")?.trim()?.takeSurrogateSafe(MAX_REASON_LENGTH)
        } else {
            null
        }
        val chatProgram = json.text("chatProgram")?.trim()?.let { program ->
            when (program) {
                "available", "installable", "missing", "unknown" -> program
                else -> "unknown"
            }
        }
        return AgentAvailabilityEntry(
            agent = agent,
            state = state,
            reason = reason,
            chatProgram = chatProgram,
        )
    }

    private fun String.takeSurrogateSafe(maxChars: Int): String {
        if (length <= maxChars) return this
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(this[end - 1])) end--
        return substring(0, end)
    }
}
