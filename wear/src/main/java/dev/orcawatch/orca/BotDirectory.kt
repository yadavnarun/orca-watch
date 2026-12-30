package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Base64
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** What is known about one bot. [items] is null until its page is opened. */
data class BotState(
    val bot: Bot,
    val needsYou: List<Item> = emptyList(),
    val chats: List<Chat> = emptyList(),
    val items: List<Item>? = null,
    val automations: List<Automation> = emptyList(),
    val waits: List<Automation> = emptyList(),
    val workers: List<BotWorker> = emptyList(),
    val inProgress: List<ActivityRow> = emptyList(),
    val completed: List<ActivityRow> = emptyList(),
    val suggestions: List<Suggestion> = emptyList(),
    val lookingAround: Boolean = false,
    val pairedAsks: List<PairedServerAsk> = emptyList(),
    val upNextUnseen: Int = 0,
) {
    val waitingChats: List<Chat> get() = chats.filter { it.needsYou && !it.closed && !(it.isHome && pairedAsks.isNotEmpty()) }
    val waitingWorkers: List<String> get() = chats.filterNot { it.closed }.flatMap { it.waitingWorkers }
    val home: Chat? get() = chats.find { it.isHome && !it.closed }
    val waitingCount: Int get() = needsYou.size + waitingChats.size + waitingWorkers.size + pairedAsks.size
}

/** One row of a computer's project list, kept so unchanged rows need not be sent again. */
class ProjectRow(val project: Project?, val coders: List<Coder>)

/** One computer's projects as last read, by the row Orca listed them in, so that only what changed is sent again. */
class CoderList(val snapshot: String?, val rows: List<ProjectRow>)

/** Handles returned by [BotDirectory.subscribeNativeChatTracked] so unsubscribe cancels both local and server state. */
data class NativeChatSubscription(val rpcId: String, val subscriptionId: String)

/** Every bot on the paired computer and on the servers it is connected to. Reading it changes nothing in Orca. */
class BotDirectory(
    private val client: OrcaClient,
    /** From an earlier connection, shown until this one has read them again. */
    known: List<BotState> = emptyList(),
    private val coderLists: MutableMap<String?, CoderList> = HashMap(),
    private val now: () -> Long = System::currentTimeMillis,
    private val onChange: () -> Unit,
) {
    private val states = known.associateByTo(LinkedHashMap()) { it.bot.key }
    private val hosts = LinkedHashMap<String?, Host>()
    private val readyRelayHosts = HashSet<String>()
    private val pairedAsksByHost = LinkedHashMap<String?, List<PairedServerAsk>>()
    private val restartByHost = LinkedHashMap<String?, Pair<List<RestartResumeCandidate>, List<RestartResumeFailure>>>()
    private val repoIconIdsByHost = LinkedHashMap<String?, Map<String, String>>()
    private val lineageByHost = HashMap<String?, Map<String, WorktreeParentRef>>()
    private val lineageFetchedAt = HashMap<String?, Long>()
    private val lineageUnsupportedHosts = HashSet<String?>()
    private val upNextFetchedAt = HashMap<String?, Long>()
    private val upNextUnsupportedHosts = HashSet<String?>()
    private val upNextSeenRound = HashMap<String, Int>()
    private val markedCoderRead = object : LinkedHashMap<Pair<String?, String>, Long>(
        MARKED_CODER_READ_MAX,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Pair<String?, String>, Long>?,
        ): Boolean = size > MARKED_CODER_READ_MAX
    }
    private val codersGenByHost = HashMap<String?, Long>()
    private val reposGenByHost = HashMap<String?, Long>()
    private val restartGenByHost = HashMap<String?, Long>()
    private val pairedAsksGenByHost = HashMap<String?, Long>()
    private val itemsGenByBot = HashMap<String, Long>()
    private val automationsGenByBot = HashMap<String, Long>()
    private val coderProblemsByHost = LinkedHashMap<String?, String>()
    private var nextCodersGen = 0L
    private var nextReposGen = 0L
    private var nextRestartGen = 0L
    private var nextPairedAsksGen = 0L
    private var nextItemsGen = 0L
    private var nextAutomationsGen = 0L
    private var workItemCountsEpoch = 0L
    private val botRosterCache = MetadataCache<Pair<String?, Boolean>, BotRosterResult>(now)
    private val botAgentChoicesCache = MetadataCache<Pair<String?, String?>, BotAgentChoicesResult>(now)
    private val botImportSourcesCache = MetadataCache<String?, BotImportSourcesResult>(now)
    private val autoRestoreFitCache = MetadataCache<String?, TerminalAutoRestoreFit>(now)
    private val inFlightMrReviewerUpdates = HashSet<Triple<String?, String, Int>>()
    private val workItemCounts = object : LinkedHashMap<Triple<String?, String, String>, Pair<Long, Int>>(
        WORK_ITEM_COUNT_CACHE_MAX,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Triple<String?, String, String>, Pair<Long, Int>>?,
        ): Boolean = size > WORK_ITEM_COUNT_CACHE_MAX
    }
    private val statusFeed = SessionStatusFeed(client, onChange)
    private val availabilityFeed = AgentAvailabilityFeed(client, onChange)
    private val seen = HashSet<String>()
    private var pending = 0

    /** Reads begun before the latest [refresh] that gave up on them no longer count as pending. */
    private var round = 0
    private var primaryAnsweredRound = -1
    private var hostsListResolved = false
    private var expectedBotLists = 0
    private var succeededBotLists = 0
    private var began = 0L

    /** True once the primary paired Mac answered `status.get` in the current refresh round. */
    val primaryAnsweredThisRound: Boolean get() = primaryAnsweredRound == round

    /** Starts of the alert keys whose lists were read in full this time. */
    private val fresh = HashSet<String>()

    val bots: List<BotState> get() = states.values.toList()
    val loading: Boolean get() = pending > 0

    /** Returns the known [Host] (including its capabilities) for [id], or null if not yet seen. */
    fun host(id: String?): Host? = hosts[id] ?: bots.firstOrNull { it.bot.host.id == id }?.bot?.host

    /** Last read waiting paired-server asks for [hostId]. */
    fun pairedAsks(hostId: String?): List<PairedServerAsk> = pairedAsksByHost[hostId].orEmpty()

    /** Restart-resumable agent sessions across connected hosts advertising [RESTART_RESUME]. */
    val restartResumable: List<RestartResumeCandidate> get() = restartByHost.values.flatMap { it.first }

    /** Restart-resumable agent sessions that failed to restart across connected hosts. */
    val restartResumeFailed: List<RestartResumeFailure> get() = restartByHost.values.flatMap { it.second }

    /** Merged repository icon ID map across connected hosts, populated from `repo.list`. */
    val repoIconIds: Map<String, String>
        get() = LinkedHashMap<String, String>().apply { repoIconIdsByHost.values.forEach(::putAll) }

    /** Looks up the icon ID reported by `repo.list` for [project], checking host-qualified and bare repo keys. */
    fun iconIdOf(project: Project): String? {
        val repoId = project.repoId ?: project.id
        val execHostId = project.host.id ?: "local"
        val candidates = buildList {
            add("$execHostId|$repoId")
            if (execHostId.startsWith("runtime:")) {
                add("${execHostId.removePrefix("runtime:")}|$repoId")
            }
            add(repoId)
        }
        val primary = repoIconIdsByHost[project.host.id]
        if (primary != null) {
            for (key in candidates) {
                primary[key]?.let { return it }
            }
        }
        if (project.host.id != null) {
            val fallback = repoIconIdsByHost[null]
            if (fallback != null) {
                for (key in candidates) {
                    fallback[key]?.let { return it }
                }
            }
        }
        return null
    }

    /** True once at least one host answered `status.get` and populated [hosts]. */
    val hasResolvedHosts: Boolean get() = hosts.isNotEmpty()

    /** Hosts discovered in the latest refresh (or inferred from loaded bots). */
    val connectedHosts: List<Host> get() = hosts.values.toList().ifEmpty { states.values.map { it.bot.host }.distinctBy { it.id } }

    /** Computers or bots that could not be read, so a short list is never mistaken for a full one. */
    var problems: List<String> = emptyList()
        private set

    /** SSH-managed remote server hosts reported by `mobileRelay.hosts.list`. */
    var managedServerHosts: List<ManagedServerHost> = emptyList()
        private set

    fun refresh() {
        // One computer that never answers must not hold up all the others for good.
        if (loading && now() - began < STUCK_MS) return
        began = now()
        round++
        pending = 0
        fresh.clear()
        seen.clear()
        readyRelayHosts.clear()
        hostsListResolved = false
        expectedBotLists = 0
        succeededBotLists = 0
        problems = emptyList()
        read("status.get", null, null, "This computer") { status ->
            primaryAnsweredRound = round
            val capabilities = status.capabilities()
            Host(null, "", capabilities).let {
                hosts[it.id] = it
                readBots(it)
                readCoders(it, inRefresh = true)
                readLineage(it)
                readPairedAsks(it)
                readRestartResumable(it, inRefresh = true)
            }
            if (RELAY in capabilities) {
                read("mobileRelay.hosts.list", null, null, "Other computers") { result ->
                    val hostsArray = result.optJSONArray("hosts")
                    if (hostsArray == null) {
                        problems = problems + "Other computers: bad response"
                        return@read
                    }
                    hostsListResolved = true
                    val list = hostsArray.objects()
                    managedServerHosts = list.mapNotNull(ManagedServerHost::parse)
                    val active = HashSet<String?>().apply { add(null) }
                    val nonReadyIds = HashSet<String>()
                    list.forEach { json ->
                        val hostId = json.text("hostId") ?: return@forEach
                        active += hostId
                        if (json.optString("relay") == "ready") {
                            readyRelayHosts += hostId
                        } else {
                            nonReadyIds += hostId
                        }
                    }
                    readyRelayHosts.removeAll(nonReadyIds)
                    pruneRemovedHosts(active)
                    list.forEach(::readServer)
                }
            } else {
                hostsListResolved = true
                managedServerHosts = emptyList()
                pruneRemovedHosts(setOf(null))
            }
        }
    }

    private fun pruneRemovedHosts(activeIds: Set<String?>) {
        val removedHosts = hosts.keys.retainAll(activeIds)
        readyRelayHosts.retainAll { it in activeIds }
        states.entries.removeAll { it.value.bot.host.id !in activeIds }
        pairedAsksByHost.keys.retainAll(activeIds)
        restartByHost.keys.retainAll(activeIds)
        repoIconIdsByHost.keys.retainAll(activeIds)
        lineageByHost.keys.retainAll(activeIds)
        lineageFetchedAt.keys.retainAll(activeIds)
        lineageUnsupportedHosts.retainAll(activeIds)
        upNextFetchedAt.keys.retainAll(activeIds)
        upNextUnsupportedHosts.retainAll(activeIds)
        upNextSeenRound.keys.retainAll { key -> states.containsKey(key) }
        itemsGenByBot.keys.retainAll { key -> states.containsKey(key) }
        automationsGenByBot.keys.retainAll { key -> states.containsKey(key) }
        markedCoderRead.keys.retainAll { it.first in activeIds }
        val removedWorkItemCounts = workItemCounts.keys.retainAll { it.first in activeIds }
        if (removedHosts || removedWorkItemCounts) workItemCountsEpoch++
        codersGenByHost.keys.retainAll(activeIds)
        reposGenByHost.keys.retainAll(activeIds)
        restartGenByHost.keys.retainAll(activeIds)
        pairedAsksGenByHost.keys.retainAll(activeIds)
        if (coderProblemsByHost.keys.retainAll(activeIds)) {
            coderProblems = coderProblemsByHost.values.toList()
        }
        botRosterCache.retainKeys { it.first in activeIds }
        botAgentChoicesCache.retainKeys { it.first in activeIds }
        botImportSourcesCache.retainKeys { it in activeIds }
        autoRestoreFitCache.retainKeys { it in activeIds }
        statusFeed.retainHosts(activeIds)
        availabilityFeed.retainHosts(activeIds)
        coderLists.keys.retainAll(activeIds)
        coders = coders?.filter { it.host.id in activeIds }
        projects = projects?.filter { it.host.id in activeIds }
        repos = repos?.filter { it.host.id in activeIds }
    }

    private fun readServer(json: JSONObject) {
        val name = json.text("label") ?: "Server"
        val id = json.text("hostId")
        if (json.optString("relay") != "ready" || id == null) {
            if (id != null) {
                hosts.remove(id)
                readyRelayHosts.remove(id)
                pairedAsksByHost.remove(id)
                restartByHost.remove(id)
                repoIconIdsByHost.remove(id)
                lineageByHost.remove(id)
                lineageFetchedAt.remove(id)
                lineageUnsupportedHosts.remove(id)
                upNextFetchedAt.remove(id)
                upNextUnsupportedHosts.remove(id)
                markedCoderRead.keys.removeAll { it.first == id }
                workItemCounts.keys.removeAll { it.first == id }
                workItemCountsEpoch++
                coderLists.remove(id)
                codersGenByHost[id] = ++nextCodersGen
                reposGenByHost[id] = ++nextReposGen
                restartGenByHost[id] = ++nextRestartGen
                pairedAsksGenByHost[id] = ++nextPairedAsksGen
                if (coderProblemsByHost.remove(id) != null) {
                    coderProblems = coderProblemsByHost.values.toList()
                }
                coders = coders?.filter { it.host.id != id }
                projects = projects?.filter { it.host.id != id }
                repos = repos?.filter { it.host.id != id }
                statusFeed.removeHost(id)
                availabilityFeed.removeHost(id)
                botRosterCache.invalidateMatching { it.first == id }
                botRosterCache.invalidate(null to true)
                botAgentChoicesCache.invalidateMatching { it.first == id }
                botImportSourcesCache.invalidate(id)
                autoRestoreFitCache.invalidate(id)
                autoRestoreFitCache.invalidate(null)
            }
            problems = problems + "$name can't be reached now"
            return
        }
        val mine = round
        read("status.get", null, id, name) { status ->
            if (mine != this.round || id !in readyRelayHosts) return@read
            Host(id, name, status.capabilities()).let {
                hosts[it.id] = it
                readBots(it)
                readCoders(it, inRefresh = true)
                readLineage(it)
                readPairedAsks(it)
                readRestartResumable(it, inRefresh = true)
            }
        }
    }

    private fun readBots(host: Host) {
        val name = host.name.ifEmpty { "This computer" }
        if (ITEMS !in host.capabilities) {
            problems = problems + "$name: update Orca to see its bots"
            return
        }
        expectedBotLists++
        read("bots.list", null, host.id, name) { result ->
            val list = result.optJSONArray("bots")
            if (list == null) {
                problems = problems + "$name: bad bot list response"
                return@read
            }
            succeededBotLists++
            list.objects().forEach { json ->
                val bot = Bot.parseOrNull(json, host) ?: return@forEach
                seen += bot.key
                val seeded = if (pairedAsksByHost.containsKey(host.id)) {
                    pairedAsksByHost[host.id].orEmpty().filter { it.botId == bot.id }
                } else {
                    null
                }
                states[bot.key] = states[bot.key]?.let { existing ->
                    if (seeded != null) existing.copy(bot = bot, pairedAsks = seeded) else existing.copy(bot = bot)
                } ?: BotState(bot, pairedAsks = seeded.orEmpty())
                val reqGen = ++nextItemsGen
                itemsGenByBot[bot.key] = reqGen
                read("bots.items.owner.list", bot.params().put("needsYouOnly", true).put("summary", true), host.id, bot.name) { items ->
                    if (bot.key !in states || itemsGenByBot[bot.key] != reqGen) return@read
                    val waiting = items.items().filter { it.needsYou(now()) }.sortedByDescending { it.lastActivityAt }
                    update(bot) { it.copy(needsYou = waiting) }
                    fresh += "${bot.key}/"
                }
                readChats(bot)
            }
            if (list.length() > 0) readUpNextUnseen(host)
        }
    }

    private fun isUnsupportedRpcError(why: String): Boolean {
        val lower = why.lowercase()
        return "update orca on this computer" in lower ||
            "not supported" in lower ||
            "unknown method" in lower ||
            "method_not_found" in lower ||
            "method not found" in lower
    }

    private fun readUpNextUnseen(host: Host) {
        if (host.id in upNextUnsupportedHosts) return
        val ts = now()
        if (ts - (upNextFetchedAt[host.id] ?: 0L) < METADATA_TTL_MS) return
        val mine = round
        client.call(
            "bots.upNext.unseen",
            null,
            host.id,
            onError = {
                if (mine != this.round || host.id !in hosts) return@call
                if (isUnsupportedRpcError(it)) {
                    upNextUnsupportedHosts.add(host.id)
                    upNextFetchedAt[host.id] = now()
                }
            },
        ) { result ->
            if (mine != this.round || host.id !in hosts) return@call
            val counts = UpNextUnseen.parseOrNull(result) ?: return@call
            upNextFetchedAt[host.id] = now()
            var changed = false
            states.entries.toList().forEach { (key, state) ->
                if (state.bot.host.id == host.id && mine > (upNextSeenRound[key] ?: -1)) {
                    val count = counts[state.bot.id] ?: 0
                    if (state.upNextUnseen != count) {
                        states[key] = state.copy(upNextUnseen = count)
                        changed = true
                    }
                }
            }
            if (changed) onChange()
        }
    }

    private fun readLineage(host: Host) {
        if (host.id in lineageUnsupportedHosts) return
        val ts = now()
        if (ts - (lineageFetchedAt[host.id] ?: 0L) < METADATA_TTL_MS) return
        val mine = round
        client.call(
            "worktree.lineageList",
            null,
            host.id,
            onError = {
                if (mine != this.round || host.id !in hosts) return@call
                if (isUnsupportedRpcError(it)) {
                    lineageUnsupportedHosts.add(host.id)
                    lineageFetchedAt[host.id] = now()
                }
            },
        ) { result ->
            if (mine != this.round || host.id !in hosts) return@call
            val parsed = WorktreeLineageMap.parseOrNull(result) ?: return@call
            lineageFetchedAt[host.id] = now()
            if (lineageByHost[host.id] != parsed) {
                lineageByHost[host.id] = parsed
                onChange()
            }
        }
    }

    /** Human-readable parent label for a child workspace, if lineage metadata exists. */
    fun parentLabelOf(project: Project): String? {
        if (project.createInRepo) return null
        val map = lineageByHost[project.host.id] ?: return null
        val key = if (project.id.startsWith("worktree:") || project.id.startsWith("folder:")) project.id else "worktree:${project.id}"
        val ref = map[key] ?: return null
        val bareId = ref.parentKey.removePrefix("worktree:").removePrefix("folder:")
        val parent = projects?.firstOrNull {
            it.host.id == project.host.id && (it.id == bareId || it.id == ref.parentKey)
        }
        return when {
            parent != null -> parent.name
            ref.botHandover -> "Bot task"
            ref.crossStore -> "Remote task"
            else -> null
        }
    }

    private fun readChats(bot: Bot) = read("bots.chatTree", bot.params(), bot.host.id, bot.name) { tree ->
        if (bot.key !in states) return@read
        val chats = tree.optJSONArray("chats").objects().mapNotNull(Chat::parseOrNull)
        fresh += "${bot.key}/chat/"
        update(bot) { it.copy(chats = chats.sortedWith(compareBy({ chat -> !chat.isHome }, { chat -> -chat.lastActiveAt }))) }
    }

    private fun readPairedAsks(host: Host) {
        val reqGen = ++nextPairedAsksGen
        if (host.id in hosts) pairedAsksGenByHost[host.id] = reqGen
        if (CLIENT_AGENT_ASKS !in host.capabilities) {
            if (host.id in hosts) {
                pairedAsksByHost.remove(host.id)
                applyPairedAsks(host.id, emptyList())
                fresh += "paired-ask:${host.id}"
            }
            return
        }
        read("pairedServerAsks.list", JSONObject(), host.id, host.name.ifEmpty { "This computer" }, onError = {}) { result ->
            if (host.id !in hosts || pairedAsksGenByHost[host.id] != reqGen) return@read
            val asks = result.optJSONArray("cards").objects().mapNotNull(PairedServerAsk::parse)
            pairedAsksByHost[host.id] = asks
            applyPairedAsks(host.id, asks)
            fresh += "paired-ask:${host.id}"
        }
    }

    private fun applyPairedAsks(hostId: String?, asks: List<PairedServerAsk>): Boolean {
        val byBot = asks.groupBy { it.botId }
        var changed = false
        states.entries.toList().forEach { (key, state) ->
            if (state.bot.host.id == hostId) {
                val next = byBot[state.bot.id].orEmpty()
                if (state.pairedAsks != next) {
                    states[key] = state.copy(pairedAsks = next)
                    changed = true
                }
            }
        }
        return changed
    }

    private fun removePairedAsk(hostId: String?, messageId: String): Boolean {
        val existing = pairedAsksByHost[hostId]
        if (existing != null) {
            val remaining = existing.filterNot { it.messageId == messageId }
            val listChanged = remaining.size != existing.size
            pairedAsksByHost[hostId] = remaining
            return applyPairedAsks(hostId, remaining) || listChanged
        }
        var changed = false
        states.entries.toList().forEach { (key, state) ->
            if (state.bot.host.id == hostId && state.pairedAsks.any { it.messageId == messageId }) {
                states[key] = state.copy(pairedAsks = state.pairedAsks.filterNot { it.messageId == messageId })
                changed = true
            }
        }
        return changed
    }

    /** Whether the list that [alertKey] came from was just read, so that its absence there means it is settled. */
    fun covers(alertKey: String): Boolean = coversAlertKey(fresh, alertKey)

    /** All of one bot's open items and its newest closed ones. */
    fun loadItems(bot: Bot) {
        val reqGen = ++nextItemsGen
        itemsGenByBot[bot.key] = reqGen
        client.call("bots.items.owner.list", bot.params().put("summary", true).put("closedLimit", CLOSED_SHOWN), bot.host.id, onError = {}) { result ->
            if (bot.key !in states || itemsGenByBot[bot.key] != reqGen) return@call
            val items = result.items().sortedByDescending { it.lastActivityAt }
            update(bot) { it.copy(items = items, needsYou = items.filter { item -> item.needsYou(now()) }) }
            onChange()
        }
    }

    fun loadAutomations(bot: Bot) {
        val reqGen = ++nextAutomationsGen
        automationsGenByBot[bot.key] = reqGen
        client.call("bots.activity", bot.params(), bot.host.id, onError = {}) { result ->
            if (bot.key !in states || automationsGenByBot[bot.key] != reqGen) return@call
            val activity = result.optJSONObject("activity")
            val found = activity?.optJSONArray("automations").objects().mapNotNull(Automation::parseOrNull)
            val waits = activity?.optJSONArray("waits").objects().mapNotNull(Automation::parseOrNull)
            val workers = activity?.optJSONArray("workers").objects().map(BotWorker::parse)
            val inProgress = activity?.optJSONArray("inProgress").objects().mapNotNull(ActivityRow::parse)
            val completed = activity?.optJSONArray("completed").objects().mapNotNull(ActivityRow::parse)
            val upNext = activity?.optJSONObject("upNext")
            val upState = upNext?.optJSONObject("state")
            val seenAt = upState?.optLong("seenAt") ?: 0L
            val suggestions = upNext?.optJSONArray("items").objects().mapNotNull { Suggestion.parse(it, seenAt) }
            val looking = upState?.optBoolean("running") == true
            update(bot) {
                it.copy(
                    automations = found,
                    waits = waits,
                    workers = workers,
                    inProgress = inProgress,
                    completed = completed,
                    suggestions = suggestions,
                    lookingAround = looking,
                )
            }
            onChange()
        }
    }

    /** Marks [suggestionId] started and returns the draft message to put in the bot's chat box. */
    fun startSuggestion(bot: Bot, suggestionId: String, onError: (String) -> Unit, onAsk: (String) -> Unit) {
        val params = bot.params().put("suggestionId", suggestionId)
        client.call("bots.suggestions.start", params, bot.host.id, onError) { result ->
            if (bot.key in states) automationsGenByBot[bot.key] = ++nextAutomationsGen
            update(bot) { it.copy(suggestions = it.suggestions.filterNot { s -> s.id == suggestionId }) }
            onChange()
            onAsk(result.optString("ask"))
        }
    }

    /** Dismisses one Up next suggestion. */
    fun dismissSuggestion(bot: Bot, suggestionId: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = bot.params().put("suggestionId", suggestionId)
        client.call("bots.suggestions.dismiss", params, bot.host.id, onError) {
            if (bot.key in states) automationsGenByBot[bot.key] = ++nextAutomationsGen
            update(bot) { it.copy(suggestions = it.suggestions.filterNot { s -> s.id == suggestionId }) }
            onChange()
            onDone()
        }
    }

    /** Marks [bot]'s Up next suggestions as seen so Orca clears its unread dot. */
    fun markUpNextSeen(bot: Bot) {
        if (bot.key in states) automationsGenByBot[bot.key] = ++nextAutomationsGen
        upNextSeenRound[bot.key] = round
        update(bot) { it.copy(suggestions = it.suggestions.map { s -> s.copy(isNew = false) }, upNextUnseen = 0) }
        client.call("bots.upNext.seen", bot.params(), bot.host.id, onError = {}) {}
    }

    fun runAutomation(bot: Bot, id: String, onError: (String) -> Unit, onDone: () -> Unit) {
        client.call("automation.runNow", JSONObject().put("id", id), bot.host.id, onError) { onDone() }
    }

    fun enableAutomation(bot: Bot, id: String, on: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        client.call("automation.update", JSONObject().put("id", id).put("updates", JSONObject().put("enabled", on)), bot.host.id, onError) { onDone() }
    }

    /** Cancels a scheduled wait or deletes an automation on [bot]'s host. */
    fun deleteAutomation(bot: Bot, id: String, onError: (String) -> Unit, onDone: () -> Unit) {
        client.call("automation.delete", JSONObject().put("id", id), bot.host.id, onError) {
            if (bot.key in states) automationsGenByBot[bot.key] = ++nextAutomationsGen
            update(bot) {
                it.copy(
                    automations = it.automations.filterNot { a -> a.id == id },
                    waits = it.waits.filterNot { w -> w.id == id },
                )
            }
            onChange()
            onDone()
        }
    }

    /** Reads the latest previewed run history for one automation. */
    fun loadAutomationRuns(bot: Bot, automationId: String, onError: (String) -> Unit, onRuns: (List<AutomationRun>) -> Unit) {
        val params = JSONObject()
            .put("automationId", automationId)
            .put("limit", 6)
            .put("preview", true)
        client.call("automation.runs", params, bot.host.id, onError) { result ->
            onRuns(result.optJSONArray("runs").objects().mapNotNull(AutomationRun::parse))
        }
    }

    /** Lists scoped automations on [host] (`automation.list`). */
    fun loadAutomations(
        host: Host,
        onError: (String) -> Unit,
        onDone: (AutomationListView) -> Unit,
    ) {
        client.call("automation.list", JSONObject(), host.id, onError) { result ->
            onDone(AutomationListView.parse(result))
        }
    }

    /** Reads one automation's full details on [host] (`automation.show`). */
    fun showAutomation(
        host: Host,
        id: String,
        onError: (String) -> Unit,
        onDone: (AutomationDetail) -> Unit,
    ) {
        if (id.isBlank()) return onError("Automation not found")
        client.call("automation.show", JSONObject().put("id", id), host.id, onError) { result ->
            val detail = AutomationDetail.parse(result)
            if (detail != null) onDone(detail) else onError("Automation not found")
        }
    }

    /** Creates a scheduled bot automation on [host] (`automation.create`). Never sends `precheck`, `extraAgentArgs`, or `setupDecision`. */
    fun createAutomation(
        host: Host,
        bot: Bot,
        name: String,
        prompt: String,
        rrule: String,
        dtstart: Long = System.currentTimeMillis(),
        agentId: String = bot.agent ?: "claude",
        onError: (String) -> Unit,
        onDone: (AutomationDetail) -> Unit,
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return onError("Name is empty")
        val trimmedPrompt = prompt.trim()
        if (trimmedPrompt.isEmpty()) return onError("Prompt is empty")
        val trimmedRrule = rrule.trim()
        if (trimmedRrule.isEmpty()) return onError("Schedule is required")
        val trimmedAgent = agentId.trim()
        if (trimmedAgent.isEmpty()) return onError("Agent is required")
        val botTarget = JSONObject()
            .put("botId", bot.id)
            .put("runsIn", "chat")
            .put("resultsTo", "chat")
        val params = JSONObject()
            .put("name", trimmedName)
            .put("prompt", trimmedPrompt)
            .put("agentId", trimmedAgent)
            .put("rrule", trimmedRrule)
            .put("dtstart", dtstart)
            .put("bot", botTarget)
        client.call("automation.create", params, host.id, onError) { result ->
            val detail = AutomationDetail.parse(result)
            if (detail != null) onDone(detail) else onError("Couldn't create automation")
        }
    }

    /** Pauses or wakes [bot] on its computer. */
    fun setPaused(bot: Bot, paused: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = bot.params().put("updates", JSONObject().put("paused", paused))
        client.call("bots.update", params, bot.host.id, onError) {
            update(bot) { it.copy(bot = it.bot.copy(paused = paused)) }
            botRosterCache.invalidateMatching { it.first == bot.host.id }
            botRosterCache.invalidate(null to true)
            onChange()
            onDone()
        }
    }

    /** Retries a stalled or failed kickoff for [bot] (`bots.kickoff.retry`). */
    fun retryBotKickoff(bot: Bot, onError: (String) -> Unit, onDone: (Boolean) -> Unit) {
        client.call("bots.kickoff.retry", bot.params(), bot.host.id, onError) { result ->
            onDone(result.optBoolean("retried", false))
        }
    }

    /** Switches [bot] between asking before acting ("ask") and acting without asking ("full-access"). */
    fun setAsksBeforeActing(bot: Bot, asks: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val mode = if (asks) "ask" else "full-access"
        val params = bot.params().put("updates", JSONObject().put("permissionMode", mode))
        client.call("bots.update", params, bot.host.id, onError) {
            update(bot) { it.copy(bot = it.bot.copy(asksBeforeActing = asks)) }
            botRosterCache.invalidateMatching { it.first == bot.host.id }
            botRosterCache.invalidate(null to true)
            onChange()
            onDone()
        }
    }

    /** Marks a bot's side chat seen so Orca Desktop clears its unread thread dot. */
    fun markChatSeen(bot: Bot, sessionId: String) {
        if (Coder.isCoder(bot.id)) return
        val params = JSONObject().put("sessionIds", JSONArray().put(sessionId))
        client.call("bots.chats.seen", params, bot.host.id, onError = {}) {}
    }

    /** Searches [bot]'s chats (including closed ones and conversation text) for [query]. */
    fun searchChats(bot: Bot, query: String, onError: (String) -> Unit, onResult: (List<Chat>, Int) -> Unit) {
        val trimmed = query.trim().take(200)
        if (trimmed.isEmpty()) return onResult(emptyList(), 0)
        val params = bot.params()
            .put("query", trimmed)
            .put("limit", 15)
        client.call("bots.chats.search", params, bot.host.id, onError) { result ->
            val found = result.optJSONArray("chats").objects().map(Chat::parse)
            onResult(found, result.optInt("more"))
        }
    }

    /** Reads recent recorded changes to [bot]'s memory. */
    fun loadMemoryHistory(bot: Bot, onError: (String) -> Unit, onRows: (List<MemoryChange>) -> Unit) {
        client.call("bots.memory.history", bot.params(), bot.host.id, onError) { result ->
            onRows(result.optJSONArray("rows").objects().mapNotNull(MemoryChange::parse))
        }
    }

    /** Quick-adds a new fact to [bot]'s memory. Callback receives true if already in memory. */
    /** Adds a new fact to [bot]'s `MEMORY.md`, or rewords [replacing] when non-null. */
    fun rememberFact(
        bot: Bot,
        text: String,
        replacing: String? = null,
        onError: (String) -> Unit,
        onSaved: (Boolean) -> Unit,
    ) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return onError("Nothing to remember")
        val params = bot.params().put("text", cleanText)
        if (!replacing.isNullOrBlank()) params.put("fact", replacing)
        client.call("bots.memory.edit", params, bot.host.id, onError) { result ->
            onSaved(result.optBoolean("alreadyInMemory"))
        }
    }

    /** Undoes one recorded memory change [changeId] for [bot]. */
    fun undoMemoryChange(bot: Bot, changeId: String, onError: (String) -> Unit, onUndone: (Boolean) -> Unit) {
        val params = bot.params().put("id", changeId)
        client.call("bots.memory.undo", params, bot.host.id, onError) { result ->
            onUndone(result.optBoolean("undone"))
        }
    }

    /** Reads [bot]'s current remembered facts from `MEMORY.md` in its home folder workspace. */
    fun loadMemoryFacts(bot: Bot, onError: (String) -> Unit, onFacts: (List<MemoryFact>) -> Unit) {
        val folderId = bot.folderWorkspaceId ?: return onFacts(emptyList())
        val params = JSONObject()
            .put("worktree", "folder:$folderId")
            .put("relativePath", "MEMORY.md")
        client.call(
            "files.readPreview",
            params,
            bot.host.id,
            onError = { why ->
                val lower = why.lowercase()
                if ("not_found" in lower || "not found" in lower || "enoent" in lower) onFacts(emptyList()) else onError(why)
            },
        ) { result ->
            onFacts(MemoryFact.parseAll(result.optString("content")))
        }
    }

    /** Reads one markdown note (such as `SOUL.md` or `memory/<topic>.md`) from [bot]'s home folder. */
    fun loadBotNote(bot: Bot, relativePath: String, onError: (String) -> Unit, onContent: (String?) -> Unit) {
        val folderId = bot.folderWorkspaceId ?: return onContent(null)
        val params = JSONObject()
            .put("worktree", "folder:$folderId")
            .put("relativePath", relativePath)
        client.call(
            "files.readPreview",
            params,
            bot.host.id,
            onError = { why ->
                val lower = why.lowercase()
                if ("not_found" in lower || "not found" in lower || "enoent" in lower) onContent(null) else onError(why)
            },
        ) { result ->
            onContent(result.optString("content").ifBlank { null })
        }
    }

    /** Lists markdown topic notes under `memory/` in [bot]'s home folder. */
    fun loadMemoryTopics(bot: Bot, onError: (String) -> Unit, onTopics: (List<String>) -> Unit) {
        val folderId = bot.folderWorkspaceId ?: return onTopics(emptyList())
        val params = JSONObject()
            .put("worktree", "folder:$folderId")
            .put("relativePath", "memory")
            .put("limit", 20)
        client.call(
            "files.readDir",
            params,
            bot.host.id,
            onError = { why ->
                val lower = why.lowercase()
                if ("not_found" in lower || "not found" in lower || "enoent" in lower) onTopics(emptyList()) else onError(why)
            },
        ) { result ->
            val files = result.optJSONArray("entries").objects()
                .filter { !it.optBoolean("isDirectory") }
                .mapNotNull { it.text("name") }
                .filter { it.endsWith(".md", ignoreCase = true) }
                .sortedBy { it.lowercase() }
            onTopics(files)
        }
    }

    /** Removes one remembered [fact] from [bot]'s `MEMORY.md` via `bots.memory.forget`. */
    fun forgetMemoryFact(bot: Bot, fact: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = bot.params().put("fact", fact)
        client.call("bots.memory.forget", params, bot.host.id, onError) { onDone() }
    }

    /** Reads [bot]'s memory Tidy-up schedule and last run summary. */
    fun loadTidyUp(bot: Bot, onError: (String) -> Unit, onStatus: (TidyUpStatus) -> Unit) {
        client.call("bots.tidyUp.get", bot.params(), bot.host.id, onError) { result ->
            val status = TidyUpStatus.parse(result)
            if (status != null) onStatus(status) else onError("Couldn't read tidy-up status")
        }
    }

    /** Triggers a memory tidy-up run right now for [bot]. */
    fun tidyUpNow(bot: Bot, onError: (String) -> Unit, onDone: () -> Unit) {
        client.call(
            "bots.tidyUp.now",
            bot.params(),
            bot.host.id,
            onError = { why ->
                onError(
                    when {
                        "tidy_now_running" in why || "tidy_now_busy" in why -> "${bot.name} is already tidying"
                        "tidy_now_paused" in why -> "Wake ${bot.name} first"
                        else -> why
                    },
                )
            },
        ) { onDone() }
    }

    /** Undoes [bot]'s latest memory tidy-up run ([rowId]). */
    fun undoTidyUp(bot: Bot, rowId: String, onError: (String) -> Unit, onResult: (Boolean, TidyUpStatus?) -> Unit) {
        val params = bot.params().put("rowId", rowId)
        client.call("bots.tidyUp.undo", params, bot.host.id, onError) { result ->
            onResult(result.optBoolean("undone"), TidyUpStatus.parse(result))
        }
    }

    /** Lists [bot]'s own and inherited MCP servers/plugins. */
    fun loadBotTools(bot: Bot, onError: (String) -> Unit, onTools: (BotToolsView) -> Unit) {
        client.call("bots.tools.list", bot.params(), bot.host.id, onError) { result ->
            onTools(BotToolsView.parse(result))
        }
    }

    /** Checks [bot]'s tools for sign-in, missing key, or connection problems. */
    fun loadBotToolProblems(bot: Bot, onError: (String) -> Unit, onProblems: (Map<String, BotToolProblem>) -> Unit) {
        val params = bot.params().put("scope", "all")
        client.call("bots.tools.problems", params, bot.host.id, onError) { result ->
            val obj = result.optJSONObject("problems")
            val out = LinkedHashMap<String, BotToolProblem>()
            if (obj != null) {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    obj.optJSONObject(name)?.let { out[name] = BotToolProblem.parse(it) }
                }
            }
            onProblems(out)
        }
    }

    /** Toggles whether [bot]'s sessions also inherit Orca's host MCP servers. */
    fun setBotHostMcpServers(bot: Bot, enabled: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = bot.params().put("enabled", enabled)
        client.call("bots.tools.setHostMcpServers", params, bot.host.id, onError) { onDone() }
    }

    /** Lists multi-bot group chat rooms on [host]. */
    fun loadGroups(host: Host, onError: (String) -> Unit, onGroups: (List<BotGroup>) -> Unit) {
        client.call("bots.groups.list", null, host.id, onError) { result ->
            onGroups(result.optJSONArray("groups").objects().mapNotNull(BotGroup::parse))
        }
    }

    /** Creates a new multi-bot group chat room on [host]. */
    fun createGroup(host: Host, name: String, botIds: List<String>, onError: (String) -> Unit, onCreated: (BotGroup) -> Unit) {
        val cleaned = name.trim()
        if (cleaned.isEmpty() || botIds.isEmpty()) return onError("Pick a name and at least one bot")
        val ids = JSONArray()
        botIds.distinct().forEach(ids::put)
        val params = JSONObject()
            .put("name", cleaned)
            .put("botIds", ids)
        client.call("bots.groups.create", params, host.id, onError) { result ->
            val group = result.optJSONObject("group")?.let(BotGroup::parse)
            if (group == null) onError("Couldn't create group") else onCreated(group)
        }
    }

    /** Reads recent messages and bot replies in one group room or thread. */
    fun readGroup(
        host: Host,
        groupId: String,
        threadId: String? = null,
        onError: (String) -> Unit,
        onTranscript: (GroupTranscript) -> Unit,
    ) {
        val params = JSONObject().put("groupId", groupId)
        if (!threadId.isNullOrBlank()) params.put("threadId", threadId)
        client.call("bots.groups.read", params, host.id, onError) { result ->
            onTranscript(GroupTranscript.parse(result))
        }
    }

    /** Posts a new owner message into one group room or thread. */
    fun sendGroup(
        host: Host,
        groupId: String,
        revision: Int,
        text: String,
        threadId: String? = null,
        onError: (String) -> Unit,
        onSent: () -> Unit,
    ) {
        val params = JSONObject()
            .put("groupId", groupId)
            .put("revision", revision)
            .put("messageId", java.util.UUID.randomUUID().toString())
            .put("text", text.trim())
        if (!threadId.isNullOrBlank()) params.put("threadId", threadId)
        client.call("bots.groups.send", params, host.id, onError) { onSent() }
    }

    /** Stops currently working bot turns in one group room or thread. */
    fun stopGroup(
        host: Host,
        groupId: String,
        threadId: String? = null,
        onError: (String) -> Unit,
        onStopped: () -> Unit,
    ) {
        val params = JSONObject().put("groupId", groupId)
        if (!threadId.isNullOrBlank()) params.put("threadId", threadId)
        client.call("bots.groups.stop", params, host.id, onError) { onStopped() }
    }

    /** Opens a fresh thread inside an existing multi-bot group chat room. */
    fun newGroupThread(
        host: Host,
        groupId: String,
        onError: (String) -> Unit,
        onCreated: (BotGroup?, String) -> Unit,
    ) {
        val params = JSONObject().put("groupId", groupId)
        client.call("bots.groups.newThread", params, host.id, onError) { result ->
            val threadId = result.text("threadId")
            if (threadId == null) {
                onError("Couldn't open new thread")
            } else {
                onCreated(result.optJSONObject("group")?.let(BotGroup::parse), threadId)
            }
        }
    }

    /** Renames an existing topic thread inside a multi-bot group chat room. */
    fun renameGroupThread(
        host: Host,
        groupId: String,
        threadId: String,
        title: String,
        onError: (String) -> Unit,
        onRenamed: (BotGroup?) -> Unit,
    ) {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return onError("Thread name can't be empty")
        val params = JSONObject()
            .put("groupId", groupId)
            .put("threadId", threadId)
            .put("title", cleaned)
        client.call("bots.groups.renameThread", params, host.id, onError) { result ->
            onRenamed(result.optJSONObject("group")?.let(BotGroup::parse))
        }
    }

    /** Switches a group room between replying with all bots or only @mentioned bots. */
    fun setGroupReplyMode(
        host: Host,
        groupId: String,
        revision: Int,
        mentionsOnly: Boolean,
        onError: (String) -> Unit,
        onUpdated: (BotGroup?) -> Unit,
    ) {
        val params = JSONObject()
            .put("groupId", groupId)
            .put("revision", revision)
            .put("replyMode", JSONObject().put("kind", if (mentionsOnly) "mentions" else "all"))
        client.call("bots.groups.update", params, host.id, onError) { result ->
            onUpdated(result.optJSONObject("group")?.let(BotGroup::parse))
        }
    }

    /** Deletes a multi-bot group chat room on [host]. */
    fun deleteGroup(host: Host, groupId: String, onError: (String) -> Unit, onDeleted: () -> Unit) {
        val params = JSONObject().put("groupId", groupId)
        client.call("bots.groups.delete", params, host.id, onError) { onDeleted() }
    }

    /** Loads the bot roster on [host] (`bots.roster`). */
    fun loadBotRoster(
        host: Host,
        allComputers: Boolean = false,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (BotRosterResult) -> Unit,
    ) {
        val params = JSONObject().apply {
            if (allComputers) put("allComputers", true)
        }
        botRosterCache.get(host.id to allComputers, force, onError, onDone) { onFail, onOk ->
            client.call("bots.roster", params, host.id, onFail) { result ->
                onOk(BotRosterResult.parse(result))
            }
        }
    }

    /** Lists reachable and optionally closed bot chats on [host] (`bots.chats`). */
    fun loadBotChats(
        host: Host,
        botId: String? = null,
        all: Boolean = true,
        onError: (String) -> Unit = {},
        onDone: (BotChatsListResult) -> Unit,
    ) {
        val params = JSONObject().put("all", all).apply {
            botId?.trim()?.ifEmpty { null }?.let { put("botId", it) }
        }
        client.call("bots.chats", params, host.id, onError) { result ->
            onDone(BotChatsListResult.parse(result))
        }
    }

    /** Lists the reader's own side chats and counts of others' work on [host] (`bots.chats.own`). */
    fun loadOwnBotChats(
        host: Host,
        botIds: List<String>? = null,
        onError: (String) -> Unit = {},
        onDone: (BotOwnWorkResult) -> Unit,
    ) {
        val params = JSONObject().apply {
            if (botIds != null) {
                put("botIds", JSONArray(cleanStringList(botIds).take(MAX_BOT_CHATS_OWN_IDS)))
            }
        }
        client.call("bots.chats.own", params, host.id, onError) { result ->
            onDone(BotOwnWorkResult.parse(result))
        }
    }

    /** Reads the PNG avatar for [botId] on [host] (`bots.avatar.read`). */
    fun readBotAvatar(
        host: Host,
        botId: String,
        onError: (String) -> Unit = {},
        onDone: (BotAvatarReadResult) -> Unit,
    ) {
        val cleanBotId = botId.trim()
        if (cleanBotId.isEmpty()) return onError("Missing bot id")
        val params = JSONObject().put("botId", cleanBotId)
        client.call("bots.avatar.read", params, host.id, onError) { result ->
            onDone(BotAvatarReadResult.parse(result))
        }
    }

    /** Reads live shared bot links (optionally scoped to [botId]) on [host] (`bots.share.status`). */
    fun loadBotShareStatus(
        host: Host,
        botId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (BotShareStatusResult) -> Unit,
    ) {
        val params = JSONObject().apply {
            botId?.trim()?.ifEmpty { null }?.let { put("botId", it) }
        }
        client.call("bots.share.status", params, host.id, onError) { result ->
            onDone(BotShareStatusResult.parse(result))
        }
    }

    /** Reads the recorded outcome of a bot request card on [host] (`bots.request.outcome`). */
    fun loadBotRequestOutcome(
        host: Host,
        messageId: String,
        onClient: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (BotRequestOutcomeResult) -> Unit,
    ) {
        val cleanMessageId = messageId.trim()
        if (cleanMessageId.isEmpty()) return onError("Missing messageId")
        val params = JSONObject()
            .put("messageId", cleanMessageId)
            .apply {
                if (onClient) put("onClient", true)
            }
        client.call("bots.request.outcome", params, host.id, onError) { result ->
            onDone(BotRequestOutcomeResult.parse(result))
        }
    }

    /** Lists importable external bot sources on [host] (`bots.import.sources`). */
    fun loadBotImportSources(
        host: Host,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (BotImportSourcesResult) -> Unit,
    ) {
        botImportSourcesCache.get(host.id, force, onError, onDone) { onFail, onOk ->
            client.call("bots.import.sources", JSONObject(), host.id, onFail) { result ->
                onOk(BotImportSourcesResult.parse(result))
            }
        }
    }

    /** Re-sends a bot run that failed to start on [host] (`bots.sendRunAgain`). */
    fun sendBotRunAgain(
        host: Host,
        botId: String,
        sessionId: String,
        runId: String,
        onError: (String) -> Unit = {},
        onDone: (BotSendRunAgainResult?) -> Unit,
    ) {
        val cleanBotId = botId.trim()
        if (cleanBotId.isEmpty()) return onError("Missing bot id")
        val cleanSessionId = sessionId.trim()
        if (cleanSessionId.isEmpty()) return onError("Missing session id")
        val cleanRunId = runId.trim()
        if (cleanRunId.isEmpty()) return onError("Missing run id")
        val params = JSONObject()
            .put("botId", cleanBotId)
            .put("sessionId", cleanSessionId)
            .put("runId", cleanRunId)
        client.call("bots.sendRunAgain", params, host.id, onError) { result ->
            onDone(BotSendRunAgainResult.parse(result))
        }
    }

    /** Sends an owner answer to a bot offer card on [host] (`bots.offer.answer`). */
    fun answerBotOffer(
        host: Host,
        botId: String,
        text: String,
        sessionId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (BotOfferAnswerResult) -> Unit,
    ) {
        val cleanBotId = botId.trim()
        if (cleanBotId.isEmpty()) return onError("Missing bot id")
        val cleanText = text.trim()
        if (cleanText.isEmpty() || cleanText.length > MAX_BOT_OFFER_ANSWER_LENGTH) {
            return onError("Invalid answer text")
        }
        val params = JSONObject()
            .put("botId", cleanBotId)
            .put("text", cleanText)
            .apply {
                sessionId?.trim()?.ifEmpty { null }?.let { put("sessionId", it) }
            }
        client.call("bots.offer.answer", params, host.id, onError) { result ->
            botRosterCache.invalidateMatching { it.first == host.id }
            botRosterCache.invalidate(null to true)
            botImportSourcesCache.invalidate(host.id)
            onDone(BotOfferAnswerResult.parse(result))
        }
    }

    /** Lists available agents for creating or configuring bots on [host] (`bots.agentChoices`). */
    fun loadBotAgentChoices(
        host: Host,
        proposedName: String? = null,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (BotAgentChoicesResult) -> Unit,
    ) {
        val cleanName = proposedName?.trim()?.ifEmpty { null }
        val params = JSONObject().apply {
            cleanName?.let { put("proposedName", it) }
        }
        botAgentChoicesCache.get(host.id to cleanName, force, onError, onDone) { onFail, onOk ->
            client.call("bots.agentChoices", params, host.id, onFail) { result ->
                onOk(BotAgentChoicesResult.parse(result))
            }
        }
    }

    /** Scans linked project skills (and optionally a bot's own skills) on [host] (`bots.skillProjects.scan`). */
    fun scanBotSkillProjects(
        host: Host,
        repoIds: List<String>,
        botId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (BotSkillProjectsScanResult) -> Unit,
    ) {
        val cleanRepoIds = cleanStringList(repoIds).take(MAX_BOT_SKILL_PROJECT_IDS)
        val params = JSONObject().put("repoIds", JSONArray(cleanRepoIds)).apply {
            botId?.trim()?.ifEmpty { null }?.let { put("botId", it) }
        }
        client.call("bots.skillProjects.scan", params, host.id, onError) { result ->
            onDone(BotSkillProjectsScanResult.parse(result))
        }
    }

    /** Reads masked details for a bot tool on [host] (`bots.tools.details`). */
    fun loadBotToolDetails(
        host: Host,
        name: String,
        botId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (BotToolDetails?) -> Unit,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return onError("Missing tool name")
        val params = JSONObject().put("name", cleanName).apply {
            botId?.trim()?.ifEmpty { null }?.let { put("botId", it) }
        }
        client.call("bots.tools.details", params, host.id, onError) { result ->
            onDone(BotToolDetails.parse(result))
        }
    }

    /** Reads execution context metadata for bot tools on [host] (`bots.tools.context`). */
    fun loadBotToolsContext(
        host: Host,
        botId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (BotToolsContext) -> Unit,
    ) {
        val params = JSONObject().apply {
            botId?.trim()?.ifEmpty { null }?.let { put("botId", it) }
        }
        client.call("bots.tools.context", params, host.id, onError) { result ->
            onDone(BotToolsContext.parse(result))
        }
    }

    /** Cancels an active bot tool health check on [host] (`bots.tools.cancelProblems`). */
    fun cancelBotToolProblems(
        host: Host,
        botId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit = {},
    ) {
        val params = JSONObject().apply {
            botId?.trim()?.ifEmpty { null }?.let { put("botId", it) }
        }
        client.call("bots.tools.cancelProblems", params, host.id, onError) { result ->
            onDone(result.opt("cancelled") == true)
        }
    }

    /** Reads sign-in status for a bot tool on [host] (`bots.tools.signInStatus`). */
    fun loadBotToolSignInStatus(
        host: Host,
        name: String,
        botId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (BotToolSignInStatus) -> Unit,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return onError("Missing tool name")
        val params = JSONObject().put("name", cleanName).apply {
            botId?.trim()?.ifEmpty { null }?.let { put("botId", it) }
        }
        client.call("bots.tools.signInStatus", params, host.id, onError) { result ->
            onDone(BotToolSignInStatus.parse(result))
        }
    }

    /** Reads compact journal rows for one bot group turn (`bots.groups.turnRows`). */
    fun loadBotGroupTurnRows(
        host: Host,
        groupId: String,
        operationId: String,
        threadId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (BotGroupTurnRowsResult) -> Unit,
    ) {
        val cleanGroupId = groupId.trim()
        if (cleanGroupId.isEmpty()) return onError("Missing group id")
        val cleanOperationId = operationId.trim()
        if (cleanOperationId.isEmpty()) return onError("Missing operation id")
        val params = JSONObject()
            .put("groupId", cleanGroupId)
            .put("operationId", cleanOperationId)
            .apply {
                threadId?.trim()?.ifEmpty { null }?.let { put("threadId", it) }
            }
        client.call("bots.groups.turnRows", params, host.id, onError) { result ->
            onDone(BotGroupTurnRowsResult.parse(result))
        }
    }

    /** Updates the sidebar order of a bot group room on [host] (`bots.groups.reorder`). */
    fun reorderBotGroup(
        host: Host,
        groupId: String,
        sidebarOrder: Int,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        val cleanGroupId = groupId.trim()
        if (cleanGroupId.isEmpty()) return onError("Missing group id")
        if (sidebarOrder < 0) return onError("Invalid sidebar order")
        val params = JSONObject()
            .put("groupId", cleanGroupId)
            .put("sidebarOrder", sidebarOrder)
        client.call("bots.groups.reorder", params, host.id, onError) { result ->
            onDone(result.opt("ok") == true)
        }
    }

    /** Lists recent past coding-agent sessions from AI Vault on the paired computer. */
    fun loadVaultSessions(limit: Int = 20, onError: (String) -> Unit, onSessions: (List<VaultSession>) -> Unit) {
        val params = JSONObject().put("limit", limit)
        val localHost = hosts[null] ?: Host(null, "")
        client.call("aiVault.listSessions", params, null, onError) { result ->
            val list = result.optJSONArray("sessions").objects()
                .mapNotNull { VaultSession.parse(it, localHost) }
                .sortedByDescending { it.updatedAt }
            onSessions(list)
        }
    }

    /** Full-text searches past coding-agent sessions in AI Vault on the paired computer. */
    fun searchVaultSessions(query: String, limit: Int = 15, onError: (String) -> Unit, onResult: (VaultSearchResult) -> Unit) {
        val params = JSONObject()
            .put("query", query.trim())
            .put("limit", limit)
        val localHost = hosts[null] ?: Host(null, "")
        client.call("aiVault.searchSessions", params, null, onError) { result ->
            if (result.optString("kind") == "unavailable") {
                val msg = when (result.optString("reason")) {
                    "disabled" -> "Session search is off in Orca"
                    "not-ready" -> "Session search is still indexing"
                    else -> "Session search unavailable"
                }
                onResult(VaultSearchResult(emptyList(), unavailable = msg))
            } else {
                val hits = result.optJSONArray("hits").objects()
                    .mapNotNull { VaultSession.parseHit(it, localHost) }
                onResult(VaultSearchResult(hits))
            }
        }
    }

    /** Reads AI Vault search indexing health on [host] (`aiVault.searchStatus`). */
    fun loadVaultSearchStatus(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (VaultSearchStatus?) -> Unit,
    ) {
        client.call("aiVault.searchStatus", JSONObject(), host.id, onError) { result ->
            onDone(VaultSearchStatus.parse(result))
        }
    }

    /** Resolves up-to-date titles for past coding-agent sessions (`aiVault.resolveSessionTitles`). */
    fun resolveVaultSessionTitles(
        host: Host,
        sessions: List<VaultSession>,
        onError: (String) -> Unit = {},
        onDone: (List<VaultResolvedTitle>) -> Unit,
    ) {
        if (AI_VAULT_TITLES_CAP !in host.capabilities) {
            onDone(emptyList())
            return
        }
        val allowAntigravity = AI_VAULT_ANTIGRAVITY_TITLES_CAP in host.capabilities
        val requests = JSONArray()
        val seenRequests = HashSet<Pair<String, String>>()
        for (session in sessions) {
            if (requests.length() >= AI_VAULT_MAX_TITLE_REQUESTS) break
            val agent = session.agent.trim().lowercase(Locale.ROOT)
            val allowed = agent == "claude" || agent == "codex" || (agent == "antigravity" && allowAntigravity)
            if (!allowed) continue
            val sessionId = session.id.trim()
            if (sessionId.isEmpty() || sessionId.length > MAX_VAULT_TITLE_SESSION_ID_LEN) continue
            if (!seenRequests.add(agent to sessionId)) continue
            val entry = JSONObject()
                .put("agent", agent)
                .put("sessionId", sessionId)
            session.filePath?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_VAULT_TITLE_PATH_LEN }?.let {
                entry.put("transcriptPath", it)
            }
            requests.put(entry)
        }
        if (requests.length() == 0) {
            onDone(emptyList())
            return
        }
        val params = JSONObject().put("requests", requests)
        client.call("aiVault.resolveSessionTitles", params, host.id, onError) { result ->
            onDone(VaultResolvedTitle.parseList(result))
        }
    }

    /** Lists incoming webhooks configured on [bot]. */
    fun loadWebhooks(bot: Bot, onError: (String) -> Unit, onHooks: (List<BotWebhook>) -> Unit) {
        client.call("webhooks.list", bot.params(), bot.host.id, onError) { result ->
            onHooks(result.optJSONArray("hooks").objects().mapNotNull(BotWebhook::parse))
        }
    }

    /** Reads recent incoming calls for one webhook [hookId] on [bot]. */
    fun loadWebhookCalls(bot: Bot, hookId: String, onError: (String) -> Unit, onCalls: (List<WebhookCall>) -> Unit) {
        val params = JSONObject().put("hookId", hookId)
        client.call("webhooks.calls", params, bot.host.id, onError) { result ->
            onCalls(result.optJSONArray("calls").objects().mapNotNull(WebhookCall::parse).take(20))
        }
    }

    /** Reads one webhook summary card on [host] (`webhooks.card`). */
    fun loadWebhookCard(
        host: Host,
        hookId: String,
        onError: (String) -> Unit = {},
        onDone: (BotWebhook?) -> Unit,
    ) {
        val cleanHookId = hookId.trim()
        if (cleanHookId.isEmpty()) return onError("Missing hook id")
        client.call("webhooks.card", JSONObject().put("hookId", cleanHookId), host.id, onError) { result ->
            onDone(BotWebhook.parse(result))
        }
    }

    /** Pauses or resumes one webhook [hookId] on [bot]. */
    fun setWebhookPaused(bot: Bot, hookId: String, paused: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("hookId", hookId)
            .put("paused", paused)
        client.call("webhooks.pause", params, bot.host.id, onError) { onDone() }
    }

    /** Sends a sample delivery for webhook [hookId] on [host] (`webhooks.sample`). */
    fun sendWebhookSample(
        host: Host,
        hookId: String,
        operationId: String,
        onError: (String) -> Unit = {},
        onDone: (WebhookSampleResult?) -> Unit,
    ) {
        val cleanHookId = hookId.trim()
        if (cleanHookId.isEmpty()) return onError("Missing hook id")
        val cleanOperationId = operationId.trim()
        if (cleanOperationId.isEmpty()) return onError("Missing operation id")
        val params = JSONObject()
            .put("hookId", cleanHookId)
            .put("operationId", cleanOperationId)
        client.call("webhooks.sample", params, host.id, onError) { result ->
            onDone(WebhookSampleResult.parse(result))
        }
    }

    /** Lists waiting connector access requests for bots on [host]. */
    fun loadAccessRequests(host: Host, onError: (String) -> Unit, onRequests: (List<AccessRequest>) -> Unit) {
        client.call("bots.access.list", null, host.id, onError) { result ->
            if (!result.optBoolean("ok", true)) {
                onError(accessError(result.text("error")))
            } else {
                val list = result.optJSONArray("value").objects()
                    .mapNotNull(AccessRequest::parse)
                    .sortedByDescending { it.createdAt }
                onRequests(list)
            }
        }
    }

    /** Grants or declines a waiting connector access request on [host]. */
    fun decideAccessRequest(host: Host, requestId: String, allow: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("requestId", requestId)
            .put("decision", if (allow) "granted" else "declined")
        client.call("bots.access.decide", params, host.id, onError) { result ->
            if (!result.optBoolean("ok", true)) {
                onError(accessError(result.text("error")))
            } else {
                onDone()
            }
        }
    }

    /** Lists waiting paired-server access asks on [host] (requires `orchestration.client-agent-asks.v1`). */
    fun loadPairedServerAsks(host: Host, onError: (String) -> Unit, onAsks: (List<PairedServerAsk>) -> Unit) {
        val reqGen = ++nextPairedAsksGen
        if (host.id in hosts) pairedAsksGenByHost[host.id] = reqGen
        if (CLIENT_AGENT_ASKS !in host.capabilities) {
            if (host.id in hosts) {
                val removed = pairedAsksByHost.remove(host.id) != null
                val changed = applyPairedAsks(host.id, emptyList())
                if (removed || changed) onChange()
            }
            return onAsks(emptyList())
        }
        client.call("pairedServerAsks.list", JSONObject(), host.id, onError) { result ->
            if (host.id !in hosts) {
                onAsks(emptyList())
                return@call
            }
            if (pairedAsksGenByHost[host.id] != reqGen) {
                onAsks(pairedAsksByHost[host.id].orEmpty())
                return@call
            }
            val asks = result.optJSONArray("cards").objects().mapNotNull(PairedServerAsk::parse)
            val prev = pairedAsksByHost.put(host.id, asks)
            val statesChanged = applyPairedAsks(host.id, asks)
            if (prev != asks || statesChanged) onChange()
            onAsks(asks)
        }
    }

    /** Decides a waiting paired-server ask (`"once"`, `"not_now"`, `"allow"`, or `"always"`). */
    fun decidePairedServerAsk(
        host: Host,
        messageId: String,
        decision: String,
        onError: (String) -> Unit,
        onDone: (Boolean) -> Unit,
    ) {
        val params = JSONObject()
            .put("messageId", messageId)
            .put("decision", decision)
        client.call("pairedServerAsks.decide", params, host.id, onError) { result ->
            val hostKnown = host.id in hosts
            if (hostKnown) {
                pairedAsksGenByHost[host.id] = ++nextPairedAsksGen
                if (removePairedAsk(host.id, messageId)) onChange()
            }
            if (result.optBoolean("decided")) {
                onDone(true)
            } else {
                onError("Ask was already answered")
            }
        }
    }

    /** Renames a structured chat session via `agentSession.rename`. */
    fun renameChat(host: Host, sessionId: String, name: String, onError: (String) -> Unit, onDone: (String?, Boolean) -> Unit) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return onError("Name is empty")
        val clean = if (trimmed.length > 4096) {
            var end = 4096
            if (Character.isHighSurrogate(trimmed[end - 1])) end--
            trimmed.substring(0, end)
        } else {
            trimmed
        }
        if (clean.isEmpty()) return onError("Name is empty")
        val params = JSONObject()
            .put("sessionId", sessionId)
            .put("name", clean)
        client.call("agentSession.rename", params, host.id, onError) { result ->
            onDone(result.text("name"), result.optBoolean("applied", false))
        }
    }

    private fun accessError(code: String?): String = when (code) {
        "expired" -> "Request already answered or expired"
        "not_this_host" -> "This bot is not taking requests here"
        "full" -> "This bot's allowed list is full"
        "granted_not_added" -> "Granted in cloud; tap Allow again to finish"
        "not_signed_in", "cloud_unavailable" -> "Sign in to Orca to review access requests"
        null -> "Couldn't complete access request"
        else -> code.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /** Reads Jira connection status via Orca's default tracker host. */
    fun loadJiraStatus(onError: (String) -> Unit = {}, onResult: (JiraStatus) -> Unit) {
        client.call("jira.status", null, null, onError) { result ->
            onResult(JiraStatus.parse(result))
        }
    }

    /** Lists Jira issues via Orca's default tracker host (`assigned`, `reported`, `all`, `done`). */
    fun loadJiraIssues(
        filter: String = "assigned",
        limit: Int = 20,
        statuses: List<String> = emptyList(),
        onError: (String) -> Unit,
        onIssues: (List<JiraIssue>) -> Unit,
    ) {
        val params = JSONObject()
            .put("filter", filter)
            .put("limit", limit)
        val cleanStatuses = statuses
            .mapNotNull { raw ->
                raw.trim().takeIf { it.isNotEmpty() && it.length <= MAX_JIRA_STATUS_NAME_LENGTH }
            }
            .distinct()
            .take(MAX_JIRA_STATUS_FILTERS)
        if (cleanStatuses.isNotEmpty()) {
            params.put("filters", JSONObject().put("statuses", JSONArray(cleanStatuses)))
        }
        client.call("jira.listIssues", params, null, onError) { result ->
            onIssues(result.optJSONArray("items").objects().mapNotNull(JiraIssue::parse))
        }
    }

    /** Searches Jira issues by raw JQL via `jira.searchIssues`. */
    fun searchJiraIssuesByJql(
        jql: String,
        limit: Int = 20,
        onError: (String) -> Unit,
        onIssues: (List<JiraIssue>) -> Unit,
    ) {
        val cleanJql = jql.trim()
        if (cleanJql.isEmpty()) return onError("Missing JQL")
        val params = JSONObject()
            .put("jql", cleanJql)
            .put("limit", limit)
        client.call("jira.searchIssues", params, null, onError) { result ->
            onIssues(result.optJSONArray("items").objects().mapNotNull(JiraIssue::parse))
        }
    }

    /** Searches Jira issues by plain text or exact issue key via `jira.searchIssues`. */
    fun searchJiraIssues(query: String, limit: Int = 20, onError: (String) -> Unit, onIssues: (List<JiraIssue>) -> Unit) {
        val cleaned = query.trim()
        val jql = if (JIRA_KEY.matches(cleaned)) {
            "key = \"${cleaned.uppercase()}\""
        } else {
            val escaped = cleaned.replace("\\", "\\\\").replace("\"", "\\\"")
            "summary ~ \"$escaped\" OR text ~ \"$escaped\" ORDER BY updated DESC"
        }
        val params = JSONObject()
            .put("jql", jql)
            .put("limit", limit)
        client.call("jira.searchIssues", params, null, onError) { result ->
            onIssues(result.optJSONArray("items").objects().mapNotNull(JiraIssue::parse))
        }
    }

    /** Reads one Jira issue by [key] via Orca's default tracker host. */
    fun loadJiraIssue(key: String, siteId: String? = null, onError: (String) -> Unit, onIssue: (JiraIssue?) -> Unit) {
        val params = JSONObject().put("key", key.trim())
        siteId?.let { params.put("siteId", it) }
        client.call("jira.getIssue", params, null, onError) { result ->
            onIssue(JiraIssue.parse(result))
        }
    }

    /** Reads comments on one Jira issue [key] via Orca's default tracker host. */
    fun loadJiraIssueComments(key: String, siteId: String? = null, onError: (String) -> Unit, onComments: (List<JiraComment>) -> Unit) {
        val params = JSONObject().put("key", key.trim())
        siteId?.let { params.put("siteId", it) }
        client.call("jira.issueComments", params, null, onError) { result ->
            onComments(result.optJSONArray("items").objects().mapNotNull(JiraComment::parse).takeLast(12))
        }
    }

    /** Starts a fresh Home chat for [bot], archiving the old one in Orca. */
    fun resetHomeChat(bot: Bot, onError: (String) -> Unit, onDone: () -> Unit) {
        client.call("bots.chat.reset", bot.params(), bot.host.id, onError) {
            botRosterCache.invalidateMatching { it.first == bot.host.id }
            botRosterCache.invalidate(null to true)
            readChats(bot)
            onDone()
        }
    }

    /** Updates [bot]'s proactive Look around schedule or focus via `bots.lookAround.set`. */
    fun setLookAround(
        bot: Bot,
        on: Boolean? = null,
        every: String? = null,
        weekdaysOnly: Boolean? = null,
        focus: String? = null,
        onError: (String) -> Unit,
        onDone: (Bot) -> Unit,
    ) {
        val params = bot.params()
        on?.let { params.put("on", it) }
        every?.let { params.put("every", it) }
        weekdaysOnly?.let { params.put("weekdaysOnly", it) }
        focus?.let { params.put("focus", it.trim()) }
        client.call("bots.lookAround.set", params, bot.host.id, onError) { result ->
            val updated = result.optJSONObject("bot")?.let { Bot.parseOrNull(it, bot.host) } ?: bot.copy(
                lookAround = bot.lookAround.copy(
                    on = on ?: bot.lookAround.on,
                    every = every ?: bot.lookAround.every,
                    weekdaysOnly = weekdaysOnly ?: bot.lookAround.weekdaysOnly,
                    focus = focus?.trim() ?: bot.lookAround.focus,
                ),
            )
            update(bot) { it.copy(bot = updated) }
            onChange()
            onDone(updated)
        }
    }

    /** Nudges [bot] to run its Look around check right now. */
    fun lookNow(bot: Bot, onError: (String) -> Unit, onDone: () -> Unit) {
        client.call(
            "bots.lookAround.lookNow",
            bot.params(),
            bot.host.id,
            onError = { why ->
                onError(
                    when {
                        "look_now_disabled" in why -> "Look around is off in Orca"
                        "look_now_busy" in why || "running" in why -> "${bot.name} is already checking"
                        "look_now_paused" in why -> "Wake ${bot.name} first"
                        else -> why
                    },
                )
            },
        ) { onDone() }
    }

    /** Reads uncommitted changes and ahead/behind counts for an existing Git workspace. */
    fun loadGitStatus(project: Project, onResult: (GitSummary?) -> Unit) {
        if (project.createInRepo || project.id.startsWith("folder:")) return onResult(null)
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("includeLineStats", true)
            .put("includeUpstreamStatus", true)
        client.call("git.status", params, project.host.id, onError = { onResult(null) }) { result ->
            onResult(GitSummary.parse(result))
        }
    }

    /** Reads detailed upstream tracking and divergence info for an existing Git workspace. */
    fun loadGitUpstreamStatus(
        project: Project,
        onError: (String) -> Unit = {},
        onResult: (GitUpstreamInfo?) -> Unit,
    ) {
        if (project.createInRepo || project.id.startsWith("folder:")) return onResult(null)
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("divergedProbeMode", "fast")
        client.call("git.upstreamStatus", params, project.host.id, onError) { result ->
            onResult(GitUpstreamInfo.parse(result))
        }
    }

    /** Resolves a remote commit web URL without waking stopped WSL distros (`git.remoteCommitUrl`). */
    fun loadRemoteCommitUrl(
        project: Project,
        sha: String,
        onError: (String) -> Unit = {},
        onDone: (String?) -> Unit,
    ) {
        val cleanSha = sha.trim()
        if (!FULL_OID.matches(cleanSha)) return onError("Invalid commit SHA")
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("sha", cleanSha)
            .put("wakeWslDistro", false)
        client.call("git.remoteCommitUrl", params, project.host.id, onError) { result ->
            onDone(parseRemoteCommitUrl(result))
        }
    }

    /** Discovers commit-message models for [agentId] in [project] (`git.discoverCommitMessageModels`). */
    fun discoverCommitMessageModels(
        project: Project,
        agentId: String,
        onError: (String) -> Unit = {},
        onDone: (GitCommitMessageModelsResult) -> Unit,
    ) {
        val cleanAgentId = agentId.trim()
        if (cleanAgentId.isEmpty()) return onError("Missing agent id")
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("agentId", cleanAgentId)
        client.call("git.discoverCommitMessageModels", params, project.host.id, onError) { result ->
            onDone(GitCommitMessageModelsResult.parse(result))
        }
    }

    /** Runs a background-only fork default-branch sync for [project] (`git.forkSync`). */
    fun forkSync(
        project: Project,
        expectedUpstream: GitHubOwnerRepo,
        onError: (String) -> Unit = {},
        onDone: (GitForkSyncResult) -> Unit,
    ) {
        if (expectedUpstream.owner.trim().isEmpty() || expectedUpstream.repo.trim().isEmpty()) {
            return onError("Missing upstream owner or repo")
        }
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("expectedUpstream", expectedUpstream.toJson())
            .put("background", true)
        client.call("git.forkSync", params, project.host.id, onError) { result ->
            onDone(GitForkSyncResult.parse(result))
        }
    }

    /** Reads Git status across every member repo inside a multi-repo task folder. */
    fun loadTaskFolderStatus(
        project: Project,
        onError: (String) -> Unit = {},
        onResult: (TaskFolderStatus?) -> Unit,
    ) {
        if (project.createInRepo || !project.id.startsWith("folder:")) return onResult(null)
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.taskFolderStatus", params, project.host.id, onError) { result ->
            onResult(TaskFolderStatus.parse(result))
        }
    }

    /** Reads a compact unified diff preview for one file inside a task folder member repository. */
    fun loadTaskFolderMemberDiff(
        project: Project,
        memberRootPath: String,
        filePath: String,
        oldPath: String? = null,
        untracked: Boolean = false,
        onError: (String) -> Unit,
        onDiff: (List<DiffLine>, String?) -> Unit,
    ) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("memberRootPath", memberRootPath)
            .put("filePath", filePath)
            .put("wakeWslDistro", true)
        oldPath?.takeIf { it.isNotBlank() }?.let { params.put("oldPath", it) }
        if (untracked) params.put("untracked", true)
        client.call("git.taskFolderMemberDiff", params, project.host.id, onError) { result ->
            val (lines, note) = DiffPreview.fromUnifiedDiff(result.optString("diff"))
            onDiff(lines, note)
        }
    }

    /** Reads a compact diff preview for one changed [file] in [project]. */
    fun loadFileDiff(project: Project, file: ChangedFile, onError: (String) -> Unit, onDiff: (List<DiffLine>, String?) -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("filePath", file.path)
            .put("staged", file.staged)
        client.call("git.diff", params, project.host.id, onError) { result ->
            val (lines, note) = DiffPreview.fromResult(result)
            onDiff(lines, note)
        }
    }

    /** Reads the latest commits on HEAD in an existing Git workspace. */
    fun loadCommits(project: Project, onError: (String) -> Unit, onCommits: (List<GitCommit>) -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("limit", RECENT_COMMITS)
            .put("refs", "head")
        client.call("git.history", params, project.host.id, onError) { result ->
            onCommits(result.optJSONArray("items").objects().mapNotNull(GitCommit::parse))
        }
    }

    /** Reads the files changed inside one past commit [commitOid] in [project]. */
    fun loadCommitCompare(project: Project, commitOid: String, onError: (String) -> Unit, onCompare: (CommitCompare) -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("commitId", commitOid)
        client.call("git.commitCompare", params, project.host.id, onError) { result ->
            val (compare, error) = CommitCompare.parse(result)
            if (compare != null) onCompare(compare) else onError(error ?: "Couldn't read commit")
        }
    }

    /** Reads a compact diff preview for one file inside a past commit [commitOid]. */
    fun loadCommitDiff(
        project: Project,
        commitOid: String,
        parentOid: String?,
        filePath: String,
        oldPath: String?,
        onError: (String) -> Unit,
        onDiff: (List<DiffLine>, String?) -> Unit,
    ) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("commitOid", commitOid)
            .put("filePath", filePath)
        parentOid?.let { params.put("parentOid", it) }
        oldPath?.let { params.put("oldPath", it) }
        client.call("git.commitDiff", params, project.host.id, onError) { result ->
            val (lines, note) = DiffPreview.fromResult(result)
            onDiff(lines, note)
        }
    }

    /** Compares [project]'s current branch against [baseRef] to list all branch changes. */
    fun loadBranchCompare(project: Project, baseRef: String, onError: (String) -> Unit, onCompare: (BranchCompare) -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("baseRef", baseRef)
            .put("admissionTier", "interactive")
        client.call("git.branchCompare", params, project.host.id, onError) { result ->
            val (compare, error) = BranchCompare.parse(result)
            if (compare != null) onCompare(compare) else onError(error ?: "Couldn't compare branch")
        }
    }

    /** Reads a compact diff preview for one file in a branch [compare]. */
    fun loadBranchDiff(
        project: Project,
        compare: BranchCompare,
        filePath: String,
        oldPath: String?,
        onError: (String) -> Unit,
        onDiff: (List<DiffLine>, String?) -> Unit,
    ) {
        val cmp = JSONObject()
            .put("baseRef", compare.baseRef)
            .put("headOid", compare.headOid)
            .put("mergeBase", compare.mergeBase)
        compare.baseOid?.let { cmp.put("baseOid", it) }
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("filePath", filePath)
            .put("compare", cmp)
        oldPath?.let { params.put("oldPath", it) }
        client.call("git.branchDiff", params, project.host.id, onError) { result ->
            val (lines, note) = DiffPreview.fromResult(result)
            onDiff(lines, note)
        }
    }

    /** Lists files and subfolders inside [relativePath] of [project]. */
    fun loadDir(project: Project, relativePath: String, onError: (String) -> Unit, onEntries: (List<DirItem>, Boolean) -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("relativePath", relativePath)
            .put("limit", 40)
        client.call("files.readDir", params, project.host.id, onError) { result ->
            val arr = result.optJSONArray("entries") ?: result.optJSONArray("items")
            val entries = arr.objects().mapNotNull(DirItem::parse)
                .sortedWith(compareByDescending<DirItem> { it.isDirectory }.thenBy { it.name.lowercase() })
            onEntries(entries, result.optBoolean("hasMore"))
        }
    }

    /** Reads a bounded text or image preview for [relativePath] in [project]. */
    fun loadFilePreview(
        project: Project,
        relativePath: String,
        focusLine: Int? = null,
        onError: (String) -> Unit,
        onPreview: (FilePreview) -> Unit,
    ) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("relativePath", relativePath)
        client.call("files.readPreview", params, project.host.id, onError) { result ->
            onPreview(FilePreview.parse(result, focusLine))
        }
    }

    /** Reads metadata for [relativePath] inside [project] (`files.stat`). */
    fun statFile(
        project: Project,
        relativePath: String,
        onError: (String) -> Unit = {},
        onDone: (FileStatInfo?) -> Unit,
    ) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("relativePath", relativePath)
        client.call("files.stat", params, project.host.id, onError) { result ->
            onDone(FileStatInfo.parse(result))
        }
    }

    /** Searches file contents across [project] for [query]. */
    fun searchCode(project: Project, query: String, onError: (String) -> Unit, onMatches: (List<CodeMatch>, Boolean) -> Unit) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return onMatches(emptyList(), false)
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("query", trimmed)
            .put("maxResults", 20)
        client.call("files.search", params, project.host.id, onError) { result ->
            onMatches(CodeMatch.parseAll(result), result.optBoolean("truncated"))
        }
    }

    /** Searches file paths in [project] by [query]. */
    fun searchFiles(project: Project, query: String, onError: (String) -> Unit, onMatches: (List<FileMatch>, Boolean) -> Unit) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return onMatches(emptyList(), false)
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("query", trimmed)
            .put("limit", 16)
        client.call("files.searchPaths", params, project.host.id, onError) { result ->
            val files = result.optJSONArray("files").objects().mapNotNull(FileMatch::parse)
            onMatches(files, result.optBoolean("truncated"))
        }
    }

    /** Lists files across [project] (`files.list`). */
    fun listWorkspaceFiles(
        project: Project,
        onError: (String) -> Unit = {},
        onDone: (WorkspaceFileListResult) -> Unit,
    ) {
        val params = JSONObject().put("worktree", worktreeSelector(project.id))
        client.call("files.list", params, project.host.id, onError) { result ->
            onDone(WorkspaceFileListResult.parse(result))
        }
    }

    /** Reads a text file in [project] (`files.read`). */
    fun readWorkspaceFile(
        project: Project,
        relativePath: String,
        onError: (String) -> Unit = {},
        onDone: (WorkspaceFileReadResult?) -> Unit,
    ) {
        val cleanPath = relativePath.trim()
        if (cleanPath.isEmpty()) return onError("Missing relative path")
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("relativePath", cleanPath)
        client.call("files.read", params, project.host.id, onError) { result ->
            onDone(WorkspaceFileReadResult.parse(result))
        }
    }

    /** Reads a byte range from [relativePath] in [project] (`files.readChunk`). */
    fun readWorkspaceFileChunk(
        project: Project,
        relativePath: String,
        offset: Int,
        length: Int = 32_768,
        onError: (String) -> Unit = {},
        onDone: (WorkspaceFileChunkResult?) -> Unit,
    ) {
        val cleanPath = relativePath.trim()
        if (cleanPath.isEmpty()) return onError("Missing relative path")
        if (offset < 0) return onError("Invalid offset")
        if (length !in 1..MAX_FILE_CHUNK_BYTES) return onError("Invalid chunk length")
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("relativePath", cleanPath)
            .put("offset", offset)
            .put("length", length)
        client.call("files.readChunk", params, project.host.id, onError) { result ->
            onDone(WorkspaceFileChunkResult.parse(result))
        }
    }

    /** Reads a document preview resource in [project] (`files.readDocPreview`). */
    fun readDocPreviewFile(
        project: Project,
        relativePath: String,
        entryRelativePath: String,
        implicitRoot: String? = null,
        authorizedRoots: List<String> = emptyList(),
        onError: (String) -> Unit = {},
        onDone: (DocPreviewFileResult?) -> Unit,
    ) {
        val cleanPath = relativePath.trim()
        if (cleanPath.isEmpty()) return onError("Missing relative path")
        val cleanEntryPath = entryRelativePath.trim()
        if (cleanEntryPath.isEmpty()) return onError("Missing entry relative path")
        val cleanImplicitRoot = implicitRoot?.trim()?.ifEmpty { null }
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("relativePath", cleanPath)
            .put("entryRelativePath", cleanEntryPath)
            .put("implicitRootRelativePath", cleanImplicitRoot ?: JSONObject.NULL)
            .put("authorizedRootRelativePaths", JSONArray(cleanStringList(authorizedRoots)))
        client.call("files.readDocPreview", params, project.host.id, onError) { result ->
            onDone(DocPreviewFileResult.parse(result))
        }
    }

    /** Checks existence of up to 128 workspace-relative paths in [project] (`files.pathsExist`). */
    fun checkWorkspacePathsExist(
        project: Project,
        relativePaths: List<String>,
        onError: (String) -> Unit = {},
        onDone: (List<PathExistenceItem>) -> Unit,
    ) {
        val cleanPaths = cleanStringList(relativePaths).take(MAX_PATHS_EXIST_BATCH)
        if (cleanPaths.isEmpty()) return onDone(emptyList())
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("relativePaths", JSONArray(cleanPaths))
        client.call("files.pathsExist", params, project.host.id, onError) { result ->
            onDone(PathExistenceItem.parseList(cleanPaths, result))
        }
    }

    /** Reads a chat image attachment from [project]'s host (`files.readChatImage`). */
    fun readChatImage(
        project: Project,
        path: String,
        onError: (String) -> Unit = {},
        onDone: (ChatImageReadResult?) -> Unit,
    ) {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty() || cleanPath.length > MAX_FILE_PATH_LENGTH) {
            return onError("Invalid image path")
        }
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("path", cleanPath)
        client.call("files.readChatImage", params, project.host.id, onError) { result ->
            onDone(ChatImageReadResult.parse(result))
        }
    }

    /** Opens [relativePath] in [project] on the target desktop (`files.open`). */
    fun openWorkspaceFileOnHost(
        project: Project,
        relativePath: String,
        line: Int? = null,
        navigation: String = "host",
        onError: (String) -> Unit = {},
        onDone: (FileOpenResult?) -> Unit,
    ) {
        val cleanPath = relativePath.trim()
        if (cleanPath.isEmpty()) return onError("Missing relative path")
        if (line != null && line <= 0) return onError("Invalid line number")
        val cleanNav = navigation.trim()
        if (cleanNav !in RUNTIME_NAVIGATION_TARGETS) return onError("Invalid navigation target")
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("relativePath", cleanPath)
            .put("navigation", cleanNav)
            .apply {
                if (line != null) put("line", line)
            }
        client.call("files.open", params, project.host.id, onError) { result ->
            onDone(FileOpenResult.parse(result))
        }
    }

    /** Opens a diff for [relativePath] in [project] on the target desktop (`files.openDiff`). */
    fun openWorkspaceDiffOnHost(
        project: Project,
        relativePath: String,
        staged: Boolean = false,
        oldPath: String? = null,
        navigation: String = "host",
        onError: (String) -> Unit = {},
        onDone: (FileOpenResult?) -> Unit,
    ) {
        val cleanPath = relativePath.trim()
        if (cleanPath.isEmpty()) return onError("Missing relative path")
        val cleanNav = navigation.trim()
        if (cleanNav !in RUNTIME_NAVIGATION_TARGETS) return onError("Invalid navigation target")
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("relativePath", cleanPath)
            .put("staged", staged)
            .put("navigation", cleanNav)
            .apply {
                oldPath?.trim()?.ifEmpty { null }?.let { put("oldPath", it) }
            }
        client.call("files.openDiff", params, project.host.id, onError) { result ->
            onDone(FileOpenResult.parse(result))
        }
    }

    /** Aborts an in-progress Git merge or rebase in [project]. */
    fun abortConflictOperation(project: Project, operation: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val method = when (operation) {
            "merge" -> "git.abortMerge"
            "rebase" -> "git.abortRebase"
            else -> return onError("Abort $operation in Orca")
        }
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call(method, params, project.host.id, onError) { onDone() }
    }

    /** Pushes local commits in [project] to its configured upstream, or publishes the branch when [publish] is true. */
    fun gitPush(project: Project, onError: (String) -> Unit, onDone: () -> Unit) =
        gitPush(project, publish = false, onError = onError, onDone = onDone)

    fun gitPush(project: Project, publish: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        if (publish) params.put("publish", true)
        client.call("git.push", params, project.host.id, onError) { onDone() }
    }

    /** Pulls incoming commits in [project] from its configured upstream. */
    fun gitPull(project: Project, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.pull", params, project.host.id, onError) { onDone() }
    }

    /** Fetches remote refs for [project] so ahead/behind counts reflect the server. */
    fun gitFetch(project: Project, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.fetch", params, project.host.id, onError) { onDone() }
    }

    /** Fast-forwards [project] to its configured upstream without creating a merge commit. */
    fun gitFastForward(project: Project, onError: (String) -> Unit, onDone: (Boolean) -> Unit) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.fastForward", params, project.host.id, onError) { result ->
            onDone(result.optBoolean("autostashConflict"))
        }
    }

    /** Rebases [project]'s current branch onto [baseRef] (e.g. `origin/main`). */
    fun gitRebaseFromBase(project: Project, baseRef: String, onError: (String) -> Unit, onDone: (Boolean) -> Unit) {
        val trimmed = baseRef.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("-")) return onError("Invalid base branch")
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("baseRef", trimmed)
        client.call("git.rebaseFromBase", params, project.host.id, onError) { result ->
            onDone(result.optBoolean("autostashConflict"))
        }
    }

    /** Completes an in-progress Git merge in [project] once conflicts are resolved. */
    fun completeGitMerge(project: Project, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.completeMerge", params, project.host.id, onError) { result ->
            if (result.optBoolean("success", true)) {
                onDone()
            } else {
                onError(result.text("error") ?: "Couldn't complete merge")
            }
        }
    }

    /** Resolves a delete/modify Git conflict in [project] (`keep_file` or `keep_deletion` only). */
    fun resolveGitConflict(
        project: Project,
        filePath: String,
        resolution: String,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        if (project.createInRepo || project.id.startsWith("folder:")) {
            return onError("Conflict resolution unavailable")
        }
        if (filePath.isBlank()) return onError("Invalid file path")
        if (resolution != "keep_file" && resolution != "keep_deletion") {
            return onError("Resolve this conflict in Orca")
        }
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("filePath", filePath)
            .put("resolution", resolution)
        client.call("git.resolveConflict", params, project.host.id, onError) { onDone() }
    }

    /** Discards unstaged changes to one [filePath] in [project]. */
    fun discardFile(project: Project, filePath: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("filePath", filePath)
        client.call("git.discard", params, project.host.id, onError) { onDone() }
    }

    /** Stages or unstages one [filePath] in [project]. */
    fun setFileStaged(project: Project, filePath: String, staged: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("filePath", filePath)
        client.call(if (staged) "git.stage" else "git.unstage", params, project.host.id, onError) { onDone() }
    }

    /** Stages all changed and untracked files in [project]. */
    fun stageAllFiles(project: Project, paths: List<String>, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("filePaths", JSONArray(paths))
            .put("scope", "all")
        client.call("git.bulkStage", params, project.host.id, onError) { onDone() }
    }

    /** Unstages all currently staged files in [project]. */
    fun unstageAllFiles(project: Project, paths: List<String>, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("filePaths", JSONArray(paths))
        client.call("git.bulkUnstage", params, project.host.id, onError) { onDone() }
    }

    /** Reads local branches in an existing Git workspace. */
    fun loadBranches(project: Project, onError: (String) -> Unit, onBranches: (LocalBranches) -> Unit) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.localBranches", params, project.host.id, onError) { result ->
            onBranches(LocalBranches.parse(result))
        }
    }

    /** Checks out an existing local [branch] in [project]. */
    fun checkoutBranch(project: Project, branch: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("branch", branch)
        client.call("git.checkout", params, project.host.id, onError) {
            projects = projects?.map {
                if (it.host.id == project.host.id && it.id == project.id) it.copy(branch = branch) else it
            }
            onChange()
            onDone()
        }
    }

    /** Stops waiting locally for an in-flight RPC call returned by [client]. */
    fun forgetCall(id: String?) {
        if (id != null) client.forget(id)
    }

    /** Generates a draft commit message for staged changes in [project] using Orca's AI. */
    fun generateCommitMessage(project: Project, onError: (String) -> Unit, onMessage: (String) -> Unit): String? {
        val params = JSONObject().put("worktree", "id:${project.id}")
        return client.call("git.generateCommitMessage", params, project.host.id, onError) { result ->
            val msg = result.text("message")
            if (result.optBoolean("success") && msg != null) {
                onMessage(msg)
            } else {
                onError(result.text("error") ?: "Couldn't draft commit message")
            }
        }
    }

    /** Cancels an in-flight AI commit-message draft on [project]'s host. */
    fun cancelGenerateCommitMessage(project: Project) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.cancelGenerateCommitMessage", params, project.host.id, onError = {}) {}
    }

    /** Commits staged changes in [project] with [message]. */
    fun gitCommit(project: Project, message: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("message", message.trim())
        client.call("git.commit", params, project.host.id, onError) { onDone() }
    }

    /** Looks up the live pull request for [project]'s current branch. */
    fun loadPrForBranch(project: Project, onResult: (PullRequest?) -> Unit) {
        val repoId = project.repoId
        if (project.createInRepo || repoId == null || project.branch.isEmpty()) return onResult(project.linkedPr)
        val params = JSONObject()
            .put("repo", repoId)
            .put("branch", project.branch)
            .put("reason", "visible")
        project.linkedPr?.number?.let { params.put("linkedPRNumber", it) }
        client.call("github.prForBranch", params, project.host.id, onError = { onResult(project.linkedPr) }) { result ->
            when (result.optString("kind")) {
                "found" -> onResult(result.optJSONObject("pr")?.let(PullRequest::parseInfo) ?: project.linkedPr)
                "no-pr" -> onResult(null)
                else -> onResult(project.linkedPr)
            }
        }
    }

    /** Looks up provider-agnostic PR/MR status for [project]'s branch via `hostedReview.forBranch`. */
    fun loadHostedReviewForBranch(
        project: Project,
        onError: (String) -> Unit = {},
        onResult: (HostedReviewSummary?) -> Unit,
    ) {
        val repoId = project.repoId
        if (project.createInRepo || repoId == null || project.branch.isEmpty()) return onResult(null)
        val params = JSONObject()
            .put("repo", repoId)
            .put("branch", project.branch)
            .put("active", true)
            .put("reportReadOutcome", true)
        project.linkedPr?.number?.let { params.put("linkedGitHubPR", it) }
        client.call("hostedReview.forBranch", params, project.host.id, onError) { result ->
            onResult(HostedReviewSummary.parse(result))
        }
    }

    /** Lazily subscribes to `agentSession.subscribeStatus` for [host] once a chat opens. */
    fun ensureStatusFeed(host: Host) = statusFeed.start(hosts[host.id] ?: host)

    /** Latest live status-feed metadata for one chat session on [hostId]. */
    fun sessionStatus(hostId: String?, sessionId: String): SessionLiveStatus? = statusFeed.statusOf(hostId, sessionId)

    /** Lazily subscribes to `agentSession.subscribeAvailability` for [host]. */
    fun ensureAvailabilityFeed(host: Host) = availabilityFeed.start(hosts[host.id] ?: host)

    /** Latest live agent availability entries for [hostId]. */
    fun agentAvailability(hostId: String?): List<AgentAvailabilityEntry> = availabilityFeed.entriesOf(hostId)

    /** Clears local subscriptions and host-scoped caches held by directory feeds. */
    fun stop() {
        statusFeed.stop()
        availabilityFeed.stop()
        repoIconIdsByHost.clear()
    }

    /** Reads the OS platform reported by [host] (`host.platform`). */
    fun loadHostPlatform(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (HostPlatformInfo?) -> Unit,
    ) {
        client.call("host.platform", null, host.id, onError) { result ->
            onDone(HostPlatformInfo.parse(result))
        }
    }

    /** Checks whether Git Bash is available on [host] (`host.gitBash.isAvailable`). */
    fun loadHostGitBashAvailable(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        client.call("host.gitBash.isAvailable", null, host.id, onError) { result ->
            onDone(result.opt("value") == true)
        }
    }

    /** Checks whether PowerShell 7 (`pwsh`) is available on [host] (`host.pwsh.isAvailable`). */
    fun loadHostPwshAvailable(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        client.call("host.pwsh.isAvailable", null, host.id, onError) { result ->
            onDone(result.opt("value") == true)
        }
    }

    /** Checks whether WSL is available on [host] (`host.wsl.isAvailable`). */
    fun loadHostWslAvailable(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        client.call("host.wsl.isAvailable", null, host.id, onError) { result ->
            onDone(result.opt("value") == true)
        }
    }

    /** Lists WSL distributions reported by [host] (`host.wsl.listDistros`). */
    fun loadHostWslDistros(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (List<String>) -> Unit,
    ) {
        client.call("host.wsl.listDistros", null, host.id, onError) { result ->
            val array = result.optJSONArray("items")
            val distros = if (array == null) {
                emptyList()
            } else {
                (0 until array.length()).mapNotNull { i ->
                    (array.opt(i) as? String)?.trim()?.takeIf(String::isNotEmpty)
                }.distinct()
            }
            onDone(distros)
        }
    }

    /** Reads CLI and hosted-provider preflight status on [host] (`preflight.check`). */
    fun loadPreflightCheck(
        host: Host,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (PreflightCheckStatus?) -> Unit,
    ) {
        val params = if (force) JSONObject().put("force", true) else JSONObject()
        client.call("preflight.check", params, host.id, onError) { result ->
            onDone(PreflightCheckStatus.parse(result))
        }
    }

    /** Detects agents available on [host] or a specific workspace (`preflight.detectAgents`). */
    fun detectAgents(
        host: Host,
        worktreeId: String? = null,
        repoId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (AgentDetectionResult) -> Unit,
    ) {
        val params = JSONObject()
        worktreeId?.trim()?.takeIf(String::isNotEmpty)?.let { params.put("worktreeId", it) }
        repoId?.trim()?.takeIf(String::isNotEmpty)?.let { params.put("repoId", it) }
        client.call("preflight.detectAgents", params, host.id, onError) { result ->
            onDone(AgentDetectionResult.parseList(result))
        }
    }

    /** Detects agents installed on a remote SSH connection (`preflight.detectRemoteAgents`). */
    fun detectRemoteAgents(
        host: Host,
        connectionId: String,
        onError: (String) -> Unit,
        onDone: (AgentDetectionResult) -> Unit,
    ) {
        val cleanConnectionId = connectionId.trim()
        if (cleanConnectionId.isEmpty()) return onError("Connection unavailable")
        val params = JSONObject().put("connectionId", cleanConnectionId)
        client.call("preflight.detectRemoteAgents", params, host.id, onError) { result ->
            onDone(AgentDetectionResult.parseList(result))
        }
    }

    /** Re-hydrates PATH and refreshes detected agents on [host] (`preflight.refreshAgents`). */
    fun refreshAgents(
        host: Host,
        userInitiated: Boolean = true,
        onError: (String) -> Unit,
        onDone: (AgentRefreshResult?) -> Unit,
    ) {
        val params = if (userInitiated) JSONObject().put("userInitiated", true) else JSONObject()
        client.call("preflight.refreshAgents", params, host.id, onError) { result ->
            botAgentChoicesCache.invalidateMatching { it.first == host.id }
            onDone(AgentRefreshResult.parse(result))
        }
    }

    /** Lists registered agent capabilities reported by [host] (`agentSession.agents`). */
    fun loadRegisteredAgents(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (List<RegisteredAgentInfo>) -> Unit,
    ) {
        client.call("agentSession.agents", JSONObject(), host.id, onError) { result ->
            onDone(RegisteredAgentInfo.parseList(result))
        }
    }

    /** Lists project host setups on [host] (`projectHostSetup.list`). */
    fun loadProjectHostSetups(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (List<ProjectHostSetupSummary>) -> Unit,
    ) {
        client.call("projectHostSetup.list", null, host.id, onError) { result ->
            onDone(ProjectHostSetupSummary.parseList(result))
        }
    }

    /** Lists folder workspaces on [host] (`folderWorkspace.list`). */
    fun loadFolderWorkspaces(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (List<FolderWorkspaceSummary>) -> Unit,
    ) {
        client.call("folderWorkspace.list", null, host.id, onError) { result ->
            onDone(FolderWorkspaceSummary.parseList(result))
        }
    }

    /** Reads the paired computer's mobile project sections catalog (`mobileRelay.projectSections`). */
    fun loadMobileProjectSections(
        onError: (String) -> Unit = {},
        onDone: (MobileProjectSectionsCatalog?) -> Unit,
    ) {
        client.call("mobileRelay.projectSections", null, null, onError) { result ->
            onDone(MobileProjectSectionsCatalog.parse(result))
        }
    }

    /** Reads relayed `worktree.ps` rows for one remote host (`mobileRelay.hosts.worktrees`). */
    fun loadRelayedHostWorktrees(
        hostId: String,
        onError: (String) -> Unit,
        onDone: (RelayedWorktreesResult) -> Unit,
    ) {
        val cleanHostId = hostId.trim()
        if (cleanHostId.isEmpty()) return onError("Host unavailable")
        val params = JSONObject().put("hostId", cleanHostId)
        client.call("mobileRelay.hosts.worktrees", params, null, onError) { result ->
            onDone(RelayedWorktreesResult.parse(result))
        }
    }

    /** Stops relaying row-change updates for remote hosts (`mobileRelay.hosts.unwatchRows`). */
    fun unwatchRelayedHostRows(
        onError: (String) -> Unit = {},
        onDone: () -> Unit = {},
    ) {
        client.call("mobileRelay.hosts.unwatchRows", null, null, onError) {
            onDone()
        }
    }

    /** Returns the subset of [paths] ignored by Git in [project] (`git.checkIgnored`). */
    fun checkGitIgnored(
        project: Project,
        paths: List<String>,
        onError: (String) -> Unit = {},
        onDone: (Set<String>) -> Unit,
    ) {
        val cleanPaths = paths
            .mapNotNull { it.trim().ifEmpty { null } }
            .distinct()
            .take(MAX_GIT_CHECK_IGNORED_PATHS)
        if (cleanPaths.isEmpty()) return onDone(emptySet())
        val pathsArray = JSONArray()
        cleanPaths.forEach(pathsArray::put)
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("paths", pathsArray)
        client.callDetailed(
            "git.checkIgnored",
            params,
            project.host.id,
            onError = { err ->
                if (err.code == "method_not_found") onDone(emptySet()) else onError(err.message)
            },
        ) { result ->
            onDone(parseGitIgnoredPaths(result))
        }
    }

    /** Lists open session tabs for [project] (`session.tabs.list`). */
    fun loadSessionTabs(
        project: Project,
        onError: (String) -> Unit,
        onDone: (List<SessionTabSummary>) -> Unit,
    ) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("session.tabs.list", params, project.host.id, onError) { result ->
            onDone(SessionTabSummary.parseList(result))
        }
    }

    /** Reads the full session tab snapshot for [worktree] on [host] (`session.tabs.list`). */
    fun loadSessionTabSnapshot(
        host: String,
        worktree: String,
        onError: (String) -> Unit,
        onDone: (SessionTabSnapshot) -> Unit,
    ) {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        val params = JSONObject().put("worktree", worktreeSelector(cleanWorktree))
        client.call("session.tabs.list", params, hostSelector(host), onError) { result ->
            onDone(SessionTabSnapshot.parse(result))
        }
    }

    /** Lists tab snapshots across all worktrees on [host] (`session.tabs.listAll`). */
    fun listAllSessionTabs(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (SessionTabsAllResult) -> Unit,
    ) {
        client.call("session.tabs.listAll", null, host.id, onError) { result ->
            onDone(SessionTabsAllResult.parse(result))
        }
    }

    /** Activates a tab (and optional split leaf) in [worktreeId] on [host] (`session.tabs.activate`). */
    fun activateSessionTab(
        host: Host,
        worktreeId: String,
        tabId: String,
        leafId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (SessionTabsAllSnapshot?) -> Unit,
    ) {
        val cleanWorktreeId = worktreeId.trim()
        if (cleanWorktreeId.isEmpty()) return onError("Missing worktree id")
        val cleanTabId = tabId.trim()
        if (cleanTabId.isEmpty()) return onError("Missing tab id")
        val params = JSONObject()
            .put("worktree", worktreeSelector(cleanWorktreeId))
            .put("tabId", cleanTabId)
            .apply {
                leafId?.trim()?.ifEmpty { null }?.let { put("leafId", it) }
            }
        client.call("session.tabs.activate", params, host.id, onError) { result ->
            onDone(SessionTabsAllSnapshot.parse(result))
        }
    }

    /** Reopens the most recently closed tab in [worktreeId] on [host] (`session.tabs.reopenClosed`). */
    fun reopenClosedSessionTab(
        host: Host,
        worktreeId: String,
        onError: (String) -> Unit = {},
        onDone: (SessionTabReopenResult) -> Unit,
    ) {
        val cleanWorktreeId = worktreeId.trim()
        if (cleanWorktreeId.isEmpty()) return onError("Missing worktree id")
        val params = JSONObject().put("worktree", worktreeSelector(cleanWorktreeId))
        client.call("session.tabs.reopenClosed", params, host.id, onError) { result ->
            onDone(SessionTabReopenResult.parse(result))
        }
    }

    /** Opens a file or diff tab in [project]'s tab list (`session.tabs.openFile`). */
    fun openSessionFileTab(
        project: Project,
        relativePath: String,
        mode: String = "edit",
        staged: Boolean = false,
        oldPath: String? = null,
        activate: Boolean = true,
        onError: (String) -> Unit = {},
        onDone: (List<SessionTabSummary>) -> Unit,
    ) {
        val cleanPath = relativePath.trim()
        if (cleanPath.isEmpty() || cleanPath.length > MAX_FILE_PATH_LENGTH) {
            return onError("Invalid relative path")
        }
        val cleanMode = mode.trim().lowercase(Locale.US)
        if (cleanMode !in SESSION_TAB_FILE_MODES) return onError("Invalid file tab mode")
        val cleanOldPath = oldPath?.trim()?.ifEmpty { null }
        if (cleanOldPath != null && cleanOldPath.length > MAX_FILE_PATH_LENGTH) {
            return onError("Invalid old path")
        }
        val params = JSONObject()
            .put("worktree", worktreeSelector(project.id))
            .put("relativePath", cleanPath)
            .put("mode", cleanMode)
            .put("staged", staged)
            .put("activate", activate)
            .apply {
                if (cleanOldPath != null) put("oldPath", cleanOldPath)
            }
        client.call("session.tabs.openFile", params, project.host.id, onError) { result ->
            onDone(SessionTabSummary.parseList(result))
        }
    }

    /** Reorders tabs within [targetGroupId] for [worktreeId] on [host] (`session.tabs.move`). */
    fun reorderSessionTabs(
        host: Host,
        worktreeId: String,
        tabId: String,
        targetGroupId: String,
        tabOrder: List<String>,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        val cleanWorktreeId = worktreeId.trim()
        if (cleanWorktreeId.isEmpty()) return onError("Missing worktree id")
        val params = try {
            moveSessionTabReorderParams(
                worktree = worktreeSelector(cleanWorktreeId),
                tabId = tabId,
                targetGroupId = targetGroupId,
                tabOrder = tabOrder,
            )
        } catch (err: IllegalArgumentException) {
            return onError(err.message ?: "Invalid tab reorder")
        }
        client.call("session.tabs.move", params, host.id, onError) { result ->
            onDone(result.opt("moved") == true)
        }
    }

    /** Reads one open markdown tab in [project] (`markdown.readTab`). */
    fun readMarkdownTab(
        project: Project,
        tabId: String,
        onError: (String) -> Unit,
        onDone: (MarkdownTabDocument) -> Unit,
    ) {
        val cleanTabId = tabId.trim()
        if (cleanTabId.isEmpty()) return onError("Tab unavailable")
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("tabId", cleanTabId)
        client.call("markdown.readTab", params, project.host.id, onError) { result ->
            val document = MarkdownTabDocument.parse(result)
            if (document != null) onDone(document) else onError("Couldn't read document")
        }
    }

    /** Checks whether [agent] can start a new structured session in [project] (`agentSession.createSupport`). */
    fun loadAgentCreateSupport(
        project: Project,
        agent: String,
        onError: (String) -> Unit = {},
        onDone: (AgentCreateSupport?) -> Unit,
    ) {
        val cleanAgent = agent.trim()
        if (cleanAgent.isEmpty()) return onDone(null)
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("agent", cleanAgent)
        client.call("agentSession.createSupport", params, project.host.id, onError) { result ->
            onDone(AgentCreateSupport.parse(result))
        }
    }

    /** Reads the model catalog for [agent] on [host] (`agentSession.modelCatalog`). */
    fun loadModelCatalog(
        host: Host,
        agent: String,
        sessionId: String? = null,
        worktreeId: String? = null,
        savedOnly: Boolean = true,
        relist: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (ModelCatalogResult?) -> Unit,
    ) {
        val cleanAgent = agent.trim()
        if (cleanAgent.isEmpty()) return onDone(null)
        val params = JSONObject().put("agent", cleanAgent)
        sessionId?.trim()?.ifEmpty { null }?.let { params.put("sessionId", it) }
        worktreeId?.trim()?.ifEmpty { null }?.let { raw ->
            val selector = if (raw.startsWith("id:") || raw.startsWith("folder:")) raw else "id:$raw"
            params.put("worktree", selector)
        }
        if (savedOnly && MODEL_CATALOG_SAVED_ONLY_CAP in host.capabilities) {
            params.put("savedOnly", true)
        }
        if (relist && MODEL_CATALOG_RELIST_CAP in host.capabilities) {
            params.put("relist", true)
        }
        client.call("agentSession.modelCatalog", params, host.id, onError) { result ->
            onDone(ModelCatalogResult.parse(result))
        }
    }

    /** Lists accepted and pending shared bots on the paired computer (`sharedBots.phone.list`). */
    fun loadSharedBots(
        onError: (String) -> Unit,
        onDone: (SharedBotsPhoneList) -> Unit,
    ) {
        client.callDetailed(
            "sharedBots.phone.list",
            null,
            null,
            onError = { err -> onError(err.message) },
        ) { result ->
            onDone(SharedBotsPhoneList.parse(result))
        }
    }

    /** Accepts or declines a pending shared bot offer (`sharedBots.phone.accept` / `sharedBots.phone.decline`). */
    fun answerSharedBot(
        shareId: String,
        accept: Boolean,
        onError: (String) -> Unit,
        onDone: (Boolean) -> Unit,
    ) {
        val cleanShareId = shareId.trim()
        if (cleanShareId.isEmpty()) return onError("Share unavailable")
        val method = if (accept) "sharedBots.phone.accept" else "sharedBots.phone.decline"
        val params = JSONObject().put("shareId", cleanShareId)
        client.call(method, params, null, onError) { result ->
            val answered = result.opt("answered") == true
            if (answered) {
                botRosterCache.invalidateMatching { it.first == null }
                botRosterCache.invalidate(null to true)
            }
            onDone(answered)
        }
    }

    /** Prepares handoff prompts for [session] on [host] (`aiVault.prepareSessionHandoffPrompt`). */
    fun prepareVaultHandoffPrompt(
        host: Host,
        session: VaultSession,
        previewMessages: List<JSONObject> = emptyList(),
        onError: (String) -> Unit,
        onDone: (AiVaultHandoffPrompts) -> Unit,
    ) {
        val params = prepareVaultHandoffParams(session, previewMessages)
            ?: return onError("Handoff unavailable for this session")
        client.call("aiVault.prepareSessionHandoffPrompt", params, host.id, onError) { result ->
            onDone(AiVaultHandoffPrompts.parse(result))
        }
    }

    /** Prepares an AI Vault session for resume or fork on [host] (`aiVault.prepareSessionResume`). */
    fun prepareVaultSessionResume(
        host: Host,
        agent: String,
        filePath: String,
        codexHome: String? = null,
        sessionId: String? = null,
        executionHostId: String? = null,
        fork: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (AiVaultPrepareResumeResult) -> Unit,
    ) {
        val params = try {
            prepareVaultResumeParams(
                agent = agent,
                filePath = filePath,
                codexHome = codexHome,
                sessionId = sessionId,
                executionHostId = executionHostId,
                fork = fork,
            )
        } catch (err: IllegalArgumentException) {
            return onError(err.message ?: "Invalid resume request")
        }
        client.call("aiVault.prepareSessionResume", params, host.id, onError) { result ->
            onDone(AiVaultPrepareResumeResult.parse(result))
        }
    }

    /** Searches Git refs for [repoId] on [host] (`repo.searchRefs`). */
    fun searchRepoRefs(
        host: Host,
        repoId: String,
        query: String,
        namespace: String? = null,
        limit: Int = 20,
        onError: (String) -> Unit = {},
        onDone: (RepoRefSearchResult) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        val cleanNamespace = namespace?.trim()?.ifEmpty { null }
        if (cleanNamespace != null && cleanNamespace != "remote") {
            return onError("Invalid ref namespace")
        }
        if (limit <= 0) return onError("Invalid limit")
        val params = JSONObject()
            .put("repo", repoSelector(cleanRepoId))
            .put("query", query)
            .put("limit", limit.coerceAtMost(MAX_REPO_SEARCH_REFS_LIMIT))
            .apply {
                if (cleanNamespace != null) put("namespace", cleanNamespace)
            }
        client.call("repo.searchRefs", params, host.id, onError) { result ->
            onDone(RepoRefSearchResult.parse(result))
        }
    }

    /** Reads raster repository icon data URLs for up to 16 distinct [ids] (`sidebarInputs.repoIcons`). */
    fun loadRepoIcons(
        ids: List<String>,
        onError: (String) -> Unit = {},
        onDone: (Map<String, String>) -> Unit,
    ) {
        val cleanIds = ids
            .mapNotNull { it.trim().ifEmpty { null } }
            .distinct()
            .take(MAX_REPO_ICON_IDS)
        if (cleanIds.isEmpty()) return onDone(emptyMap())
        val idsArray = JSONArray()
        cleanIds.forEach(idsArray::put)
        val params = JSONObject().put("ids", idsArray)
        client.call("sidebarInputs.repoIcons", params, null, onError) { result ->
            val icons = LinkedHashMap<String, String>()
            for (entry in RepoIconEntry.parseList(result)) {
                val dataUrl = entry.dataUrl ?: continue
                icons[entry.id] = dataUrl
            }
            onDone(icons)
        }
    }

    /** Checks whether mobile artifacts are available on the paired computer (`artifacts.mobileAvailability`). */
    fun loadArtifactsAvailability(
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        client.call("artifacts.mobileAvailability", null, null, onError) { result ->
            onDone(result.opt("value") == true)
        }
    }

    /** Lists published artifacts from the paired computer (`artifacts.mobileList`). */
    fun loadArtifacts(
        cursor: String? = null,
        onError: (String) -> Unit,
        onDone: (ArtifactListPage?) -> Unit,
    ) {
        val params = JSONObject()
        val cleanCursor = cursor?.trim()
        if (!cleanCursor.isNullOrEmpty()) {
            if (cleanCursor.length > MAX_ARTIFACT_CURSOR_LEN) return onError("Invalid cursor")
            params.put("cursor", cleanCursor)
        }
        client.call("artifacts.mobileList", params, null, onError) { result ->
            onDone(ArtifactListPage.parse(result))
        }
    }

    /** Reads Slack mirror state for one chat session on [host] (`connector.slackMirror.status`). */
    fun loadSlackMirrorStatus(
        host: Host,
        sessionId: String,
        onError: (String) -> Unit = {},
        onDone: (SlackMirrorState?) -> Unit,
    ) {
        val cleanSessionId = sessionId.trim()
        if (cleanSessionId.isEmpty()) return onDone(null)
        client.callDetailed(
            "connector.slackMirror.status",
            JSONObject().put("sessionId", cleanSessionId),
            host.id,
            onError = { err ->
                if (err.code == "connectors_disabled" || err.code == "method_not_found") {
                    onDone(null)
                } else {
                    onError(err.message)
                }
            },
        ) { result ->
            onDone(SlackMirrorState.parse(result))
        }
    }

    /** Marks a coding-agent pane read on desktop (`agentActivity.setRead`), skipping redundant cursors. */
    fun markCoderRead(host: Host, paneKey: String, upToTimestamp: Long = 0L, onDone: () -> Unit = {}) {
        if (paneKey.isBlank()) return onDone()
        val key = host.id to paneKey
        val previous = markedCoderRead[key] ?: -1L
        if (previous >= upToTimestamp) return onDone()
        markedCoderRead[key] = upToTimestamp
        val params = JSONObject()
            .put("paneKeys", JSONArray().put(paneKey))
            .put("read", true)
        if (upToTimestamp > 0L) params.put("upToTimestamp", upToTimestamp)
        client.call(
            "agentActivity.setRead",
            params,
            host.id,
            onError = {
                if (markedCoderRead[key] == upToTimestamp) {
                    if (previous < 0L) markedCoderRead.remove(key) else markedCoderRead[key] = previous
                }
                onDone()
            },
        ) { onDone() }
    }

    /** Clears coding-agent activity markers on [host] (`agentActivity.clear`), chunking beyond 500 keys. */
    fun clearCoderActivity(
        host: Host,
        paneKeys: List<String>,
        upToTimestamp: Long? = null,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val cleaned = paneKeys
            .filter { it.isNotBlank() && it.length <= 512 }
            .distinct()
        val chunks = cleaned.chunked(500)
        if (chunks.isEmpty()) return onError("Nothing to clear")
        var firstError: String? = null
        fun sendChunk(index: Int) {
            if (index >= chunks.size) {
                val error = firstError
                if (error != null) onError(error) else onDone()
                return
            }
            val params = JSONObject().put("paneKeys", JSONArray(chunks[index]))
            if (upToTimestamp != null && upToTimestamp > 0L) {
                params.put("upToTimestamp", upToTimestamp)
            }
            client.call(
                "agentActivity.clear",
                params,
                host.id,
                onError = { why ->
                    if (firstError == null) firstError = why
                    sendChunk(index + 1)
                },
            ) { result ->
                if (!result.optBoolean("applied", false) && firstError == null) {
                    firstError = "Couldn't clear activity"
                }
                sendChunk(index + 1)
            }
        }
        sendChunk(0)
    }

    /** Reads the individual CI checks for [pr] in [project]. */
    fun loadPrChecks(project: Project, pr: PullRequest, onError: (String) -> Unit, onChecks: (List<PrCheck>) -> Unit) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("reason", "visible")
        pr.headSha?.let { params.put("headSha", it) }
        client.call("github.prChecks", params, project.host.id, onError) { result ->
            val checks = result.optJSONArray("items").objects().mapNotNull(PrCheck::parse)
                .sortedWith(compareBy<PrCheck> { it.sortOrder }.thenBy { it.name.lowercase() })
            onChecks(checks)
        }
    }

    /** Reruns failed CI checks on [pr] in [project]. */
    fun rerunFailedPrChecks(project: Project, pr: PullRequest, onError: (String) -> Unit, onRerun: (Int) -> Unit) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("failedOnly", true)
        pr.headSha?.let { params.put("headSha", it) }
        client.call("github.rerunPRChecks", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) {
                onRerun(result.optInt("count"))
            } else {
                onError(result.text("error") ?: "Couldn't rerun checks")
            }
        }
    }

    /** Reads annotations, failing steps, and log tail for one CI [check]. */
    fun loadPrCheckDetails(project: Project, check: PrCheck, onError: (String) -> Unit, onDetails: (PrCheckDetails) -> Unit) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("checkName", check.name)
        check.checkRunId?.let { params.put("checkRunId", it) }
        check.workflowRunId?.let { params.put("workflowRunId", it) }
        check.url?.let { params.put("url", it) }
        client.call("github.prCheckDetails", params, project.host.id, onError) { result ->
            onDetails(PrCheckDetails.parse(result))
        }
    }

    /** Reads conversation and inline review comments on [pr] in [project]. */
    fun loadPrComments(
        project: Project,
        pr: PullRequest,
        noCache: Boolean = false,
        onError: (String) -> Unit,
        onComments: (List<PrComment>) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
        if (noCache) params.put("noCache", true)
        client.call("github.prComments", params, project.host.id, onError) { result ->
            onComments(result.optJSONArray("items").objects().mapNotNull(PrComment::parse))
        }
    }

    /** Posts a new top-level comment on [pr] in [project]. */
    fun commentOnPr(
        project: Project,
        pr: PullRequest,
        text: String,
        onError: (String) -> Unit,
        onPosted: (PrComment?) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("number", pr.number)
            .put("body", text.trim())
            .put("type", "pr")
        client.call("github.addIssueComment", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) {
                onPosted(result.optJSONObject("comment")?.let(PrComment::parse))
            } else {
                onError(result.text("error") ?: "Couldn't post comment")
            }
        }
    }

    /** Resolves or reopens one inline review thread on a pull request. */
    fun setReviewThreadResolved(
        project: Project,
        threadId: String,
        resolve: Boolean,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("threadId", threadId)
            .put("resolve", resolve)
        client.call("github.resolveReviewThread", params, project.host.id, onError) { result ->
            if (result.optBoolean("value", true)) onDone() else onError("Couldn't update thread")
        }
    }

    /** Replies to one inline review comment thread on [pr] in [project]. */
    fun replyToPrReviewThread(
        project: Project,
        pr: PullRequest,
        comment: PrComment,
        body: String,
        onError: (String) -> Unit,
        onPosted: (PrComment?) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        if (comment.id <= 0L) return onError("Cannot reply to this comment")
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return onError("Reply is empty")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("commentId", comment.id)
            .put("body", trimmed)
        comment.threadId?.let { params.put("threadId", it) }
        comment.rawPath?.let { params.put("path", it) }
        comment.line?.takeIf { it > 0 }?.let { params.put("line", it) }
        client.call("github.addPRReviewCommentReply", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) {
                onPosted(result.optJSONObject("comment")?.let(PrComment::parse))
            } else {
                onError(result.text("error") ?: "Couldn't post reply")
            }
        }
    }

    /** Reads a live terminal tail (read-only) via `terminal.read`. */
    fun loadTerminalRead(
        host: Host,
        handle: String,
        onError: (String) -> Unit,
        onOutput: (TerminalOutput) -> Unit,
    ) {
        val params = JSONObject()
            .put("terminal", handle)
            .put("limit", 30)
            .put("screen", true)
        client.call("terminal.read", params, host.id, onError) { result ->
            onOutput(TerminalOutput.parse(result))
        }
    }

    /** Inspects the foreground process and child command lines for a terminal (`terminal.inspectProcess`). */
    fun inspectTerminalProcess(
        host: Host,
        terminal: String,
        includeForegroundCommandLines: Boolean = true,
        expectedIncarnationId: String? = null,
        onError: (String) -> Unit,
        onDone: (TerminalProcessInfo?) -> Unit,
    ) {
        val cleanTerminal = terminal.trim()
        if (cleanTerminal.isEmpty()) return onError("Terminal unavailable")
        val params = JSONObject()
            .put("terminal", cleanTerminal)
            .put("scanChildProcesses", true)
            .put("includeForegroundCommandLines", includeForegroundCommandLines)
        expectedIncarnationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            params.put("expectedIncarnationId", it)
        }
        client.call("terminal.inspectProcess", params, host.id, onError) { result ->
            onDone(TerminalProcessInfo.parse(result))
        }
    }

    /** Reads the live agent running status for [terminalHandle] on [host] (`terminal.agentStatus`). */
    fun loadTerminalAgentStatus(
        host: Host,
        terminalHandle: String,
        onError: (String) -> Unit = {},
        onDone: (TerminalAgentStatus?) -> Unit,
    ) {
        val cleanHandle = terminalHandle.trim()
        if (cleanHandle.isEmpty()) return onError("Missing terminal handle")
        client.call("terminal.agentStatus", JSONObject().put("terminal", cleanHandle), host.id, onError) { result ->
            onDone(TerminalAgentStatus.parse(result))
        }
    }

    /** Renames (or clears the custom title of) a terminal on [host] (`terminal.rename`). */
    fun renameTerminal(
        host: Host,
        terminalHandle: String,
        title: String?,
        onError: (String) -> Unit = {},
        onDone: (TerminalRenameResult?) -> Unit,
    ) {
        val cleanHandle = terminalHandle.trim()
        if (cleanHandle.isEmpty()) return onError("Missing terminal handle")
        val params = JSONObject()
            .put("terminal", cleanHandle)
            .put("title", title ?: JSONObject.NULL)
        client.call("terminal.rename", params, host.id, onError) { result ->
            onDone(TerminalRenameResult.parse(result))
        }
    }

    /** Checks whether a workspace branch is eligible for creating a pull request. */
    fun loadPrCreationEligibility(
        project: Project,
        git: GitSummary?,
        onError: (String) -> Unit,
        onResult: (PrCreationEligibility) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", "id:$repoId")
            .put("worktree", "id:${project.id}")
            .put("branch", project.branch)
            .put("base", JSONObject.NULL)
            .put("hasUncommittedChanges", (git?.count ?: 0) > 0)
            .put("hasUpstream", git?.hasUpstream == true)
            .put("ahead", git?.ahead ?: 0)
            .put("behind", git?.behind ?: 0)
        client.call("hostedReview.getCreationEligibility", params, project.host.id, onError) { result ->
            onResult(PrCreationEligibility.parse(result))
        }
    }

    /** Generates draft PR title and description using Orca's configured AI. */
    fun generatePrFields(
        project: Project,
        base: String,
        provider: String,
        title: String,
        body: String,
        draft: Boolean,
        onError: (String) -> Unit,
        onFields: (GeneratedPrFields) -> Unit,
    ): String? {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("base", base.removePrefix("origin/"))
            .put("title", title)
            .put("body", body)
            .put("draft", draft)
            .put("provider", provider)
        return client.call("git.generatePullRequestFields", params, project.host.id, onError) { result ->
            val fields = GeneratedPrFields.parse(result)
            if (fields != null) {
                onFields(fields)
            } else {
                onError(result.text("error") ?: "Couldn't draft PR")
            }
        }
    }

    /** Cancels an in-flight AI PR title/description draft on [project]'s host. */
    fun cancelGeneratePullRequestFields(project: Project) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call("git.cancelGeneratePullRequestFields", params, project.host.id, onError = {}) {}
    }

    /** Creates a pull request on the repository's hosted review provider. */
    fun createPr(
        project: Project,
        eligibility: PrCreationEligibility,
        title: String,
        body: String,
        draft: Boolean,
        onError: (String) -> Unit,
        onCreated: (Int) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val base = (eligibility.defaultBaseRef ?: "main").removePrefix("origin/")
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) return onError("Title is empty")
        val params = JSONObject()
            .put("repo", "id:$repoId")
            .put("worktree", "id:${project.id}")
            .put("provider", eligibility.provider)
            .put("base", base)
            .put("head", project.branch)
            .put("title", trimmedTitle)
            .put("draft", draft && eligibility.supportsDraft)
        body.trim().ifEmpty { null }?.let { params.put("body", it) }
        client.call("hostedReview.create", params, project.host.id, onError) { result ->
            val number = result.optInt("number")
            if (result.optBoolean("ok") && number > 0) {
                invalidateWorkItemCounts(project.host.id, repoId)
                onCreated(number)
            } else {
                onError(result.text("error") ?: "Couldn't create PR")
            }
        }
    }

    /** Detects the hosted review provider for [project]'s repository (`hostedReview.detectProvider`). */
    fun detectHostedReviewProvider(
        project: Project,
        onError: (String) -> Unit,
        onDone: (String) -> Unit,
    ) {
        val repoId = project.repoId?.takeIf(String::isNotBlank) ?: return onError("Repository unavailable")
        val params = JSONObject().put("repo", "id:$repoId")
        client.call("hostedReview.detectProvider", params, project.host.id, onError) { result ->
            onDone(result.text("value") ?: "unsupported")
        }
    }

    /** Creates a stacked pull request on the repository's hosted review provider (`hostedReview.createStacked`). */
    fun createStackedPr(
        project: Project,
        base: String,
        title: String,
        body: String,
        draft: Boolean,
        provider: String,
        useTemplate: Boolean = false,
        head: String = project.branch,
        onError: (String) -> Unit,
        onDone: (StackedPrCreated) -> Unit,
    ) {
        val repoId = project.repoId?.takeIf(String::isNotBlank) ?: return onError("Repository unavailable")
        val cleanBase = normalizeHostedReviewRef(base, stripRemoteShortcut = true)
        if (cleanBase.isEmpty()) return onError("Base branch is required")
        val cleanHead = normalizeHostedReviewRef(head, stripRemoteShortcut = false)
        if (cleanHead.isEmpty()) return onError("Branch name unavailable")
        if (cleanHead == cleanBase) return onError("Head and base branches are the same")
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) return onError("Title is empty")
        val cleanProvider = provider.trim()
        if (cleanProvider.isEmpty()) return onError("Provider unavailable")
        val params = JSONObject()
            .put("repo", "id:$repoId")
            .put("provider", cleanProvider)
            .put("base", cleanBase)
            .put("head", cleanHead)
            .put("title", trimmedTitle)
            .put("draft", draft)
        if (!project.createInRepo && !project.id.startsWith("folder:")) {
            params.put("worktree", "id:${project.id}")
        }
        body.trim().ifEmpty { null }?.let { params.put("body", it) }
        if (useTemplate) params.put("useTemplate", true)
        client.call("hostedReview.createStacked", params, project.host.id, onError) { result ->
            val created = StackedPrCreated.parse(result)
            if (created != null) {
                invalidateWorkItemCounts(project.host.id, repoId)
                onDone(created)
            } else {
                onError(stackedPrFailureMessage(result))
            }
        }
    }

    /** Lists labels defined on [project]'s GitHub repository via `github.listLabels`. */
    fun loadRepoLabels(
        project: Project,
        onError: (String) -> Unit,
        onLabels: (List<String>) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject().put("repo", repoId)
        client.call("github.listLabels", params, project.host.id, onError) { result ->
            val arr = result.optJSONArray("items")
            val labels = if (arr == null) {
                emptyList()
            } else {
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.text("name") ?: (arr.opt(i) as? String)?.takeIf(String::isNotBlank)
                }.distinctBy { it.lowercase() }
            }
            onLabels(labels)
        }
    }

    /** Lists assignable GitHub collaborators for [project]'s repository, for PR reviewer requests. */
    fun loadAssignableUsers(
        project: Project,
        onError: (String) -> Unit,
        onUsers: (List<GitHubUser>) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject().put("repo", repoId)
        client.call("github.listAssignableUsers", params, project.host.id, onError) { result ->
            val users = result.optJSONArray("items").objects()
                .mapNotNull(GitHubUser::parse)
                .distinctBy { it.login.lowercase() }
            onUsers(users)
        }
    }

    /** Requests or removes one reviewer [login] on pull request [pr]. */
    fun setPrReviewer(
        project: Project,
        pr: PullRequest,
        login: String,
        requested: Boolean,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val trimmed = login.trim()
        if (trimmed.isEmpty()) return onError("Missing reviewer")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("reviewers", JSONArray().put(trimmed))
        val method = if (requested) "github.requestPRReviewers" else "github.removePRReviewers"
        client.call(method, params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) {
                onDone()
            } else {
                onError(result.text("error") ?: if (requested) "Couldn't request reviewer" else "Couldn't remove reviewer")
            }
        }
    }

    /** Marks a draft pull request ready for review. */
    fun markPrReady(
        project: Project,
        pr: PullRequest,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
        client.call("github.markPRReadyForReview", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't mark ready")
        }
    }

    /** Updates a pull request's title via `github.updatePRTitle`. */
    fun updatePrTitle(
        project: Project,
        pr: PullRequest,
        title: String,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return onError("Title is empty")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("title", cleaned)
        client.call("github.updatePRTitle", params, project.host.id, onError) { result ->
            if (result.optBoolean("value", true)) onDone() else onError("Couldn't update title")
        }
    }

    /** Converts an open pull request back to draft. */
    fun markPrDraft(
        project: Project,
        pr: PullRequest,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
        client.call("github.markPRDraft", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't convert to draft")
        }
    }

    /** Closes or reopens a pull request (`state` = `"closed"` or `"open"`). */
    fun setPrState(
        project: Project,
        pr: PullRequest,
        state: String,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("updates", JSONObject().put("state", state))
        client.call("github.updatePRState", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) {
                invalidateWorkItemCounts(project.host.id, repoId)
                onDone()
            } else {
                onError(result.text("error") ?: if (state == "closed") "Couldn't close PR" else "Couldn't reopen PR")
            }
        }
    }

    /** Merges an open pull request, fenced to its reviewed head commit when available. */
    fun mergePr(
        project: Project,
        pr: PullRequest,
        onError: (String) -> Unit,
        onMerged: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("method", pr.mergeMethod)
        pr.headSha?.takeIf { FULL_OID.matches(it) }?.let { params.put("expectedHeadSha", it) }
        client.call("github.mergePR", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) {
                invalidateWorkItemCounts(project.host.id, repoId)
                onMerged()
            } else {
                onError(result.text("error") ?: "Couldn't merge PR")
            }
        }
    }

    /** Enables or disables GitHub auto-merge on an open pull request. */
    fun setPrAutoMerge(
        project: Project,
        pr: PullRequest,
        enabled: Boolean,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("prNumber", pr.number)
            .put("enabled", enabled)
            .put("method", pr.mergeMethod)
        client.call("github.setPRAutoMerge", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't update auto-merge")
        }
    }

    /** Reads a GitHub issue via mobile-allowed `github.workItemDetails`. */
    fun loadIssue(project: Project, number: Int, onError: (String) -> Unit, onIssue: (GitHubIssue) -> Unit) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("number", number)
            .put("type", "issue")
        client.call("github.workItemDetails", params, project.host.id, onError) { result ->
            val issue = GitHubIssue.parseWorkItemDetails(result) ?: return@call onError("Issue not found")
            onIssue(issue)
        }
    }

    /** Lists recent open GitHub issues for [project]'s repository via `github.listWorkItems`. */
    fun loadRepoIssues(
        project: Project,
        query: String? = null,
        noCache: Boolean = false,
        onError: (String) -> Unit,
        onIssues: (List<GitHubIssue>) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("limit", RECENT_WORK_ITEMS)
        query?.trim()?.ifEmpty { null }?.let { params.put("query", it) }
        if (noCache) params.put("noCache", true)
        client.call("github.listWorkItems", params, project.host.id, onError) { result ->
            val issues = result.optJSONArray("items").objects()
                .filter { it.optString("type").ifEmpty { "issue" } == "issue" }
                .mapNotNull(GitHubIssue::parse)
                .take(RECENT_ISSUES)
            onIssues(issues)
        }
    }

    /** Lists open and draft GitHub pull requests for [project]'s repository via `github.listWorkItems`. */
    fun loadRepoPrs(
        project: Project,
        query: String? = null,
        noCache: Boolean = false,
        onError: (String) -> Unit,
        onPrs: (List<PullRequest>) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("limit", RECENT_WORK_ITEMS)
        query?.trim()?.ifEmpty { null }?.let { params.put("query", it) }
        if (noCache) params.put("noCache", true)
        client.call("github.listWorkItems", params, project.host.id, onError) { result ->
            val prs = result.optJSONArray("items").objects()
                .filter { it.optString("type") == "pr" }
                .mapNotNull(PullRequest::parseInfo)
                .take(RECENT_ISSUES)
            onPrs(prs)
        }
    }

    /** Removes cached `github.countWorkItems` totals for [repo] on [hostId]. */
    private fun invalidateWorkItemCounts(hostId: String?, repo: String) {
        workItemCounts.keys.removeAll { it.first == hostId && it.second == repo }
        workItemCountsEpoch++
    }

    /** Clears all cached `github.countWorkItems` totals when only a GitHub slug (not a watch repo ID) is known. */
    private fun invalidateAllWorkItemCounts() {
        workItemCounts.clear()
        workItemCountsEpoch++
    }

    /**
     * Counts GitHub issues or pull requests for [project]'s repository via `github.countWorkItems`, cached briefly.
     * [noCache] only bypasses the watch-side LRU cache because Orca's `WorkItemsCount` schema doesn't currently accept `noCache`.
     */
    fun countGitHubWorkItems(
        project: Project,
        kind: String,
        query: String?,
        noCache: Boolean = false,
        onError: (String) -> Unit = {},
        onResult: (Int?) -> Unit,
    ) {
        val repo = project.repoId?.takeIf(String::isNotBlank) ?: return onResult(null)
        val typeFilter = if (kind == "pr") "is:pr" else "is:issue"
        val trimmedQuery = query?.trim().orEmpty()
        if (kind != "pr" && WORK_ITEM_MERGED_FILTER.containsMatchIn(trimmedQuery)) {
            return onResult(null)
        }
        val searchQuery = if (trimmedQuery.isEmpty()) {
            "$typeFilter is:open"
        } else {
            "$typeFilter $trimmedQuery"
        }
        val cacheKey = Triple(project.host.id, repo, searchQuery)
        val ts = now()
        if (!noCache) {
            val cached = workItemCounts[cacheKey]
            if (cached != null) {
                if (ts - cached.first < WORK_ITEM_COUNT_CACHE_TTL_MS) {
                    onResult(cached.second)
                    return
                }
                workItemCounts.remove(cacheKey)
            }
        }
        val reqEpoch = workItemCountsEpoch
        val params = JSONObject()
            .put("repo", repo)
            .put("query", searchQuery)
            .put("wakeWslDistro", false)
        client.call("github.countWorkItems", params, project.host.id, onError) { result ->
            val count = exactNonNegativeInt(result.opt("value"))
            if (count != null && project.host.id in hosts && workItemCountsEpoch == reqEpoch) {
                workItemCounts[cacheKey] = now() to count
            }
            onResult(count)
        }
    }

    /** Reads full details (review decision, mergeability, auto-merge) for one PR via `github.workItemDetails`. */
    fun loadPrDetails(
        project: Project,
        number: Int,
        onError: (String) -> Unit,
        onPr: (PullRequest) -> Unit,
    ) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("number", number)
            .put("type", "pr")
        client.call("github.workItemDetails", params, project.host.id, onError) { result ->
            val pr = PullRequest.parseWorkItemDetails(result) ?: return@call onError("PR not found")
            onPr(pr)
        }
    }

    /** Creates a new GitHub issue in [project]'s repository. */
    fun createRepoIssue(project: Project, title: String, onError: (String) -> Unit, onCreated: (Int) -> Unit) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("title", title.trim())
            .put("body", "")
        client.call("github.createIssue", params, project.host.id, onError) { result ->
            val number = result.optInt("number")
            if (result.optBoolean("ok") && number > 0) {
                invalidateWorkItemCounts(project.host.id, repoId)
                onCreated(number)
            } else {
                onError(result.text("error") ?: "Couldn't create issue")
            }
        }
    }

    /** Reads one Linear issue by identifier (e.g. ENG-142) via Orca's default tracker host. */
    fun loadLinearIssue(
        identifier: String,
        workspaceId: String? = null,
        onError: (String) -> Unit,
        onIssue: (LinearIssue) -> Unit,
    ) {
        val params = JSONObject().put("id", identifier)
        if (!workspaceId.isNullOrBlank()) params.put("workspaceId", workspaceId.trim())
        client.call("linear.getIssue", params, null, onError) { result ->
            val issue = LinearIssue.parse(result)
            if (issue != null) onIssue(issue) else onError("Issue $identifier not found")
        }
    }

    /** Reads Linear connection status via Orca's default tracker host. */
    fun loadLinearStatus(onError: (String) -> Unit = {}, onResult: (LinearStatus) -> Unit) {
        client.call("linear.status", null, null, onError) { result ->
            onResult(LinearStatus.parse(result))
        }
    }

    /** Lists Linear issues via Orca's default tracker host (`filter`: "assigned" or "all"). */
    fun loadLinearIssues(filter: String = "assigned", onError: (String) -> Unit, onIssues: (List<LinearIssue>) -> Unit) {
        val params = JSONObject()
            .put("filter", filter)
            .put("limit", 20)
        client.call("linear.listIssues", params, null, onError) { result ->
            onIssues(result.optJSONArray("items").objects().mapNotNull(LinearIssue::parse))
        }
    }

    /** Searches Linear issues by [query] via Orca's default tracker host. */
    fun searchLinearIssues(query: String, onError: (String) -> Unit, onIssues: (List<LinearIssue>) -> Unit) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return onIssues(emptyList())
        val params = JSONObject()
            .put("query", trimmed)
            .put("limit", 15)
        client.call("linear.searchIssues", params, null, onError) { result ->
            onIssues(result.optJSONArray("items").objects().mapNotNull(LinearIssue::parse))
        }
    }

    /** Lists Linear teams available on Orca's default tracker host. */
    fun loadLinearTeams(onError: (String) -> Unit, onTeams: (List<LinearTeam>) -> Unit) {
        client.call("linear.listTeams", JSONObject(), null, onError) { result ->
            onTeams(result.optJSONArray("items").objects().mapNotNull(LinearTeam::parse))
        }
    }

    /** Creates a new Linear issue in [team] via Orca's default tracker host. */
    fun createLinearIssue(team: LinearTeam, title: String, onError: (String) -> Unit, onCreated: (String) -> Unit) {
        val params = JSONObject()
            .put("teamId", team.id)
            .put("title", title.trim())
        team.workspaceId?.let { params.put("workspaceId", it) }
        client.call("linear.createIssue", params, null, onError) { result ->
            val identifier = result.text("identifier")
            if (result.optBoolean("ok") && identifier != null) {
                onCreated(identifier)
            } else {
                onError(result.text("error") ?: "Couldn't create Linear issue")
            }
        }
    }

    /** Reads comments on one Linear [issue]. */
    fun loadLinearComments(issue: LinearIssue, onError: (String) -> Unit, onComments: (List<LinearComment>) -> Unit) {
        val params = JSONObject().put("issueId", issue.id)
        issue.workspaceId?.let { params.put("workspaceId", it) }
        client.call("linear.issueComments", params, null, onError) { result ->
            onComments(result.optJSONArray("items").objects().mapNotNull(LinearComment::parse))
        }
    }

    /** Posts a new comment on one Linear [issue]. */
    fun commentOnLinearIssue(issue: LinearIssue, text: String, onError: (String) -> Unit, onPosted: (String) -> Unit) {
        val params = JSONObject()
            .put("issueId", issue.id)
            .put("body", text.trim())
        issue.workspaceId?.let { params.put("workspaceId", it) }
        client.call("linear.addIssueComment", params, null, onError) { result ->
            if (result.optBoolean("ok")) {
                onPosted(result.text("id") ?: "")
            } else {
                onError(result.text("error") ?: "Couldn't post comment")
            }
        }
    }

    /** Reads workflow states for [issue]'s Linear team. */
    fun loadLinearTeamStates(issue: LinearIssue, onError: (String) -> Unit, onStates: (List<LinearWorkflowState>) -> Unit) {
        val teamId = issue.teamId ?: return onStates(emptyList())
        val params = JSONObject().put("teamId", teamId)
        issue.workspaceId?.let { params.put("workspaceId", it) }
        client.call("linear.teamStates", params, null, onError) { result ->
            val states = result.optJSONArray("items").objects().mapNotNull(LinearWorkflowState::parse)
                .sortedWith(compareBy<LinearWorkflowState> { it.sortOrder }.thenBy { it.position }.thenBy { it.name.lowercase() })
            onStates(states)
        }
    }

    /** Reads labels for one Linear team on Orca's default tracker host (`linear.teamLabels`). */
    fun loadLinearTeamLabels(
        teamId: String,
        workspaceId: String? = null,
        onError: (String) -> Unit,
        onDone: (List<LinearLabel>) -> Unit,
    ) {
        val cleanedTeamId = teamId.trim()
        if (cleanedTeamId.isEmpty()) return onError("Linear team unavailable")
        val params = JSONObject().put("teamId", cleanedTeamId)
        workspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("workspaceId", it) }
        client.call("linear.teamLabels", params, null, onError) { result ->
            val labels = result.optJSONArray("items").objects()
                .mapNotNull(LinearLabel::fromJson)
                .sortedBy { it.name.lowercase(Locale.ROOT) }
            onDone(labels)
        }
    }

    /** Reads members for one Linear team on Orca's default tracker host (`linear.teamMembers`). */
    fun loadLinearTeamMembers(
        teamId: String,
        workspaceId: String? = null,
        onError: (String) -> Unit,
        onDone: (List<LinearMember>) -> Unit,
    ) {
        val cleanedTeamId = teamId.trim()
        if (cleanedTeamId.isEmpty()) return onError("Linear team unavailable")
        val params = JSONObject().put("teamId", cleanedTeamId)
        workspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("workspaceId", it) }
        client.call("linear.teamMembers", params, null, onError) { result ->
            val members = result.optJSONArray("items").objects()
                .mapNotNull(LinearMember::fromJson)
                .sortedBy { it.displayName.lowercase(Locale.ROOT) }
            onDone(members)
        }
    }

    /** Moves a Linear [issue] to a different workflow [state]. */
    fun setLinearIssueState(issue: LinearIssue, state: LinearWorkflowState, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("id", issue.id)
            .put("updates", JSONObject().put("stateId", state.id))
        issue.workspaceId?.let { params.put("workspaceId", it) }
        client.call("linear.updateIssue", params, null, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't update status")
        }
    }

    /** Replaces labels on a Linear [issue] (`linear.updateIssue`). */
    fun setLinearIssueLabels(issue: LinearIssue, labelIds: List<String>, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("id", issue.id)
            .put("updates", JSONObject().put("labelIds", JSONArray(labelIds.distinct())))
        issue.workspaceId?.let { params.put("workspaceId", it) }
        client.call("linear.updateIssue", params, null, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't update labels")
        }
    }

    /** Assigns or unassigns a Linear [issue] (`linear.updateIssue`). */
    fun setLinearIssueAssignee(issue: LinearIssue, assigneeId: String?, onError: (String) -> Unit, onDone: () -> Unit) {
        val cleaned = assigneeId?.trim()?.ifEmpty { null }
        val params = JSONObject()
            .put("id", issue.id)
            .put("updates", JSONObject().put("assigneeId", cleaned ?: JSONObject.NULL))
        issue.workspaceId?.let { params.put("workspaceId", it) }
        client.call("linear.updateIssue", params, null, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't update assignee")
        }
    }

    /** Sets priority (`0..4`) on a Linear [issue] (`linear.updateIssue`). */
    fun setLinearIssuePriority(issue: LinearIssue, priority: Int, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = linearIssuePriorityUpdateParams(issue.id, priority, issue.workspaceId)
            ?: return onError("Invalid priority")
        client.call("linear.updateIssue", params, null, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't update priority")
        }
    }

    /** Lists Linear projects via Orca's default tracker host (`linear.listProjects`). */
    fun loadLinearProjects(
        query: String? = null,
        limit: Int = 20,
        workspaceId: String? = null,
        force: Boolean = false,
        onMeta: ((LinearCollectionMeta) -> Unit)? = null,
        onError: (String) -> Unit,
        onDone: (List<LinearProjectSummary>) -> Unit,
    ) {
        val params = linearListProjectsParams(query = query, limit = limit, workspaceId = workspaceId, force = force)
        client.call("linear.listProjects", params, null, onError) { result ->
            val items = (result.optJSONArray("items") ?: result.optJSONArray("value"))
                .objects()
                .mapNotNull(LinearProjectSummary::parse)
            onMeta?.invoke(parseLinearCollectionMeta(result))
            onDone(items)
        }
    }

    /** Lists issues belonging to one Linear project (`linear.listProjectIssues`). */
    fun loadLinearProjectIssues(
        projectId: String,
        workspaceId: String,
        limit: Int = 30,
        force: Boolean = false,
        onMeta: ((LinearCollectionMeta) -> Unit)? = null,
        onError: (String) -> Unit,
        onDone: (List<LinearIssue>) -> Unit,
    ) {
        val params = linearListProjectIssuesParams(
            projectId = projectId,
            workspaceId = workspaceId,
            limit = limit,
            force = force,
        ) ?: return onError("Linear workspace unavailable")
        client.call("linear.listProjectIssues", params, null, onError) { result ->
            onMeta?.invoke(parseLinearCollectionMeta(result))
            onDone(result.optJSONArray("items").objects().mapNotNull(LinearIssue::parse))
        }
    }

    /** Reads full details for one Linear project (`linear.getProject`). */
    fun loadLinearProject(
        projectId: String,
        workspaceId: String,
        force: Boolean = false,
        onError: (String) -> Unit,
        onDone: (LinearProjectDetail?) -> Unit,
    ) {
        val params = linearGetProjectParams(
            projectId = projectId,
            workspaceId = workspaceId,
            force = force,
        ) ?: return onError("Linear workspace unavailable")
        client.call("linear.getProject", params, null, onError) { result ->
            if (result.has("value") && result.isNull("value")) {
                onDone(null)
            } else {
                onDone(LinearProjectDetail.parse(result))
            }
        }
    }

    /** Lists Linear custom views on [host] (`linear.listCustomViews`). */
    fun listLinearCustomViews(
        host: Host,
        model: String = "issue",
        workspaceId: String? = null,
        limit: Int = 30,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (LinearCustomViewsResult) -> Unit,
    ) {
        val params = JSONObject()
            .put("model", model.trim())
            .put("limit", limit.coerceIn(1, MAX_ROUND95_LIST_LIMIT))
        workspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("workspaceId", it) }
        if (force) params.put("force", true)
        client.call("linear.listCustomViews", params, host.id, onError) { result ->
            onDone(LinearCustomViewsResult.parse(result))
        }
    }

    /** Reads metadata for one Linear custom view on [host] (`linear.getCustomView`). */
    fun getLinearCustomView(
        host: Host,
        viewId: String,
        model: String,
        workspaceId: String,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (LinearCustomViewSummary?) -> Unit,
    ) {
        val cleanViewId = viewId.trim()
        val cleanModel = model.trim()
        val cleanWorkspaceId = workspaceId.trim()
        if (cleanViewId.isEmpty() || cleanModel.isEmpty() || !isConcreteLinearWorkspaceId(cleanWorkspaceId)) {
            return onError("Linear workspace unavailable")
        }
        val params = JSONObject()
            .put("viewId", cleanViewId)
            .put("model", cleanModel)
            .put("workspaceId", cleanWorkspaceId)
        if (force) params.put("force", true)
        client.call("linear.getCustomView", params, host.id, onError) { result ->
            onDone(LinearCustomViewSummary.parseNullable(result))
        }
    }

    /** Lists Linear issues inside custom view [viewId] on [host] (`linear.listCustomViewIssues`). */
    fun listLinearCustomViewIssues(
        host: Host,
        viewId: String,
        workspaceId: String,
        limit: Int = 30,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (List<LinearIssue>, Boolean) -> Unit,
    ) {
        val cleanViewId = viewId.trim()
        val cleanWorkspaceId = workspaceId.trim()
        if (cleanViewId.isEmpty() || !isConcreteLinearWorkspaceId(cleanWorkspaceId)) {
            return onError("Linear workspace unavailable")
        }
        val params = JSONObject()
            .put("viewId", cleanViewId)
            .put("workspaceId", cleanWorkspaceId)
            .put("limit", limit.coerceIn(1, MAX_ROUND95_LIST_LIMIT))
        if (force) params.put("force", true)
        client.call("linear.listCustomViewIssues", params, host.id, onError) { result ->
            onDone(result.optJSONArray("items").objects().mapNotNull(LinearIssue::parse), result.opt("hasMore") == true)
        }
    }

    /** Lists Linear projects inside custom view [viewId] on [host] (`linear.listCustomViewProjects`). */
    fun listLinearCustomViewProjects(
        host: Host,
        viewId: String,
        workspaceId: String,
        limit: Int = 30,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (List<LinearProjectSummary>, Boolean) -> Unit,
    ) {
        val cleanViewId = viewId.trim()
        val cleanWorkspaceId = workspaceId.trim()
        if (cleanViewId.isEmpty() || !isConcreteLinearWorkspaceId(cleanWorkspaceId)) {
            return onError("Linear workspace unavailable")
        }
        val params = JSONObject()
            .put("viewId", cleanViewId)
            .put("workspaceId", cleanWorkspaceId)
            .put("limit", limit.coerceIn(1, MAX_ROUND95_LIST_LIMIT))
        if (force) params.put("force", true)
        client.call("linear.listCustomViewProjects", params, host.id, onError) { result ->
            onDone(
                result.optJSONArray("items").objects().mapNotNull(LinearProjectSummary::parse),
                result.opt("hasMore") == true,
            )
        }
    }

    /** Resolves the Linear issue linked to the given workspace context on [host] (`linear.resolveCurrentIssue`). */
    fun resolveCurrentLinearIssue(
        host: Host,
        worktreeId: String? = null,
        terminalHandle: String? = null,
        cwd: String? = null,
        onError: (String) -> Unit = {},
        onDone: (LinearCurrentIssueLink?) -> Unit,
    ) {
        val params = JSONObject()
        worktreeId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("worktreeId", it) }
        terminalHandle?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("terminalHandle", it) }
        cwd?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("cwd", it) }
        client.call(
            "linear.resolveCurrentIssue",
            params,
            host.id,
            onError = { why ->
                val lower = why.lowercase(Locale.US)
                if (
                    "linear_no_linked_issue" in lower ||
                    "no linked linear issue" in lower ||
                    "not linked to linear" in lower
                ) {
                    onDone(null)
                } else {
                    onError(why)
                }
            },
        ) { result ->
            onDone(LinearCurrentIssueLink.parse(result))
        }
    }

    /** Reads condensed sub-issues, relations, and attachments for [identifier] via Orca's default tracker host (`linear.issueContext`). */
    fun loadLinearIssueContext(
        host: Host,
        identifier: String,
        workspaceId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (LinearIssueContext?) -> Unit,
    ) {
        val cleanIdentifier = identifier.trim()
        if (cleanIdentifier.isEmpty()) return onError("Issue identifier is required")
        val include = JSONObject()
            .put("comments", false)
            .put("children", true)
            .put("attachments", true)
            .put("relations", true)
            .put("activity", false)
        val params = JSONObject()
            .put("input", cleanIdentifier)
            .put("depth", 1)
            .put("include", include)
        workspaceId?.takeIf(::isConcreteLinearWorkspaceId)?.trim()?.let { params.put("workspaceId", it) }
        client.call("linear.issueContext", params, null, onError) { result ->
            onDone(LinearIssueContext.parse(result))
        }
    }

    /** Lists Linear issues via Orca's default tracker host using strict MCP filters (`linear.mcpListIssues`). */
    fun mcpListLinearIssues(
        query: String? = null,
        priority: Int? = null,
        orderBy: String? = null,
        cursor: String? = null,
        workspaceId: String? = null,
        limit: Int = 25,
        onError: (String) -> Unit = {},
        onDone: (LinearMcpListResult) -> Unit,
    ) {
        val params = linearMcpListIssuesParams(
            query = query,
            priority = priority,
            orderBy = orderBy,
            cursor = cursor,
            workspaceId = workspaceId,
            limit = limit,
        )
        client.call("linear.mcpListIssues", params, null, onError) { result ->
            onDone(LinearMcpListResult.parse(result))
        }
    }

    /** Selects the active Linear workspace (or `"all"`) via Orca's default tracker host (`linear.selectWorkspace`). */
    fun selectLinearWorkspace(
        workspaceId: String,
        onError: (String) -> Unit = {},
        onDone: (LinearStatus) -> Unit,
    ) {
        val cleanWorkspaceId = workspaceId.trim()
        if (cleanWorkspaceId.isEmpty()) return onError("Linear workspace unavailable")
        val params = JSONObject().put("workspaceId", cleanWorkspaceId)
        client.call("linear.selectWorkspace", params, null, onError) { result ->
            onDone(LinearStatus.parse(result))
        }
    }

    /** Creates a Linear project via Orca's default tracker host (`linear.createProject`). */
    fun createLinearProject(
        name: String,
        teamIds: List<String>,
        description: String? = null,
        workspaceId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (LinearCreateProjectResult) -> Unit,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return onError("Project name is required")
        val cleanTeamIds = teamIds.map(String::trim).filter(String::isNotEmpty).distinct()
        if (cleanTeamIds.isEmpty()) return onError("At least one team is required")
        val params = JSONObject()
            .put("name", cleanName)
            .put("teamIds", JSONArray(cleanTeamIds))
        description?.trim()?.ifEmpty { null }?.let { params.put("description", it) }
        workspaceId?.takeIf(::isConcreteLinearWorkspaceId)?.trim()?.let { params.put("workspaceId", it) }
        client.call("linear.createProject", params, null, onError) { result ->
            onDone(LinearCreateProjectResult.parse(result))
        }
    }

    /** Searches Linear issues across workspaces using the agent search endpoint on [host] (`linear.agentSearchIssues`). */
    fun agentSearchLinearIssues(
        host: Host,
        query: String,
        workspaceId: String? = null,
        limit: Int = 20,
        onError: (String) -> Unit = {},
        onDone: (LinearAgentSearchResult) -> Unit,
    ) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return onError("Missing query")
        val params = JSONObject()
            .put("query", cleanQuery)
            .put("limit", limit.coerceIn(1, MAX_ROUND95_LIST_LIMIT))
        workspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("workspaceId", it) }
        client.call("linear.agentSearchIssues", params, host.id, onError) { result ->
            onDone(LinearAgentSearchResult.parse(result))
        }
    }

    /** Resolves the GitHub `owner/repo` slug for [repoId] on [host] without waking WSL (`github.repoSlug`). */
    fun loadGitHubRepoSlug(
        host: Host,
        repoId: String,
        onError: (String) -> Unit = {},
        onDone: (GitHubOwnerRepo?) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        client.call("github.repoSlug", JSONObject().put("repo", cleanRepoId), host.id, onError) { result ->
            onDone(GitHubOwnerRepo.parse(result))
        }
    }

    /** Resolves the GitHub issue source repository for [repoId] on [host] (`github.repoIssueSource`). */
    fun loadGitHubIssueSource(
        host: Host,
        repoId: String,
        preference: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubOwnerRepo?) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        val params = JSONObject().put("repo", cleanRepoId)
        preference?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("preference", it) }
        client.call("github.repoIssueSource", params, host.id, onError) { result ->
            onDone(GitHubOwnerRepo.parse(result))
        }
    }

    /** Reads a compact GitHub issue or pull request summary on [host] (`github.workItem`). */
    fun loadGitHubWorkItem(
        host: Host,
        repoId: String,
        number: Int,
        type: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubWorkItemBrief?) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        if (number <= 0) return onError("Invalid item number")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("number", number)
        type?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("type", it) }
        client.call("github.workItem", params, host.id, onError) { result ->
            onDone(GitHubWorkItemBrief.parse(result))
        }
    }

    /** Reads a compact GitHub issue or pull request by explicit owner/repo on [host] (`github.workItemByOwnerRepo`). */
    fun loadGitHubWorkItemByOwnerRepo(
        host: Host,
        repoId: String,
        owner: String,
        ownerRepo: String,
        number: Int,
        type: String,
        hostName: String? = null,
        preview: Boolean = true,
        onError: (String) -> Unit = {},
        onDone: (GitHubWorkItemBrief?) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        val cleanOwner = owner.trim()
        val cleanOwnerRepo = ownerRepo.trim()
        val cleanType = type.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        if (cleanOwner.isEmpty() || cleanOwnerRepo.isEmpty()) return onError("Missing owner or repo")
        if (cleanType.isEmpty()) return onError("Missing item type")
        if (number <= 0) return onError("Invalid item number")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("owner", cleanOwner)
            .put("ownerRepo", cleanOwnerRepo)
            .put("number", number)
            .put("type", cleanType)
            .put("preview", preview)
        hostName?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("host", it) }
        client.call("github.workItemByOwnerRepo", params, host.id, onError) { result ->
            onDone(GitHubWorkItemBrief.parse(result))
        }
    }

    /** Reads before/after file contents for one changed PR file on [host] (`github.prFileContents`). */
    fun loadPrFileContents(
        host: Host,
        repoId: String,
        prNumber: Int,
        path: String,
        oldPath: String? = null,
        status: String,
        headSha: String,
        baseSha: String,
        prRepo: GitHubOwnerRepo? = null,
        onError: (String) -> Unit = {},
        onDone: (PrFileContentsResult?) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        if (prNumber <= 0) return onError("Invalid pull request number")
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return onError("Missing file path")
        val cleanStatus = status.trim().lowercase(Locale.US)
        if (cleanStatus !in PR_FILE_STATUSES) return onError("Invalid file status")
        val cleanHeadSha = headSha.trim()
        if (cleanHeadSha.isEmpty()) return onError("Missing head SHA")
        val cleanBaseSha = baseSha.trim()
        if (cleanBaseSha.isEmpty()) return onError("Missing base SHA")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("prNumber", prNumber)
            .put("path", cleanPath)
            .put("status", cleanStatus)
            .put("headSha", cleanHeadSha)
            .put("baseSha", cleanBaseSha)
        oldPath?.trim()?.ifEmpty { null }?.let { params.put("oldPath", it) }
        prRepo?.let { params.put("prRepo", it.toJson()) }
        client.call("github.prFileContents", params, host.id, onError) { result ->
            onDone(PrFileContentsResult.parse(result))
        }
    }

    /** Marks or unmarks a PR file as viewed on [host] (`github.setPRFileViewed`). */
    fun setPrFileViewed(
        host: Host,
        repoId: String,
        pullRequestId: String,
        path: String,
        viewed: Boolean,
        prRepo: GitHubOwnerRepo? = null,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        val cleanPrId = pullRequestId.trim()
        if (cleanPrId.isEmpty()) return onError("Missing pull request ID")
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return onError("Missing file path")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("pullRequestId", cleanPrId)
            .put("path", cleanPath)
            .put("viewed", viewed)
        prRepo?.let { params.put("prRepo", it.toJson()) }
        client.call("github.setPRFileViewed", params, host.id, onError) { result ->
            val ok = result.optBoolean("value", false)
            if (ok) onDone(viewed) else onError("Couldn't update viewed state")
        }
    }

    /** Updates a pull request's title and/or body on [host] (`github.updatePR`). */
    fun updateGitHubPr(
        host: Host,
        repoId: String,
        prNumber: Int,
        title: String? = null,
        body: String? = null,
        prRepo: GitHubOwnerRepo? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubPrMutationResult) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        if (prNumber <= 0) return onError("Invalid pull request number")
        val updates = JSONObject()
        title?.trim()?.ifEmpty { null }?.let { updates.put("title", it) }
        if (body != null) updates.put("body", body)
        if (updates.length() == 0) return onError("No updates provided")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("prNumber", prNumber)
            .put("updates", updates)
        prRepo?.let { params.put("prRepo", it.toJson()) }
        client.call("github.updatePR", params, host.id, onError) { result ->
            onDone(GitHubPrMutationResult.parse(result))
        }
    }

    /** Adds an inline review comment on a pull request on [host] (`github.addPRReviewComment`). */
    fun addGitHubPrReviewComment(
        host: Host,
        repoId: String,
        prNumber: Int,
        commitId: String,
        path: String,
        line: Int,
        body: String,
        startLine: Int? = null,
        prRepo: GitHubOwnerRepo? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubPrReviewCommentResult) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        if (prNumber <= 0) return onError("Invalid pull request number")
        val cleanCommitId = commitId.trim()
        if (cleanCommitId.isEmpty()) return onError("Missing PR head SHA")
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return onError("File path required")
        if (line <= 0) return onError("Invalid line number")
        if (startLine != null && startLine <= 0) return onError("Invalid start line")
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return onError("Comment body required")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("prNumber", prNumber)
            .put("commitId", cleanCommitId)
            .put("path", cleanPath)
            .put("line", line)
            .put("body", cleanBody)
            .apply {
                if (startLine != null) put("startLine", startLine)
                prRepo?.let { put("prRepo", it.toJson()) }
            }
        client.call("github.addPRReviewComment", params, host.id, onError) { result ->
            onDone(GitHubPrReviewCommentResult.parse(result))
        }
    }

    /** Lists accessible GitHub Projects via the paired desktop (`github.project.listAccessible`). */
    fun listAccessibleGitHubProjects(
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectsResult) -> Unit,
    ) {
        val params = JSONObject()
        hostName?.trim()?.ifEmpty { null }?.let { params.put("host", it) }
        client.call("github.project.listAccessible", params, null, onError) { result ->
            onDone(GitHubProjectsResult.parse(result))
        }
    }

    /** Lists views for a GitHub Project via the paired desktop (`github.project.listViews`). */
    fun listGitHubProjectViews(
        owner: String,
        ownerType: String,
        projectNumber: Int,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectViewsResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        if (cleanOwner.isEmpty()) return onError("Missing owner")
        val cleanOwnerType = ownerType.trim().lowercase(Locale.US)
        if (cleanOwnerType !in GITHUB_PROJECT_OWNER_TYPES) return onError("Invalid owner type")
        if (projectNumber <= 0) return onError("Invalid project number")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("ownerType", cleanOwnerType)
            .put("projectNumber", projectNumber)
        hostName?.trim()?.ifEmpty { null }?.let { params.put("host", it) }
        client.call("github.project.listViews", params, null, onError) { result ->
            onDone(GitHubProjectViewsResult.parse(result))
        }
    }

    /** Reads compact table rows for a GitHub Project view via the paired desktop (`github.project.viewTable`). */
    fun loadGitHubProjectViewTable(
        owner: String,
        ownerType: String,
        projectNumber: Int,
        hostName: String? = null,
        viewId: String? = null,
        viewNumber: Int? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectTableResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        if (cleanOwner.isEmpty()) return onError("Missing owner")
        val cleanOwnerType = ownerType.trim().lowercase(Locale.US)
        if (cleanOwnerType !in GITHUB_PROJECT_OWNER_TYPES) return onError("Invalid owner type")
        if (projectNumber <= 0) return onError("Invalid project number")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("ownerType", cleanOwnerType)
            .put("projectNumber", projectNumber)
        hostName?.trim()?.ifEmpty { null }?.let { params.put("host", it) }
        viewId?.trim()?.ifEmpty { null }?.let { params.put("viewId", it) }
        viewNumber?.takeIf { it > 0 }?.let { params.put("viewNumber", it) }
        client.call("github.project.viewTable", params, null, onError) { result ->
            onDone(GitHubProjectTableResult.parse(result))
        }
    }

    /** Reads one GitHub Project work item's details via the paired desktop (`github.project.workItemDetailsBySlug`). */
    fun loadGitHubProjectWorkItemDetails(
        owner: String,
        repo: String,
        number: Int,
        type: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectWorkItemDetailResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        if (number <= 0) return onError("Invalid item number")
        val cleanType = type.trim().lowercase(Locale.US)
        if (cleanType !in GITHUB_PROJECT_WORK_ITEM_TYPES) return onError("Invalid item type")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .put("number", number)
            .put("type", cleanType)
        hostName?.trim()?.ifEmpty { null }?.let { params.put("host", it) }
        client.call("github.project.workItemDetailsBySlug", params, null, onError) { result ->
            onDone(GitHubProjectWorkItemDetailResult.parse(result))
        }
    }

    /** Resolves a GitHub Project URL or shorthand reference via the paired desktop (`github.project.resolveRef`). */
    fun resolveGitHubProjectRef(
        input: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectRefResult) -> Unit,
    ) {
        val cleanInput = input.trim()
        if (cleanInput.isEmpty()) return onError("Missing project reference")
        val params = JSONObject().put("input", cleanInput).apply {
            hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
        }
        client.call("github.project.resolveRef", params, null, onError) { result ->
            onDone(GitHubProjectRefResult.parse(result))
        }
    }

    /** Lists repository labels for a GitHub Project item via the paired desktop (`github.project.listLabelsBySlug`). */
    fun listGitHubProjectLabels(
        owner: String,
        repo: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubSlugLabelsResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.listLabelsBySlug", params, null, onError) { result ->
            onDone(GitHubSlugLabelsResult.parse(result))
        }
    }

    /** Lists assignable users for a GitHub Project repo via the paired desktop (`github.project.listAssignableUsersBySlug`). */
    fun listGitHubProjectAssignees(
        owner: String,
        repo: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubAssignableUsersResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.listAssignableUsersBySlug", params, null, onError) { result ->
            onDone(GitHubAssignableUsersResult.parse(result))
        }
    }

    /** Updates one field value on a GitHub Project item via the paired desktop (`github.project.updateItemField`). */
    fun updateGitHubProjectItemField(
        projectId: String,
        itemId: String,
        fieldId: String,
        valueKind: String,
        value: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectMutationResult) -> Unit,
    ) {
        val params = try {
            projectItemFieldUpdateParams(
                projectId = projectId,
                itemId = itemId,
                fieldId = fieldId,
                valueKind = valueKind,
                value = value,
                hostName = hostName,
            )
        } catch (e: IllegalArgumentException) {
            return onError(e.message ?: "Invalid project field update")
        }
        client.call("github.project.updateItemField", params, null, onError) { result ->
            onDone(GitHubProjectMutationResult.parse(result))
        }
    }

    /** Clears one field value on a GitHub Project item via the paired desktop (`github.project.clearItemField`). */
    fun clearGitHubProjectItemField(
        projectId: String,
        itemId: String,
        fieldId: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectMutationResult) -> Unit,
    ) {
        val cleanProjectId = projectId.trim()
        val cleanItemId = itemId.trim()
        val cleanFieldId = fieldId.trim()
        if (cleanProjectId.isEmpty() || cleanItemId.isEmpty() || cleanFieldId.isEmpty()) {
            return onError("Missing project, item, or field id")
        }
        val params = JSONObject()
            .put("projectId", cleanProjectId)
            .put("itemId", cleanItemId)
            .put("fieldId", cleanFieldId)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.clearItemField", params, null, onError) { result ->
            onDone(GitHubProjectMutationResult.parse(result))
        }
    }

    /** Updates a GitHub issue referenced by slug via the paired desktop (`github.project.updateIssueBySlug`). */
    fun updateGitHubProjectIssue(
        owner: String,
        repo: String,
        number: Int,
        state: String? = null,
        addLabels: List<String>? = null,
        removeLabels: List<String>? = null,
        addAssignees: List<String>? = null,
        removeAssignees: List<String>? = null,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectMutationResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        if (number <= 0) return onError("Invalid item number")
        val updates = JSONObject()
        state?.trim()?.lowercase(Locale.US)?.ifEmpty { null }?.let { cleanState ->
            if (cleanState !in GITHUB_PROJECT_ITEM_STATES) return onError("Invalid state")
            updates.put("state", cleanState)
        }
        cleanStringList(addLabels).takeIf { it.isNotEmpty() }?.let { updates.put("addLabels", JSONArray(it)) }
        cleanStringList(removeLabels).takeIf { it.isNotEmpty() }?.let { updates.put("removeLabels", JSONArray(it)) }
        cleanStringList(addAssignees).takeIf { it.isNotEmpty() }?.let { updates.put("addAssignees", JSONArray(it)) }
        cleanStringList(removeAssignees).takeIf { it.isNotEmpty() }?.let { updates.put("removeAssignees", JSONArray(it)) }
        if (updates.length() == 0) return onError("No updates provided")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .put("number", number)
            .put("updates", updates)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.updateIssueBySlug", params, null, onError) { result ->
            val parsed = GitHubProjectMutationResult.parse(result)
            if (parsed.ok) invalidateAllWorkItemCounts()
            onDone(parsed)
        }
    }

    /** Posts a comment on a GitHub issue referenced by slug via the paired desktop (`github.project.addIssueCommentBySlug`). */
    fun addGitHubProjectIssueComment(
        owner: String,
        repo: String,
        number: Int,
        body: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectCommentResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        if (number <= 0) return onError("Invalid item number")
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return onError("Comment body required")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .put("number", number)
            .put("body", cleanBody)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.addIssueCommentBySlug", params, null, onError) { result ->
            onDone(GitHubProjectCommentResult.parse(result))
        }
    }

    /** Updates a GitHub pull request referenced by slug via the paired desktop (`github.project.updatePullRequestBySlug`). */
    fun updateGitHubProjectPr(
        owner: String,
        repo: String,
        number: Int,
        state: String? = null,
        title: String? = null,
        body: String? = null,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectMutationResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        if (number <= 0) return onError("Invalid item number")
        val updates = JSONObject()
        state?.trim()?.lowercase(Locale.US)?.ifEmpty { null }?.let { cleanState ->
            if (cleanState !in GITHUB_PROJECT_ITEM_STATES) return onError("Invalid state")
            updates.put("state", cleanState)
        }
        title?.trim()?.ifEmpty { null }?.let { updates.put("title", it) }
        body?.trim()?.ifEmpty { null }?.let { updates.put("body", it) }
        if (updates.length() == 0) return onError("No updates provided")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .put("number", number)
            .put("updates", updates)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.updatePullRequestBySlug", params, null, onError) { result ->
            val parsed = GitHubProjectMutationResult.parse(result)
            if (parsed.ok) invalidateAllWorkItemCounts()
            onDone(parsed)
        }
    }

    /** Lists GitHub issue types for a repository slug via the paired desktop (`github.project.listIssueTypesBySlug`). */
    fun listGitHubIssueTypes(
        owner: String,
        repo: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubIssueTypesResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.listIssueTypesBySlug", params, null, onError) { result ->
            onDone(GitHubIssueTypesResult.parse(result))
        }
    }

    /** Sets or clears a GitHub issue's type by slug via the paired desktop (`github.project.updateIssueTypeBySlug`). */
    fun updateGitHubIssueType(
        owner: String,
        repo: String,
        number: Int,
        issueTypeId: String?,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectMutationResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        if (number <= 0) return onError("Invalid item number")
        val cleanIssueTypeId = issueTypeId?.trim()?.ifEmpty { null }
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .put("number", number)
            .put("issueTypeId", cleanIssueTypeId ?: JSONObject.NULL)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.updateIssueTypeBySlug", params, null, onError) { result ->
            onDone(GitHubProjectMutationResult.parse(result))
        }
    }

    /** Edits an existing GitHub issue comment by slug via the paired desktop (`github.project.updateIssueCommentBySlug`). */
    fun updateGitHubProjectComment(
        owner: String,
        repo: String,
        commentId: Long,
        body: String,
        hostName: String? = null,
        onError: (String) -> Unit = {},
        onDone: (GitHubProjectMutationResult) -> Unit,
    ) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim()
        if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) return onError("Missing owner or repo")
        if (commentId <= 0L) return onError("Invalid comment")
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return onError("Comment body required")
        val params = JSONObject()
            .put("owner", cleanOwner)
            .put("repo", cleanRepo)
            .put("commentId", commentId)
            .put("body", cleanBody)
            .apply {
                hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
            }
        client.call("github.project.updateIssueCommentBySlug", params, null, onError) { result ->
            onDone(GitHubProjectMutationResult.parse(result))
        }
    }

    private fun GitHubOwnerRepo.toJson(): JSONObject = JSONObject()
        .put("owner", owner.trim())
        .put("repo", repo.trim())
        .also { obj -> host?.trim()?.ifEmpty { null }?.let { obj.put("host", it) } }

    /** Posts a comment on a linked GitHub issue in [project]. */
    fun commentOnIssue(project: Project, number: Int, text: String, onError: (String) -> Unit, onPosted: (PrComment?) -> Unit) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("number", number)
            .put("body", text.trim())
            .put("type", "issue")
        client.call("github.addIssueComment", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) {
                onPosted(result.optJSONObject("comment")?.let(PrComment::parse))
            } else {
                onError(result.text("error") ?: "Couldn't post comment")
            }
        }
    }

    /** Applies [updates] to a GitHub issue via `github.updateIssue`. */
    private fun updateIssue(project: Project, number: Int, updates: JSONObject, onError: (String) -> Unit, onDone: () -> Unit) {
        val repoId = project.repoId ?: return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repoId)
            .put("number", number)
            .put("updates", updates)
        client.call("github.updateIssue", params, project.host.id, onError) { result ->
            if (result.optBoolean("ok")) onDone() else onError(result.text("error") ?: "Couldn't update issue")
        }
    }

    /** Closes or reopens a linked GitHub issue in [project]. */
    fun setIssueState(project: Project, number: Int, state: String, onError: (String) -> Unit, onDone: () -> Unit) =
        updateIssue(project, number, JSONObject().put("state", state), onError) {
            project.repoId?.let { invalidateWorkItemCounts(project.host.id, it) }
            onDone()
        }

    /** Renames a GitHub issue in [project]. */
    fun updateIssueTitle(project: Project, number: Int, title: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return onError("Title is empty")
        updateIssue(project, number, JSONObject().put("title", cleaned), onError, onDone)
    }

    /** Adds or removes one [label] on a GitHub issue in [project]. */
    fun setIssueLabel(project: Project, number: Int, label: String, add: Boolean, onError: (String) -> Unit, onDone: () -> Unit) =
        updateIssue(project, number, JSONObject().put(if (add) "addLabels" else "removeLabels", JSONArray().put(label)), onError, onDone)

    /** Adds or removes one assignee [login] on a GitHub issue in [project]. */
    fun setIssueAssignee(project: Project, number: Int, login: String, add: Boolean, onError: (String) -> Unit, onDone: () -> Unit) =
        updateIssue(project, number, JSONObject().put(if (add) "addAssignees" else "removeAssignees", JSONArray().put(login)), onError, onDone)

    /** Pins or unpins an existing workspace in Orca and updates the watch's project order. */
    fun setWorkspacePinned(project: Project, pinned: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("isPinned", pinned)
        client.call("worktree.set", params, project.host.id, onError) {
            projects = projects?.map {
                if (it.host.id == project.host.id && it.id == project.id) it.copy(pinned = pinned) else it
            }?.sortedWith(compareByDescending<Project> { it.pinned }.thenByDescending { it.lastActivityAt }.thenBy { it.name.lowercase() })
            onChange()
            onDone()
        }
    }

    /** Sets or clears a workspace note (`comment`) in Orca. */
    fun setWorkspaceNote(project: Project, note: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val cleaned = note.trim()
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("comment", cleaned)
        client.call("worktree.set", params, project.host.id, onError) {
            val stored = cleaned.ifEmpty { null }
            projects = projects?.map {
                if (it.host.id == project.host.id && it.id == project.id) it.copy(note = stored) else it
            }
            onChange()
            onDone()
        }
    }

    /** Sleeps a workspace's running agents and terminals without losing branch or edits. */
    fun sleepWorkspace(project: Project, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("markChatsAsleep", true)
        client.call("worktree.sleep", params, project.host.id, onError) {
            loadCoders()
            onDone()
        }
    }

    /** Checks whether [project] has local ignored/untracked files at risk before archiving. */
    fun loadAtRiskLocalFiles(project: Project, onResult: (AtRiskLocalFiles?) -> Unit) {
        val params = JSONObject().put("worktree", "id:${project.id}")
        client.call(
            "git.atRiskLocalFiles",
            params,
            project.host.id,
            onError = { why ->
                val lower = why.lowercase()
                if ("update orca" in lower || "method_not_found" in lower) {
                    onResult(null)
                } else {
                    onResult(AtRiskLocalFiles(0, emptyList(), complete = false))
                }
            },
        ) { result ->
            onResult(AtRiskLocalFiles.parse(result))
        }
    }

    /** Archives a non-main Git worktree in Orca via mobile-allowed `worktree.set`. */
    fun archiveWorkspace(project: Project, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("isArchived", true)
        client.call("worktree.set", params, project.host.id, onError) {
            projects = projects?.filterNot { it.host.id == project.host.id && it.id == project.id }
            loadCoders()
            onDone()
        }
    }

    /** Activates a managed workspace on [host] (`worktree.activate`). */
    fun activateWorktree(
        host: Host,
        worktreeId: String,
        notifyClients: Boolean = true,
        onError: (String) -> Unit,
        onDone: (WorktreeActivationResult) -> Unit,
    ) {
        val trimmed = worktreeId.trim()
        if (trimmed.isEmpty()) return onError("Workspace unavailable")
        val selector = if (trimmed.startsWith("id:")) trimmed else "id:$trimmed"
        val params = JSONObject()
            .put("worktree", selector)
            .put("notifyClients", notifyClients)
        client.call("worktree.activate", params, host.id, onError) { result ->
            val parsed = WorktreeActivationResult.parse(result)
            if (parsed != null) onDone(parsed) else onError("Couldn't read workspace activation result")
        }
    }

    /** Answers a worker's permission prompt directly (e.g., from a watch notification action). */
    fun answerWorker(bot: Bot, dispatchId: String, approvalId: String, allow: Boolean, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = JSONObject()
            .put("dispatch", dispatchId)
            .put("prompt", approvalId)
            .put("decision", if (allow) "allow" else "deny")
        if (!allow) params.put("reason", "Denied by the owner.")
        client.call("orchestration.approvalAnswer", params, bot.host.id, onError) { onDone() }
    }

    /** Reads auto-close state for an orchestrated worker (`orchestration.workerAutoClose`). */
    fun getWorkerAutoClose(
        host: Host,
        paneKey: String? = null,
        sessionId: String? = null,
        terminal: String? = null,
        onError: (String) -> Unit,
        onDone: (WorkerAutoCloseState?) -> Unit,
    ) {
        if (WORKER_KEEP_OPEN !in host.capabilities) return onDone(null)
        val params = workerSubjectParams(paneKey, sessionId, terminal) ?: return onError("Worker unavailable")
        client.call("orchestration.workerAutoClose", params, host.id, onError) { result ->
            onDone(WorkerAutoCloseState.parse(result))
        }
    }

    /** Sets whether an orchestrated worker stays open instead of auto-closing (`orchestration.workerKeepOpen`). */
    fun setWorkerKeepOpen(
        host: Host,
        keep: Boolean,
        paneKey: String? = null,
        sessionId: String? = null,
        terminal: String? = null,
        onError: (String) -> Unit,
        onDone: (WorkerAutoCloseState?) -> Unit,
    ) {
        if (WORKER_KEEP_OPEN !in host.capabilities) {
            return onError("Auto-close controls unavailable on this computer")
        }
        val params = workerSubjectParams(paneKey, sessionId, terminal) ?: return onError("Worker unavailable")
        params.put("keep", keep)
        client.call("orchestration.workerKeepOpen", params, host.id, onError) { result ->
            onDone(WorkerAutoCloseState.parse(result))
        }
    }

    /** Opens (resuming if closed) an orchestration party by mailbox [address] on [host] (`orchestration.partyOpen`). */
    fun openOrchestrationParty(
        host: Host,
        address: String,
        onError: (String) -> Unit = {},
        onDone: (OrchestrationPartyOpenResult) -> Unit,
    ) {
        val cleanAddress = address.trim()
        if (cleanAddress.isEmpty()) return onError("Missing address")
        val params = JSONObject().put("address", cleanAddress)
        client.call("orchestration.partyOpen", params, host.id, onError) { result ->
            onDone(OrchestrationPartyOpenResult.parse(result))
        }
    }

    private fun workerSubjectParams(paneKey: String?, sessionId: String?, terminal: String?): JSONObject? {
        val cleanPaneKey = paneKey?.trim()?.ifEmpty { null }
        val cleanSessionId = sessionId?.trim()?.ifEmpty { null }
        val cleanTerminal = terminal?.trim()?.ifEmpty { null }
        if (cleanPaneKey == null && cleanSessionId == null && cleanTerminal == null) return null
        val params = JSONObject()
        cleanPaneKey?.let { params.put("paneKey", it) }
        cleanSessionId?.let { params.put("sessionId", it) }
        cleanTerminal?.let { params.put("terminal", it) }
        return params
    }

    /** Agents in projects that belong to no bot, the ones that need someone first. Null until read. */
    var coders: List<Coder>? = null
        private set

    /** Open workspaces where a new coding agent can be started, newest active first. Null until read. */
    var projects: List<Project>? = null
        private set

    /** Git repositories where a new worktree + coding agent can be created. Null until read. */
    var repos: List<Project>? = null
        private set

    /** Chat-backed coding agents waiting for the owner (terminal panes are read-only on the watch). */
    val waitingCoders: List<Coder> get() = coders.orEmpty().filter { it.needsYou && !it.isTerminal }

    /** Computers whose agents could not be read. */
    var coderProblems: List<String> = emptyList()
        private set

    /** Reads every computer's agent chats and projects again without touching [refresh]'s state. */
    fun loadCoders(includeRestartResumable: Boolean = true, onDone: (() -> Unit)? = null) {
        val targets = hosts.values.toList()
        if (targets.isEmpty()) {
            onDone?.invoke()
            return
        }
        var remaining = targets.size
        targets.forEach { host ->
            readCoders(host, inRefresh = false) {
                if (--remaining == 0) {
                    onChange()
                    onDone?.invoke()
                }
            }
            if (includeRestartResumable) readRestartResumable(host)
        }
    }

    /** Reads restart-resumable agent sessions from all connected hosts advertising [RESTART_RESUME]. */
    fun loadRestartResumable(onError: ((String) -> Unit)? = null, onDone: () -> Unit = {}) {
        val eligible = hosts.values.ifEmpty { states.values.map { it.bot.host }.distinctBy { it.id } }.filter(::canRestartResume)
        if (eligible.isEmpty()) return onDone()
        var left = eligible.size
        var firstError: String? = null
        eligible.forEach { host ->
            readRestartResumable(
                host,
                onError = { why -> if (firstError == null) firstError = why },
            ) {
                left--
                if (left == 0) {
                    firstError?.let { onError?.invoke(it) }
                    onDone()
                }
            }
        }
    }

    fun canRestartResume(host: Host): Boolean = RESTART_RESUME in host.capabilities

    fun canReadUpdater(host: Host): Boolean = UPDATER_MOBILE in host.capabilities

    fun canControlUpdater(host: Host): Boolean = UPDATER_MOBILE in host.capabilities && UPDATER_REMOTE_CONTROL in host.capabilities

    /** Checks for a newer Orca version on [host] (`updater.check`). */
    fun checkForUpdates(
        host: Host,
        onError: (String) -> Unit,
        onStatus: (HostUpdateStatus?) -> Unit,
    ) {
        if (!canControlUpdater(host)) return onError("Update checks unavailable on this computer")
        client.call("updater.check", JSONObject(), host.id, onError) { result ->
            onStatus(HostUpdateStatus.parse(result))
        }
    }

    /** Downloads a ready Orca update on [host] without restarting (`updater.download`). */
    fun downloadUpdate(
        host: Host,
        onError: (String) -> Unit,
        onStatus: (HostUpdateStatus?) -> Unit,
    ) {
        if (!canControlUpdater(host)) return onError("Update downloads unavailable on this computer")
        client.call("updater.download", null, host.id, onError) { result ->
            onStatus(HostUpdateStatus.parse(result))
        }
    }

    /** Installs a downloaded Orca update on [host], restarting the host (`updater.install`). */
    fun installUpdate(
        host: Host,
        expectedVersion: String? = null,
        onError: (String) -> Unit,
        onDone: (UpdateInstallResult) -> Unit,
    ) {
        if (!canControlUpdater(host)) return onError("Update installs unavailable on this computer")
        val params = JSONObject()
        val version = expectedVersion?.trim()?.takeIf { it.isNotEmpty() }
        if (version != null && UPDATER_PINNED_VERSION in host.capabilities) {
            if (version.length > 128) return onError("Invalid update version")
            params.put("expectedVersion", version)
        }
        client.call("updater.install", params, host.id, onError) { result ->
            val parsed = UpdateInstallResult.parse(result)
            if (parsed != null) onDone(parsed) else onError("Couldn't read update install result")
        }
    }

    /** Reads memory and CPU figures for the paired Mac (`paired-desktop`). */
    fun loadHostMemory(
        includeAgents: Boolean = true,
        onError: (String) -> Unit,
        onMemory: (HostMemorySnapshot?) -> Unit,
    ) {
        val params = JSONObject().put("includeAgents", includeAgents)
        client.call("diagnostics.memory", params, null, onError) { result ->
            onMemory(HostMemorySnapshot.parse(result))
        }
    }

    /**
     * Reads cached account & rate-limit status on the paired Mac.
     * Set [refreshStaleUsage] for bounded background refresh, or [refreshUsage] with an optional
     * [refreshProvider] for an explicit refresh.
     */
    fun loadAccountsList(
        refreshStaleUsage: Boolean = false,
        refreshUsage: Boolean = false,
        refreshProvider: String? = null,
        onError: (String) -> Unit,
        onAccounts: (AccountsOverview) -> Unit,
    ) {
        val params = JSONObject().put("refreshUsage", refreshUsage)
        if (refreshStaleUsage) params.put("refreshStaleUsage", true)
        refreshProvider?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("refreshProvider", it) }
        client.call("accounts.list", params, null, onError) { result ->
            onAccounts(AccountsOverview.parse(result))
        }
    }

    /** Switches the active Claude account on the paired Mac (`runningSessions` defaults to `"keep"`). */
    fun selectClaudeAccount(
        accountId: String?,
        runtime: String = "host",
        wslDistro: String? = null,
        runningSessions: String = "keep",
        onError: (String) -> Unit,
        onResult: (ClaudeSwitchMove?) -> Unit,
    ) {
        if (runtime == "wsl" && accountId == null) {
            return onError("Switching WSL back to System default isn't supported yet")
        }
        val params = JSONObject()
            .put("accountId", accountId ?: JSONObject.NULL)
            .put("runningSessions", runningSessions)
        client.call("accounts.selectClaude", params, null, onError) { result ->
            onResult(ClaudeSwitchMove.parse(result))
        }
    }

    /**
     * Switches the active Codex account on the paired Mac.
     * WSL `System default` (`accountId == null`) uses `accounts.selectCodexForTarget` so older hosts never clear the host slot.
     */
    fun selectCodexAccount(
        accountId: String?,
        runtime: String = "host",
        wslDistro: String? = null,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        if (runtime == "wsl" && accountId == null) {
            val target = JSONObject()
                .put("runtime", "wsl")
                .put("wslDistro", wslDistro?.trim()?.ifEmpty { null } ?: JSONObject.NULL)
            val params = JSONObject()
                .put("accountId", JSONObject.NULL)
                .put("target", target)
            client.call("accounts.selectCodexForTarget", params, null, onError) { onDone() }
        } else {
            val params = JSONObject().put("accountId", accountId ?: JSONObject.NULL)
            client.call("accounts.selectCodex", params, null, onError) { onDone() }
        }
    }

    /** Renames (or clears the custom name of) a saved Claude account on the paired Mac (`accounts.renameClaude`). */
    fun renameClaudeAccount(accountId: String, displayName: String?, onError: (String) -> Unit, onDone: () -> Unit) {
        renameAccount("accounts.renameClaude", accountId, displayName, onError, onDone)
    }

    /** Renames (or clears the custom name of) a saved Codex account on the paired Mac (`accounts.renameCodex`). */
    fun renameCodexAccount(accountId: String, displayName: String?, onError: (String) -> Unit, onDone: () -> Unit) {
        renameAccount("accounts.renameCodex", accountId, displayName, onError, onDone)
    }

    /** Selects the active managed data account (`opencode` or `devin`) on the paired desktop (`accounts.selectData`). */
    fun selectDataAccount(
        provider: String,
        accountId: String?,
        onError: (String) -> Unit = {},
        onDone: (String?) -> Unit,
    ) {
        val cleanProvider = provider.trim().lowercase(Locale.US)
        if (cleanProvider !in MANAGED_DATA_ACCOUNT_PROVIDERS) return onError("Invalid account provider")
        val cleanAccountId = if (accountId == null) {
            null
        } else {
            val trimmed = accountId.trim()
            if (!UUID_PATTERN.matches(trimmed)) return onError("Invalid account ID")
            trimmed
        }
        val params = JSONObject()
            .put("provider", cleanProvider)
            .put("accountId", cleanAccountId ?: JSONObject.NULL)
        client.call("accounts.selectData", params, null, onError) { result ->
            val activeAccountId = (result.opt("activeAccountId") as? String)?.trim()?.ifEmpty { null }
            onDone(activeAccountId)
        }
    }

    private fun renameAccount(
        method: String,
        accountId: String,
        displayName: String?,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val cleanedId = accountId.trim()
        if (cleanedId.isEmpty()) return onError("Account unavailable")
        val cleanedName = displayName?.trim()?.ifEmpty { null }
        if (cleanedName != null && cleanedName.length > 120) {
            return onError("Name must be 120 characters or fewer")
        }
        val params = JSONObject()
            .put("accountId", cleanedId)
            .put("displayName", cleanedName ?: JSONObject.NULL)
        client.call(method, params, null, onError) { onDone() }
    }

    /** Reads lifetime agent/PR summary figures for the paired Mac (`paired-desktop`). */
    fun loadStatsSummary(
        onError: (String) -> Unit,
        onStats: (HostStatsSummary?) -> Unit,
    ) {
        client.call("stats.summary", null, null, onError) { result ->
            onStats(HostStatsSummary.parse(result))
        }
    }

    /** Reads read-only Orca update status for [host] (requires `updater.mobile.v1`). */
    fun canCheckCliUpdates(host: Host): Boolean = CLI_UPDATE_MOBILE in host.capabilities

    /** Checks available coding-agent CLI updates on [host] (`agentCliUpdate.check`). */
    fun loadCliUpdates(
        host: Host,
        onError: (String) -> Unit,
        onResult: (CliUpdateResult) -> Unit,
    ) {
        if (!canCheckCliUpdates(host)) return onError("CLI updates unavailable on this computer")
        client.call("agentCliUpdate.check", JSONObject(), host.id, onError) { result ->
            onResult(CliUpdateResult.parse(result))
        }
    }

    /** Runs a supported coding-agent CLI update on [host] (`agentCliUpdate.run`). */
    fun runCliUpdate(
        host: Host,
        agent: String,
        onError: (String) -> Unit,
        onDone: (CliUpdateRunResult) -> Unit,
    ) {
        if (!canCheckCliUpdates(host)) return onError("CLI updates unavailable on this computer")
        val cleaned = agent.trim()
        if (cleaned.isEmpty()) return onError("CLI agent unavailable")
        val params = JSONObject().put("agent", cleaned)
        client.call("agentCliUpdate.run", params, host.id, onError) { result ->
            val parsed = CliUpdateRunResult.parse(result)
            if (parsed != null) {
                botAgentChoicesCache.invalidateMatching { it.first == host.id }
                onDone(parsed)
            } else {
                onError("Couldn't read CLI update result")
            }
        }
    }

    /** Reads per-worktree desktop notification mute state (`ui.get`) from the paired Mac. */
    fun loadUiMuteState(
        onError: (String) -> Unit,
        onMuted: (Map<String, Boolean>?) -> Unit,
    ) {
        client.call("ui.get", null, null, onError) { result ->
            onMuted(WorkspaceMuteState.parse(result))
        }
    }

    /** Sets desktop notification mute state for [worktreeId] on the paired Mac. */
    fun setWorkspaceMuted(
        worktreeId: String,
        muted: Boolean,
        onError: (String) -> Unit,
        onMuted: (Map<String, Boolean>?) -> Unit,
    ) {
        val params = JSONObject()
            .put("worktreeId", worktreeId)
            .put("muted", muted)
        client.call("ui.setWorkspaceNotificationMuted", params, null, onError) { result ->
            onMuted(WorkspaceMuteState.parse(result))
        }
    }

    /** Lists open agent conversations on [host] (`agent.list`). */
    fun loadAgentConversations(
        host: Host,
        worktreeId: String? = null,
        state: String? = null,
        onError: (String) -> Unit = {},
        onDone: (AgentListResult) -> Unit,
    ) {
        val params = JSONObject()
        worktreeId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("worktreeId", it) }
        state?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("state", it) }
        client.call("agent.list", params, host.id, onError) { result ->
            onDone(AgentListResult.parse(result))
        }
    }

    /** Shows places where agent conversation [id] is open on [host] (`agent.show`). */
    fun showAgentConversation(
        host: Host,
        id: String,
        onError: (String) -> Unit = {},
        onDone: (AgentShowResult?) -> Unit,
    ) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return onError("Missing agent ID")
        client.call("agent.show", JSONObject().put("id", cleanId), host.id, onError) { result ->
            onDone(AgentShowResult.parse(result))
        }
    }

    /** Reads recent entries from agent conversation [id] on [host] (`agent.read`). */
    fun readAgentConversation(
        host: Host,
        id: String,
        limit: Int = 20,
        onError: (String) -> Unit = {},
        onDone: (AgentReadResult?) -> Unit,
    ) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return onError("Missing agent ID")
        val params = JSONObject()
            .put("id", cleanId)
            .put("limit", limit.coerceIn(1, MAX_ROUND95_LIST_LIMIT))
        client.call("agent.read", params, host.id, onError) { result ->
            onDone(AgentReadResult.parse(result))
        }
    }

    /** Lists managed worktrees on [host] (`worktree.list`). */
    fun listWorktrees(
        host: Host,
        repoId: String? = null,
        limit: Int? = 50,
        onError: (String) -> Unit = {},
        onDone: (WorktreeListResult) -> Unit,
    ) {
        val params = JSONObject()
        repoId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("repo", it) }
        limit?.let { params.put("limit", it.coerceAtLeast(1)) }
        client.call("worktree.list", params, host.id, onError) { result ->
            onDone(WorktreeListResult.parse(result))
        }
    }

    /** Reads details for [project] on its host, matching folder workspaces (`worktree.show`). */
    fun showWorktree(
        project: Project,
        onError: (String) -> Unit = {},
        onDone: (WorktreeDetail?) -> Unit,
    ) {
        val params = JSONObject()
            .put("worktree", "id:${project.id}")
            .put("matchFolderWorkspaces", true)
        client.call("worktree.show", params, project.host.id, onError) { result ->
            onDone(WorktreeDetail.parse(result))
        }
    }

    /** Lists retired worktree names for [repoId] on [host] (`worktree.listRetiredNames`). */
    fun loadRetiredWorktreeNames(
        host: Host,
        repoId: String,
        onError: (String) -> Unit = {},
        onDone: (RetiredWorktreeNames) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        client.call("worktree.listRetiredNames", JSONObject().put("repo", cleanRepoId), host.id, onError) { result ->
            onDone(RetiredWorktreeNames.parse(result))
        }
    }

    /** Resolves the start point for creating a worktree from a GitHub PR on [host] without waking WSL (`worktree.resolvePrBase`). */
    fun resolveWorktreePrBase(
        host: Host,
        repoId: String,
        prNumber: Int,
        headRefName: String? = null,
        baseRefName: String? = null,
        isCrossRepository: Boolean? = null,
        onError: (String) -> Unit = {},
        onDone: (WorktreeResolvedBase) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        if (prNumber <= 0) return onError("Invalid pull request number")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("prNumber", prNumber)
            .put("wakeWslDistro", false)
        headRefName?.trim()?.ifEmpty { null }?.let { params.put("headRefName", it) }
        baseRefName?.trim()?.ifEmpty { null }?.let { params.put("baseRefName", it) }
        isCrossRepository?.let { params.put("isCrossRepository", it) }
        client.call("worktree.resolvePrBase", params, host.id, onError) { result ->
            onDone(WorktreeResolvedBase.parse(result))
        }
    }

    /** Resolves the start point for creating a worktree from a GitLab MR on [host] without waking WSL (`worktree.resolveMrBase`). */
    fun resolveWorktreeMrBase(
        host: Host,
        repoId: String,
        mrIid: Int,
        sourceBranch: String? = null,
        targetBranch: String? = null,
        isCrossRepository: Boolean? = null,
        onError: (String) -> Unit = {},
        onDone: (WorktreeResolvedBase) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        if (mrIid <= 0) return onError("Invalid merge request number")
        val params = JSONObject()
            .put("repo", cleanRepoId)
            .put("mrIid", mrIid)
            .put("wakeWslDistro", false)
        sourceBranch?.trim()?.ifEmpty { null }?.let { params.put("sourceBranch", it) }
        targetBranch?.trim()?.ifEmpty { null }?.let { params.put("targetBranch", it) }
        isCrossRepository?.let { params.put("isCrossRepository", it) }
        client.call("worktree.resolveMrBase", params, host.id, onError) { result ->
            onDone(WorktreeResolvedBase.parse(result))
        }
    }

    /** Warms the base ref for worktree creation on [host] (`worktree.prefetchCreateBase`). */
    fun prefetchWorktreeCreateBase(
        host: Host,
        repoId: String,
        baseBranch: String? = null,
        onError: (String) -> Unit = {},
        onDone: () -> Unit = {},
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        val params = JSONObject().put("repo", cleanRepoId)
        baseBranch?.trim()?.ifEmpty { null }?.let { params.put("baseBranch", it) }
        client.call("worktree.prefetchCreateBase", params, host.id, onError) {
            onDone()
        }
    }

    /** Lists saved Antigravity accounts on [host] using strict target params (`accounts.antigravityList`). */
    fun loadAntigravityAccounts(
        host: Host,
        runtime: String = "host",
        wslDistro: String? = null,
        usageMenu: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (AntigravityAccountState) -> Unit,
    ) {
        val params = try {
            antigravityListParams(runtime = runtime, wslDistro = wslDistro, usageMenu = usageMenu)
        } catch (e: IllegalArgumentException) {
            return onError(e.message ?: "Invalid Antigravity target")
        }
        client.call("accounts.antigravityList", params, host.id, onError) { result ->
            onDone(AntigravityAccountState.parse(result))
        }
    }

    /** Reads Orca account sign-in status on [host] (`orcaAccount.status`). */
    fun loadOrcaAccountStatus(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (OrcaAccountStatus?) -> Unit,
    ) {
        client.call("orcaAccount.status", null, host.id, onError) { result ->
            onDone(OrcaAccountStatus.parse(result))
        }
    }

    /** Reads agent launch preference defaults on [host] (`settings.getAgentLaunch`). */
    fun loadAgentLaunchSettings(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (AgentLaunchSettingsSummary) -> Unit,
    ) {
        client.call("settings.getAgentLaunch", null, host.id, onError) { result ->
            onDone(AgentLaunchSettingsSummary.parse(result))
        }
    }

    /** Reads saved terminal quick commands from the paired desktop (`settings.getTerminalQuickCommands`). */
    fun loadTerminalQuickCommands(
        onError: (String) -> Unit = {},
        onDone: (List<TerminalQuickCommandSummary>) -> Unit,
    ) {
        client.call("settings.getTerminalQuickCommands", null, null, onError) { result ->
            onDone(TerminalQuickCommandSummary.parseList(result))
        }
    }

    /** Reads selected Jira quick status filters on [host] (`ui.getJiraQuickFilters`). */
    fun loadJiraQuickFilters(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (JiraQuickFilters) -> Unit,
    ) {
        client.call("ui.getJiraQuickFilters", null, host.id, onError) { result ->
            onDone(JiraQuickFilters.parse(result))
        }
    }

    /** Reads saved Jira JQL filters on [host] (`ui.getJiraSavedFilters`). */
    fun loadJiraSavedFilters(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (JiraSavedFiltersResult) -> Unit,
    ) {
        client.call("ui.getJiraSavedFilters", null, host.id, onError) { result ->
            onDone(JiraSavedFiltersResult.parse(result))
        }
    }

    /** Reads compact global settings from the paired desktop (`settings.get`). */
    fun loadGlobalSettings(
        onError: (String) -> Unit = {},
        onDone: (GlobalSettingsSummary) -> Unit,
    ) {
        client.call("settings.get", null, null, onError) { result ->
            onDone(GlobalSettingsSummary.parse(result))
        }
    }

    /** Updates selected Jira quick status filters on [host] (`ui.setJiraQuickFilters`). */
    fun setJiraQuickFilters(
        host: Host,
        statuses: List<String>,
        onError: (String) -> Unit = {},
        onDone: (JiraQuickFilters) -> Unit,
    ) {
        val params = jiraQuickFiltersParams(statuses)
        client.call("ui.setJiraQuickFilters", params, host.id, onError) { result ->
            onDone(JiraQuickFilters.parse(result))
        }
    }

    /** Selects or clears the active saved Jira JQL filter on [host] (`ui.mutateJiraSavedFilters`, strictly `"select"`). */
    fun selectJiraSavedFilter(
        host: Host,
        id: String?,
        onError: (String) -> Unit = {},
        onDone: (JiraSavedFiltersResult) -> Unit,
    ) {
        val params = jiraSelectSavedFilterParams(id)
        client.call("ui.mutateJiraSavedFilters", params, host.id, onError) { result ->
            onDone(JiraSavedFiltersResult.parse(result))
        }
    }

    /** Fetches a raster preview data URI for an `https://` URL via the paired desktop (`linkPreview.image`). */
    fun loadLinkPreviewImage(
        url: String,
        onError: (String) -> Unit = {},
        onDone: (LinkPreviewImageResult) -> Unit,
    ) {
        val cleanUrl = url.trim()
        if (!isAllowedHttpsPreviewUrl(cleanUrl)) return onError("Only https:// image URLs are allowed")
        val params = JSONObject().put("url", cleanUrl)
        client.call("linkPreview.image", params, null, onError) { result ->
            onDone(LinkPreviewImageResult.parse(result))
        }
    }

    /** Lists host MCP servers on [host] (`mcpServers.list`). */
    fun listMcpServers(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (McpServersListResult) -> Unit,
    ) {
        client.call("mcpServers.list", JSONObject(), host.id, onError) { result ->
            onDone(McpServersListResult.parse(result))
        }
    }

    /** Reads masked MCP server details on [host] (`mcpServers.details`). */
    fun loadMcpServerDetails(
        host: Host,
        id: String,
        onError: (String) -> Unit = {},
        onDone: (McpServerDetails?) -> Unit,
    ) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return onError("Missing server id")
        val params = JSONObject().put("id", cleanId)
        client.call("mcpServers.details", params, host.id, onError) { result ->
            onDone(McpServerDetails.parse(result))
        }
    }

    /** Reads stale MCP session counts on [host] (`mcpServers.sessions.stale`). */
    fun loadStaleMcpSessions(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (McpStaleSessionsSummary) -> Unit,
    ) {
        client.call("mcpServers.sessions.stale", JSONObject(), host.id, onError) { result ->
            onDone(McpStaleSessionsSummary.parse(result))
        }
    }

    /** Checks MCP server health problems on [host] (`mcpServers.problems`). */
    fun checkMcpServerProblems(
        host: Host,
        scope: String = "remote",
        requestId: String? = null,
        agent: String? = null,
        ids: List<String>? = null,
        onError: (String) -> Unit = {},
        onDone: (McpServerProblemsResult) -> Unit,
    ) {
        val cleanScope = scope.trim().lowercase(Locale.US)
        if (cleanScope !in MCP_PROBLEMS_SCOPES) return onError("Invalid check scope")
        val cleanAgent = agent?.trim()?.lowercase(Locale.US)?.ifEmpty { null }
        if (cleanAgent != null && cleanAgent !in MCP_PROBLEMS_AGENTS) return onError("Invalid agent")
        val cleanRequestId = requestId?.trim()?.ifEmpty { null }
        if (cleanRequestId != null && !MCP_PROBLEMS_REQUEST_ID.matches(cleanRequestId)) {
            return onError("Invalid request id")
        }
        val params = JSONObject().put("scope", cleanScope).apply {
            cleanRequestId?.let { put("requestId", it) }
            cleanAgent?.let { put("agent", it) }
            if (ids != null) {
                put("ids", JSONArray(cleanStringList(ids).take(MAX_MCP_PROBLEM_IDS)))
            }
        }
        client.call("mcpServers.problems", params, host.id, onError) { result ->
            onDone(McpServerProblemsResult.parse(result))
        }
    }

    /** Cancels an active MCP server health check on [host] (`mcpServers.cancelProblems`). */
    fun cancelMcpServerProblems(
        host: Host,
        requestId: String? = null,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit = {},
    ) {
        val cleanRequestId = requestId?.trim()?.ifEmpty { null }
        if (cleanRequestId != null && !MCP_PROBLEMS_REQUEST_ID.matches(cleanRequestId)) {
            return onError("Invalid request id")
        }
        val params = JSONObject().apply {
            cleanRequestId?.let { put("requestId", it) }
        }
        client.call("mcpServers.cancelProblems", params, host.id, onError) { result ->
            onDone(result.opt("cancelled") == true)
        }
    }

    /** Enables or disables one agent for a host MCP server (`mcpServers.setAgentEnabled`). */
    fun setMcpServerAgentEnabled(
        host: Host,
        id: String,
        agent: String,
        enabled: Boolean,
        onError: (String) -> Unit = {},
        onDone: (McpServerRow?) -> Unit,
    ) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return onError("Missing server id")
        val cleanAgent = agent.trim()
        if (cleanAgent.isEmpty()) return onError("Missing agent")
        val params = JSONObject()
            .put("id", cleanId)
            .put("agent", cleanAgent)
            .put("enabled", enabled)
        client.call("mcpServers.setAgentEnabled", params, host.id, onError) { result ->
            onDone(result.optJSONObject("server")?.let(McpServerRow::parse))
        }
    }

    /** Toggles shared-process mode for a host MCP server (`mcpServers.setSharedProcess`). */
    fun setMcpServerSharedProcess(
        host: Host,
        id: String,
        enabled: Boolean,
        onError: (String) -> Unit = {},
        onDone: (McpServerRow?) -> Unit,
    ) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return onError("Missing server id")
        val params = JSONObject()
            .put("id", cleanId)
            .put("enabled", enabled)
        client.call("mcpServers.setSharedProcess", params, host.id, onError) { result ->
            onDone(result.optJSONObject("server")?.let(McpServerRow::parse))
        }
    }

    /** Updates workspace scoping for a host MCP server (`mcpServers.setWorkspaces`). */
    fun setMcpServerWorkspaces(
        host: Host,
        id: String,
        workspaces: McpServerWorkspaces,
        base: McpServerWorkspaces? = null,
        onError: (String) -> Unit = {},
        onDone: (McpServerRow?) -> Unit,
    ) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return onError("Missing server id")
        val params = JSONObject()
            .put("id", cleanId)
            .put("workspaces", workspaces.toJson())
            .apply {
                base?.let { put("base", it.toJson()) }
            }
        client.call("mcpServers.setWorkspaces", params, host.id, onError) { result ->
            onDone(result.optJSONObject("server")?.let(McpServerRow::parse))
        }
    }

    /** Discovers MCP servers configured in agent files on [host] (`mcpServers.discover`). */
    fun discoverMcpServers(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (McpDiscoverResult) -> Unit,
    ) {
        client.call("mcpServers.discover", JSONObject(), host.id, onError) { result ->
            onDone(McpDiscoverResult.parse(result))
        }
    }

    /** Restarts stale MCP sessions on [host] (`mcpServers.sessions.restart`). */
    fun restartStaleMcpSessions(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (McpSessionsRestartResult) -> Unit,
    ) {
        client.call("mcpServers.sessions.restart", JSONObject(), host.id, onError) { result ->
            onDone(McpSessionsRestartResult.parse(result))
        }
    }

    /** Updates whether Orca may manage an agent's own MCP config file on [host] (`mcpServers.agentFiles.allow`). */
    fun setMcpAgentFileAllowed(
        host: Host,
        agent: String,
        allowed: Boolean,
        onError: (String) -> Unit = {},
        onDone: (McpAgentFilesResult) -> Unit,
    ) {
        val cleanAgent = agent.trim()
        if (cleanAgent.isEmpty()) return onError("Missing agent")
        val params = JSONObject()
            .put("agent", cleanAgent)
            .put("allowed", allowed)
        client.call("mcpServers.agentFiles.allow", params, host.id, onError) { result ->
            onDone(McpAgentFilesResult.parse(result))
        }
    }

    /** Lists terminals on [host] without previews or visual layouts (`terminal.list`). */
    fun listTerminals(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (TerminalListResult) -> Unit,
    ) {
        val params = JSONObject()
            .put("includePreview", false)
            .put("includeVisualLayouts", false)
        client.call("terminal.list", params, host.id, onError) { result ->
            onDone(TerminalListResult.parse(result))
        }
    }

    /** Checks whether [terminalHandle] is currently running an agent on [host] (`terminal.isRunningAgent`). */
    fun isTerminalRunningAgent(
        host: Host,
        terminalHandle: String,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        val cleanHandle = terminalHandle.trim()
        if (cleanHandle.isEmpty()) return onError("Missing terminal handle")
        val params = JSONObject().put("terminal", cleanHandle)
        client.call("terminal.isRunningAgent", params, host.id, onError) { result ->
            onDone(result.optBoolean("isRunningAgent", false))
        }
    }

    /** Reveals a structured agent session on [host] using caller navigation (`agentSession.reveal`). */
    fun revealAgentSession(
        host: Host,
        sessionId: String,
        onError: (String) -> Unit = {},
        onDone: (AgentSessionRevealResult) -> Unit,
    ) {
        val params = try {
            revealSessionParams(sessionId)
        } catch (e: IllegalArgumentException) {
            return onError(e.message ?: "Invalid session id")
        }
        client.call("agentSession.reveal", params, host.id, onError) { result ->
            onDone(AgentSessionRevealResult.parse(result))
        }
    }

    /** Reads a bare `.html` inline visual from a structured agent session on [host] (`agentSession.readVisual`). */
    fun readAgentSessionVisual(
        host: Host,
        sessionId: String,
        file: String,
        knownRevision: String? = null,
        onError: (String) -> Unit = {},
        onDone: (AgentSessionVisualResult) -> Unit,
    ) {
        val params = try {
            readVisualParams(sessionId = sessionId, file = file, knownRevision = knownRevision)
        } catch (e: IllegalArgumentException) {
            return onError(e.message ?: "Invalid visual request")
        }
        client.call("agentSession.readVisual", params, host.id, onError) { result ->
            onDone(AgentSessionVisualResult.parse(result))
        }
    }

    /** Reads the paired desktop's phone-fit auto-restore delay (`terminal.getAutoRestoreFit`). */
    fun loadTerminalAutoRestoreFit(
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onDone: (TerminalAutoRestoreFit) -> Unit,
    ) {
        autoRestoreFitCache.get(null, force, onError, onDone) { onFail, onOk ->
            client.call("terminal.getAutoRestoreFit", JSONObject(), null, onFail) { result ->
                onOk(TerminalAutoRestoreFit.parse(result))
            }
        }
    }

    /** Updates the paired desktop's phone-fit auto-restore delay (`terminal.setAutoRestoreFit`). */
    fun setTerminalAutoRestoreFit(
        ms: Long?,
        onError: (String) -> Unit = {},
        onDone: (TerminalAutoRestoreFit) -> Unit,
    ) {
        val params = JSONObject().put("ms", ms ?: JSONObject.NULL)
        client.call("terminal.setAutoRestoreFit", params, null, onError) { result ->
            val fit = TerminalAutoRestoreFit.parse(result)
            autoRestoreFitCache.invalidate(null)
            onDone(fit)
        }
    }

    /** Lists browser profiles on [host] (`browser.profileList`). */
    fun listBrowserProfiles(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (BrowserProfileListResult) -> Unit,
    ) {
        client.call("browser.profileList", null, host.id, onError) { result ->
            onDone(BrowserProfileListResult.parse(result))
        }
    }

    /** Lists speech models via the paired desktop (`speech.models.list`). */
    fun listSpeechModels(
        onError: (String) -> Unit = {},
        onDone: (SpeechModelsListResult) -> Unit,
    ) {
        client.call("speech.models.list", JSONObject(), null, onError) { result ->
            onDone(SpeechModelsListResult.parse(result))
        }
    }

    /** Lists pending GitLab to-do items for [repo] on [host] (`gitlab.todos`). */
    fun loadGitLabTodos(
        host: Host,
        repo: String,
        wakeWslDistro: Boolean = false,
        onError: (String) -> Unit,
        onTodos: (List<GitLabTodo>) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("wakeWslDistro", wakeWslDistro)
        client.call("gitlab.todos", params, host.id, onError) { result ->
            onTodos(result.optJSONArray("items").objects().mapNotNull(GitLabTodo::parse))
        }
    }

    /** Lists GitLab MRs and issues for [repo] on [host] (`gitlab.listWorkItems`). */
    fun loadGitLabWorkItems(
        host: Host,
        repo: String,
        state: String = "opened",
        query: String? = null,
        wakeWslDistro: Boolean = false,
        onError: (String) -> Unit,
        onResult: (GitLabPagedWorkItems) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("state", state)
            .put("perPage", 20)
            .put("wakeWslDistro", wakeWslDistro)
        query?.trim()?.takeIf(String::isNotEmpty)?.let { params.put("query", it) }
        client.call("gitlab.listWorkItems", params, host.id, onError) { result ->
            onResult(GitLabPagedWorkItems.parse(result, fallbackRepoId = repo))
        }
    }

    /** Loads one GitLab MR or issue with comments and pipeline jobs (`gitlab.workItemDetails`). */
    fun loadGitLabWorkItemDetails(
        host: Host,
        repo: String,
        type: String,
        iid: Int,
        projectRef: GitLabProjectRef? = null,
        wakeWslDistro: Boolean = false,
        onError: (String) -> Unit,
        onResult: (GitLabWorkItemDetails?) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("type", type)
            .put("iid", iid)
            .put("includeReviewDetails", type == "mr")
            .put("markViewerComments", false)
            .put("wakeWslDistro", wakeWslDistro)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.workItemDetails", params, host.id, onError) { result ->
            if (result.has("value") && result.isNull("value")) {
                onResult(null)
            } else {
                onResult(GitLabWorkItemDetails.parse(result, fallbackRepoId = repo))
            }
        }
    }

    /**
     * Looks up one GitLab MR or issue by explicit host and project path (`gitlab.workItemByPath`).
     * [wakeWslDistro] is retained for caller parity; `WorkItemByPath` does not accept it, so it is omitted.
     */
    fun loadGitLabWorkItemByPath(
        host: Host,
        repo: String,
        targetHost: String,
        path: String,
        iid: Int,
        type: String,
        wakeWslDistro: Boolean = false,
        onError: (String) -> Unit,
        onDone: (GitLabWorkItem?) -> Unit,
    ) {
        val cleanedRepo = repo.trim()
        val cleanedHost = targetHost.trim()
        val cleanedPath = path.trim()
        if (cleanedRepo.isEmpty()) return onError("Repository unavailable")
        if (cleanedHost.isEmpty()) return onError("GitLab host is required")
        if (cleanedPath.isEmpty()) return onError("GitLab project path is required")
        if (iid <= 0) return onError("Invalid item number")
        if (type != "issue" && type != "mr") return onError("Invalid item type")
        val params = JSONObject()
            .put("repo", cleanedRepo)
            .put("host", cleanedHost)
            .put("path", cleanedPath)
            .put("iid", iid)
            .put("type", type)
        client.call("gitlab.workItemByPath", params, host.id, onError) { result ->
            val payload = if (result.has("value")) result.optJSONObject("value") else result
            onDone(payload?.let { GitLabWorkItem.parse(it, fallbackRepoId = cleanedRepo) })
        }
    }

    /** Loads a bounded excerpt of one GitLab pipeline job log (`gitlab.jobTrace`). */
    fun loadGitLabJobTrace(
        host: Host,
        repo: String,
        jobId: Long,
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onResult: (GitLabJobTraceResult) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("jobId", jobId)
            .put("logExcerpt", true)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.jobTrace", params, host.id, onError) { result ->
            onResult(GitLabJobTraceResult.parse(result))
        }
    }

    /** Posts a comment on a GitLab MR (`gitlab.addMRComment`, `iid`) or issue (`gitlab.addIssueComment`, `number`). */
    fun addGitLabComment(
        host: Host,
        repo: String,
        type: String,
        iid: Int,
        body: String,
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onResult: (GitLabCommentResult) -> Unit,
    ) {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return onError("Write a comment first")
        val (method, idKey) = when (type) {
            "mr" -> "gitlab.addMRComment" to "iid"
            "issue" -> "gitlab.addIssueComment" to "number"
            else -> return onError("Unsupported item type")
        }
        val params = JSONObject()
            .put("repo", repo)
            .put(idKey, iid)
            .put("body", trimmed)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call(method, params, host.id, onError) { result ->
            onResult(GitLabCommentResult.parse(result))
        }
    }

    /** Retries one failed or canceled GitLab pipeline job (`gitlab.retryJob`). */
    fun retryGitLabJob(
        host: Host,
        repo: String,
        jobId: Long,
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onResult: (GitLabRetryJobResult) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("jobId", jobId)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.retryJob", params, host.id, onError) { result ->
            onResult(GitLabRetryJobResult.parse(result))
        }
    }

    /** Merges one GitLab merge request (`gitlab.mergeMR`). */
    fun mergeGitLabMR(
        host: Host,
        repo: String,
        iid: Int,
        method: String = "merge",
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onResult: (GitLabActionResult) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("iid", iid)
            .put("method", method)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.mergeMR", params, host.id, onError) { result ->
            onResult(GitLabActionResult.parse(result))
        }
    }

    /** Closes or reopens one GitLab merge request (`gitlab.updateMRState`). */
    fun updateGitLabMRState(
        host: Host,
        repo: String,
        iid: Int,
        state: String,
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onResult: (GitLabActionResult) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("iid", iid)
            .put("state", state)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.updateMRState", params, host.id, onError) { result ->
            onResult(GitLabActionResult.parse(result))
        }
    }

    /** Creates a new GitLab issue in [repo] (`gitlab.createIssue`). */
    fun createGitLabIssue(
        host: Host,
        repo: String,
        title: String,
        body: String = "",
        onError: (String) -> Unit,
        onCreated: (Int) -> Unit,
    ) {
        if (repo.isBlank()) return onError("Repository unavailable")
        val trimmedTitle = title.trim()
        if (trimmedTitle.isEmpty()) return onError("Title is empty")
        val params = JSONObject()
            .put("repo", repo)
            .put("title", trimmedTitle)
            .put("body", body)
        client.call("gitlab.createIssue", params, host.id, onError) { result ->
            val num = result.optInt("number", 0)
            if (result.optBoolean("ok", false) && num > 0) {
                onCreated(num)
            } else {
                onError(result.text("error") ?: "Couldn't create issue")
            }
        }
    }

    /** Closes or reopens one GitLab issue (`gitlab.updateIssue`). */
    fun updateGitLabIssueState(
        host: Host,
        repo: String,
        number: Int,
        state: String,
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onResult: (GitLabActionResult) -> Unit,
    ) {
        if (repo.isBlank()) return onError("Repository unavailable")
        if (number <= 0) return onError("Invalid issue number")
        if (state != "opened" && state != "closed") return onError("Invalid issue state")
        val params = JSONObject()
            .put("repo", repo)
            .put("number", number)
            .put("updates", JSONObject().put("state", state))
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.updateIssue", params, host.id, onError) { result ->
            onResult(GitLabActionResult.parse(result))
        }
    }

    /** Resolves or unresolves one inline GitLab MR discussion thread (`gitlab.resolveMRDiscussion`). */
    fun resolveGitLabDiscussion(
        host: Host,
        repo: String,
        iid: Int,
        discussionId: String,
        resolved: Boolean,
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onResult: (GitLabActionResult) -> Unit,
    ) {
        val params = JSONObject()
            .put("repo", repo)
            .put("iid", iid)
            .put("discussionId", discussionId)
            .put("resolved", resolved)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.resolveMRDiscussion", params, host.id, onError) { result ->
            onResult(GitLabActionResult.parse(result))
        }
    }

    /** Marks a draft GitLab merge request ready for review (`gitlab.updateMR`, strictly without `title`). */
    fun markGitLabMRReady(
        host: Host,
        repo: String,
        iid: Int,
        projectRef: GitLabProjectRef? = null,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        if (GITLAB_READY_FOR_REVIEW !in host.capabilities) {
            return onError("Marking ready isn't supported on this host")
        }
        if (repo.isBlank()) return onError("Repository unavailable")
        if (iid <= 0) return onError("Invalid merge request number")
        val params = JSONObject()
            .put("repo", repo)
            .put("iid", iid)
            .put("updates", JSONObject().put("readyForReview", true))
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.updateMR", params, host.id, onError) { result ->
            if (result.optBoolean("ok", false)) {
                onDone()
            } else {
                onError(result.text("error") ?: "Couldn't mark merge request ready")
            }
        }
    }

    /** Lists assignable GitLab users for [repo] on [host] (`gitlab.listAssignableUsers`). */
    fun loadGitLabAssignableUsers(
        host: Host,
        repo: String,
        wakeWslDistro: Boolean = true,
        onError: (String) -> Unit,
        onDone: (List<GitLabUser>) -> Unit,
    ) {
        if (repo.isBlank()) return onError("Repository unavailable")
        val params = JSONObject()
            .put("repo", repo)
            .put("wakeWslDistro", wakeWslDistro)
        client.call("gitlab.listAssignableUsers", params, host.id, onError) { result ->
            val users = (result.optJSONArray("items") ?: result.optJSONArray("value"))
                .objects()
                .mapNotNull(GitLabUser::fromJson)
            onDone(users)
        }
    }

    /**
     * Adds or removes one reviewer on a GitLab merge request (`gitlab.updateMRReviewers`).
     * Re-reads `gitlab.workItemDetails` first and serializes updates per `(host, repo, iid)`
     * so full-list replacement never drops concurrent or unresolved reviewers.
     */
    fun updateGitLabMRReviewers(
        host: Host,
        repo: String,
        iid: Int,
        projectRef: GitLabProjectRef? = null,
        toggleUserId: Int,
        add: Boolean,
        fallbackUsers: List<GitLabUser> = emptyList(),
        onError: (String) -> Unit,
        onDone: (GitLabReviewersUpdateResult) -> Unit,
    ) {
        if (repo.isBlank()) return onError("Repository unavailable")
        if (iid <= 0) return onError("Invalid merge request number")
        if (toggleUserId < 0) return onError("Invalid reviewer ID")
        val key = Triple(host.id, repo, iid)
        if (!inFlightMrReviewerUpdates.add(key)) {
            return onError("Reviewer update already in progress")
        }
        fun fail(message: String) {
            inFlightMrReviewerUpdates.remove(key)
            onError(message)
        }
        fun finish(result: GitLabReviewersUpdateResult) {
            inFlightMrReviewerUpdates.remove(key)
            onDone(result)
        }
        val detailsParams = JSONObject()
            .put("repo", repo)
            .put("type", "mr")
            .put("iid", iid)
            .put("includeReviewDetails", true)
            .put("markViewerComments", false)
            .put("wakeWslDistro", true)
            .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
        client.call("gitlab.workItemDetails", detailsParams, host.id, onError = ::fail) { result ->
            if (result.has("value") && result.isNull("value")) {
                return@call fail("Merge request not found")
            }
            val details = GitLabWorkItemDetails.parse(result, fallbackRepoId = repo)
                ?: return@call fail("Couldn't read current reviewers")
            if (details.hasUnparsedReviewer || details.reviewerNames.size > details.reviewers.size) {
                return@call fail("Can't update reviewers: some reviewers couldn't be read")
            }
            val fallbackByUsername = HashMap<String, Int>()
            fallbackUsers.forEach { user ->
                val id = user.id
                val usernameKey = user.username.lowercase(Locale.ROOT)
                if (id != null && id >= 0 && usernameKey !in fallbackByUsername) {
                    fallbackByUsername[usernameKey] = id
                }
            }
            val currentIds = LinkedHashSet<Int>()
            for (reviewer in details.reviewers) {
                val resolvedId = reviewer.id?.takeIf { it >= 0 }
                    ?: fallbackByUsername[reviewer.username.lowercase(Locale.ROOT)]
                if (resolvedId == null) {
                    val label = reviewer.username.trim().ifEmpty { "reviewer" }
                    return@call fail("Can't update reviewers: missing ID for @$label")
                }
                currentIds.add(resolvedId)
            }
            val nextIds = if (add) {
                currentIds.apply { add(toggleUserId) }.toList()
            } else {
                currentIds.filterNot { it == toggleUserId }
            }
            val updateParams = JSONObject()
                .put("repo", repo)
                .put("iid", iid)
                .put("reviewerIds", JSONArray(nextIds))
                .put("projectRef", projectRef?.toJson() ?: JSONObject.NULL)
            client.call("gitlab.updateMRReviewers", updateParams, host.id, onError = ::fail) { updateResult ->
                val parsed = GitLabReviewersUpdateResult.parse(updateResult)
                val result = if (!parsed.ok && parsed.error == null) {
                    parsed.copy(error = "Couldn't update reviewers")
                } else {
                    parsed
                }
                finish(result)
            }
        }
    }

    fun loadUpdaterStatus(
        host: Host,
        onError: (String) -> Unit,
        onStatus: (HostUpdateStatus?) -> Unit,
    ) {
        if (!canReadUpdater(host)) return onStatus(null)
        client.call("updater.getStatus", null, host.id, onError) { result ->
            onStatus(HostUpdateStatus.parse(result))
        }
    }

    /** Reads sessions/terminals that would restart if [host] updates now. */
    fun loadUpdaterRestartImpact(
        host: Host,
        onError: (String) -> Unit,
        onImpact: (UpdateRestartImpact) -> Unit,
    ) {
        if (!canReadUpdater(host)) return onError("Updates unavailable on this computer")
        client.call("updater.restartImpact", null, host.id, onError) { result ->
            onImpact(UpdateRestartImpact.parse(result))
        }
    }

    /** Lists paired remote servers and their access policy on [host] (read-only). */
    fun loadPairedServers(
        host: Host,
        onError: (String) -> Unit,
        onServers: (List<PairedServerSummary>) -> Unit,
    ) {
        client.call("pairedServerAsks.servers", JSONObject(), host.id, onError) { result ->
            onServers(result.optJSONArray("servers").objects().mapNotNull(PairedServerSummary::parse))
        }
    }

    /** Lists configured SSH target summaries on [host] (read-only display identity), falling back to `ssh.listTargets`. */
    fun loadSshTargets(
        host: Host,
        onError: (String) -> Unit = {},
        onResult: (List<SshTargetSummary>) -> Unit,
    ) {
        client.callDetailed(
            "ssh.listTargetSummaries",
            null,
            host.id,
            onError = { err ->
                if (err.code == "method_not_found") {
                    client.call("ssh.listTargets", null, host.id, onError) { res ->
                        onResult(SshTargetSummary.parseList(res))
                    }
                } else {
                    onError(err.message)
                }
            },
        ) { result ->
            onResult(SshTargetSummary.parseList(result))
        }
    }

    /** Lists labels remembered for removed SSH targets on [host] (`ssh.listRemovedTargetLabels`). */
    fun loadRemovedSshTargetLabels(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (Map<String, String>) -> Unit,
    ) {
        client.call("ssh.listRemovedTargetLabels", null, host.id, onError) { result ->
            val labels = LinkedHashMap<String, String>()
            val obj = result.optJSONObject("labels")
            if (obj != null) {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = obj.text(key)
                    if (key.isNotBlank() && value != null) labels[key] = value
                }
            }
            onDone(labels)
        }
    }

    /** Reads the current connection state of SSH target [targetId] on [host] (`ssh.getState`). */
    fun getSshState(
        host: Host,
        targetId: String,
        onError: (String) -> Unit,
        onDone: (SshConnectionState?) -> Unit,
    ) {
        if (targetId.isBlank()) return onError("SSH target unavailable")
        val params = JSONObject().put("targetId", targetId)
        client.call("ssh.getState", params, host.id, onError) { result ->
            onDone(result.optJSONObject("state")?.let(SshConnectionState::fromJson))
        }
    }

    /** Connects SSH target [targetId] on [host] (`ssh.connect`, omitting `automatic`). */
    fun connectSshTarget(
        host: Host,
        targetId: String,
        onError: (String) -> Unit,
        onDone: (SshConnectionState) -> Unit,
    ) {
        if (targetId.isBlank()) return onError("SSH target unavailable")
        val params = JSONObject().put("targetId", targetId)
        client.call("ssh.connect", params, host.id, onError) { result ->
            val state = result.optJSONObject("state")?.let(SshConnectionState::fromJson)
            if (state != null) {
                onDone(state)
            } else {
                onError("Couldn't read SSH connection state")
            }
        }
    }

    /** Reads managed runtime status for an SSH-managed server on [host] (`managedServer.status`). */
    fun loadManagedServerStatus(
        host: Host,
        selector: String,
        skipTerminalCensus: Boolean = false,
        onError: (String) -> Unit,
        onDone: (ManagedServerStatus?) -> Unit,
    ) {
        if (MANAGED_SERVER_MOBILE !in host.capabilities) {
            return onError("Managed server controls unavailable on this computer")
        }
        val cleanSelector = selector.trim()
        if (cleanSelector.isEmpty()) return onError("Managed server unavailable")
        val params = JSONObject()
            .put("selector", cleanSelector)
            .put("skipTerminalCensus", skipTerminalCensus)
        client.call("managedServer.status", params, host.id, onError) { result ->
            if (result.has("value") && result.isNull("value")) {
                onDone(null)
            } else {
                onDone(ManagedServerStatus.parse(result))
            }
        }
    }

    /** Updates an SSH-managed server on [host] (`managedServer.update`). Never sends `force` or `endInProcessTerminals`. */
    fun updateManagedServer(
        host: Host,
        selector: String,
        pastLiveTerminals: Boolean = false,
        incumbentVersion: String? = null,
        uncounted: Boolean = false,
        onError: (String) -> Unit,
        onDone: (ManagedServerUpdateOutcome) -> Unit,
    ) {
        if (MANAGED_SERVER_MOBILE !in host.capabilities) {
            return onError("Managed server updates unavailable on this computer")
        }
        val params = try {
            managedServerUpdateParams(
                selector = selector,
                pastLiveTerminals = pastLiveTerminals,
                incumbentVersion = incumbentVersion,
                uncounted = uncounted,
            )
        } catch (_: IllegalArgumentException) {
            return onError("Managed server unavailable")
        }
        client.call("managedServer.update", params, host.id, onError) { result ->
            val parsed = ManagedServerUpdateOutcome.parse(result)
            if (parsed != null) onDone(parsed) else onError("Couldn't read managed server update result")
        }
    }

    private fun readRestartResumable(
        host: Host,
        inRefresh: Boolean = false,
        onError: ((String) -> Unit)? = null,
        onDone: (() -> Unit)? = null,
    ) {
        val reqGen = ++nextRestartGen
        if (host.id in hosts) restartGenByHost[host.id] = reqGen
        if (!canRestartResume(host)) {
            val removed = if (host.id in hosts) restartByHost.remove(host.id) != null else false
            if (!inRefresh && removed) onChange()
            onDone?.invoke()
            return
        }
        fun apply(result: JSONObject): Boolean {
            val parsed = RestartResumeResult.parse(result, host)
            val previous = restartByHost[host.id] ?: (emptyList<RestartResumeCandidate>() to emptyList())
            val next = parsed.sessions to parsed.failed
            restartByHost[host.id] = next
            return next != previous
        }
        if (inRefresh) {
            read("agentSession.restartResumable", JSONObject(), host.id, host.name.ifEmpty { "This computer" }, onError = { onDone?.invoke() }) { result ->
                if (host.id in hosts && restartGenByHost[host.id] == reqGen) {
                    apply(result)
                }
                onDone?.invoke()
            }
        } else {
            client.call("agentSession.restartResumable", JSONObject(), host.id, onError = { why ->
                if (host.id in hosts && restartGenByHost[host.id] == reqGen) {
                    onError?.invoke(why)
                }
                onDone?.invoke()
            }) { result ->
                if (host.id in hosts && restartGenByHost[host.id] == reqGen && apply(result)) onChange()
                onDone?.invoke()
            }
        }
    }

    /** Continues one or all restart-resumable agent sessions on [host]. */
    fun continueRestartOffers(
        host: Host,
        sessionIds: List<String>? = null,
        onError: (String) -> Unit,
        onDone: (RestartResumeResult) -> Unit,
    ) {
        val params = JSONObject()
        if (sessionIds != null) params.put("sessionIds", JSONArray(sessionIds))
        val reqGen = ++nextRestartGen
        if (host.id in hosts) restartGenByHost[host.id] = reqGen
        client.call("agentSession.restartContinue", params, host.id, onError) { result ->
            val parsed = RestartResumeResult.parse(result, host)
            if (host.id in hosts && restartGenByHost[host.id] == reqGen) {
                val previous = restartByHost[host.id] ?: (emptyList<RestartResumeCandidate>() to emptyList())
                val next = parsed.sessions to parsed.failed
                restartByHost[host.id] = next
                if (next != previous) onChange()
            }
            onDone(parsed)
        }
    }

    /** Dismisses one or all restart-resumable agent offers on [host]. */
    fun dismissRestartOffers(
        host: Host,
        sessionIds: List<String>? = null,
        onError: (String) -> Unit,
        onDone: (RestartResumeResult) -> Unit,
    ) {
        val params = JSONObject()
        if (sessionIds != null) params.put("sessionIds", JSONArray(sessionIds))
        val reqGen = ++nextRestartGen
        if (host.id in hosts) restartGenByHost[host.id] = reqGen
        client.call("agentSession.restartResumableDismiss", params, host.id, onError) { result ->
            val parsed = RestartResumeResult.parse(result, host)
            if (host.id in hosts && restartGenByHost[host.id] == reqGen) {
                val previous = restartByHost[host.id] ?: (emptyList<RestartResumeCandidate>() to emptyList())
                val next = parsed.sessions to parsed.failed
                restartByHost[host.id] = next
                if (next != previous) onChange()
            }
            onDone(parsed)
        }
    }

    /** Reads every computer's Git repositories for creating a new workspace. */
    fun loadRepos(onDone: (() -> Unit)? = null) {
        val targets = hosts.values.toList()
        if (targets.isEmpty()) {
            onDone?.invoke()
            return
        }
        var remaining = targets.size
        targets.forEach { host ->
            readRepos(host) {
                if (--remaining == 0) {
                    onChange()
                    onDone?.invoke()
                }
            }
        }
    }

    private fun readRepos(host: Host, onDone: () -> Unit = {}) {
        val requestGen = ++nextReposGen
        reposGenByHost[host.id] = requestGen
        val params = JSONObject().put("deferInlineIcons", true)
        client.call(
            "repo.list",
            params,
            host.id,
            onError = {
                if (host.id !in hosts || reposGenByHost[host.id] != requestGen) {
                    onDone()
                    return@call
                }
                onDone()
            },
        ) { result ->
            if (host.id !in hosts || reposGenByHost[host.id] != requestGen) {
                onDone()
                return@call
            }
            val here = result.optJSONArray("repos").objects().mapNotNull { Project.parseRepo(it, host) }
            val iconIdsObj = result.optJSONObject("repoIconIds")
            if (iconIdsObj != null) {
                val parsedIcons = LinkedHashMap<String, String>()
                val keys = iconIdsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key.isBlank()) continue
                    val value = iconIdsObj.opt(key) as? String ?: continue
                    if (value.isBlank()) continue
                    parsedIcons[key] = value
                }
                repoIconIdsByHost[host.id] = parsedIcons
            } else {
                repoIconIdsByHost.remove(host.id)
            }
            repos = (repos.orEmpty().filter { it.host.id != host.id } + here)
                .distinctBy { it.host.id to it.id }
                .sortedBy { it.name.lowercase() }
            onDone()
        }
    }

    /** Lists Orca projects on [host] (`project.list`, deferring inline icons). */
    fun loadOrcaProjects(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (List<OrcaProjectSummary>) -> Unit,
    ) {
        client.call("project.list", JSONObject().put("deferInlineIcons", true), host.id, onError) { result ->
            onDone(OrcaProjectSummary.parseList(result))
        }
    }

    /** Checks whether git is available on [host] (`repo.gitAvailable`). */
    fun loadRepoGitAvailable(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        client.call("repo.gitAvailable", null, host.id, onError) { result ->
            onDone(result.optBoolean("available", false))
        }
    }

    /** Reads the default parent directory for newly created repos on [host] (`repo.defaultCreateParent`). */
    fun loadRepoDefaultCreateParent(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (String?) -> Unit,
    ) {
        client.call("repo.defaultCreateParent", null, host.id, onError) { result ->
            onDone(result.text("parentPath"))
        }
    }

    /** Reads the default base ref for [repoId] on [host] (`repo.baseRefDefault`). */
    fun loadRepoBaseRefDefault(
        host: Host,
        repoId: String,
        onError: (String) -> Unit = {},
        onDone: (RepoBaseRefDefault) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        client.call("repo.baseRefDefault", JSONObject().put("repo", cleanRepoId), host.id, onError) { result ->
            onDone(RepoBaseRefDefault.parse(result))
        }
    }

    /** Reads saved sparse-checkout presets for [repoId] on [host] (`repo.sparsePresets`). */
    fun loadRepoSparsePresets(
        host: Host,
        repoId: String,
        onError: (String) -> Unit = {},
        onDone: (List<RepoSparsePreset>) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Repository unavailable")
        client.call("repo.sparsePresets", JSONObject().put("repo", cleanRepoId), host.id, onError) { result ->
            onDone(RepoSparsePreset.parseList(result))
        }
    }

    /** Lists Orca project groups on [host] (`projectGroup.list`). */
    fun loadProjectGroups(
        host: Host,
        onError: (String) -> Unit = {},
        onDone: (List<OrcaProjectGroup>) -> Unit,
    ) {
        client.call("projectGroup.list", null, host.id, onError) { result ->
            onDone(OrcaProjectGroup.parseList(result))
        }
    }

    /** Discovers available skills on [host] (`skills.discover`), sending compact/workspace options only when advertised. */
    fun discoverSkills(
        host: Host,
        worktreeId: String? = null,
        compact: Boolean = true,
        onError: (String) -> Unit,
        onDone: (List<SkillSummary>) -> Unit,
    ) {
        val params = JSONObject()
        if (compact && SKILLS_DISCOVER_COMPACT in host.capabilities) {
            params.put("compact", true)
        }
        val cleanWorktreeId = worktreeId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanWorktreeId != null && SKILLS_DISCOVER_WORKSPACE in host.capabilities) {
            params.put("worktreeId", cleanWorktreeId)
        }
        client.call("skills.discover", params, host.id, onError) { result ->
            onDone(SkillSummary.parseList(result))
        }
    }

    fun canLaunchCoder(host: Host): Boolean = LAUNCH in host.capabilities && LAUNCH_REPLAY in host.capabilities

    /** Installed, enabled coding agents for [project], Orca's default and chat-capable ones first. */
    fun loadAgents(project: Project, onError: (String) -> Unit, onAgents: (List<String>) -> Unit) {
        val params = JSONObject().put(if (project.createInRepo) "repoId" else "worktreeId", project.id)
        client.call("preflight.installedAgents", params, project.host.id, onError) { result ->
            val found = result.optJSONArray("agents").strings()
            val settings = result.optJSONObject("settings")
            val disabled = settings?.optJSONArray("disabledTuiAgents").strings().toSet()
            val default = settings?.text("defaultTuiAgent")?.takeIf { it != "blank" }
            val enabled = found.distinct().filterNot { it in disabled }
            val ordered = enabled.sortedWith(compareBy<String>({ it != default }, { !Coder.hasChat(it) }))
            onAgents(ordered)
        }
    }

    /**
     * Starts a new [agent] in [project] with [prompt]. Reusing [operationId] after a lost reply replays
     * Orca's result instead of starting a second agent.
     */
    fun launchCoder(
        project: Project,
        agent: String,
        prompt: String,
        operationId: String,
        onError: (String) -> Unit,
        onLaunched: (LaunchResult) -> Unit,
    ) {
        if (!canLaunchCoder(project.host)) return onError("Update Orca on this computer to start an agent from here.")
        val target = if (project.createInRepo) {
            JSONObject().put("kind", "create-worktree").put("create", JSONObject().put("repo", project.id))
        } else {
            JSONObject().put("kind", "existing").put("worktree", "id:${project.id}")
        }
        val params = JSONObject()
            .put("agent", agent)
            .put("operationId", operationId)
            .put("target", target)
            .put("prompt", JSONObject().put("text", prompt.trimEnd()).put("delivery", "submit"))
            .put("nativeChatDefault", true)
            .put("launchSource", "watch")
        client.call(
            "agent.launchReplay",
            params,
            project.host.id,
            onError = { why ->
                onError(
                    when {
                        "agent_session_operation_unknown" in why -> "Couldn't confirm it started. Check Coding agents before trying again."
                        "agent_launch_tab_closed" in why -> "The agent's tab was closed, so it stopped."
                        else -> why
                    },
                )
            },
        ) { result ->
            val launch = LaunchResult.parseOrNull(result)
                ?: return@call onError("Orca sent an unreadable launch response.")
            onLaunched(launch)
        }
    }

    private fun readCoders(
        host: Host,
        allowDelta: Boolean = true,
        inRefresh: Boolean = true,
        gen: Long? = null,
        onDone: () -> Unit = {},
    ) {
        val requestGen = gen ?: (++nextCodersGen).also { codersGenByHost[host.id] = it }
        val last = if (allowDelta) coderLists[host.id] else null
        val params = JSONObject()
            .put("limit", MOST_PROJECTS)
            .put("afterSnapshotId", last?.snapshot ?: JSONObject.NULL)
            .apply { if (allowDelta) put("acceptRowDelta", true) }
        val name = host.name.ifEmpty { "This computer" }
        fun handleResult(result: JSONObject) {
            if (host.id !in hosts || codersGenByHost[host.id] != requestGen) {
                onDone()
                return
            }
            val currentLast = coderLists[host.id]
            val changed = result.optJSONArray("rowsFromBase")
            val snapshotId = result.text("snapshotId")
            val baseSnapshotId = result.text("baseSnapshotId")
            val isUnchanged = result.optBoolean("unchanged")
            val rows = when {
                isUnchanged -> {
                    if (currentLast == null || (snapshotId != null && currentLast.snapshot != snapshotId)) {
                        if (allowDelta) readCoders(host, allowDelta = false, inRefresh = inRefresh, gen = requestGen, onDone = onDone)
                        else onDone()
                        return
                    }
                    currentLast.rows
                }
                changed == null -> result.optJSONArray("worktrees").objects().map { rowIn(it, host) }
                // A number stands for a row the watch already has; verify baseSnapshotId matches.
                else -> {
                    if (currentLast == null || baseSnapshotId == null || currentLast.snapshot != baseSnapshotId) {
                        if (allowDelta) readCoders(host, allowDelta = false, inRefresh = inRefresh, gen = requestGen, onDone = onDone)
                        else onDone()
                        return
                    }
                    val rebuilt = ArrayList<ProjectRow>(changed.length())
                    for (i in 0 until changed.length()) {
                        val row = changed.opt(i)
                        if (row is JSONObject) {
                            rebuilt.add(rowIn(row, host))
                        } else {
                            val reused = exactNonNegativeInt(row)?.let { currentLast.rows.getOrNull(it) }
                            if (reused == null) {
                                if (allowDelta) readCoders(host, allowDelta = false, inRefresh = inRefresh, gen = requestGen, onDone = onDone)
                                else onDone()
                                return
                            }
                            rebuilt.add(reused)
                        }
                    }
                    rebuilt
                }
            }
            val nextSnapshotId = if (isUnchanged && snapshotId == null) currentLast?.snapshot else snapshotId
            coderLists[host.id] = CoderList(nextSnapshotId, rows)
            if (coderProblemsByHost.remove(host.id) != null) {
                coderProblems = coderProblemsByHost.values.toList()
            }
            if (inRefresh) fresh += "${host.id}/${Coder.PREFIX}"
            val hereCoders = rows.flatMap { it.coders }.map { it.copy(host = host) }
            coders = (coders.orEmpty().filter { it.host.id != host.id } + hereCoders).sortedWith(compareBy<Coder> { it.status }.thenByDescending { it.updatedAt })
            val hereProjects = rows.mapNotNull { it.project?.copy(host = host) }
            projects = (projects.orEmpty().filter { it.host.id != host.id } + hereProjects)
                .sortedWith(compareByDescending<Project> { it.pinned }.thenByDescending { it.lastActivityAt }.thenBy { it.name.lowercase() })
            onDone()
        }
        val onErr: (String) -> Unit = onErr@{ why ->
            if (host.id !in hosts || codersGenByHost[host.id] != requestGen) {
                onDone()
                return@onErr
            }
            coderProblemsByHost[host.id] = "$name: $why"
            coderProblems = coderProblemsByHost.values.toList()
            onDone()
        }
        if (inRefresh) {
            read("worktree.ps", params, host.id, name, onError = onErr, onResult = ::handleResult)
        } else {
            client.call("worktree.ps", params, host.id, onError = onErr, onResult = ::handleResult)
        }
    }

    private fun rowIn(project: JSONObject, host: Host): ProjectRow {
        if (project.text("bot") != null || project.optBoolean("botHome") || project.optBoolean("isArchived")) return ProjectRow(null, emptyList())
        val name = project.text("displayName") ?: project.text("repo") ?: "Project"
        val coders = project.optJSONArray("agents").objects().mapNotNull { Coder.parse(it, name, host) }
        return ProjectRow(Project.parse(project, host, coders), coders)
    }

    /** The bytes of [picture], which lies on [bot]'s computer. */
    fun loadPicture(bot: Bot, picture: Picture, onError: (String) -> Unit, onPicture: (ByteArray) -> Unit) {
        client.call("agentSessionAttachment.read", JSONObject().put("path", picture.path), bot.host.id, onError) { result ->
            val content = result.text("content")
            if (!result.optBoolean("isImage") || content == null) return@call onError("The watch can't show this picture")
            if (content.length > MAX_PICTURE_BASE64_CHARS) return@call onError("File is too large for the watch")
            val bytes = try {
                Base64.getDecoder().decode(content)
            } catch (_: IllegalArgumentException) {
                return@call onError("The watch can't show this picture")
            } catch (_: OutOfMemoryError) {
                return@call onError("File is too large for the watch")
            }
            onPicture(bytes)
        }
    }

    fun loadItem(bot: Bot, uid: String, onError: (String) -> Unit, onItem: (ItemDetail) -> Unit) {
        client.call("bots.items.owner.show", bot.params().put("item", uid).put("newest", true), bot.host.id, onError) {
            val detail = ItemDetail.parseOrNull(it, bot.name)
                ?: return@call onError("Orca sent an unreadable item response.")
            onItem(detail)
        }
    }

    /**
     * Posts [text] on an item as the owner. With [question], it answers that question, and Orca refuses it
     * if the bot has asked another since. The same [requestId] never posts twice.
     */
    fun comment(bot: Bot, uid: String, text: String, question: ItemQuestion?, requestId: String, onError: (String) -> Unit, onSent: () -> Unit) {
        val params = bot.params().put("item", uid).put("text", text)
        if (REQUEST_ID in bot.host.capabilities) params.put("requestId", requestId)
        if (question != null && QUESTION_ID in bot.host.capabilities) params.put("questionId", question.eventId)
        client.call("bots.items.owner.comment", params, bot.host.id, onError) { onSent() }
    }

    /** Moves an item to [status], such as "done", "canceled" or "working". */
    fun setStatus(bot: Bot, uid: String, status: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val params = bot.params().put("items", JSONArray().put(uid)).put("status", status)
        if (status == "canceled" && NO_REASON !in bot.host.capabilities) params.put("reason", "Canceled from the watch")
        client.call("bots.items.owner.status", params, bot.host.id, onError) { onDone() }
    }

    /** Hides an item's question until [until], or brings it back with null. */
    fun snooze(bot: Bot, item: Item, until: Long?, onError: (String) -> Unit, onDone: () -> Unit) {
        val seen = item.othersLast ?: return onError("Update Orca to snooze from here")
        val entry = JSONObject().put("item", item.uid).put("othersLastEventId", seen)
        val params = bot.params().put("items", JSONArray().put(entry)).put("until", until ?: JSONObject.NULL)
        client.call("bots.items.owner.snooze", params, bot.host.id, onError) { onDone() }
    }

    /** Clears one `needs_you` item alert using mobile's strict 1-item `cleared`-only rule. */
    fun clearItemAlert(bot: Bot, item: Item, onError: (String) -> Unit, onDone: () -> Unit) {
        if (item.status != "needs_you") return onError("Item isn't waiting on you")
        val event = item.othersLastEventNumber ?: return onError("Can't clear this alert from here")
        val marks = JSONObject().put(item.uid, JSONObject().put("cleared", event))
        val params = bot.params().put("marks", marks)
        client.call("bots.items.owner.mark", params, bot.host.id, onError) { result ->
            if (ItemMarkParser.isCleared(result, item.uid, event)) {
                if (bot.key in states) itemsGenByBot[bot.key] = ++nextItemsGen
                update(bot) { state ->
                    state.copy(
                        needsYou = state.needsYou.filterNot { it.uid == item.uid },
                        items = state.items?.map { if (it.uid == item.uid) it.copy(status = "waiting") else it },
                    )
                }
                onChange()
                onDone()
            } else {
                onError("Alert couldn't be cleared")
            }
        }
    }

    /** Syncs [bot]'s seen item cursor with Orca so Desktop clears its unread indicator. */
    fun markItemsOpened(bot: Bot, seenEventId: String?) {
        val params = bot.params()
        if (!seenEventId.isNullOrBlank()) params.put("seenEventId", seenEventId)
        client.call("bots.items.owner.opened", params, bot.host.id, onError = {}) {}
    }

    // ---------------------------------------------------------------------------
    // Round 99 RPC wrappers
    // ---------------------------------------------------------------------------

    /** Saves edits to an open markdown tab on [host] (`markdown.saveTab`). */
    fun saveMarkdownTab(
        host: String,
        worktree: String,
        tabId: String,
        baseVersion: String,
        content: String,
        onError: (String) -> Unit,
        onDone: (MarkdownSaveTabResult) -> Unit,
    ) {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        if (tabId.isBlank()) return onError("Missing tab id")
        if (baseVersion.isBlank()) return onError("Missing document version")
        val params = buildMarkdownSaveTabParams(
            worktree = worktreeSelector(cleanWorktree),
            tabId = tabId,
            baseVersion = baseVersion,
            content = content,
        ) ?: return onError("Markdown file is too large to save")
        client.call("markdown.saveTab", params, hostSelector(host), onError) { result ->
            val saved = MarkdownSaveTabResult.parse(result)
            if (saved != null) onDone(saved) else onError("Couldn't read saved markdown tab")
        }
    }

    /** Sends a best-effort user-input keepalive for a worker terminal on [host] (`orchestration.workerTerminalUserInput`). */
    fun touchWorkerTerminal(
        host: String,
        terminal: String? = null,
        paneKey: String? = null,
        sessionId: String? = null,
    ) {
        val params = buildWorkerSubjectParams(
            paneKey = paneKey,
            sessionId = sessionId,
            terminal = terminal,
        ) ?: return
        client.call("orchestration.workerTerminalUserInput", params, hostSelector(host), onError = {}) {}
    }

    /** Reads a transcript page for a native chat session on [host] (`nativeChat.readSession`). */
    fun readNativeChatSession(
        host: String,
        agent: String,
        sessionId: String,
        limit: Int = 40,
        transcriptPath: String? = null,
        beforeOffset: Int? = null,
        onError: (String) -> Unit,
        onDone: (NativeChatTranscriptPage) -> Unit,
    ) {
        val params = buildNativeChatSessionParams(
            agent = agent,
            sessionId = sessionId,
            limit = limit,
            transcriptPath = transcriptPath,
            beforeOffset = beforeOffset,
        ) ?: return onError("Invalid native chat request")
        client.call("nativeChat.readSession", params, hostSelector(host), onError) { result ->
            val page = NativeChatTranscriptPage.parse(result)
            if (page != null) onDone(page) else onError("Couldn't read chat transcript")
        }
    }

    /** Streams transcript updates for a native chat session on [host] (`nativeChat.subscribe`). Prefer [subscribeNativeChatTracked] to retain the server subscription id for unsubscribe. */
    fun subscribeNativeChat(
        host: String,
        agent: String,
        sessionId: String,
        limit: Int = 40,
        transcriptPath: String? = null,
        onError: (String) -> Unit,
        onEvent: (NativeChatTranscriptEvent) -> Unit,
    ): String = subscribeNativeChatTracked(
        host = host,
        agent = agent,
        sessionId = sessionId,
        limit = limit,
        transcriptPath = transcriptPath,
        onError = onError,
        onEvent = onEvent,
    ).rpcId

    /** Streams transcript updates for a native chat session on [host] with an explicit server [subscriptionId] (`nativeChat.subscribe`). */
    fun subscribeNativeChatTracked(
        host: String,
        agent: String,
        sessionId: String,
        limit: Int = 40,
        transcriptPath: String? = null,
        subscriptionId: String = UUID.randomUUID().toString(),
        onError: (String) -> Unit,
        onEvent: (NativeChatTranscriptEvent) -> Unit,
    ): NativeChatSubscription {
        val cleanSubscriptionId = subscriptionId.trim().ifEmpty { UUID.randomUUID().toString() }
        val params = buildNativeChatSessionParams(
            agent = agent,
            sessionId = sessionId,
            limit = limit,
            transcriptPath = transcriptPath,
        ) ?: run {
            onError("Invalid native chat subscription")
            return NativeChatSubscription(rpcId = "", subscriptionId = "")
        }
        params.put("subscriptionId", cleanSubscriptionId)
        val rpcId = client.call("nativeChat.subscribe", params, hostSelector(host), onError) { result ->
            NativeChatTranscriptEvent.parse(result)?.let(onEvent)
        }
        return NativeChatSubscription(rpcId = rpcId, subscriptionId = cleanSubscriptionId)
    }

    /** Best-effort unsubscribe for a native chat transcript stream on [host] (`nativeChat.unsubscribe`). */
    fun unsubscribeNativeChat(host: String, subscriptionId: String, rpcId: String? = null) {
        val cleanRpcId = rpcId?.trim()?.ifEmpty { null }
        if (cleanRpcId != null) client.forget(cleanRpcId)
        val cleanId = subscriptionId.trim()
        if (cleanId.isEmpty()) return
        if (cleanId.startsWith("watch-")) {
            if (cleanRpcId == null) client.forget(cleanId)
            return
        }
        client.call("nativeChat.unsubscribe", JSONObject().put("subscriptionId", cleanId), hostSelector(host), onError = {}) {}
    }

    /** Creates an at-rest draft agent session on [host] (`agentSession.create`, omitting firstMessage/resume/fork). */
    fun createAgentSessionDraft(
        host: String,
        sessionId: String,
        worktree: String,
        agent: String,
        options: Map<String, String>? = null,
        onError: (String) -> Unit,
        onDone: (AgentSessionMutationAck) -> Unit,
    ) {
        val cleanSessionId = sessionId.trim()
        if (cleanSessionId.isEmpty()) return onError("Missing session id")
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        val cleanAgent = agent.trim()
        if (cleanAgent.isEmpty()) return onError("Missing agent")
        val params = Mutations.createSession(
            sessionId = cleanSessionId,
            operationId = Mutations.newOperationId(now()),
            worktree = worktreeSelector(cleanWorktree),
            agent = cleanAgent,
            options = options,
        )
        client.call("agentSession.create", params, hostSelector(host), onError) { result ->
            onDone(AgentSessionMutationAck.parse(result))
        }
    }

    /** Streams session tab updates for [worktree] on [host] (`session.tabs.subscribe`). */
    fun subscribeSessionTabs(
        host: String,
        worktree: String,
        onError: (String) -> Unit,
        onEvent: (SessionTabsStreamEvent) -> Unit,
    ): String {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) {
            onError("Missing worktree")
            return ""
        }
        val params = JSONObject().put("worktree", worktreeSelector(cleanWorktree))
        return client.call("session.tabs.subscribe", params, hostSelector(host), onError) { result ->
            SessionTabsStreamEvent.parse(result)?.let(onEvent)
        }
    }

    /** Best-effort unsubscribe for a worktree session tab stream on [host] (`session.tabs.unsubscribe`). */
    fun unsubscribeSessionTabs(host: String, worktree: String, subscriptionId: String, rpcId: String? = null) {
        val cleanWorktree = worktree.trim()
        val cleanRpcId = rpcId?.trim()?.ifEmpty { null }
        val cleanId = subscriptionId.trim()
        (cleanRpcId ?: cleanId.ifEmpty { null })?.let(client::forget)
        if (cleanWorktree.isEmpty() || cleanId.isEmpty()) return
        val params = JSONObject()
            .put("worktree", worktreeSelector(cleanWorktree))
            .put("subscriptionId", cleanId)
        client.call("session.tabs.unsubscribe", params, hostSelector(host), onError = {}) {}
    }

    /** Streams session tab updates for all worktrees on [host] (`session.tabs.subscribeAll`). */
    fun subscribeAllSessionTabs(
        host: String,
        onError: (String) -> Unit,
        onEvent: (SessionTabsAllStreamEvent) -> Unit,
    ): String = client.call("session.tabs.subscribeAll", null, hostSelector(host), onError) { result ->
        SessionTabsAllStreamEvent.parse(result)?.let(onEvent)
    }

    /** Best-effort unsubscribe for an all-worktrees session tab stream on [host] (`session.tabs.unsubscribeAll`). */
    fun unsubscribeAllSessionTabs(host: String, subscriptionId: String, rpcId: String? = null) {
        val cleanRpcId = rpcId?.trim()?.ifEmpty { null }
        val cleanId = subscriptionId.trim()
        (cleanRpcId ?: cleanId.ifEmpty { null })?.let(client::forget)
        if (cleanId.isEmpty()) return
        client.call("session.tabs.unsubscribeAll", JSONObject().put("subscriptionId", cleanId), hostSelector(host), onError = {}) {}
    }

    /** Lists available terminal shells for [worktree] on [host] (`session.tabs.terminalShellChoices`). */
    fun terminalShellChoices(
        host: String,
        worktree: String,
        onError: (String) -> Unit,
        onDone: (SessionTerminalShellChoices) -> Unit,
    ) {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        val params = JSONObject().put("worktree", worktreeSelector(cleanWorktree))
        client.call("session.tabs.terminalShellChoices", params, hostSelector(host), onError) { result ->
            onDone(SessionTerminalShellChoices.parse(result))
        }
    }

    /** Creates a plain shell terminal tab in [worktree] on [host] (`session.tabs.createTerminal`). */
    fun createTerminalTab(
        host: String,
        worktree: String,
        shell: String? = null,
        activate: Boolean = true,
        onError: (String) -> Unit,
        onDone: (SessionTerminalCreatedTab) -> Unit,
    ) {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        val params = buildCreateTerminalTabParams(
            worktree = worktreeSelector(cleanWorktree),
            shell = shell,
            activate = activate,
        ) ?: return onError("Invalid terminal request")
        client.call("session.tabs.createTerminal", params, hostSelector(host), onError) { result ->
            onDone(SessionTerminalCreatedTab.parse(result))
        }
    }

    /** Closes a session tab with user intent in [worktree] on [host] (`session.tabs.close`). */
    fun closeSessionTab(
        host: String,
        worktree: String,
        tabId: String,
        force: Boolean = false,
        terminal: String? = null,
        onError: (String) -> Unit,
        onDone: (SessionTabCloseResult) -> Unit,
    ) {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        val params = buildCloseSessionTabParams(
            worktree = worktreeSelector(cleanWorktree),
            tabId = tabId,
            force = force,
            terminal = terminal,
        ) ?: return onError("Invalid tab close request")
        client.call("session.tabs.close", params, hostSelector(host), onError) { result ->
            onDone(SessionTabCloseResult.parse(result))
        }
    }

    /** Closes a lifecycle-fenced session tab in [worktree] on [host] (`session.tabs.closeLifecycle`). */
    fun closeLifecycleTab(
        host: String,
        worktree: String,
        tabId: String,
        reason: String,
        publicationEpoch: String,
        terminal: String,
        onError: (String) -> Unit,
        onDone: (SessionTabCloseResult) -> Unit,
    ) {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        val params = buildCloseLifecycleTabParams(
            worktree = worktreeSelector(cleanWorktree),
            tabId = tabId,
            reason = reason,
            publicationEpoch = publicationEpoch,
            terminal = terminal,
        ) ?: return onError("Invalid lifecycle tab close request")
        client.call("session.tabs.closeLifecycle", params, hostSelector(host), onError) { result ->
            onDone(SessionTabCloseResult.parse(result))
        }
    }

    /** Reads a terminal scrollback buffer snapshot by [ref] in [worktree] on [host] (`session.readTerminalScrollback`). */
    fun readTerminalScrollback(
        host: String,
        worktree: String,
        ref: String,
        onError: (String) -> Unit,
        onDone: (SessionTerminalScrollbackResult) -> Unit,
    ) {
        val cleanWorktree = worktree.trim()
        if (cleanWorktree.isEmpty()) return onError("Missing worktree")
        val params = buildReadTerminalScrollbackParams(
            worktree = worktreeSelector(cleanWorktree),
            ref = ref,
        ) ?: return onError("Invalid scrollback reference")
        client.call("session.readTerminalScrollback", params, hostSelector(host), onError) { result ->
            val scrollback = SessionTerminalScrollbackResult.parse(result)
            if (scrollback != null) onDone(scrollback) else onError("Couldn't read terminal scrollback")
        }
    }

    /** Selects the active Orca organization on [host] (`orcaAccount.selectOrg`). */
    fun selectOrcaOrg(
        host: String,
        orgId: String,
        onError: (String) -> Unit,
        onDone: (OrcaAccountStatus) -> Unit,
    ) {
        val cleanOrgId = orgId.trim()
        if (cleanOrgId.isEmpty()) return onError("Missing organization")
        client.call("orcaAccount.selectOrg", JSONObject().put("orgId", cleanOrgId), hostSelector(host), onError) { result ->
            val status = OrcaAccountStatus.parse(result)
            if (status != null) onDone(status) else onError("Couldn't read Orca account status")
        }
    }

    /** Streams Orca account status changes on [host] (`orcaAccount.subscribe`). */
    fun subscribeOrcaAccount(
        host: String,
        onError: (String) -> Unit,
        onEvent: (OrcaAccountStreamEvent) -> Unit,
    ): String = client.call("orcaAccount.subscribe", null, hostSelector(host), onError) { result ->
        OrcaAccountStreamEvent.parse(result)?.let(onEvent)
    }

    /** Best-effort unsubscribe for an Orca account status stream on [host] (`orcaAccount.unsubscribe`). */
    fun unsubscribeOrcaAccount(host: String, subscriptionId: String, rpcId: String? = null) {
        val cleanRpcId = rpcId?.trim()?.ifEmpty { null }
        if (cleanRpcId != null) client.forget(cleanRpcId)
        val cleanId = subscriptionId.trim()
        if (cleanId.isEmpty()) return
        if (cleanId.startsWith("watch-")) {
            if (cleanRpcId == null) client.forget(cleanId)
            return
        }
        client.call("orcaAccount.unsubscribe", JSONObject().put("subscriptionId", cleanId), hostSelector(host), onError = {}) {}
    }

    /** Reads Google connection status on [host] (`google.status`). */
    fun loadGoogleStatus(
        host: String,
        check: Boolean = false,
        onError: (String) -> Unit,
        onDone: (GoogleStatusView) -> Unit,
    ) {
        val params = if (check) JSONObject().put("check", true) else JSONObject()
        client.call("google.status", params, hostSelector(host), onError) { result ->
            onDone(GoogleStatusView.parse(result))
        }
    }

    /** Sets the default Google account on [host] (`google.default.set`). */
    fun setDefaultGoogleAccount(
        host: String,
        account: String,
        onError: (String) -> Unit,
        onDone: (String) -> Unit,
    ) {
        val params = buildGoogleDefaultSetParams(account) ?: return onError("Invalid Google account")
        client.call("google.default.set", params, hostSelector(host), onError) { result ->
            val updated = result.text("defaultAccount")?.trim()?.ifEmpty { null }
            if (updated != null) onDone(updated) else onError("Couldn't update default Google account")
        }
    }

    /** Updates one bot's Google account access on [host] (`google.bot.set`). */
    fun setBotGoogleAccess(
        host: String,
        botId: String,
        on: Boolean,
        accounts: List<String>? = null,
        allAccounts: Boolean = false,
        basedOnOn: Boolean? = null,
        basedOnAccounts: List<String>? = null,
        onError: (String) -> Unit,
        onDone: (GoogleBotAccessResult) -> Unit,
    ) {
        val params = buildGoogleBotSetParams(
            botId = botId,
            on = on,
            accounts = accounts,
            allAccounts = allAccounts,
            basedOnOn = basedOnOn,
            basedOnAccounts = basedOnAccounts,
        ) ?: return onError("Invalid Google access request")
        client.call("google.bot.set", params, hostSelector(host), onError) { result ->
            val parsed = GoogleBotAccessResult.parse(result)
            if (parsed != null) onDone(parsed) else onError("Couldn't update Google access")
        }
    }

    /** Reads setup and archive hook metadata for [repoId] on [host] (`repo.hooks`). */
    fun loadRepoHooks(
        host: String,
        repoId: String,
        onError: (String) -> Unit,
        onDone: (RepoHooksInfo) -> Unit,
    ) {
        val cleanRepoId = repoId.trim()
        if (cleanRepoId.isEmpty()) return onError("Missing repository")
        val params = JSONObject().put("repo", repoSelector(cleanRepoId))
        client.call("repo.hooks", params, hostSelector(host), onError) { result ->
            onDone(RepoHooksInfo.parse(result))
        }
    }

    /** Updates allowlisted settings on the paired desktop (`settings.update`). */
    fun updateSettings(
        patch: SettingsUpdatePatch,
        allowHostNotifications: Boolean,
        onError: (String) -> Unit,
        onDone: (SettingsUpdateResult) -> Unit,
    ) {
        val params = patch.toJson(allowHostNotifications = allowHostNotifications)
        if (params.length() == 0) return onError("No settings to update")
        client.call("settings.update", params, null, onError) { result ->
            onDone(SettingsUpdateResult.parse(result))
        }
    }

    /** Upserts one terminal quick command on the paired desktop (`settings.updateTerminalQuickCommands`). */
    fun upsertTerminalQuickCommand(
        id: String,
        label: String,
        command: String,
        appendEnter: Boolean = true,
        repoId: String? = null,
        onError: (String) -> Unit,
        onDone: (JSONObject) -> Unit,
    ) {
        val params = buildUpsertTerminalQuickCommandParams(
            id = id,
            label = label,
            command = command,
            appendEnter = appendEnter,
            repoId = repoId,
        ) ?: return onError("Invalid quick command")
        client.call("settings.updateTerminalQuickCommands", params, null, onError, onDone)
    }

    /** Reads safe UI filter flags from the paired desktop (`ui.get`). */
    fun loadUiFilters(
        onError: (String) -> Unit,
        onDone: (PairedUiFilters) -> Unit,
    ) {
        client.call("ui.get", null, null, onError) { result ->
            onDone(PairedUiFilters.parse(result))
        }
    }

    /** Updates safe UI filter flags on the paired desktop (`ui.set`). */
    fun updateUiFilters(
        patch: UiFilterPatch,
        onError: (String) -> Unit,
        onDone: (JSONObject) -> Unit,
    ) {
        val params = patch.toJson()
        if (params.length() == 0) return onError("No filters to update")
        client.call("ui.set", params, null, onError, onDone)
    }

    /** Records a feature interaction on the paired desktop as a bare JSON string (`ui.recordFeatureInteraction`). */
    fun recordFeatureInteraction(featureId: String) {
        val cleanFeatureId = featureId.trim()
        if (cleanFeatureId.isEmpty()) return
        client.callWithParam("ui.recordFeatureInteraction", cleanFeatureId, host = null, onError = {}) {}
    }

    /** Clears saved Orca hook trust for [repoId] on the paired desktop (`ui.mutateOrcaHookTrust`, strictly `action = "clear"`). */
    fun clearOrcaHookTrust(
        repoId: String,
        onError: (String) -> Unit,
        onDone: (JSONObject) -> Unit,
    ) {
        val params = buildClearOrcaHookTrustParams(repoId) ?: return onError("Invalid repository")
        client.call("ui.mutateOrcaHookTrust", params, null, onError, onDone)
    }

    /** Streams paired-desktop account snapshot updates (`accounts.subscribe`). */
    fun subscribeAccounts(
        onError: (String) -> Unit,
        onEvent: (AccountsStreamEvent) -> Unit,
    ): String = client.call("accounts.subscribe", null, null, onError) { result ->
        AccountsStreamEvent.parse(result)?.let(onEvent)
    }

    /** Best-effort unsubscribe for a paired-desktop accounts stream (`accounts.unsubscribe`). */
    fun unsubscribeAccounts(subscriptionId: String, rpcId: String? = null) {
        val cleanRpcId = rpcId?.trim()?.ifEmpty { null }
        if (cleanRpcId != null) client.forget(cleanRpcId)
        val cleanId = subscriptionId.trim()
        if (cleanId.isEmpty()) return
        if (cleanId.startsWith("watch-")) {
            if (cleanRpcId == null) client.forget(cleanId)
            return
        }
        client.call("accounts.unsubscribe", JSONObject().put("subscriptionId", cleanId), null, onError = {}) {}
    }

    /** Loads direct listener endpoints from the paired desktop (`pairing.getDirectEndpoints`). */
    fun loadDirectEndpoints(
        onError: (String) -> Unit,
        onDone: (DirectEndpointsResult) -> Unit,
    ) {
        client.call("pairing.getDirectEndpoints", null, null, onError) { result ->
            val endpoints = DirectEndpointsResult.parse(result)
            if (endpoints != null) onDone(endpoints) else onError("Couldn't read direct endpoints")
        }
    }

    // ---------------------------------------------------------------------------
    // Round 100 RPC wrappers
    // ---------------------------------------------------------------------------

    /** Loads unseen bot chat counts on [host] (`bots.chats.unseen`). */
    fun loadUnseenBotChats(
        host: String,
        onError: (String) -> Unit,
        onDone: (BotUnseenChats) -> Unit,
    ) {
        client.call("bots.chats.unseen", null, hostSelector(host), onError) { result ->
            onDone(BotUnseenChats.parse(result))
        }
    }

    /** Reads GitHub connector state on [host] (`bots.github.state`). */
    fun loadBotGitHubState(
        host: String,
        onError: (String) -> Unit,
        onDone: (BotGitHubState) -> Unit,
    ) {
        client.call("bots.github.state", null, hostSelector(host), onError) { result ->
            onDone(BotGitHubState.parse(result))
        }
    }

    /** Searches GitHub users for bot routing on [host] (`bots.github.users`). */
    fun searchBotGitHubUsers(
        host: String,
        query: String,
        onError: (String) -> Unit,
        onDone: (BotDirectoryMembersResult) -> Unit,
    ) {
        val params = buildBotGitHubUsersParams(query) ?: return onError("Invalid GitHub user query")
        client.call("bots.github.users", params, hostSelector(host), onError) { result ->
            onDone(BotDirectoryMembersResult.parse(result))
        }
    }

    /** Sets or clears the default GitHub routing bot on [host] (`bots.github.setDefaultBot`). */
    fun setBotGitHubDefault(
        host: String,
        botId: String?,
        userId: String? = null,
        onError: (String) -> Unit,
        onDone: (BotSimpleResult) -> Unit,
    ) {
        val params = buildBotGitHubSetDefaultParams(botId = botId, userId = userId)
            ?: return onError("Invalid GitHub default bot request")
        client.call("bots.github.setDefaultBot", params, hostSelector(host), onError) { result ->
            onDone(BotSimpleResult.parse(result))
        }
    }

    /** Reads Linear connector state on [host] (`bots.linear.state`). */
    fun loadBotLinearState(
        host: String,
        onError: (String) -> Unit,
        onDone: (BotLinearState) -> Unit,
    ) {
        client.call("bots.linear.state", null, hostSelector(host), onError) { result ->
            onDone(BotLinearState.parse(result))
        }
    }

    /** Searches Linear workspace members for bot routing on [host] (`bots.linear.members`). */
    fun searchBotLinearMembers(
        host: String,
        workspaceId: String,
        query: String,
        onError: (String) -> Unit,
        onDone: (BotDirectoryMembersResult) -> Unit,
    ) {
        val params = buildBotLinearMembersParams(workspaceId = workspaceId, query = query)
            ?: return onError("Invalid Linear member query")
        client.call("bots.linear.members", params, hostSelector(host), onError) { result ->
            onDone(BotDirectoryMembersResult.parse(result))
        }
    }

    /** Sets or clears the default Linear routing bot for [workspaceId] on [host] (`bots.linear.setDefaultBot`). */
    fun setBotLinearDefault(
        host: String,
        workspaceId: String,
        botId: String?,
        onError: (String) -> Unit,
        onDone: (BotSimpleResult) -> Unit,
    ) {
        val params = buildBotLinearSetDefaultParams(workspaceId = workspaceId, botId = botId)
            ?: return onError("Invalid Linear default bot request")
        client.call("bots.linear.setDefaultBot", params, hostSelector(host), onError) { result ->
            onDone(BotSimpleResult.parse(result))
        }
    }

    /** Reads Slack app state for [botId] on [host] (`bots.slack.state`). */
    fun loadBotSlackState(
        host: String,
        botId: String,
        teamId: String? = null,
        onError: (String) -> Unit,
        onDone: (BotSlackState) -> Unit,
    ) {
        val params = buildBotSlackStateParams(botId = botId, teamId = teamId)
            ?: return onError("Invalid Slack state request")
        client.call("bots.slack.state", params, hostSelector(host), onError) { result ->
            onDone(BotSlackState.parse(result))
        }
    }

    /** Searches Slack members for [botId] on [host] (`bots.slack.members`). */
    fun searchBotSlackMembers(
        host: String,
        botId: String,
        query: String,
        teamId: String? = null,
        onError: (String) -> Unit,
        onDone: (BotDirectoryMembersResult) -> Unit,
    ) {
        val params = buildBotSlackMembersParams(botId = botId, query = query, teamId = teamId)
            ?: return onError("Invalid Slack member query")
        client.call("bots.slack.members", params, hostSelector(host), onError) { result ->
            onDone(BotDirectoryMembersResult.parse(result))
        }
    }

    /** Reads Composio key and limit status for [botId] on [host] (`bots.composio.status`). */
    fun loadBotComposioStatus(
        host: String,
        botId: String,
        onError: (String) -> Unit,
        onDone: (BotComposioStatus?) -> Unit,
    ) {
        val params = buildBotComposioBotParams(botId) ?: return onError("Invalid bot id")
        client.call("bots.composio.status", params, hostSelector(host), onError) { result ->
            onDone(BotComposioStatus.parse(result))
        }
    }

    /** Lists Composio apps available to [botId] on [host] (`bots.composio.apps`). */
    fun loadBotComposioApps(
        host: String,
        botId: String,
        search: String? = null,
        cursor: String? = null,
        onError: (String) -> Unit,
        onDone: (BotComposioAppsResult) -> Unit,
    ) {
        val params = buildBotComposioAppsParams(botId = botId, search = search, cursor = cursor)
            ?: return onError("Invalid Composio apps request")
        client.call("bots.composio.apps", params, hostSelector(host), onError) { result ->
            onDone(BotComposioAppsResult.parse(result))
        }
    }

    /** Reads one Composio app summary for [botId] on [host] (`bots.composio.app`). */
    fun loadBotComposioApp(
        host: String,
        botId: String,
        app: String,
        onError: (String) -> Unit,
        onDone: (BotComposioApp?) -> Unit,
    ) {
        val params = buildBotComposioAppParams(botId = botId, app = app)
            ?: return onError("Invalid Composio app request")
        client.call("bots.composio.app", params, hostSelector(host), onError) { result ->
            onDone(BotComposioApp.parse(result))
        }
    }

    /** Lists Composio connections for [botId] on [host] (`bots.composio.connections`). */
    fun loadBotComposioConnections(
        host: String,
        botId: String,
        onError: (String) -> Unit,
        onDone: (BotComposioConnectionsResult) -> Unit,
    ) {
        val params = buildBotComposioBotParams(botId) ?: return onError("Invalid bot id")
        client.call("bots.composio.connections", params, hostSelector(host), onError) { result ->
            onDone(BotComposioConnectionsResult.parse(result))
        }
    }

    /** Reads Composio trigger event routing status on [host] (`bots.composio.eventsStatus`). */
    fun loadBotComposioEventsStatus(
        host: String,
        botId: String,
        hookId: String,
        trigger: String,
        onError: (String) -> Unit,
        onDone: (BotComposioEventsStatus?) -> Unit,
    ) {
        val params = buildBotComposioEventsStatusParams(botId = botId, hookId = hookId, trigger = trigger)
            ?: return onError("Invalid Composio events request")
        client.call("bots.composio.eventsStatus", params, hostSelector(host), onError) { result ->
            onDone(BotComposioEventsStatus.parse(result))
        }
    }

    /** Checks whether Composio requests are rate-limited on [host] (`bots.composio.checkLimit`). */
    fun checkBotComposioLimit(
        host: String,
        onError: (String) -> Unit,
        onDone: (BotComposioLimitCheck) -> Unit,
    ) {
        client.call("bots.composio.checkLimit", null, hostSelector(host), onError) { result ->
            onDone(BotComposioLimitCheck.parse(result))
        }
    }

    /** Reads Google setup progress for [botId] on [host] (`bots.googleSetup.read`). */
    fun loadBotGoogleSetup(
        host: String,
        botId: String,
        onError: (String) -> Unit,
        onDone: (BotGoogleSetupState) -> Unit,
    ) {
        val params = buildBotGoogleSetupReadParams(botId) ?: return onError("Invalid bot id")
        client.call("bots.googleSetup.read", params, hostSelector(host), onError) { result ->
            onDone(BotGoogleSetupState.parse(result))
        }
    }

    /** Reads files for one share candidate part on [host] (`bots.share.view`). */
    fun viewBotSharePart(
        host: String,
        botId: String,
        candidateId: String,
        part: String,
        onError: (String) -> Unit,
        onDone: (List<BotSharePartFile>) -> Unit,
    ) {
        val params = buildBotShareViewParams(botId = botId, candidateId = candidateId, part = part)
            ?: return onError("Invalid bot share view request")
        client.call("bots.share.view", params, hostSelector(host), onError) { result ->
            onDone(BotSharePartFile.parseList(result))
        }
    }

    /** Reads a compact share review summary on [host] (`bots.share.review`). */
    fun reviewBotShare(
        host: String,
        shareId: String,
        versionId: String? = null,
        onError: (String) -> Unit,
        onDone: (BotShareReviewResult?) -> Unit,
    ) {
        val params = buildBotShareReviewParams(shareId = shareId, versionId = versionId)
            ?: return onError("Invalid bot share review request")
        val targetHost = hostSelector(host)
        client.call("bots.share.review", params, targetHost, onError) { result ->
            botRosterCache.invalidateMatching { it.first == targetHost }
            botRosterCache.invalidate(null to true)
            botImportSourcesCache.invalidate(targetHost)
            onDone(BotShareReviewResult.parse(result))
        }
    }

    /** Lists server directories at [path] on [host] (`files.browseServerDir`). */
    fun browseServerDir(
        host: String,
        path: String,
        markGitRepos: Boolean = true,
        onError: (String) -> Unit,
        onDone: (ServerDirBrowseResult?) -> Unit,
    ) {
        val params = buildBrowseServerDirParams(path = path, markGitRepos = markGitRepos)
            ?: return onError("Invalid directory path")
        client.call("files.browseServerDir", params, hostSelector(host), onError) { result ->
            onDone(ServerDirBrowseResult.parse(result))
        }
    }

    /** Resolves terminal path text inside [worktree] on [host] (`files.resolveTerminalPath`). */
    fun resolveTerminalPath(
        host: String,
        worktree: String,
        pathText: String,
        terminal: String? = null,
        cwd: String? = null,
        existenceOnly: Boolean = false,
        onError: (String) -> Unit,
        onDone: (TerminalPathResolution) -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildResolveTerminalPathParams(
            worktree = worktreeSelector(cleanWorktree),
            pathText = pathText,
            terminal = terminal,
            cwd = cwd,
            existenceOnly = existenceOnly,
        ) ?: return onError("Invalid terminal path request")
        client.call("files.resolveTerminalPath", params, hostSelector(host), onError) { result ->
            onDone(TerminalPathResolution.parse(result))
        }
    }

    /** Stats a granted terminal artifact in [worktree] on [host] (`files.statTerminalArtifact`). */
    fun statTerminalArtifact(
        host: String,
        worktree: String,
        grantId: String,
        absolutePath: String,
        onError: (String) -> Unit,
        onDone: (TerminalArtifactStat?) -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildTerminalArtifactParams(
            worktree = worktreeSelector(cleanWorktree),
            grantId = grantId,
            absolutePath = absolutePath,
        ) ?: return onError("Invalid terminal artifact request")
        client.call("files.statTerminalArtifact", params, hostSelector(host), onError) { result ->
            onDone(TerminalArtifactStat.parse(result))
        }
    }

    /** Reads a granted terminal artifact as text in [worktree] on [host] (`files.readTerminalArtifact`). */
    fun readTerminalArtifact(
        host: String,
        worktree: String,
        grantId: String,
        absolutePath: String,
        onError: (String) -> Unit,
        onDone: (TerminalArtifactText?) -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildTerminalArtifactParams(
            worktree = worktreeSelector(cleanWorktree),
            grantId = grantId,
            absolutePath = absolutePath,
        ) ?: return onError("Invalid terminal artifact request")
        client.call("files.readTerminalArtifact", params, hostSelector(host), onError) { result ->
            onDone(TerminalArtifactText.parse(result))
        }
    }

    /** Reads a granted terminal artifact preview in [worktree] on [host] (`files.readTerminalArtifactPreview`). */
    fun readTerminalArtifactPreview(
        host: String,
        worktree: String,
        grantId: String,
        absolutePath: String,
        onError: (String) -> Unit,
        onDone: (TerminalArtifactPreview) -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildTerminalArtifactParams(
            worktree = worktreeSelector(cleanWorktree),
            grantId = grantId,
            absolutePath = absolutePath,
        ) ?: return onError("Invalid terminal artifact request")
        client.call("files.readTerminalArtifactPreview", params, hostSelector(host), onError) { result ->
            onDone(TerminalArtifactPreview.parse(result))
        }
    }

    /** Reads one byte chunk of a granted terminal artifact in [worktree] on [host] (`files.readTerminalArtifactChunk`). */
    fun readTerminalArtifactChunk(
        host: String,
        worktree: String,
        grantId: String,
        absolutePath: String,
        offset: Int,
        length: Int = 32_768,
        onError: (String) -> Unit,
        onDone: (TerminalArtifactChunk?) -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildTerminalArtifactChunkParams(
            worktree = worktreeSelector(cleanWorktree),
            grantId = grantId,
            absolutePath = absolutePath,
            offset = offset,
            length = length,
        ) ?: return onError("Invalid terminal artifact chunk request")
        client.call("files.readTerminalArtifactChunk", params, hostSelector(host), onError) { result ->
            onDone(TerminalArtifactChunk.parse(result, fallbackOffset = offset))
        }
    }

    /** Creates a directory without overwriting existing entries in [worktree] on [host] (`files.createDir`). */
    fun createWorkspaceDir(
        host: String,
        worktree: String,
        relativePath: String,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildFileCreateParams(
            worktree = worktreeSelector(cleanWorktree),
            relativePath = relativePath,
        ) ?: return onError("Invalid directory path")
        client.call("files.createDir", params, hostSelector(host), onError) { onDone() }
    }

    /** Creates a file without overwriting existing entries in [worktree] on [host] (`files.createFile`). */
    fun createWorkspaceFile(
        host: String,
        worktree: String,
        relativePath: String,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildFileCreateParams(
            worktree = worktreeSelector(cleanWorktree),
            relativePath = relativePath,
        ) ?: return onError("Invalid file path")
        client.call("files.createFile", params, hostSelector(host), onError) { onDone() }
    }

    /** Renames a file or directory without clobbering in [worktree] on [host] (`files.rename`). */
    fun renameWorkspaceFile(
        host: String,
        worktree: String,
        oldRelativePath: String,
        newRelativePath: String,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildFileRenameParams(
            worktree = worktreeSelector(cleanWorktree),
            oldRelativePath = oldRelativePath,
            newRelativePath = newRelativePath,
        ) ?: return onError("Invalid rename path")
        client.call("files.rename", params, hostSelector(host), onError) { onDone() }
    }

    /** Copies a file or directory without clobbering in [worktree] on [host] (`files.copy`). */
    fun copyWorkspaceFile(
        host: String,
        worktree: String,
        sourceRelativePath: String,
        destinationRelativePath: String,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildFileCopyParams(
            worktree = worktreeSelector(cleanWorktree),
            sourceRelativePath = sourceRelativePath,
            destinationRelativePath = destinationRelativePath,
        ) ?: return onError("Invalid copy path")
        client.call("files.copy", params, hostSelector(host), onError) { onDone() }
    }

    /** Previews servers parsed from pasted MCP configuration on [host] (`mcpServers.previewPaste`). */
    fun previewMcpPaste(
        host: String,
        source: String,
        onError: (String) -> Unit,
        onDone: (List<McpPastePreviewServer>) -> Unit,
    ) {
        val params = buildMcpPreviewPasteParams(source) ?: return onError("Invalid MCP paste source")
        client.call("mcpServers.previewPaste", params, hostSelector(host), onError) { result ->
            onDone(McpPastePreviewServer.parseList(result))
        }
    }

    /** Copies an MCP server entry on [host] (`mcpServers.copy`). */
    fun copyMcpServer(
        host: String,
        key: String,
        onError: (String) -> Unit,
        onDone: (JSONObject) -> Unit,
    ) {
        val params = buildMcpCopyParams(key) ?: return onError("Invalid MCP server key")
        client.call("mcpServers.copy", params, hostSelector(host), onError, onDone)
    }

    /** Focuses a terminal tab on [host] (`terminal.focus`). */
    fun focusTerminal(
        host: String,
        terminal: String,
        navigation: String = "caller",
        onError: (String) -> Unit,
        onDone: (TerminalFocusResult) -> Unit,
    ) {
        val params = buildTerminalFocusParams(terminal = terminal, navigation = navigation)
            ?: return onError("Invalid terminal focus request")
        client.call("terminal.focus", params, hostSelector(host), onError) { result ->
            onDone(TerminalFocusResult.parse(result))
        }
    }

    /** Sets the display mode of [terminal] on [host] (`terminal.setDisplayMode`). */
    fun setTerminalDisplayMode(
        host: String,
        terminal: String,
        mode: String,
        clientId: String? = null,
        cols: Int? = null,
        rows: Int? = null,
        onError: (String) -> Unit,
        onDone: (TerminalDisplayModeResult?) -> Unit,
    ) {
        val params = buildTerminalDisplayModeParams(
            terminal = terminal,
            mode = mode,
            clientId = clientId,
            cols = cols,
            rows = rows,
        ) ?: return onError("Invalid terminal display mode request")
        client.call("terminal.setDisplayMode", params, hostSelector(host), onError) { result ->
            onDone(TerminalDisplayModeResult.parse(result))
        }
    }

    /** Updates the viewport dimensions reported for [terminal] on [host] (`terminal.updateViewport`). */
    fun updateTerminalViewport(
        host: String,
        terminal: String,
        clientId: String,
        cols: Int,
        rows: Int,
        claim: Boolean = false,
        onError: (String) -> Unit,
        onDone: (TerminalViewportUpdateResult) -> Unit,
    ) {
        val params = buildTerminalViewportParams(
            terminal = terminal,
            clientId = clientId,
            cols = cols,
            rows = rows,
            claim = claim,
        ) ?: return onError("Invalid terminal viewport request")
        client.call("terminal.updateViewport", params, hostSelector(host), onError) { result ->
            onDone(TerminalViewportUpdateResult.parse(result))
        }
    }

    /** Saves a sparse-checkout preset for [repoId] on [host] (`repo.saveSparsePreset`). */
    fun saveRepoSparsePreset(
        host: String,
        repoId: String,
        name: String,
        directories: List<String>,
        id: String? = null,
        onError: (String) -> Unit,
        onDone: (SavedSparsePresetResult?) -> Unit,
    ) {
        val cleanRepoId = repoId.trim().ifEmpty { return onError("Missing repository") }
        val params = buildSaveSparsePresetParams(
            repoId = repoSelector(cleanRepoId),
            name = name,
            directories = directories,
            id = id,
        ) ?: return onError("Invalid sparse preset request")
        client.call("repo.saveSparsePreset", params, hostSelector(host), onError) { result ->
            onDone(SavedSparsePresetResult.parse(result))
        }
    }

    /** Updates strictly allowlisted safe preferences for [repoId] on [host] (`repo.update`). */
    fun updateRepoSafePrefs(
        host: String,
        repoId: String,
        updates: RepoSafeUpdates,
        onError: (String) -> Unit,
        onDone: (JSONObject) -> Unit,
    ) {
        val cleanRepoId = repoId.trim().ifEmpty { return onError("Missing repository") }
        val params = buildRepoSafeUpdateParams(
            repoId = repoSelector(cleanRepoId),
            updates = updates,
        ) ?: return onError("Invalid repository update")
        client.call("repo.update", params, hostSelector(host), onError, onDone)
    }

    /** Creates a metadata-only folder workspace on [host] (`folderWorkspace.create`). */
    fun createFolderWorkspace(
        host: String,
        projectGroupId: String,
        name: String? = null,
        folderPath: String? = null,
        connectionId: String? = null,
        onError: (String) -> Unit,
        onDone: (FolderWorkspaceCreateResult) -> Unit,
    ) {
        val params = buildFolderWorkspaceCreateParams(
            projectGroupId = projectGroupId,
            name = name,
            folderPath = folderPath,
            connectionId = connectionId,
        ) ?: return onError("Invalid folder workspace request")
        client.call("folderWorkspace.create", params, hostSelector(host), onError) { result ->
            onDone(FolderWorkspaceCreateResult.parse(result))
        }
    }

    /** Cancels an in-flight subscription RPC so its `ready` frame triggers [onReadyUnsubscribe]. */
    internal fun cancelPendingSubscription(rpcId: String, onReadyUnsubscribe: (JSONObject) -> Unit) {
        client.cancelPendingSubscription(rpcId, onReadyUnsubscribe)
    }

    // ---------------------------------------------------------------------------
    // Round 101 RPC wrappers
    // ---------------------------------------------------------------------------

    /** Navigates the targeted browser page backward on [host] (`browser.back`). */
    fun browserBack(
        host: String,
        worktree: String? = null,
        page: String? = null,
        expectUrl: String? = null,
        onError: (String) -> Unit,
        onDone: (BrowserPageResult?) -> Unit,
    ) {
        val params = buildBrowserTargetParams(worktree = worktree, page = page, expectUrl = expectUrl)
            ?: return onError("Invalid browser target")
        client.call("browser.back", params, hostSelector(host), onError) { result ->
            onDone(BrowserPageResult.parse(result))
        }
    }

    /** Navigates the targeted browser page forward on [host] (`browser.forward`). */
    fun browserForward(
        host: String,
        worktree: String? = null,
        page: String? = null,
        expectUrl: String? = null,
        onError: (String) -> Unit,
        onDone: (BrowserPageResult?) -> Unit,
    ) {
        val params = buildBrowserTargetParams(worktree = worktree, page = page, expectUrl = expectUrl)
            ?: return onError("Invalid browser target")
        client.call("browser.forward", params, hostSelector(host), onError) { result ->
            onDone(BrowserPageResult.parse(result))
        }
    }

    /** Reloads the targeted browser page on [host] (`browser.reload`). */
    fun browserReload(
        host: String,
        worktree: String? = null,
        page: String? = null,
        expectUrl: String? = null,
        ignoreCache: Boolean = false,
        onError: (String) -> Unit,
        onDone: (BrowserPageResult?) -> Unit,
    ) {
        val params = buildBrowserReloadParams(
            worktree = worktree,
            page = page,
            expectUrl = expectUrl,
            ignoreCache = ignoreCache,
        ) ?: return onError("Invalid browser reload request")
        client.call("browser.reload", params, hostSelector(host), onError) { result ->
            onDone(BrowserPageResult.parse(result))
        }
    }

    /** Stops loading the targeted browser page on [host] (`browser.stop`). */
    fun browserStop(
        host: String,
        worktree: String? = null,
        page: String? = null,
        onError: (String) -> Unit,
        onDone: (BrowserPageResult?) -> Unit,
    ) {
        val params = buildBrowserTargetParams(worktree = worktree, page = page)
            ?: return onError("Invalid browser target")
        client.call("browser.stop", params, hostSelector(host), onError) { result ->
            onDone(BrowserPageResult.parse(result))
        }
    }

    /** Navigates the targeted browser page to safe web [url] on [host] (`browser.goto`). */
    fun browserGoto(
        host: String,
        url: String,
        worktree: String? = null,
        page: String? = null,
        expectUrl: String? = null,
        onError: (String) -> Unit,
        onDone: (BrowserPageResult?) -> Unit,
    ) {
        val params = buildBrowserGotoParams(
            url = url,
            worktree = worktree,
            page = page,
            expectUrl = expectUrl,
        ) ?: return onError("Invalid browser URL")
        client.call("browser.goto", params, hostSelector(host), onError) { result ->
            onDone(BrowserPageResult.parse(result))
        }
    }

    /** Creates a browser tab on [host] scoped to the calling device (`browser.tabCreate`). */
    fun browserCreateTab(
        host: String,
        url: String? = null,
        worktree: String? = null,
        profileId: String? = null,
        activate: Boolean = true,
        onError: (String) -> Unit,
        onDone: (BrowserTabCreatedResult?) -> Unit,
    ) {
        val params = buildBrowserTabCreateParams(
            url = url,
            worktree = worktree,
            profileId = profileId,
            activate = activate,
        ) ?: return onError("Invalid browser tab request")
        client.call("browser.tabCreate", params, hostSelector(host), onError) { result ->
            onDone(BrowserTabCreatedResult.parse(result))
        }
    }

    /** Dismisses an active JavaScript dialog on the targeted browser page on [host] (`browser.dialogDismiss`). */
    fun browserDismissDialog(
        host: String,
        worktree: String? = null,
        page: String? = null,
        expectUrl: String? = null,
        onError: (String) -> Unit,
        onDone: (BrowserDialogDismissResult?) -> Unit,
    ) {
        val params = buildBrowserTargetParams(worktree = worktree, page = page, expectUrl = expectUrl)
            ?: return onError("Invalid browser target")
        client.call("browser.dialogDismiss", params, hostSelector(host), onError) { result ->
            onDone(BrowserDialogDismissResult.parse(result))
        }
    }

    /** Sets or resets the viewport size on the targeted browser page on [host] (`browser.viewport`). */
    fun browserSetViewport(
        host: String,
        worktree: String? = null,
        page: String? = null,
        width: Int? = null,
        height: Int? = null,
        deviceScaleFactor: Double? = null,
        mobile: Boolean? = null,
        reset: Boolean = false,
        onError: (String) -> Unit,
        onDone: (BrowserViewportResult?) -> Unit,
    ) {
        val params = buildBrowserViewportParams(
            worktree = worktree,
            page = page,
            width = width,
            height = height,
            deviceScaleFactor = deviceScaleFactor,
            mobile = mobile,
            reset = reset,
        ) ?: return onError("Invalid browser viewport request")
        client.call("browser.viewport", params, hostSelector(host), onError) { result ->
            onDone(BrowserViewportResult.parse(result))
        }
    }

    /** Checks whether a repository clone destination is free on [host] (`repo.checkCloneTarget`). */
    fun checkRepoCloneTarget(
        host: String,
        url: String,
        destination: String,
        folderName: String? = null,
        onError: (String) -> Unit,
        onDone: (CloneTargetCheckResult?) -> Unit,
    ) {
        val params = buildCheckCloneTargetParams(
            url = url,
            destination = destination,
            folderName = folderName,
        ) ?: return onError("Invalid clone target request")
        client.call("repo.checkCloneTarget", params, hostSelector(host), onError) { result ->
            onDone(CloneTargetCheckResult.parse(result))
        }
    }

    /** Registers an existing directory or repository on [host] (`repo.add`). */
    fun addExistingRepo(
        host: String,
        path: String,
        kind: String? = null,
        displayName: String? = null,
        onError: (String) -> Unit,
        onDone: (RepoAdmissionResult?) -> Unit,
    ) {
        val params = buildRepoAddParams(
            path = path,
            kind = kind,
            displayName = displayName,
        ) ?: return onError("Invalid repository add request")
        client.call("repo.add", params, hostSelector(host), onError) { result ->
            onDone(RepoAdmissionResult.parse(result))
        }
    }

    /** Creates and registers a new repository or folder on [host] (`repo.create`). */
    fun createNewRepo(
        host: String,
        parentPath: String,
        name: String,
        kind: String? = null,
        onError: (String) -> Unit,
        onDone: (RepoAdmissionResult?) -> Unit,
    ) {
        val params = buildRepoCreateParams(
            parentPath = parentPath,
            name = name,
            kind = kind,
        ) ?: return onError("Invalid repository create request")
        client.call("repo.create", params, hostSelector(host), onError) { result ->
            onDone(RepoAdmissionResult.parse(result))
        }
    }

    /** Writes UTF-8 [content] to [relativePath] in [worktree] on [host] only if the disk signature still matches (`files.writeIfUnchanged`). */
    fun writeFileIfUnchanged(
        host: String,
        worktree: String,
        relativePath: String,
        content: String,
        expectedSignature: String,
        onError: (String) -> Unit,
        onDone: (FileWriteIfUnchangedResult) -> Unit,
    ) {
        val cleanWorktree = worktree.trim().ifEmpty { return onError("Missing worktree") }
        val params = buildWriteIfUnchangedParams(
            worktree = worktreeSelector(cleanWorktree),
            relativePath = relativePath,
            content = content,
            expectedSignature = expectedSignature,
        ) ?: return onError("Invalid file write request")
        client.call("files.writeIfUnchanged", params, hostSelector(host), onError) { result ->
            onDone(FileWriteIfUnchangedResult.parse(result))
        }
    }

    /** Reads safe Composio key metadata on [host] without requesting secret values (`bots.composio.key`). */
    fun loadBotComposioKeyInfo(
        host: String,
        onError: (String) -> Unit,
        onDone: (BotComposioKeyInfo?) -> Unit,
    ) {
        client.call("bots.composio.key", null, hostSelector(host), onError) { result ->
            onDone(BotComposioKeyInfo.parse(result))
        }
    }

    /** Waits for [terminal] on [host] to satisfy [condition] (`terminal.wait`). */
    fun waitForTerminal(
        host: String,
        terminal: String,
        condition: String,
        timeoutMs: Long = 45_000L,
        expectedIncarnationId: String? = null,
        onError: (String) -> Unit,
        onDone: (TerminalWaitResult?) -> Unit,
    ): String {
        val params = buildTerminalWaitParams(
            terminal = terminal,
            condition = condition,
            timeoutMs = timeoutMs,
            expectedIncarnationId = expectedIncarnationId,
        ) ?: run {
            onError("Invalid terminal wait request")
            return ""
        }
        return client.call("terminal.wait", params, hostSelector(host), onError) { result ->
            onDone(TerminalWaitResult.parse(result))
        }
    }

    /** Cancels an in-flight RPC returned by methods such as [waitForTerminal]. */
    fun cancelCall(callId: String?) {
        callId?.takeIf { it.isNotBlank() }?.let(client::forget)
    }

    /** Updates dictation preferences on the paired desktop (`speech.dictation.setup`). */
    fun updateSpeechDictationSetup(
        enabled: Boolean? = null,
        modelId: String? = null,
        dictationMode: String? = null,
        dictationHoldToRecord: Boolean? = null,
        locale: String? = null,
        onError: (String) -> Unit,
        onDone: (SpeechModelsListResult) -> Unit,
    ) {
        val params = buildSpeechDictationSetupParams(
            enabled = enabled,
            modelId = modelId,
            dictationMode = dictationMode,
            dictationHoldToRecord = dictationHoldToRecord,
            locale = locale,
        ) ?: return onError("Invalid dictation setup request")
        client.call("speech.dictation.setup", params, null, onError) { result ->
            onDone(SpeechModelsListResult.parse(result))
        }
    }

    private fun Bot.params() = JSONObject().put("botId", id)

    private fun update(bot: Bot, change: (BotState) -> BotState) {
        states[bot.key]?.let { states[bot.key] = change(it) }
    }

    private fun read(
        method: String, params: JSONObject?, host: String?, what: String,
        onError: (String) -> Unit = { why -> problems = problems + "$what: $why" },
        onResult: (JSONObject) -> Unit,
    ) {
        val mine = round
        pending++
        client.call(
            method, params, host,
            onError = { why ->
                if (mine != this.round) return@call
                onError(why)
                finished(mine)
            },
        ) { result ->
            if (mine != this.round) return@call
            onResult(result)
            finished(mine)
        }
    }

    private fun finished(round: Int) {
        if (round != this.round) return
        pending--
        val allBotsListed = primaryAnsweredRound == round &&
            hostsListResolved &&
            expectedBotLists > 0 &&
            succeededBotLists == expectedBotLists
        // Only a full, clean read proves that a bot is gone.
        if (!loading && problems.isEmpty() && allBotsListed) {
            states.keys.retainAll(seen)
            upNextSeenRound.keys.retainAll(seen)
            itemsGenByBot.keys.retainAll(seen)
            automationsGenByBot.keys.retainAll(seen)
        }
        onChange()
    }

    private fun JSONObject.capabilities(): Set<String> =
        optJSONArray("capabilities")?.let { all -> (0 until all.length()).mapNotNull { all.opt(it) as? String }.toSet() }.orEmpty()

    private fun JSONObject.items() = optJSONArray("items").objects().mapNotNull(Item::parseOrNull)

    private class MetadataCache<K, T>(
        private val now: () -> Long,
        private val ttlMs: Long = METADATA_CACHE_TTL_MS,
        private val maxEntries: Int = 64,
        private val maxWaitersPerKey: Int = 16,
    ) {
        private data class Entry<T>(val fetchedAt: Long, val value: T)
        private data class Pending<T>(
            val gen: Long,
            val waiters: MutableList<Pair<(String) -> Unit, (T) -> Unit>>,
        )

        private val entries = object : LinkedHashMap<K, Entry<T>>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Entry<T>>?): Boolean =
                size > maxEntries
        }
        private val inFlight = HashMap<K, Pending<T>>()
        private var nextGen = 0L

        private fun bypassFetch(
            onError: (String) -> Unit,
            onDone: (T) -> Unit,
            fetch: (onFail: (String) -> Unit, onOk: (T) -> Unit) -> Unit,
        ) {
            var settled = false
            fetch(
                { err ->
                    if (settled) return@fetch
                    settled = true
                    onError(err)
                },
                { value ->
                    if (settled) return@fetch
                    settled = true
                    onDone(value)
                },
            )
        }

        fun get(
            key: K,
            force: Boolean,
            onError: (String) -> Unit,
            onDone: (T) -> Unit,
            fetch: (onFail: (String) -> Unit, onOk: (T) -> Unit) -> Unit,
        ) {
            if (!force) {
                val cached = entries[key]
                if (cached != null && (now() - cached.fetchedAt) in 0 until ttlMs) {
                    onDone(cached.value)
                    return
                }
                val existing = inFlight[key]
                if (existing != null) {
                    if (existing.waiters.size < maxWaitersPerKey) {
                        existing.waiters.add(onError to onDone)
                        return
                    }
                    bypassFetch(onError, onDone, fetch)
                    return
                }
            }
            if (key !in inFlight && inFlight.size >= maxEntries) {
                bypassFetch(onError, onDone, fetch)
                return
            }
            val gen = ++nextGen
            val pending = Pending(gen, mutableListOf(onError to onDone))
            inFlight[key] = pending
            var settled = false
            try {
                fetch(
                    { err ->
                        if (settled) return@fetch
                        settled = true
                        if (inFlight[key] === pending) inFlight.remove(key)
                        pending.waiters.toList().also { pending.waiters.clear() }.forEach { it.first(err) }
                    },
                    { value ->
                        if (settled) return@fetch
                        settled = true
                        val current = inFlight[key]
                        if (current === pending && current.gen == gen) {
                            inFlight.remove(key)
                            entries[key] = Entry(now(), value)
                        }
                        pending.waiters.toList().also { pending.waiters.clear() }.forEach { it.second(value) }
                    },
                )
            } catch (e: RuntimeException) {
                if (!settled) {
                    settled = true
                    if (inFlight[key] === pending) inFlight.remove(key)
                    val msg = e.message ?: "Request failed"
                    pending.waiters.toList().also { pending.waiters.clear() }.forEach { it.first(msg) }
                }
                throw e
            }
        }

        fun invalidate(key: K) {
            entries.remove(key)
            inFlight.remove(key)
        }

        fun invalidateMatching(pred: (K) -> Boolean) {
            entries.keys.removeAll(pred)
            inFlight.keys.removeAll(pred)
        }

        fun retainKeys(predicate: (K) -> Boolean) {
            entries.keys.retainAll(predicate)
            inFlight.keys.retainAll(predicate)
        }
    }

    companion object {
        fun newRequestId(): String = UUID.randomUUID().toString()

        internal fun coversAlertKey(fresh: Set<String>, alertKey: String): Boolean {
            if ("/paired-ask/" in alertKey) return "paired-ask:${alertKey.substringBefore('/')}" in fresh
            val chat = "/chat/" in alertKey
            return fresh.any { alertKey.startsWith(it) && it.endsWith("/chat/") == chat }
        }

        const val MOST_PROJECTS = 1000
        private const val STUCK_MS = 30_000L
        private const val METADATA_TTL_MS = 5 * 60_000L
        private const val RELAY = "mobile.desktop-relay.v1"
        private const val ITEMS = "bots.items.v1"
        private const val REQUEST_ID = "bots.item-comment-request-id.v1"
        private const val QUESTION_ID = "bots.item-comment-question-id.v1"
        private const val NO_REASON = "bots.item-cancel-no-reason.v1"
        private const val LAUNCH = "agent.launch.v2"
        private const val LAUNCH_REPLAY = "agent.launch.replay-required.v1"
        const val RESTART_RESUME = "agent-session.restart-resume.phone.v1"
        const val UPDATER_MOBILE = "updater.mobile.v1"
        const val UPDATER_REMOTE_CONTROL = "updater.remote-control.v1"
        const val CLI_UPDATE_MOBILE = "agent-cli-update.mobile.v1"
        const val CLIENT_AGENT_ASKS = "orchestration.client-agent-asks.v1"
        const val SKILLS_DISCOVER_COMPACT = "skills.discover-compact.v1"
        const val SKILLS_DISCOVER_WORKSPACE = "skills.discover-workspace.v1"
        private const val CLOSED_SHOWN = 10
        private const val RECENT_COMMITS = 12
        private const val RECENT_ISSUES = 15
        private const val RECENT_WORK_ITEMS = 32
        private const val WORK_ITEM_COUNT_CACHE_MAX = 64
        private const val WORK_ITEM_COUNT_CACHE_TTL_MS = 120_000L
        private const val MARKED_CODER_READ_MAX = 512
        private const val METADATA_CACHE_TTL_MS = 15_000L
        private const val MAX_ARTIFACT_CURSOR_LEN = 2_048
        private const val MAX_VAULT_TITLE_SESSION_ID_LEN = 512
        private const val MAX_VAULT_TITLE_PATH_LEN = 32_768
        private const val MAX_GIT_CHECK_IGNORED_PATHS = 2_000
        private const val MAX_REPO_ICON_IDS = 16
        private const val MAX_ROUND95_LIST_LIMIT = 100
        private val FULL_OID = Regex("^(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})$")
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        private val JIRA_KEY = Regex("^[A-Za-z][A-Za-z0-9]+-\\d+$")
        private val WORK_ITEM_MERGED_FILTER = Regex("""(?:^|\s)(?:is|state):merged(?=$|\s)""", RegexOption.IGNORE_CASE)
        private val QUALIFIED_BRANCH_PREFIX = Regex("^refs/(?:heads/|remotes/[^/]+/)")
        private val REMOTE_SHORTCUT_PREFIX = Regex("^(?:origin|upstream)/")
        private val PR_FILE_STATUSES = setOf("added", "removed", "modified", "renamed", "copied", "changed", "unchanged")
        private val GITHUB_PROJECT_OWNER_TYPES = setOf("organization", "user")
        private val GITHUB_PROJECT_WORK_ITEM_TYPES = setOf("issue", "pr")
        private val GITHUB_PROJECT_ITEM_STATES = setOf("open", "closed")
        private val MANAGED_DATA_ACCOUNT_PROVIDERS = setOf("opencode", "devin")
        private val RUNTIME_NAVIGATION_TARGETS = setOf("caller", "host", "clients", "all")
        private val SESSION_TAB_FILE_MODES = setOf("edit", "diff")
        private val MCP_PROBLEMS_SCOPES = setOf("all", "remote")
        private val MCP_PROBLEMS_AGENTS = setOf("claude", "codex")
        private val MCP_PROBLEMS_REQUEST_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
        private const val MAX_JIRA_STATUS_FILTERS = 50
        private const val MAX_JIRA_STATUS_NAME_LENGTH = 128
        private const val MAX_BOT_SKILL_PROJECT_IDS = 500
        private const val MAX_BOT_CHATS_OWN_IDS = 500
        private const val MAX_BOT_OFFER_ANSWER_LENGTH = 100_000
        private const val MAX_FILE_CHUNK_BYTES = 512 * 1024
        private const val MAX_PATHS_EXIST_BATCH = 128
        private const val MAX_FILE_PATH_LENGTH = 4_096
        private const val MAX_REPO_SEARCH_REFS_LIMIT = 1_000
        private const val MAX_MCP_PROBLEM_IDS = 256
        private const val MAX_PICTURE_BASE64_CHARS = 8 * 1024 * 1024
        private val HTTPS_PREVIEW_SCHEMES = setOf("https")
        private const val MAX_HTTPS_PREVIEW_URL_LENGTH = 2048
        private val MAX_INT_BIG_INT: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())

        private fun exactNonNegativeInt(raw: Any?): Int? = when (raw) {
            is Byte -> raw.toInt().takeIf { it >= 0 }
            is Short -> raw.toInt().takeIf { it >= 0 }
            is Int -> raw.takeIf { it >= 0 }
            is Long -> raw.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            is BigInteger -> raw.takeIf { it.signum() >= 0 && it <= MAX_INT_BIG_INT }?.toInt()
            is BigDecimal -> try {
                raw.intValueExact().takeIf { it >= 0 }
            } catch (_: ArithmeticException) {
                null
            }
            is Double -> raw.takeIf {
                it.isFinite() && it >= 0.0 && it <= Int.MAX_VALUE.toDouble() && Math.rint(it) == it
            }?.toInt()
            is Float -> raw.toDouble().takeIf {
                it.isFinite() && it >= 0.0 && it <= Int.MAX_VALUE.toDouble() && Math.rint(it) == it
            }?.toInt()
            else -> null
        }

        private fun cleanStringList(values: List<String>?): List<String> =
            values.orEmpty()
                .mapNotNull { it.trim().ifEmpty { null } }
                .distinct()

        private fun hostSelector(host: String): String? =
            host.trim().ifEmpty { null }

        private fun worktreeSelector(worktreeId: String): String =
            if (
                worktreeId.startsWith("id:") ||
                worktreeId.startsWith("folder:") ||
                worktreeId.startsWith("path:")
            ) {
                worktreeId
            } else {
                "id:$worktreeId"
            }

        private fun repoSelector(repoId: String): String =
            if (
                repoId.startsWith("id:") ||
                repoId.startsWith("path:") ||
                repoId.startsWith("name:")
            ) {
                repoId
            } else {
                "id:$repoId"
            }

        private fun isAllowedHttpsPreviewUrl(url: String): Boolean {
            if (url.any { it.isWhitespace() || it == '\u00A0' || it == '\u2007' || it == '\u202F' }) return false
            return normalizeSafeUrl(url, HTTPS_PREVIEW_SCHEMES, maxLen = MAX_HTTPS_PREVIEW_URL_LENGTH) != null
        }

        private fun normalizeHostedReviewRef(raw: String, stripRemoteShortcut: Boolean): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return if (trimmed.startsWith("refs/")) {
                trimmed.replaceFirst(QUALIFIED_BRANCH_PREFIX, "").trim()
            } else if (stripRemoteShortcut) {
                trimmed.replaceFirst(REMOTE_SHORTCUT_PREFIX, "").trim()
            } else {
                trimmed
            }
        }
    }
}
