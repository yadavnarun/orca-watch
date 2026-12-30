package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Base64
import java.util.LinkedHashMap
import java.util.UUID
import org.json.JSONObject

/** One model offered by a chat's provider, and its supported effort levels. */
data class ModelOption(val id: String, val label: String, val efforts: List<String>)

/** File-restore checkpoint availability reported by `agentSession.rewindCheckpoint`. */
data class RewindCheckpointResult(
    val canRestoreFiles: Boolean,
    val reason: String? = null,
) {
    /** Short watch-friendly explanation when [canRestoreFiles] is false. */
    val shortReason: String?
        get() = when (reason) {
            "no-checkpoint" -> "No file checkpoint"
            "non-git" -> "Not a git repo"
            "checkpoint-unavailable" -> "Checkpoint unavailable"
            "workspace-busy" -> "Workspace busy"
            "capture-failed" -> "Checkpoint failed"
            "unsupported" -> "Not supported"
            else -> reason?.takeIf { it.isNotBlank() }
        }

    companion object {
        fun parse(json: JSONObject): RewindCheckpointResult? {
            val canRestore = json.opt("canRestoreFiles") as? Boolean ?: return null
            return RewindCheckpointResult(
                canRestoreFiles = canRestore,
                reason = if (canRestore) null else json.text("reason"),
            )
        }
    }
}

/** Outcome reported by `agentSession.queuedMessageEditHold`. */
sealed interface QueuedEditHoldOutcome {
    data class Held(val fingerprint: String, val leaseDurationMs: Long, val remainingMs: Long) : QueuedEditHoldOutcome
    data class Ended(val status: String) : QueuedEditHoldOutcome
}

/** Outcome reported by `agentSession.queuedMessageUpdate`. */
sealed interface QueuedUpdateOutcome {
    data class Saved(val status: String, val messageId: String, val fingerprint: String) : QueuedUpdateOutcome
    data class Rejected(val status: String, val messageId: String, val disposition: String? = null) : QueuedUpdateOutcome
}

/** One open chat with a bot: what was said, what it waits on, and sending to it. */
class BotChat(
    private val client: OrcaClient,
    val bot: Bot,
    private val onChange: (BotChat) -> Unit,
    initiallyShown: Boolean = false,
) {
    private var state = ChatState()
    var sessionId: String? = null
        private set
    private var subscription: String? = null
    private var subscriptionSeq = 0
    private var liveTextViewerId: String? = null
    private var liveTextViewerSeq = 0
    private var liveTextRegistered = false
    private var liveTextOpenedShown = initiallyShown
    private var liveTextTold = initiallyShown
    private var liveTextDesired = initiallyShown
    private var heldSessionId: String? = null
    private var heldHolderId: String? = null
    private var workerSubscription: String? = null
    private var workerDockSubscription: String? = null
    private var workerApprovals: List<WorkerApproval> = emptyList()
    private var pendingWorkers: ArrayList<WorkerApproval>? = null

    private val unsentQueue = ArrayDeque<String>()
    private val acceptedQueuedOps = object : LinkedHashMap<String, Boolean>(MAX_ACCEPTED_QUEUED_OPS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_ACCEPTED_QUEUED_OPS
    }
    private var sessionGeneration = 0
    private val probeCalls = HashSet<String>()
    private val visualImageCalls = HashMap<String, (String) -> Unit>()
    private var activeSendOp: String? = null
    private var sendSeq = 0
    private var lastSettledSendSeq = 0

    /** Accepted by [send] but still waiting for the chat to load. */
    val unsent: String?
        get() = if (unsentQueue.isEmpty()) null else unsentQueue.joinToString("\n")

    /** Unsent text captured right before [stop] cleared it, so callers can recover it. */
    var lastStoppedUnsent: String? = null
        private set

    /** Returns and clears any unsent text captured by the last [stop]. */
    fun takeStoppedUnsent(): String? = lastStoppedUnsent.also { lastStoppedUnsent = null }

    /** True if [operationId] was accepted into Orca's queue without creating a submission. */
    fun wasQueued(operationId: String): Boolean = operationId in acceptedQueuedOps

    var messageId: String? = null
        private set

    var lastQueuedOpId: String? = null
        private set

    var problem: String? = null
        private set

    /** Null until known. The chat can differ from its bot's setting, and the chat's own one is what counts. */
    var asksBeforeActing: Boolean? = null
        private set

    var models: List<ModelOption> = emptyList()
        private set
    var currentModel: String? = null
        private set
    var currentEffort: String? = null
        private set
    var contextPercent: Int? = null
        private set
    var accountUsage: AccountUsage? = null
        private set
    var runningCommand = false
        private set
    var workers: List<WorkerDockEntry> = emptyList()
        private set
    private var rawWorkerDock: JSONObject? = null
    private var workerDockRevision: String? = null
    private var workerDockSeq = 0
    private var latestAppliedDockSeq = 0
    private var workerDockGen = 0
    private var workerApprovalsGen = 0
    private var accountUsageFetchedFor: String? = null
    private var accountUsageLoadingFor: String? = null
    private var accountUsageSupported = false
    var continuing = false
        private set
    var queueBusy = false
        private set
    private var threadGoalReport: ThreadGoalOptionReport? = null
    var optionsLoaded = false
        private set
    var updatingGoal = false
        private set
    var sessionMcp: SessionMcpResult? = null
        private set
    var sessionMcpLoading = false
        private set
    var sessionMcpBusyServer: String? = null
        private set
    private var sessionMcpSeq = 0
    private var sessionMcpCallId: String? = null
    var sessionCommands: SessionCommandsResult? = null
        private set
    var sessionCommandsLoading = false
        private set
    private var sessionCommandsSeq = 0
    private var sessionCommandsCallId: String? = null
    var slackMirror: SlackMirrorState? = null
        private set
    private var slackMirrorLoadedFor: String? = null
    var handoffStatus: AgentHandoffStatus? = null
        private set
    private var handoffLoadedFor: String? = null
    var loadingOlderHistory = false
        private set
    var olderHistoryError: String? = null
        private set
    private var historySeq = 0
    private var historyCallId: String? = null
    private var loadedOlderPages = false
    private var ended = false
    private var resetCount = 0
    val hasOlderHistory: Boolean get() = state.hasOlder && state.oldestCursor != null && isOrcaSessionId(sessionId)
    var rewindSupport: RewindSupport? = null
        private set
    var rewinding = false
        private set
    /** Warning note produced by the last [rewindTo] (such as partial file restore). */
    var lastRewindNote: String? = null
        private set
    /** Returns and clears any warning note produced by the last [rewindTo]. */
    fun takeLastRewindNote(): String? = lastRewindNote.also { lastRewindNote = null }
    private var rewindCheckpointSeq = 0
    private var rewindCheckpointCallId: String? = null
    private var awaitingRewindEpoch: String? = null
    private var awaitingRewindSeq: Long? = null
    private var preRewindSeq: Long? = null
    private val activeEditHolds: MutableSet<Triple<String, String, String>> = LinkedHashSet()
    private val editHoldQueues = HashMap<String, EditHoldQueue>()
    private val currentRequests = CurrentRequestsReader(
        read = { params, onError, onResult ->
            val callId = client.callDetailed("agentSession.currentRequests", params, bot.host.id, onError, onResult)
            val cancel: () -> Unit = { client.forget(callId) }
            cancel
        },
        scheduleRetry = { delayMs, work -> client.schedule(delayMs, work) },
        onChanged = { if (!closed) onChange(this) },
    )

    /** True while awaiting an authoritative `agentSession.currentRequests` read for the current marker. */
    val awaitingCurrentRequests: Boolean get() = currentRequests.state.awaitingAuthority

    /** True while at least one queued-message edit hold is active or being acquired. */
    val hasActiveEditHold: Boolean
        get() {
            if (activeEditHolds.isNotEmpty()) return true
            val session = sessionId ?: return false
            val gen = sessionGeneration
            return editHoldQueues.values.any { queue ->
                val inFlight = queue.inFlightOp
                fun isMatchingAcquire(op: EditHoldOp): Boolean =
                    op.action == "acquire" && !op.cancelled && op.session == session && op.gen == gen
                fun isReleaseFor(candidate: EditHoldOp, target: EditHoldOp): Boolean =
                    candidate.action == "release" &&
                        candidate.session == target.session &&
                        candidate.messageId == target.messageId &&
                        candidate.editId == target.editId
                fun hasReleaseFor(op: EditHoldOp): Boolean =
                    inFlight?.let { isReleaseFor(it, op) } == true ||
                        queue.pending.any { isReleaseFor(it, op) }
                (inFlight != null && isMatchingAcquire(inFlight) && !hasReleaseFor(inFlight)) ||
                    queue.pending.any { isMatchingAcquire(it) && !hasReleaseFor(it) }
            }
        }
    val awaitingRewindReset: Boolean get() = awaitingRewindEpoch != null
    val stateEpoch: String? get() = state.epoch
    val stateSequence: Long? get() = state.sequence
    val canRewindFiles: Boolean
        get() = REWIND_FILES in bot.host.capabilities && isOrcaSessionId(sessionId)
    val canRewind: Boolean
        get() = !closed &&
            !ended &&
            PHONE_REWIND in bot.host.capabilities &&
            rewindSupport?.supported == true &&
            loaded &&
            state.epoch != null &&
            state.fence != null &&
            !working &&
            state.runningTurn == null &&
            !awaitingCurrentRequests &&
            prompt == null &&
            state.queuedMessages.isEmpty() &&
            unsent == null &&
            !runningCommand &&
            !continuing &&
            !stopping &&
            !queueBusy &&
            !updatingGoal &&
            !rewinding &&
            !awaitingRewindReset &&
            isOrcaSessionId(sessionId)
    val rewindTargetIds: Set<String>
        get() = if (canRewind) state.rewindTargetIds(rewindSupport) else emptySet()

    val queuedMessages: List<QueuedMessage> get() = state.queuedMessages
    val queuePauseReason: String? get() = state.queuePauseReason
    val hasResumeEligibleQueue: Boolean get() = state.hasResumeEligibleQueue
    val canQueue: Boolean get() = QUEUED_MESSAGES in bot.host.capabilities
    val canEditQueuedMessages: Boolean get() = QUEUED_MESSAGE_EDIT in bot.host.capabilities && isOrcaSessionId(sessionId)
    fun canEditQueued(msg: QueuedMessage): Boolean =
        canEditQueuedMessages &&
            !closed &&
            !ended &&
            !rewinding &&
            !awaitingRewindReset &&
            !queueBusy &&
            msg.isEditable &&
            state.fence != null
    fun queuedBodyFingerprint(msg: QueuedMessage): String? {
        val session = sessionId ?: return null
        val body = msg.rawBody ?: return null
        return Mutations.queuedMessageBodyFingerprint(session, body)
    }
    val canReorderQueued: Boolean
        get() = !closed &&
            !ended &&
            !rewinding &&
            !awaitingRewindReset &&
            !queueBusy &&
            QUEUED_MESSAGE_REORDER in bot.host.capabilities &&
            sessionId != null &&
            state.fence != null &&
            state.queuedMessages.size >= 2
    val canSendAllQueued: Boolean
        get() {
            if (closed || runningCommand || queueBusy) return false
            val msgs = state.queuedMessages
            if (QUEUE_BATCH !in bot.host.capabilities) return false
            if (msgs.size < 2) return false
            if (state.queueBatchRevision == null) return false
            if (state.queueBatchBlock != null) return false
            if (state.queuePauseReason != null) return false
            if (stopping) return false
            if (awaitingCurrentRequests || prompt != null) return false
            if (msgs.any { it.state != "waiting" || it.paused || it.isCommand || it.text.trimStart().startsWith("/") }) return false
            val activeTurn = state.activeTurnId
            if (working || activeTurn != null) {
                return QUEUE_BATCH_LIVE in bot.host.capabilities &&
                    activeTurn != null &&
                    !activeTurn.startsWith("compact:")
            }
            return true
        }
    val canLoadFullItem: Boolean get() = ITEM_DETAIL in bot.host.capabilities
    val canSkipAsyncQuestions: Boolean get() = SKIP_ASYNC_QUESTIONS in bot.host.capabilities
    val canCancelUsageLimitContinue: Boolean get() = USAGE_LIMIT_CANCEL in bot.host.capabilities
    val canResumeUsageLimitContinue: Boolean get() = USAGE_LIMIT_RESUME in bot.host.capabilities
    val threadGoal: ThreadGoal? get() = state.threadGoal(threadGoalReport)
    val openThreadGoal: ThreadGoal? get() = threadGoal?.takeIf { it.isOpen }
    val canChangeThreadGoal: Boolean get() = threadGoalReport?.hostChanges == true && THREAD_GOAL in bot.host.capabilities
    val hasHostThreadGoalSupport: Boolean get() = threadGoalReport?.hostChanges == true
    val threadGoalElapsedSeconds: Long?
        get() = openThreadGoal?.elapsedSeconds(System.currentTimeMillis(), state.working, state.runningTurnStartedAt)
    val canRename: Boolean get() = RENAME in bot.host.capabilities && isOrcaSessionId(sessionId)
    val canManageMcp: Boolean get() = SESSION_MCP in bot.host.capabilities && isOrcaSessionId(sessionId)
    val canLoadCommands: Boolean get() = isOrcaSessionId(sessionId)

    val modelLabel: String?
        get() = currentModel?.let { id -> models.find { it.id == id }?.label ?: id }

    val availableEfforts: List<String>
        get() = currentModel?.let { id -> models.find { it.id == id }?.efforts }.orEmpty()

    val loaded: Boolean get() = state.fence != null
    val lines: List<Line> get() = state.lines(bot.name, if (loadedOlderPages) Int.MAX_VALUE else MAX_HISTORY, rewindTargetIds)
    val stalledRuns: List<StalledAutomationRun> get() = state.stalledAutomationRuns()
    val offerCards: List<BotOfferCard> get() = state.botOfferCards()
    val requestCards: List<BotRequestCard> get() = state.botRequestCards()
    val working: Boolean get() = unsent != null || state.working || progress == Progress.Working
    val prompt: Prompt?
        get() {
            val authItems = currentRequests.state.items
            val primary = if (authItems != null) {
                authItems.asReversed().firstNotNullOfOrNull(::parsePromptItem)
            } else {
                state.prompt()
            }
            return primary ?: workerApprovals.firstOrNull()?.let(Prompt::WorkerApprove)
        }

    /** What it is doing this moment, in a few words, when it uses a tool. */
    val doing: String? get() = state.doing

    /** How the last message sent from here is getting on. */
    val progress: Progress?
        get() {
            val id = messageId ?: return null
            // Picked up again after so long that Orca no longer lists the message: go by the chat itself.
            if (loaded && !state.knows(id) && resumed) {
                return if (state.working) Progress.Working else Progress.Done(lines.lastOrNull { it.who == bot.name }?.text ?: "Finished")
            }
            return state.progressOf(id)
        }
    private var resumed = false

    /** The bot's main chat, only looked at so far. Looking starts nothing in Orca; the first message does. */
    private var onlyLooking = false
    private var backgroundOnly = false
    private var opening = false
    private var startsNew = false
    private var closed = false

    /** True while Orca has a turn of this chat to stop. */
    val canStop: Boolean get() = state.runningTurn != null && !stopping
    val canContinue: Boolean get() = !ended && CONTINUE_INTERRUPTED in bot.host.capabilities && state.interruptedTurnItemId != null && !working && !continuing
    private var stopping = false

    /** Follows a message sent over an earlier connection, or carried by a launch. */
    fun resume(session: String, message: String, fromEarlier: Boolean = true) {
        messageId = message
        resumed = fromEarlier
        open(session)
    }

    /** Follows a session in lightweight background mode without hold, options, or worker dock RPCs. */
    fun resumeBackground(session: String, message: String? = null) {
        if (closed) return
        if (sessionId == session && subscription != null && !ended) return
        if (message != null) {
            messageId = message
            resumed = true
        }
        openInternal(session, liveTextDesired, background = true)
    }

    fun open(session: String, initiallyShown: Boolean = liveTextDesired) =
        openInternal(session, initiallyShown, background = false)

    private fun openInternal(session: String, initiallyShown: Boolean, background: Boolean) {
        if (closed) return
        if (background && sessionId == session && subscription != null && !ended) {
            return
        }
        if (!background && backgroundOnly && sessionId == session && subscription != null && !ended) {
            backgroundOnly = false
            setLiveTextShown(initiallyShown)
            if (closed || sessionId != session || ended) return
            val gen = sessionGeneration
            val holderId = liveTextViewerId ?: UUID.randomUUID().toString()
            hold(holderId)
            if (closed || gen != sessionGeneration || sessionId != session || ended) return
            readOptions(session)
            if (closed || gen != sessionGeneration || sessionId != session || ended) return
            subscribeWorkerDock(session)
            return
        }
        if (subscription != null) detach()
        liveTextDesired = initiallyShown
        if (sessionId != session) {
            currentRequests.reset()
            releaseActiveEditHold()
            bumpGeneration()
            workerDockGen++
            workerApprovalsGen++
            runningCommand = false
            queueBusy = false
            accountUsage = null
            accountUsageFetchedFor = null
            accountUsageLoadingFor = null
            accountUsageSupported = false
            workers = emptyList()
            rawWorkerDock = null
            workerDockRevision = null
            workerDockSeq = 0
            latestAppliedDockSeq = 0
            threadGoalReport = null
            optionsLoaded = false
            updatingGoal = false
            sessionMcp = null
            sessionCommands = null
            slackMirror = null
            slackMirrorLoadedFor = null
            handoffStatus = null
            handoffLoadedFor = null
            olderHistoryError = null
            loadedOlderPages = false
            rewindSupport = null
            rewinding = false
            lastRewindNote = null
            awaitingRewindEpoch = null
            awaitingRewindSeq = null
            preRewindSeq = null
            acceptedQueuedOps.clear()
            lastStoppedUnsent = null
            lastQueuedOpId = null
        }
        backgroundOnly = background
        ended = false
        sessionId = session
        val viewerId = if (LIVE_TEXT_VIEWER_CAP in bot.host.capabilities) {
            UUID.randomUUID().toString().also {
                liveTextViewerId = it
            }
        } else {
            liveTextViewerId = null
            null
        }
        liveTextViewerSeq = 0
        liveTextRegistered = false
        liveTextOpenedShown = liveTextDesired
        liveTextTold = liveTextDesired
        val params = JSONObject().put("sessionId", session)
        if (viewerId != null) {
            params.put(
                "capabilities",
                JSONObject().put(
                    "liveTextViewer",
                    JSONObject()
                        .put("id", viewerId)
                        .put("shown", liveTextOpenedShown)
                        .put("seq", 0),
                ),
            )
        }
        val gen = sessionGeneration
        if (!background) {
            val holderId = viewerId ?: UUID.randomUUID().toString()
            hold(holderId)
            if (closed || gen != sessionGeneration || sessionId != session || ended) return
            readOptions(session)
            if (closed || gen != sessionGeneration || sessionId != session || ended) return
            subscribeWorkerDock(session)
            if (closed || gen != sessionGeneration || sessionId != session || ended) return
        }
        val subSeq = ++subscriptionSeq
        var openingFramePending = true
        var subEnded = false
        val id = client.call("agentSession.subscribe", params, bot.host.id, ::stop) { event ->
            if (closed || sessionId != session || subSeq != subscriptionSeq) return@call
            val wasWorking = state.working
            val eventType = event.optString("type")
            val isEnd = eventType == "end"
            val reset = eventType == "reset"
            if (isEnd) {
                liveTextRegistered = false
                subEnded = true
                subscription?.let(client::forget)
                subscription = null
            } else if (!liveTextRegistered) {
                liveTextRegistered = true
                if (viewerId != null && liveTextViewerId == viewerId && liveTextDesired != liveTextOpenedShown) {
                    val seq = ++liveTextViewerSeq
                    liveTextTold = liveTextDesired
                    val shownParams = JSONObject()
                        .put("sessionId", session)
                        .put("viewerId", viewerId)
                        .put("shown", liveTextDesired)
                        .put("seq", seq)
                    client.callDetailed("agentSession.liveTextShown", shownParams, bot.host.id, onError = {}) {}
                }
            }
            val prevEpoch = state.epoch
            val prevFence = state.fence
            val hadRetainable = state.hasRetainablePendingPrompt()
            if (isEnd) {
                currentRequests.reset()
                ended = true
                problem = "Orca closed this chat"
                clearWorkers()
                cancelHistoryCall()
                loadedOlderPages = false
                runningCommand = false
                continuing = false
                stopping = false
                updatingGoal = false
                rewinding = false
                queueBusy = false
                lastRewindNote = null
                awaitingRewindEpoch = null
                awaitingRewindSeq = null
                preRewindSeq = null
                releaseActiveEditHold()
                bumpGeneration()
            }
            if (reset) {
                resetCount++
                cancelHistoryCall()
                cancelRewindCheckpointCall()
                loadedOlderPages = false
            }
            if (reset || eventType == "snapshot") {
                currentRequests.invalidate()
            }
            state.apply(
                event,
                activeMessageId = messageId,
                protectedItemIds = protectedItemIds(),
            )
            val waitEpoch = awaitingRewindEpoch
            val waitSeq = awaitingRewindSeq
            val preSeq = preRewindSeq
            val curSeq = state.sequence
            if (waitEpoch != null && (eventType == "reset" || state.epoch != waitEpoch || (waitSeq != null && preSeq != null && waitSeq > preSeq && curSeq != null && curSeq >= waitSeq))) {
                awaitingRewindEpoch = null
                awaitingRewindSeq = null
                preRewindSeq = null
            }
            if (!isEnd) {
                val qualified = qualifyRequestMarker(event, session)
                val epochChanged = prevEpoch != null && state.epoch != prevEpoch
                val fenceChanged = prevFence != null && state.fence != prevFence
                if (openingFramePending || eventType == "snapshot" || reset) {
                    val sameJournal = event.has("fence") && !event.isNull("fence") &&
                        prevFence != null && prevFence == state.fence &&
                        prevEpoch != null && prevEpoch == state.epoch
                    openingFramePending = false
                    currentRequests.onOpeningFrame(
                        sessionId = session,
                        epoch = state.epoch,
                        qualifiedMarker = qualified,
                        sameJournal = sameJournal,
                        retainable = hadRetainable && state.hasRetainablePendingPrompt(),
                    )
                } else {
                    currentRequests.onBatch(
                        sessionId = session,
                        epoch = state.epoch,
                        qualifiedMarker = qualified,
                        epochChanged = epochChanged,
                        fenceChanged = fenceChanged,
                    )
                }
                if (closed || sessionId != session) return@call
            }
            val dockRev = event.optJSONObject("backgroundTasks")?.optJSONObject("workerDock")
                ?.takeIf { it.has("revision") && !it.isNull("revision") }
                ?.opt("revision")?.toString()
            if (!backgroundOnly && !isEnd) {
                if ((wasWorking && !state.working) || reset) {
                    readOptions(session)
                    readWorkerDock(session)
                    if (accountUsageSupported && ACCOUNT_USAGE in bot.host.capabilities) readAccountUsage(session, force = true)
                } else if (dockRev != null && dockRev != workerDockRevision) {
                    readWorkerDock(session)
                }
            }
            if (state.fence != null && !opening && !isEnd && problem == null) drainUnsent()
            onChange(this)
        }
        if (closed || sessionId != session || subSeq != subscriptionSeq || subEnded) {
            client.forget(id)
        } else {
            subscription = id
        }
        if (closed || gen != sessionGeneration || sessionId != session || ended) return
        if (WORKER_APPROVALS in bot.host.capabilities && isOrcaSessionId(session)) {
            val subGen = workerApprovalsGen
            var subEnded = false
            val id = client.call(
                "orchestration.workerApprovalsSubscribe",
                JSONObject().put("party", "orca_session_id:$session"),
                bot.host.id,
                onError = {
                    subEnded = true
                    if (closed || sessionId != session || subGen != workerApprovalsGen) return@call
                    workerSubscription = null
                    pendingWorkers = null
                },
            ) { frame ->
                if (closed || sessionId != session || subGen != workerApprovalsGen) return@call
                when (frame.optString("type")) {
                    "begin" -> pendingWorkers = ArrayList()
                    "approval" -> frame.optJSONObject("entry")?.let(WorkerApproval::parse)?.let { pendingWorkers?.add(it) }
                    "complete" -> {
                        val next = pendingWorkers.orEmpty()
                        pendingWorkers = null
                        if (next != workerApprovals) {
                            workerApprovals = next
                            rawWorkerDock?.let { workers = WorkerDockEntry.parseSnapshot(it, workerApprovals) }
                            onChange(this)
                        }
                    }
                    "end" -> {
                        pendingWorkers = null
                        workerSubscription?.let(client::forget)
                        workerSubscription = null
                        subEnded = true
                        if (workerApprovals.isNotEmpty()) {
                            workerApprovals = emptyList()
                            rawWorkerDock?.let { workers = WorkerDockEntry.parseSnapshot(it, workerApprovals) }
                            onChange(this)
                        }
                    }
                }
            }
            if (closed || sessionId != session || subEnded || subGen != workerApprovalsGen) {
                client.forget(id)
            } else {
                workerSubscription = id
            }
        }
    }

    private fun readOptions(session: String) {
        val gen = sessionGeneration
        client.call("agentSession.options", JSONObject().put("sessionId", session), bot.host.id, onError = {}) { options ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            val current = options.optJSONObject("current")
            val nextAsks = current?.optString("permissionMode") == "ask" &&
                (!current.has("reportedPermissionMode") || current.isNull("reportedPermissionMode") || current.opt("reportedPermissionMode") == "ask")
            val nextModel = current?.text("model") ?: current?.text("reportedModel")
            val nextEffort = current?.text("effort") ?: current?.text("reportedEffort")
            val found = options.optJSONArray("models").objects().mapNotNull { m ->
                val id = m.text("id") ?: return@mapNotNull null
                val efforts = m.optJSONArray("efforts")?.let { all -> (0 until all.length()).mapNotNull { i -> (all.opt(i) as? String)?.takeIf(String::isNotBlank) } }.orEmpty()
                ModelOption(id, m.text("label") ?: id, efforts)
            }
            val nextModels = if (found.isNotEmpty() || options.opt("modelsKnown") != false) found else models
            val nextContext = parseContextPercent(options)
            val nextGoalReport = ThreadGoalOptionReport.parse(options)
            val nextRewind = RewindSupport.parse(options)
            val supportsUsage = options.optBoolean("accountUsage")
            accountUsageSupported = supportsUsage
            val changed = nextAsks != asksBeforeActing ||
                nextModel != currentModel ||
                nextEffort != currentEffort ||
                nextModels != models ||
                nextContext != contextPercent ||
                nextGoalReport != threadGoalReport ||
                nextRewind != rewindSupport ||
                !optionsLoaded
            asksBeforeActing = nextAsks
            currentModel = nextModel
            currentEffort = nextEffort
            models = nextModels
            contextPercent = nextContext
            threadGoalReport = nextGoalReport
            rewindSupport = nextRewind
            optionsLoaded = true
            if (changed) onChange(this)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (supportsUsage && ACCOUNT_USAGE in bot.host.capabilities && accountUsageFetchedFor != session && accountUsageLoadingFor != session) {
                readAccountUsage(session)
            }
        }
    }

    private fun readAccountUsage(session: String, force: Boolean = false) {
        if ((!force && accountUsageFetchedFor == session) || accountUsageLoadingFor == session) return
        val gen = sessionGeneration
        accountUsageLoadingFor = session
        client.call(
            "agentSession.accountUsage",
            JSONObject().put("sessionId", session),
            bot.host.id,
            onError = {
                if (!closed && gen == sessionGeneration && sessionId == session) accountUsageLoadingFor = null
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            accountUsageLoadingFor = null
            accountUsageFetchedFor = session
            val next = AccountUsage.parse(result)
            if (next != accountUsage) {
                accountUsage = next
                onChange(this)
            }
        }
    }

    private fun applyWorkerDock(dock: JSONObject, seq: Int, fromStream: Boolean) {
        val nextRevision = dock.takeIf { it.has("revision") && !it.isNull("revision") }
            ?.opt("revision")?.toString()
        val newRev = nextRevision?.toLongOrNull()
        val curRev = workerDockRevision?.toLongOrNull()
        if (newRev != null && curRev != null && newRev < curRev) return
        if (!fromStream && seq < latestAppliedDockSeq) return
        latestAppliedDockSeq = maxOf(latestAppliedDockSeq, seq)
        rawWorkerDock = dock
        workerDockRevision = nextRevision
        val next = WorkerDockEntry.parseSnapshot(dock, workerApprovals)
        if (next != workers) {
            workers = next
            onChange(this)
        }
    }

    private fun readWorkerDock(session: String) {
        if (closed || !isOrcaSessionId(session)) return
        val dGen = workerDockGen
        val seq = ++workerDockSeq
        val params = JSONObject()
            .put("party", "orca_session_id:$session")
            .put("includeRows", true)
            .put("currentOnly", true)
        client.call("orchestration.workerDockRead", params, bot.host.id, onError = {}) { result ->
            if (closed || workerDockGen != dGen || sessionId != session) return@call
            applyWorkerDock(result, seq, fromStream = false)
        }
    }

    private fun subscribeWorkerDock(session: String) {
        if (closed) return
        cancelWorkerDockSubscription()
        if (!isOrcaSessionId(session)) return
        val dGen = workerDockGen
        val seq = ++workerDockSeq
        val params = JSONObject()
            .put("party", "orca_session_id:$session")
            .put("includeRows", true)
            .put("currentOnly", true)
        var subEnded = false
        val id = client.callDetailed(
            "orchestration.workerDockSubscribe",
            params,
            bot.host.id,
            onError = { _ ->
                val shouldRefresh = !subEnded && !ended && !closed && workerDockGen == dGen && sessionId == session
                subEnded = true
                if (closed || workerDockGen != dGen || sessionId != session) return@callDetailed
                workerDockSubscription = null
                if (shouldRefresh) readWorkerDock(session)
            },
        ) { frame ->
            if (closed || workerDockGen != dGen || sessionId != session) return@callDetailed
            if (frame.optString("type") == "end") {
                workerDockSubscription?.let(client::forget)
                workerDockSubscription = null
                val shouldRefresh = !subEnded && !ended
                subEnded = true
                if (shouldRefresh) readWorkerDock(session)
                return@callDetailed
            }
            applyWorkerDock(frame, seq, fromStream = true)
        }
        if (closed || workerDockGen != dGen || sessionId != session || subEnded) {
            client.forget(id)
        } else if (workerDockSubscription == null) {
            workerDockSubscription = id
        }
    }

    fun refreshWorkers() {
        sessionId?.let(::readWorkerDock)
    }

    fun openWorker(entry: WorkerDockEntry, onError: (String) -> Unit, onLocation: (PartyLocation) -> Unit) {
        if (closed) return
        client.call(
            "orchestration.partyLocation",
            JSONObject().put("address", "dispatch:${entry.dispatchId}"),
            bot.host.id,
            onError = { if (!closed) onError(it) },
        ) { result ->
            if (!closed) onLocation(PartyLocation.parse(result))
        }
    }

    /** Continues a turn interrupted by an Orca stop/update/crash/reboot. */
    fun continueInterrupted(onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        val session = sessionId ?: return
        val turnItemId = state.interruptedTurnItemId ?: return
        if (continuing || closed) return
        if (rewinding || awaitingRewindReset) return onError("Chat is rewinding")
        val gen = sessionGeneration
        continuing = true
        problem = null
        onChange(this)
        if (closed || gen != sessionGeneration || sessionId != session) return
        val params = JSONObject()
            .put("sessionId", session)
            .put("turnItemId", turnItemId)
        client.call(
            "agentSession.continueInterrupted",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                continuing = false
                problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            continuing = false
            if (result.optString("outcome") in setOf("continued", "pending")) {
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onDone()
            } else {
                val why = result.text("reason") ?: "Couldn't continue"
                problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            }
        }
    }

    /** Changes a chat option (such as "model" or "effort") for the next turn. */
    fun setOption(key: String, value: String, onError: (String) -> Unit, onDone: () -> Unit) {
        val session = sessionId ?: return onError("Chat is not open")
        val fence = state.fence ?: return onError("Chat is still loading")
        val gen = sessionGeneration
        problem = null
        val params = Mutations.setOption(session, fence, Mutations.newOperationId(), key, value)
        client.call(
            "agentSession.setOption",
            params,
            bot.host.id,
            onError = { why -> if (!closed && gen == sessionGeneration && sessionId == session) onError(why) },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (!result.optBoolean("ok")) return@call onError(refusal(result))
            if (key == "model") currentModel = value else if (key == "effort") currentEffort = value
            readOptions(session)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            onChange(this)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            onDone()
        }
    }

    /** Runs a conversation command ("clear" or "compact") on this chat. */
    fun runConversationCommand(
        command: String,
        reopenLocally: Boolean = true,
        onError: (String) -> Unit = {},
        onDone: (String?) -> Unit = {},
    ) {
        if (closed || runningCommand) return
        if (rewinding || awaitingRewindReset) return onError("Chat is rewinding")
        if (command !in CONVERSATION_COMMANDS) return onError("Unsupported command")
        val session = sessionId ?: return onError("Chat is not open")
        val fence = state.fence ?: return onError("Chat is still loading")
        val gen = sessionGeneration
        onlyLooking = false
        val params = Mutations.conversationCommand(session, fence, Mutations.newOperationId(), command)
        runningCommand = true
        problem = null
        onChange(this)
        if (closed || gen != sessionGeneration || sessionId != session) return
        client.call(
            "agentSession.conversationCommand",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                runningCommand = false
                problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            runningCommand = false
            if (!result.optBoolean("ok")) {
                val why = refusal(result)
                problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
                return@call
            }
            val value = result.optJSONObject("value")
            val valueError = value?.text("error")
            if (valueError != null) {
                problem = valueError
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(valueError)
                return@call
            }
            val replacement = value?.text("replacementSessionId")
            if (command == "clear") {
                bumpGeneration()
                messageId = null
                resumed = false
                unsentQueue.clear()
                acceptedQueuedOps.clear()
                lastStoppedUnsent = null
                lastQueuedOpId = null
                stopping = false
                continuing = false
                queueBusy = false
                updatingGoal = false
                contextPercent = null
                accountUsage = null
                accountUsageFetchedFor = null
                accountUsageLoadingFor = null
                if (replacement != null) {
                    currentRequests.reset()
                    workerDockGen++
                    workers = emptyList()
                    rawWorkerDock = null
                    workerDockRevision = null
                    workerDockSeq = 0
                    latestAppliedDockSeq = 0
                    threadGoalReport = null
                    optionsLoaded = false
                    sessionMcp = null
                    sessionCommands = null
                    slackMirror = null
                    slackMirrorLoadedFor = null
                    handoffStatus = null
                    handoffLoadedFor = null
                    olderHistoryError = null
                    loadedOlderPages = false
                    rewindSupport = null
                    rewinding = false
                    lastRewindNote = null
                    awaitingRewindEpoch = null
                    awaitingRewindSeq = null
                    preRewindSeq = null
                    releaseActiveEditHold()
                    detach()
                    state = ChatState()
                    if (reopenLocally) {
                        open(replacement)
                        val postOpenGen = sessionGeneration
                        onChange(this)
                        if (closed || postOpenGen != sessionGeneration || sessionId != replacement) return@call
                    } else {
                        sessionId = null
                        val postClearGen = sessionGeneration
                        onChange(this)
                        if (closed || postClearGen != sessionGeneration || sessionId != null) return@call
                    }
                    onDone(replacement)
                } else {
                    val postClearGen = sessionGeneration
                    readOptions(session)
                    if (closed || postClearGen != sessionGeneration || sessionId != session) return@call
                    onChange(this)
                    if (closed || postClearGen != sessionGeneration || sessionId != session) return@call
                    onDone(null)
                }
            } else if (command == "compact") {
                readOptions(session)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onDone(null)
            } else {
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onDone(null)
            }
        }
    }

    /** Shows the bot's main chat, if it has one. [send] has Orca start it when needed. */
    fun lookHome(session: String?) {
        onlyLooking = true
        session?.let(::open)
    }

    /** A chat of its own, which Orca starts with the first message. */
    fun startNew() {
        onlyLooking = true
        startsNew = true
    }

    private fun openHome() {
        if (Coder.isCoder(bot.id)) return
        val gen = sessionGeneration
        onlyLooking = false
        opening = true
        client.call(
            if (startsNew) "bots.session.start" else "bots.chat.open",
            JSONObject().put("botId", bot.id),
            bot.host.id,
            onError = { if (!closed && gen == sessionGeneration) stop(it) },
        ) {
            if (closed || gen != sessionGeneration) return@call
            opening = false
            val session = it.text("sessionId") ?: return@call stop("Orca sent an invalid chat session")
            if (session != sessionId) {
                slackMirror = null
                slackMirrorLoadedFor = null
                handoffStatus = null
                handoffLoadedFor = null
                currentRequests.reset()
                detach()
                state = ChatState()
                open(session)
            } else if (loaded) {
                drainUnsent()
            }
        }
    }

    private fun drainUnsent() {
        if (unsentQueue.isEmpty() || opening || closed || problem != null || rewinding || awaitingRewindReset) return
        val session = sessionId ?: return
        val fence = state.fence ?: return
        val active = state.working || progress == Progress.Working
        if (active && !canQueue) return
        if (active) {
            while (unsentQueue.isNotEmpty() && !closed && problem == null) {
                queueSend(session, fence, unsentQueue.removeFirst())
            }
        } else {
            dispatchSend(session, fence, unsentQueue.removeFirst())
        }
    }

    fun send(text: String) {
        sendTracked(text)
    }

    fun sendTracked(text: String): String? {
        if (rewinding || awaitingRewindReset) return null
        if (onlyLooking) {
            if (Coder.isCoder(bot.id)) return null
            unsentQueue.addLast(text)
            problem = null
            openHome()
            return null
        }
        val session = sessionId
        val fence = state.fence
        val active = state.working || progress == Progress.Working
        if (unsentQueue.isNotEmpty() || opening || session == null || fence == null || (active && !canQueue)) {
            unsentQueue.addLast(text)
            onChange(this)
            return null
        }
        if (active && canQueue) {
            return queueSend(session, fence, text)
        }
        return dispatchSend(session, fence, text)
    }

    private fun dispatchSend(session: String, fence: Int, text: String): String {
        val gen = sessionGeneration
        problem = null
        lastStoppedUnsent = null
        lastQueuedOpId = null
        val operation = Mutations.newOperationId()
        val opSeq = ++sendSeq
        activeSendOp = operation
        messageId = operation
        resumed = false
        client.call(
            "agentSession.send",
            Mutations.send(session, fence, operation, text),
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                if (SEND_RECORDED in bot.host.capabilities && isUncertainDelivery(why)) {
                    confirmSendRecorded(
                        session = session,
                        gen = gen,
                        operation = operation,
                        onRecorded = {
                            if (activeSendOp == operation) {
                                messageId = operation
                                problem = null
                                lastSettledSendSeq = maxOf(lastSettledSendSeq, opSeq)
                                activeSendOp = null
                                onChange(this)
                            }
                        },
                        onNotRecorded = {
                            if (!closed && gen == sessionGeneration && sessionId == session && activeSendOp == operation) stop(why)
                        },
                    )
                    return@call
                }
                stop(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (!result.optBoolean("ok")) {
                stop(refusal(result))
                return@call
            }
            val value = result.optJSONObject("value")
            if (value?.has("submission") == true && !value.isNull("submission")) {
                lastSettledSendSeq = maxOf(lastSettledSendSeq, opSeq)
                if (activeSendOp == operation) activeSendOp = null
            } else if (value?.has("queued") == true && !value.isNull("queued")) {
                acceptedQueuedOps[operation] = true
                lastSettledSendSeq = maxOf(lastSettledSendSeq, opSeq)
                if (messageId == operation) messageId = null
                if (activeSendOp == operation) activeSendOp = null
                onChange(this)
            } else {
                lastSettledSendSeq = maxOf(lastSettledSendSeq, opSeq)
                if (activeSendOp == operation) activeSendOp = null
            }
        }
        return operation
    }

    private fun queueSend(session: String, fence: Int, text: String): String {
        val gen = sessionGeneration
        lastStoppedUnsent = null
        val operation = Mutations.newOperationId()
        val opSeq = ++sendSeq
        lastQueuedOpId = operation
        client.call(
            "agentSession.send",
            Mutations.send(session, fence, operation, text, delivery = "queue-if-active"),
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                if (SEND_RECORDED in bot.host.capabilities && isUncertainDelivery(why)) {
                    confirmSendRecorded(
                        session = session,
                        gen = gen,
                        operation = operation,
                        onRecorded = {
                            if (state.knows(operation)) {
                                if ((activeSendOp == null && opSeq > lastSettledSendSeq) || activeSendOp == operation) {
                                    activeSendOp = null
                                    messageId = operation
                                    resumed = false
                                    lastSettledSendSeq = maxOf(lastSettledSendSeq, opSeq)
                                }
                            } else {
                                acceptedQueuedOps[operation] = true
                            }
                            problem = null
                            onChange(this)
                        },
                        onNotRecorded = {
                            if (!closed && gen == sessionGeneration && sessionId == session) {
                                problem = why
                                onChange(this)
                            }
                        },
                    )
                    return@call
                }
                problem = why
                onChange(this)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (!result.optBoolean("ok")) {
                problem = refusal(result)
                onChange(this)
                return@call
            }
            val value = result.optJSONObject("value")
            if (value?.has("submission") == true && !value.isNull("submission")) {
                if ((activeSendOp == null && opSeq > lastSettledSendSeq) || activeSendOp == operation) {
                    activeSendOp = null
                    messageId = operation
                    resumed = false
                    lastSettledSendSeq = maxOf(lastSettledSendSeq, opSeq)
                }
            } else if (value?.has("queued") == true && !value.isNull("queued")) {
                acceptedQueuedOps[operation] = true
            }
            onChange(this)
        }
        return operation
    }

    private fun isUnknownRewindOutcome(why: String): Boolean {
        val lower = why.lowercase()
        return "outcome_unknown" in lower ||
            "outcome-unknown" in lower ||
            "agent_session_operation_unknown" in lower ||
            UNCERTAIN_REWIND_MARKERS.any { it in lower }
    }

    private fun JSONObject.rewindSeq(name: String): Long? = when (val raw = opt(name)) {
        is Long -> raw.takeIf { it >= 0L }
        is Int -> raw.takeIf { it >= 0 }?.toLong()
        is Short -> raw.takeIf { it >= 0 }?.toLong()
        is Byte -> raw.takeIf { it >= 0 }?.toLong()
        is BigInteger -> try {
            raw.longValueExact().takeIf { it >= 0L }
        } catch (_: ArithmeticException) {
            null
        }
        is BigDecimal -> try {
            raw.longValueExact().takeIf { it >= 0L }
        } catch (_: ArithmeticException) {
            null
        }
        is Double -> raw.takeIf {
            it.isFinite() && it >= 0.0 && Math.rint(it) == it && it <= 9_007_199_254_740_991.0
        }?.toLong()
        is Float -> raw.takeIf {
            it.isFinite() && it >= 0f && Math.rint(it.toDouble()) == it.toDouble() && it <= 16_777_216f
        }?.toLong()
        else -> null
    }

    /** Checks whether [itemId] has a restorable file checkpoint via `agentSession.rewindCheckpoint`. */
    fun checkRewindCheckpoint(
        itemId: String,
        expectedEpoch: String? = null,
        expectedSequence: Long? = null,
        onDone: (RewindCheckpointResult?, String?) -> Unit,
    ) {
        if (closed || ended || !canRewindFiles) {
            onDone(null, null)
            return
        }
        val session = sessionId ?: run {
            onDone(null, null)
            return
        }
        if ((expectedEpoch != null && state.epoch != expectedEpoch) ||
            (expectedSequence != null && state.sequence != expectedSequence)
        ) {
            onDone(null, null)
            return
        }
        cancelRewindCheckpointCall()
        val gen = sessionGeneration
        val seq = rewindCheckpointSeq
        val params = JSONObject()
            .put("sessionId", session)
            .put("itemId", itemId)
        var finished = false
        val id = client.call(
            "agentSession.rewindCheckpoint",
            params,
            bot.host.id,
            onError = { why ->
                finished = true
                if (closed || ended || gen != sessionGeneration || seq != rewindCheckpointSeq || sessionId != session) return@call
                if ((expectedEpoch != null && state.epoch != expectedEpoch) ||
                    (expectedSequence != null && state.sequence != expectedSequence)
                ) {
                    return@call
                }
                rewindCheckpointCallId = null
                onDone(null, why)
            },
        ) { result ->
            finished = true
            if (closed || ended || gen != sessionGeneration || seq != rewindCheckpointSeq || sessionId != session) return@call
            if ((expectedEpoch != null && state.epoch != expectedEpoch) ||
                (expectedSequence != null && state.sequence != expectedSequence)
            ) {
                return@call
            }
            rewindCheckpointCallId = null
            val parsed = RewindCheckpointResult.parse(result)
            if (parsed == null) {
                onDone(null, "Checkpoint status unavailable")
            } else {
                onDone(parsed, null)
            }
        }
        if (!finished) {
            if (closed || ended || gen != sessionGeneration || seq != rewindCheckpointSeq || sessionId != session) {
                client.forget(id)
            } else {
                rewindCheckpointCallId = id
            }
        }
    }

    /** Rewinds this chat back to before [itemId], optionally restoring files when [canRewindFiles] is true. */
    fun rewindTo(
        itemId: String,
        expectedEpoch: String,
        expectedSequence: Long? = null,
        checkSequence: Boolean = false,
        restoreFiles: Boolean = false,
        onError: (String) -> Unit,
        onDone: (returnDraft: Boolean, unknownOutcome: Boolean) -> Unit,
    ) {
        if (closed || !canRewind) {
            onError("Cannot rewind this chat right now")
            return
        }
        val session = sessionId ?: run {
            onError("Chat is not open")
            return
        }
        val fence = state.fence ?: run {
            onError("Chat is still loading")
            return
        }
        if (state.epoch != expectedEpoch || ((checkSequence || expectedSequence != null) && state.sequence != expectedSequence)) {
            onError("Chat changed; try again")
            return
        }
        if (itemId !in rewindTargetIds) {
            onError("Cannot rewind to this message")
            return
        }
        if (restoreFiles && !canRewindFiles) {
            onError("File restore isn't supported on this host")
            return
        }
        val gen = sessionGeneration
        val startResetCount = resetCount
        val opId = UUID.randomUUID().toString()
        val sendRestoreFiles: Boolean? = if (restoreFiles) true else null
        rewinding = true
        lastRewindNote = null
        problem = null
        cancelRewindCheckpointCall()
        onChange(this)
        if (closed || gen != sessionGeneration || sessionId != session || !rewinding) return
        client.call(
            "agentSession.rewind",
            Mutations.rewind(session, fence, opId, itemId, expectedEpoch, restoreFiles = sendRestoreFiles),
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                rewinding = false
                if (isUnknownRewindOutcome(why)) {
                    readOptions(session)
                    if (closed || gen != sessionGeneration || sessionId != session) return@call
                    onChange(this)
                    if (!closed && gen == sessionGeneration && sessionId == session) {
                        onDone(false, true)
                    }
                } else {
                    onChange(this)
                    if (!closed && gen == sessionGeneration && sessionId == session) {
                        onError(why)
                    }
                }
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            rewinding = false
            if (result.has("ok") && !result.optBoolean("ok")) {
                val refusalObj = result.optJSONObject("refusal")
                val code = refusalObj?.text("code")
                val detailsReason = refusalObj?.optJSONObject("details")?.text("rewindReason")
                val msg = refusalObj?.text("message")
                val unknown = code == "agent_session_operation_unknown" ||
                    detailsReason == "outcome-unknown" ||
                    (msg != null && isUnknownRewindOutcome(msg))
                if (unknown) {
                    readOptions(session)
                    if (closed || gen != sessionGeneration || sessionId != session) return@call
                    onChange(this)
                    if (!closed && gen == sessionGeneration && sessionId == session) {
                        onDone(false, true)
                    }
                } else {
                    val why = refusal(result)
                    onChange(this)
                    if (!closed && gen == sessionGeneration && sessionId == session) {
                        onError(why)
                    }
                }
                return@call
            }
            val value = result.optJSONObject("value")
            lastRewindNote = if (sendRestoreFiles == true) {
                when {
                    value?.opt("filesRollbackIncomplete") == true -> REWIND_FILES_PARTIAL_NOTE
                    value?.opt("filesRestored") == false -> REWIND_FILES_FAILED_NOTE
                    else -> null
                }
            } else {
                null
            }
            val cursor = result.optJSONObject("cursor")
            val resEpoch = value?.text("epoch") ?: cursor?.text("epoch")
            val resSeq = value?.rewindSeq("sequence") ?: cursor?.rewindSeq("sequence")
            if (!ended && state.epoch == expectedEpoch && resetCount == startResetCount) {
                awaitingRewindEpoch = expectedEpoch
                preRewindSeq = state.sequence
                awaitingRewindSeq = if (resEpoch != null && resEpoch != expectedEpoch) null else resSeq
            }
            bumpGeneration()
            val postGen = sessionGeneration
            readOptions(session)
            if (closed || postGen != sessionGeneration || sessionId != session) return@call
            onChange(this)
            if (!closed && postGen == sessionGeneration && sessionId == session) {
                onDone(true, false)
            }
        }
    }

    private fun isUncertainDelivery(why: String): Boolean {
        val lower = why.lowercase()
        return UNCERTAIN_DELIVERY_MARKERS.any { it in lower }
    }

    private fun confirmSendRecorded(
        session: String,
        gen: Int,
        operation: String,
        onRecorded: () -> Unit,
        onNotRecorded: () -> Unit,
    ) {
        val params = JSONObject()
            .put("sessionId", session)
            .put("clientMessageId", operation)
        var callId: String? = null
        var finished = false
        val id = client.call(
            "agentSession.sendRecorded",
            params,
            bot.host.id,
            onError = {
                finished = true
                callId?.let(probeCalls::remove)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onNotRecorded()
            },
        ) { result ->
            finished = true
            callId?.let(probeCalls::remove)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (result.optBoolean("recorded")) onRecorded() else onNotRecorded()
        }
        callId = id
        if (!finished) {
            if (closed || gen != sessionGeneration || sessionId != session) {
                client.forget(id)
            } else {
                probeCalls.add(id)
            }
        }
    }

    /** Loads full text for a shortened transcript item via `agentSession.item`. */
    fun loadItemDetail(itemId: String, onError: (String) -> Unit, onText: (String) -> Unit) {
        if (closed) return
        val session = sessionId ?: return onError("Chat is not open")
        val gen = sessionGeneration
        val params = JSONObject()
            .put("sessionId", session)
            .put("itemId", itemId)
        client.call(
            "agentSession.item",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            val item = result.optJSONObject("item")
            val text = item?.let(::extractItemDetailText)
            if (text.isNullOrBlank()) {
                onError("Full text unavailable")
                return@call
            }
            val capped = if (text.length > MAX_ITEM_DETAIL_CHARS) {
                var end = MAX_ITEM_DETAIL_CHARS
                if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
                text.substring(0, end) + "\n… (more in Orca)"
            } else {
                text
            }
            onText(capped)
        }
    }

    /** Skips pending async questions on a transcript item. */
    fun skipAsyncQuestions(itemId: String, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed) return
        val session = sessionId ?: return onError("Chat is not open")
        val gen = sessionGeneration
        val params = JSONObject()
            .put("sessionId", session)
            .put("itemId", itemId)
        client.call(
            "agentSession.skipAsyncQuestions",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (result.has("ok") && !result.optBoolean("ok")) {
                onError(refusal(result))
                return@call
            }
            onDone()
        }
    }

    /** Cancels automatic continuation after a usage-limit reset. */
    fun cancelUsageLimitContinue(turnItemId: String, resetsAt: Long, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed) return
        val session = sessionId ?: return onError("Chat is not open")
        val gen = sessionGeneration
        val params = JSONObject()
            .put("sessionId", session)
            .put("turnItemId", turnItemId)
            .put("resetsAt", resetsAt)
        client.call(
            "agentSession.cancelUsageLimitContinue",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (result.has("ok") && !result.optBoolean("ok")) {
                onError(refusal(result))
                return@call
            }
            onDone()
        }
    }

    /** Resumes automatic continuation after a usage-limit reset. */
    fun resumeUsageLimitContinue(turnItemId: String, resetsAt: Long, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed) return
        val session = sessionId ?: return onError("Chat is not open")
        val gen = sessionGeneration
        val params = JSONObject()
            .put("sessionId", session)
            .put("turnItemId", turnItemId)
            .put("resetsAt", resetsAt)
        client.call(
            "agentSession.resumeUsageLimitContinue",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (result.has("ok") && !result.optBoolean("ok")) {
                onError(refusal(result))
                return@call
            }
            onDone()
        }
    }

    /** Sends a queued message immediately without tearing down the chat on refusal. */
    fun sendQueuedMessage(messageId: String, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed || queueBusy) return
        val session = sessionId ?: return failProblem("Chat is not open", onError)
        val fence = state.fence ?: return failProblem("Chat is still loading", onError)
        val params = Mutations.queuedMessageSend(session, fence, Mutations.newOperationId(), messageId)
        runQueueAction("agentSession.queuedMessageSend", session, params, onError, onDone)
    }

    /** Deletes a message from this chat's queue. */
    fun deleteQueuedMessage(messageId: String, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed || queueBusy) return
        val session = sessionId ?: return failProblem("Chat is not open", onError)
        val fence = state.fence ?: return failProblem("Chat is still loading", onError)
        val params = Mutations.queuedMessageDelete(session, fence, Mutations.newOperationId(), messageId)
        runQueueAction("agentSession.queuedMessageDelete", session, params, onError, onDone)
    }

    /** Moves a queued message before [beforeMessageId], or to the end when null. */
    fun moveQueuedMessageBefore(
        messageId: String,
        beforeMessageId: String?,
        onError: (String) -> Unit = {},
        onDone: () -> Unit = {},
    ) {
        if (closed || queueBusy) return
        if (ended) return onError("Orca closed this chat")
        if (rewinding || awaitingRewindReset) return onError("Chat is rewinding")
        if (QUEUED_MESSAGE_REORDER !in bot.host.capabilities) return onError("Queue reordering is not supported")
        if (messageId.isBlank() || (beforeMessageId != null && beforeMessageId.isBlank())) {
            return onError("Invalid queued message")
        }
        val session = sessionId ?: return onError("Chat is not open")
        val fence = state.fence ?: return onError("Chat is still loading")
        val params = Mutations.queuedMessageMoveBefore(session, fence, Mutations.newOperationId(), messageId, beforeMessageId)
        runQueueAction(
            "agentSession.queuedMessageMove",
            session,
            params,
            onError,
            onDone,
            ::queuedMoveError,
            setProblemOnCheckFailure = false,
            setProblemOnError = false,
        )
    }

    /** Moves a queued message immediately after [afterMessageId]. */
    fun moveQueuedMessageAfter(
        messageId: String,
        afterMessageId: String,
        onError: (String) -> Unit = {},
        onDone: () -> Unit = {},
    ) {
        if (closed || queueBusy) return
        if (ended) return onError("Orca closed this chat")
        if (rewinding || awaitingRewindReset) return onError("Chat is rewinding")
        if (QUEUED_MESSAGE_REORDER !in bot.host.capabilities) return onError("Queue reordering is not supported")
        if (messageId.isBlank() || afterMessageId.isBlank()) {
            return onError("Invalid queued message")
        }
        val session = sessionId ?: return onError("Chat is not open")
        val fence = state.fence ?: return onError("Chat is still loading")
        val params = Mutations.queuedMessageMoveAfter(session, fence, Mutations.newOperationId(), messageId, afterMessageId)
        runQueueAction(
            "agentSession.queuedMessageMove",
            session,
            params,
            onError,
            onDone,
            ::queuedMoveError,
            setProblemOnCheckFailure = false,
            setProblemOnError = false,
        )
    }

    /** Resumes waiting messages after the queue was paused. */
    fun resumeQueuedMessages(onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed || queueBusy) return
        val session = sessionId ?: return failProblem("Chat is not open", onError)
        val fence = state.fence ?: return failProblem("Chat is still loading", onError)
        val params = Mutations.queuedMessagesResume(session, fence, Mutations.newOperationId())
        runQueueAction("agentSession.queuedMessagesResume", session, params, onError, onDone)
    }

    /** Acquires an ephemeral edit hold on a queued message via the serialized per-editId queue. */
    fun acquireQueuedEditHold(
        messageId: String,
        editId: String,
        expectedBodyFingerprint: String,
        onDone: (QueuedEditHoldOutcome?, String?) -> Unit,
    ) {
        if (closed) return onDone(null, "Chat is closed")
        if (ended) return onDone(null, "Orca closed this chat")
        if (rewinding || awaitingRewindReset) return onDone(null, "Chat is rewinding")
        if (!canEditQueuedMessages) return onDone(null, "Queued message editing is not supported")
        val session = sessionId ?: return onDone(null, "Chat is not open")
        if (messageId.isBlank() || editId.isBlank() || expectedBodyFingerprint.isBlank()) {
            return onDone(null, "Invalid edit hold request")
        }
        val params = Mutations.queuedMessageEditHoldAcquire(session, messageId, editId, expectedBodyFingerprint)
        enqueueEditHold(EditHoldOp("acquire", session, messageId, editId, sessionGeneration, params, onDone))
    }

    /** Renews an active edit hold on a queued message via the serialized per-editId queue. */
    fun renewQueuedEditHold(
        messageId: String,
        editId: String,
        onDone: (QueuedEditHoldOutcome?, String?) -> Unit,
    ) {
        if (closed) return onDone(null, "Chat is closed")
        if (ended) return onDone(null, "Orca closed this chat")
        if (rewinding || awaitingRewindReset) return onDone(null, "Chat is rewinding")
        if (!canEditQueuedMessages) return onDone(null, "Queued message editing is not supported")
        val session = sessionId ?: return onDone(null, "Chat is not open")
        if (messageId.isBlank() || editId.isBlank()) {
            return onDone(null, "Invalid edit hold request")
        }
        val params = Mutations.queuedMessageEditHoldRenew(session, messageId, editId)
        enqueueEditHold(EditHoldOp("renew", session, messageId, editId, sessionGeneration, params, onDone))
    }

    /**
     * Releases an edit hold on a queued message via the serialized per-editId queue.
     * Allowed even while the chat is closing or ended; only skipped when no session is open.
     */
    fun releaseQueuedEditHold(
        messageId: String,
        editId: String,
        onDone: (QueuedEditHoldOutcome?, String?) -> Unit = { _, _ -> },
    ) {
        val session = sessionId ?: return onDone(null, "Chat is not open")
        if (messageId.isBlank() || editId.isBlank()) {
            return onDone(null, "Invalid edit hold request")
        }
        enqueueEditHoldRelease(session, messageId, editId, onDone)
    }

    /** Updates the text of a queued message without poisoning [problem] on edit conflicts. */
    fun updateQueuedMessage(
        messageId: String,
        expectedBodyFingerprint: String,
        text: String,
        clientOperationId: String = Mutations.newOperationId(),
        onDone: (QueuedUpdateOutcome?, String?) -> Unit,
    ) {
        if (closed) {
            releaseEditHoldsForMessage(sessionId, messageId)
            return onDone(null, "Chat is closed")
        }
        if (ended) {
            releaseEditHoldsForMessage(sessionId, messageId)
            return onDone(null, "Orca closed this chat")
        }
        if (rewinding || awaitingRewindReset) {
            releaseEditHoldsForMessage(sessionId, messageId)
            return onDone(null, "Chat is rewinding")
        }
        if (queueBusy) {
            releaseEditHoldsForMessage(sessionId, messageId)
            return onDone(null, "Another queue action is in progress")
        }
        if (!canEditQueuedMessages) {
            releaseEditHoldsForMessage(sessionId, messageId)
            return onDone(null, "Queued message editing is not supported")
        }
        val session = sessionId ?: return onDone(null, "Chat is not open")
        val fence = state.fence ?: run {
            releaseEditHoldsForMessage(session, messageId)
            return onDone(null, "Chat is still loading")
        }
        if (messageId.isBlank() || expectedBodyFingerprint.isBlank() || clientOperationId.isBlank()) {
            releaseEditHoldsForMessage(session, messageId)
            return onDone(null, "Invalid queued message update")
        }
        if (text.toByteArray(Charsets.UTF_8).size > MAX_PROMPT_BYTES) {
            releaseEditHoldsForMessage(session, messageId)
            return onDone(null, "Message is too long")
        }
        val params = Mutations.queuedMessageUpdate(
            session,
            fence.toLong(),
            clientOperationId,
            messageId,
            expectedBodyFingerprint,
            text,
        )
        val gen = sessionGeneration
        queueBusy = true
        onChange(this)
        if (closed || gen != sessionGeneration || sessionId != session) return
        client.call(
            "agentSession.queuedMessageUpdate",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                queueBusy = false
                releaseEditHoldsForMessage(session, messageId)
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onDone(null, why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            queueBusy = false
            if (!result.optBoolean("ok")) {
                releaseEditHoldsForMessage(session, messageId)
                val why = refusal(result)
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onDone(null, why)
                return@call
            }
            val parsed = parseQueuedUpdateOutcome(result, messageId)
            when (parsed) {
                is QueuedUpdateOutcome.Saved -> {
                    if (parsed.status == "updated") {
                        clearEditHoldForMessage(session, messageId)
                    } else {
                        releaseEditHoldsForMessage(session, messageId)
                    }
                }
                is QueuedUpdateOutcome.Rejected -> {
                    if (parsed.status == "changed" || parsed.status == "gone") {
                        clearEditHoldForMessage(session, messageId)
                    } else {
                        releaseEditHoldsForMessage(session, messageId)
                    }
                }
                null -> releaseEditHoldsForMessage(session, messageId)
            }
            onChange(this)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (parsed == null) {
                onDone(null, "Unexpected update response")
            } else {
                onDone(parsed, null)
            }
        }
    }

    private class EditHoldOp(
        val action: String,
        val session: String,
        val messageId: String,
        val editId: String,
        val gen: Int,
        val params: JSONObject,
        val onDone: (QueuedEditHoldOutcome?, String?) -> Unit,
        var cancelled: Boolean = false,
    )

    private class EditHoldQueue {
        var inFlight = false
        var inFlightOp: EditHoldOp? = null
        var draining = false
        val pending = ArrayDeque<EditHoldOp>()
    }

    private fun enqueueEditHold(op: EditHoldOp) {
        val queue = editHoldQueues.getOrPut(op.editId) { EditHoldQueue() }
        queue.pending.addLast(op)
        drainEditHoldQueue(op.editId)
    }

    private fun enqueueEditHoldRelease(
        session: String,
        messageId: String,
        editId: String,
        onDone: (QueuedEditHoldOutcome?, String?) -> Unit = { _, _ -> },
    ) {
        activeEditHolds.remove(Triple(session, messageId, editId))
        val queue = editHoldQueues.getOrPut(editId) { EditHoldQueue() }
        queue.inFlightOp?.takeIf { it.action != "release" && it.session == session && it.messageId == messageId }?.cancelled = true
        queue.pending.removeAll { it.action == "renew" && it.session == session && it.messageId == messageId }
        queue.pending.forEach {
            if (it.action != "release" && it.session == session && it.messageId == messageId) it.cancelled = true
        }
        val params = Mutations.queuedMessageEditHoldRelease(session, messageId, editId)
        queue.pending.addLast(EditHoldOp("release", session, messageId, editId, sessionGeneration, params, onDone))
        drainEditHoldQueue(editId)
    }

    private fun releaseActiveEditHold() {
        val holds = activeEditHolds.toList()
        activeEditHolds.clear()
        editHoldQueues.values.forEach { queue ->
            queue.inFlightOp?.takeIf { it.action != "release" }?.cancelled = true
            queue.pending.removeAll { it.action == "renew" }
            queue.pending.forEach { if (it.action != "release") it.cancelled = true }
        }
        holds.forEach { (session, messageId, editId) ->
            enqueueEditHoldRelease(session, messageId, editId)
        }
    }

    private fun releaseEditHoldsForMessage(session: String?, messageId: String) {
        if (session == null || messageId.isBlank()) return
        val editIds = LinkedHashSet<String>()
        activeEditHolds.filter { it.first == session && it.second == messageId }.forEach { editIds.add(it.third) }
        editHoldQueues.values.forEach { queue ->
            queue.inFlightOp
                ?.takeIf { it.action != "release" && it.session == session && it.messageId == messageId }
                ?.let { editIds.add(it.editId) }
            queue.pending
                .filter { it.action != "release" && it.session == session && it.messageId == messageId }
                .forEach { editIds.add(it.editId) }
        }
        editIds.forEach { editId ->
            val queue = editHoldQueues[editId]
            val alreadyReleasing = queue != null && (
                (queue.inFlightOp?.let { it.action == "release" && it.session == session && it.messageId == messageId } == true) ||
                    queue.pending.any { it.action == "release" && it.session == session && it.messageId == messageId }
                )
            if (!alreadyReleasing) {
                if (sessionId == session) {
                    releaseQueuedEditHold(messageId, editId)
                } else {
                    enqueueEditHoldRelease(session, messageId, editId)
                }
            }
        }
    }

    private fun clearEditHoldForMessage(session: String, messageId: String) {
        activeEditHolds.removeAll { it.first == session && it.second == messageId }
        editHoldQueues.values.forEach { queue ->
            queue.inFlightOp?.takeIf { it.action != "release" && it.session == session && it.messageId == messageId }?.cancelled = true
            queue.pending.removeAll { it.action == "renew" && it.session == session && it.messageId == messageId }
            queue.pending.forEach {
                if (it.action != "release" && it.session == session && it.messageId == messageId) it.cancelled = true
            }
        }
    }

    private fun shouldNotifyEditHold(op: EditHoldOp): Boolean =
        op.action == "release" || (!closed && !ended && op.gen == sessionGeneration && sessionId == op.session)

    private fun updateActiveEditHoldAfter(op: EditHoldOp, queue: EditHoldQueue, outcome: QueuedEditHoldOutcome?) {
        val key = Triple(op.session, op.messageId, op.editId)
        val hasPendingRelease = queue.pending.any {
            it.action == "release" && it.session == op.session && it.messageId == op.messageId
        }
        when (op.action) {
            "release" -> activeEditHolds.remove(key)
            else -> {
                val validContext = !op.cancelled &&
                    !closed &&
                    !ended &&
                    op.gen == sessionGeneration &&
                    sessionId == op.session &&
                    !hasPendingRelease
                if (outcome is QueuedEditHoldOutcome.Held) {
                    if (validContext) {
                        activeEditHolds.add(key)
                    } else {
                        activeEditHolds.remove(key)
                        if (op.action == "acquire" && !hasPendingRelease) {
                            val params = Mutations.queuedMessageEditHoldRelease(op.session, op.messageId, op.editId)
                            queue.pending.addLast(EditHoldOp("release", op.session, op.messageId, op.editId, sessionGeneration, params, onDone = { _, _ -> }))
                        }
                    }
                } else if (outcome is QueuedEditHoldOutcome.Ended || !validContext) {
                    activeEditHolds.remove(key)
                }
            }
        }
    }

    private fun drainEditHoldQueue(editId: String) {
        val queue = editHoldQueues[editId] ?: return
        if (queue.draining || queue.inFlight) return
        queue.draining = true
        try {
            while (!queue.inFlight) {
                val op = queue.pending.removeFirstOrNull() ?: break
                if (op.action != "release" && (op.cancelled || closed || ended || op.gen != sessionGeneration || sessionId != op.session)) {
                    continue
                }
                queue.inFlight = true
                queue.inFlightOp = op
                var completedOp: Triple<QueuedEditHoldOutcome?, String?, Boolean>? = null
                var returnedFromCall = false
                client.call(
                    "agentSession.queuedMessageEditHold",
                    op.params,
                    bot.host.id,
                    onError = { why ->
                        queue.inFlight = false
                        queue.inFlightOp = null
                        val notify = shouldNotifyEditHold(op)
                        updateActiveEditHoldAfter(op, queue, null)
                        if (returnedFromCall) {
                            drainEditHoldQueue(editId)
                            if (notify) op.onDone(null, why)
                        } else {
                            completedOp = Triple(null, why, notify)
                        }
                    },
                ) { result ->
                    queue.inFlight = false
                    queue.inFlightOp = null
                    val parsed = parseEditHoldOutcome(result)
                    val err = if (parsed == null) "Unexpected edit hold response" else null
                    val notify = shouldNotifyEditHold(op)
                    updateActiveEditHoldAfter(op, queue, parsed)
                    if (returnedFromCall) {
                        drainEditHoldQueue(editId)
                        if (notify) op.onDone(parsed, err)
                    } else {
                        completedOp = Triple(parsed, err, notify)
                    }
                }
                returnedFromCall = true
                completedOp?.let { (outcome, err, notify) ->
                    if (notify) op.onDone(outcome, err)
                }
            }
        } finally {
            queue.draining = false
            if (!queue.inFlight && queue.pending.isEmpty()) {
                editHoldQueues.remove(editId)
            }
        }
    }

    private fun parseEditHoldOutcome(result: JSONObject): QueuedEditHoldOutcome? {
        val status = result.text("status") ?: return null
        return when {
            status == "held" -> {
                val fingerprint = result.text("fingerprint") ?: return null
                val leaseDurationMs = result.rewindSeq("leaseDurationMs") ?: return null
                val remainingMs = result.rewindSeq("remainingMs") ?: return null
                QueuedEditHoldOutcome.Held(fingerprint, leaseDurationMs, remainingMs)
            }
            status in EDIT_HOLD_ENDED_STATUSES -> QueuedEditHoldOutcome.Ended(status)
            else -> null
        }
    }

    private fun parseQueuedUpdateOutcome(result: JSONObject, fallbackMessageId: String): QueuedUpdateOutcome? {
        val value = result.optJSONObject("value") ?: return null
        val status = value.text("status") ?: return null
        val id = value.text("messageId") ?: fallbackMessageId
        return when (status) {
            "updated", "unchanged" -> {
                val fingerprint = value.text("fingerprint") ?: return null
                QueuedUpdateOutcome.Saved(status, id, fingerprint)
            }
            "changed", "not-editable", "gone" -> {
                QueuedUpdateOutcome.Rejected(status, id, value.text("disposition"))
            }
            else -> null
        }
    }

    /** Sends all waiting queued messages together as a single batch. */
    fun sendAllQueued(onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed || runningCommand || queueBusy) return
        val session = sessionId ?: return failProblem("Chat is not open", onError)
        val fence = state.fence ?: return failProblem("Chat is still loading", onError)
        if (QUEUE_BATCH !in bot.host.capabilities) return failProblem("Batch send is not supported", onError)
        val revision = state.queueBatchRevision ?: return failProblem("Queue batch is not available", onError)
        state.queueBatchBlock?.let { return failProblem(it, onError) }
        if (state.queuePauseReason != null) return failProblem("Queue is paused", onError)
        if (stopping) return failProblem("Chat is stopping", onError)
        if (awaitingCurrentRequests) return failProblem("Checking pending prompts…", onError)
        if (prompt != null) return failProblem("Answer the pending prompt first", onError)
        val msgs = state.queuedMessages
        if (msgs.size < 2) return failProblem("Need at least two queued messages", onError)
        if (msgs.any { it.state != "waiting" || it.paused || it.isCommand || it.text.trimStart().startsWith("/") }) {
            return failProblem("Cannot batch paused, returned, or command messages", onError)
        }
        val activeTurn = state.activeTurnId
        if ((working || activeTurn != null) &&
            (QUEUE_BATCH_LIVE !in bot.host.capabilities || activeTurn == null || activeTurn.startsWith("compact:"))
        ) {
            return failProblem("Cannot batch messages while this turn is running", onError)
        }
        val messageIds = msgs.map { it.messageId }
        val liveTurnId = if ((working || activeTurn != null) &&
            QUEUE_BATCH_LIVE in bot.host.capabilities &&
            activeTurn?.startsWith("compact:") == false
        ) {
            activeTurn
        } else {
            null
        }
        val params = Mutations.queuedMessagesSendAll(
            sessionId = session,
            operationId = Mutations.newOperationId(),
            expectedFence = fence.toLong(),
            revision = revision,
            messageIds = messageIds,
            liveTurnId = liveTurnId,
        )
        runQueueAction("agentSession.queuedMessagesSendAll", session, params, onError, onDone)
    }

    private fun runQueueAction(
        method: String,
        session: String,
        params: JSONObject,
        onError: (String) -> Unit,
        onDone: () -> Unit,
        checkResult: ((JSONObject) -> String?)? = null,
        setProblemOnCheckFailure: Boolean = true,
        setProblemOnError: Boolean = true,
    ) {
        val gen = sessionGeneration
        queueBusy = true
        problem = null
        onChange(this)
        if (closed || gen != sessionGeneration || sessionId != session) return
        client.call(
            method,
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                queueBusy = false
                if (setProblemOnError) problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            queueBusy = false
            if (!result.optBoolean("ok")) {
                val why = refusal(result)
                if (setProblemOnError) problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
                return@call
            }
            val resultError = checkResult?.invoke(result)
            if (resultError != null) {
                if (setProblemOnCheckFailure) problem = resultError
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(resultError)
                return@call
            }
            onChange(this)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            onDone()
        }
    }

    /** Sets or replaces this chat's thread goal without tearing down the chat on refusal. */
    fun setThreadGoal(objective: String, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed || updatingGoal) return
        val session = sessionId ?: return failProblem("Chat is not open", onError)
        val fence = state.fence ?: return failProblem("Chat is still loading", onError)
        val params = try {
            Mutations.setThreadGoal(session, fence, Mutations.newOperationId(), objective)
        } catch (e: IllegalArgumentException) {
            return failProblem(e.message ?: "Invalid goal", onError)
        }
        runThreadGoalAction(session, params, onError, onDone)
    }

    /** Pauses or resumes this chat's thread goal. */
    fun setThreadGoalStatus(status: String, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed || updatingGoal) return
        val session = sessionId ?: return failProblem("Chat is not open", onError)
        val fence = state.fence ?: return failProblem("Chat is still loading", onError)
        val params = try {
            Mutations.setThreadGoalStatus(session, fence, Mutations.newOperationId(), status)
        } catch (e: IllegalArgumentException) {
            return failProblem(e.message ?: "Invalid goal status", onError)
        }
        runThreadGoalAction(session, params, onError, onDone)
    }

    /** Clears this chat's thread goal. */
    fun clearThreadGoal(onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        if (closed || updatingGoal) return
        val session = sessionId ?: return failProblem("Chat is not open", onError)
        val fence = state.fence ?: return failProblem("Chat is still loading", onError)
        val params = Mutations.clearThreadGoal(session, fence, Mutations.newOperationId())
        runThreadGoalAction(session, params, onError, onDone)
    }

    private fun failProblem(why: String, onError: (String) -> Unit) {
        if (closed) return
        val session = sessionId
        val gen = sessionGeneration
        problem = why
        onChange(this)
        if (closed || gen != sessionGeneration || sessionId != session) return
        onError(why)
    }

    private fun isValidMcpServerName(server: String): Boolean =
        server.length in 1..512 && server.all { it >= ' ' && it != '\u007f' }

    /** Loads live MCP server status for this chat session. */
    fun loadSessionMcp(onError: (String) -> Unit = {}) {
        if (closed || !canManageMcp || sessionMcpLoading || sessionMcpBusyServer != null) return
        val session = sessionId ?: return
        sessionMcpCallId?.let(client::forget)
        sessionMcpCallId = null
        val gen = sessionGeneration
        val seq = ++sessionMcpSeq
        sessionMcpLoading = true
        onChange(this)
        if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return
        val params = JSONObject()
            .put("sessionId", session)
            .put("operation", JSONObject().put("action", "status"))
        var finished = false
        val id = client.call(
            "agentSession.mcp",
            params,
            bot.host.id,
            onError = { why ->
                finished = true
                if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
                sessionMcpCallId = null
                sessionMcpLoading = false
                onChange(this)
                if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            finished = true
            if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
            sessionMcpCallId = null
            sessionMcpLoading = false
            val parsed = SessionMcpResult.parse(result)
            if (parsed.status == "failed") {
                onChange(this)
                if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
                onError(parsed.message ?: "Could not load MCP servers")
                return@call
            }
            sessionMcp = parsed
            onChange(this)
        }
        if (!finished) {
            if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) {
                client.forget(id)
            } else {
                sessionMcpCallId = id
            }
        }
    }

    /** Reconnects one MCP server for this chat session. */
    fun reconnectSessionMcp(
        server: String,
        onError: (String) -> Unit = {},
        onPending: (() -> Unit)? = null,
        onDone: () -> Unit = {},
    ) {
        val operation = JSONObject()
            .put("action", "reconnect")
            .put("server", server)
        runSessionMcpMutation(server, operation, "Reconnect failed", onError) { parsed ->
            val row = parsed.servers.find { it.name == server }
            when (row?.status) {
                "connected" -> onDone()
                "disabled" -> onError("Enable $server before reconnecting")
                "pending", "not-started" -> onPending?.invoke()
                "needs-auth" -> onError(row.error ?: "Needs sign-in in Orca")
                "failed", null -> onError(row?.error ?: "Still failing")
                else -> onError(row.error ?: "Reconnect status unavailable")
            }
        }
    }

    /** Enables or disables one MCP server for this chat session. */
    fun toggleSessionMcp(server: String, enabled: Boolean, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
        val operation = JSONObject()
            .put("action", "toggle")
            .put("server", server)
            .put("enabled", enabled)
        runSessionMcpMutation(server, operation, "Could not update server", onError) { onDone() }
    }

    private fun runSessionMcpMutation(
        server: String,
        operation: JSONObject,
        failureFallback: String,
        onError: (String) -> Unit,
        onSuccess: (SessionMcpResult) -> Unit,
    ) {
        if (closed || !canManageMcp || sessionMcpBusyServer != null) return
        if (!isValidMcpServerName(server)) {
            onError("Invalid MCP server name")
            return
        }
        val session = sessionId ?: return
        sessionMcpLoading = false
        sessionMcpCallId?.let(client::forget)
        sessionMcpCallId = null
        val gen = sessionGeneration
        val seq = ++sessionMcpSeq
        sessionMcpBusyServer = server
        onChange(this)
        if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return
        val params = JSONObject()
            .put("sessionId", session)
            .put("operation", operation)
        var finished = false
        val id = client.call(
            "agentSession.mcp",
            params,
            bot.host.id,
            onError = { why ->
                finished = true
                if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
                sessionMcpCallId = null
                sessionMcpBusyServer = null
                onChange(this)
                if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            finished = true
            if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
            sessionMcpCallId = null
            sessionMcpBusyServer = null
            val parsed = SessionMcpResult.parse(result)
            if (parsed.status != "ok") {
                if (parsed.status != "failed") sessionMcp = parsed
                onChange(this)
                if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
                onError(parsed.message ?: failureFallback)
                return@call
            }
            sessionMcp = parsed
            onChange(this)
            if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) return@call
            onSuccess(parsed)
        }
        if (!finished) {
            if (closed || gen != sessionGeneration || seq != sessionMcpSeq || sessionId != session) {
                client.forget(id)
            } else {
                sessionMcpCallId = id
            }
        }
    }

    /** Loads slash commands advertised for this chat session. */
    fun loadSessionCommands(onError: (String) -> Unit = {}) {
        if (closed || !canLoadCommands || sessionCommandsLoading) return
        val session = sessionId ?: return
        sessionCommandsCallId?.let(client::forget)
        sessionCommandsCallId = null
        val gen = sessionGeneration
        val seq = ++sessionCommandsSeq
        sessionCommandsLoading = true
        onChange(this)
        if (closed || gen != sessionGeneration || seq != sessionCommandsSeq || sessionId != session) return
        val params = JSONObject().put("sessionId", session)
        var finished = false
        val id = client.call(
            "agentSession.commands",
            params,
            bot.host.id,
            onError = { why ->
                finished = true
                if (closed || gen != sessionGeneration || seq != sessionCommandsSeq || sessionId != session) return@call
                sessionCommandsCallId = null
                sessionCommandsLoading = false
                onChange(this)
                if (closed || gen != sessionGeneration || seq != sessionCommandsSeq || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            finished = true
            if (closed || gen != sessionGeneration || seq != sessionCommandsSeq || sessionId != session) return@call
            sessionCommandsCallId = null
            sessionCommandsLoading = false
            sessionCommands = SessionCommandsResult.parse(result)
            onChange(this)
        }
        if (!finished) {
            if (closed || gen != sessionGeneration || seq != sessionCommandsSeq || sessionId != session) {
                client.forget(id)
            } else {
                sessionCommandsCallId = id
            }
        }
    }

    /** Loads an older page of transcript history strictly before [ChatState.oldestCursor]. */
    fun loadOlderHistory(onError: (String) -> Unit = {}, onDone: (Int) -> Unit = {}) {
        if (closed || loadingOlderHistory || !hasOlderHistory) return
        if (rewinding || awaitingRewindReset) {
            val session = sessionId
            val gen = sessionGeneration
            val why = "Chat is rewinding"
            olderHistoryError = why
            onChange(this)
            if (closed || gen != sessionGeneration || sessionId != session) return
            onError(why)
            return
        }
        val session = sessionId ?: return
        val cursor = state.oldestCursor ?: return
        historyCallId?.let(client::forget)
        historyCallId = null
        val gen = sessionGeneration
        val seq = ++historySeq
        loadingOlderHistory = true
        olderHistoryError = null
        onChange(this)
        if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) return
        val params = JSONObject()
            .put("sessionId", session)
            .put("direction", "before")
            .put(
                "cursor",
                JSONObject()
                    .put("epoch", cursor.epoch)
                    .put("sequence", cursor.sequence),
            )
            .put("limit", MAX_HISTORY)
        var finished = false
        val id = client.call(
            "agentSession.history",
            params,
            bot.host.id,
            onError = { why ->
                finished = true
                if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) return@call
                historyCallId = null
                loadingOlderHistory = false
                olderHistoryError = why
                onChange(this)
                if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            finished = true
            if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) return@call
            historyCallId = null
            loadingOlderHistory = false
            if (!result.optBoolean("ok", false)) {
                val why = "Chat changed; try again"
                olderHistoryError = why
                onChange(this)
                if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) return@call
                onError(why)
                return@call
            }
            val beforeCount = state.lines(bot.name, Int.MAX_VALUE).size
            val applied = state.applyOlderPage(
                cursor.epoch,
                cursor.sequence,
                result,
                activeMessageId = messageId,
                protectedItemIds = protectedItemIds(),
            )
            if (!applied) {
                val why = "Chat changed; try again"
                olderHistoryError = why
                onChange(this)
                if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) return@call
                onError(why)
                return@call
            }
            val added = (state.lines(bot.name, Int.MAX_VALUE).size - beforeCount).coerceAtLeast(0)
            if (added > 0) loadedOlderPages = true
            onChange(this)
            if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) return@call
            onDone(added)
        }
        if (!finished) {
            if (closed || gen != sessionGeneration || seq != historySeq || sessionId != session) {
                client.forget(id)
            } else {
                historyCallId = id
            }
        }
    }

    /** Fetches Slack mirror status for the active session, staying quiet on unsupported or disabled responses. */
    fun loadSlackMirrorStatus(force: Boolean = false) {
        if (closed) return
        val session = sessionId ?: return
        if (!force && slackMirrorLoadedFor == session) return
        val gen = sessionGeneration
        slackMirrorLoadedFor = session
        client.callDetailed(
            "connector.slackMirror.status",
            JSONObject().put("sessionId", session),
            bot.host.id,
            onError = { err ->
                if (closed || sessionGeneration != gen || sessionId != session) return@callDetailed
                if (err.code != "connectors_disabled" && err.code != "method_not_found" && slackMirrorLoadedFor == session) {
                    slackMirrorLoadedFor = null
                }
            },
        ) { result ->
            if (closed || sessionGeneration != gen || sessionId != session) return@callDetailed
            val next = SlackMirrorState.parse(result)
            if (next != slackMirror) {
                slackMirror = next
                onChange(this)
            }
        }
    }

    /** Turns Slack thread mirroring on or off for the active chat's future owner messages. */
    fun setSlackMirror(on: Boolean, onError: (String) -> Unit = {}, onDone: (Boolean) -> Unit) {
        if (closed) return
        val session = sessionId ?: return onError("No active chat")
        val gen = sessionGeneration
        val params = JSONObject()
            .put("sessionId", session)
            .put("on", on)
        client.call(
            "connector.slackMirror.set",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            onDone(result.optBoolean("ok", false))
        }
    }

    /** Retries or dismisses one Orca-typed message's Slack mirror post; `"delete"` and other actions are refused. */
    fun actOnSlackMirrorPost(
        itemId: String,
        action: String,
        onError: (String) -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        if (closed) return
        if (action != "retry" && action != "dismiss") return onError("Unsupported action")
        val session = sessionId ?: return onError("No active chat")
        val gen = sessionGeneration
        val params = JSONObject()
            .put("sessionId", session)
            .put("itemId", itemId)
            .put("action", action)
        client.call(
            "connector.slackMirror.post",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            onDone(result.optBoolean("ok", false))
        }
    }

    /** Fetches session handoff owner status once per session (or again while switching / forced), staying quiet on errors. */
    fun loadHandoffStatus(force: Boolean = false) {
        if (closed) return
        val session = sessionId ?: return
        if (!force && handoffLoadedFor == session && handoffStatus?.phase != "switching") return
        val gen = sessionGeneration
        handoffLoadedFor = session
        client.callDetailed(
            "agentSession.handoffStatus",
            JSONObject().put("sessionId", session),
            bot.host.id,
            onError = {
                if (!closed && sessionGeneration == gen && sessionId == session && handoffLoadedFor == session) {
                    handoffLoadedFor = null
                }
            },
        ) { result ->
            if (closed || sessionGeneration != gen || sessionId != session) return@callDetailed
            val next = AgentHandoffStatus.parse(result)
            if (next != handoffStatus) {
                handoffStatus = next
                onChange(this)
            }
        }
    }

    /** Queries `agentSession.earlierOperations` for operation IDs recorded before [beforeSequence]. */
    fun lookupEarlierOperations(
        operationIds: List<String>,
        beforeSequence: Long,
        epoch: String? = state.epoch,
        onError: (String) -> Unit,
        onResult: (EarlierOperationsResult) -> Unit,
    ) {
        val session = sessionId ?: return onError("Chat is not open")
        val gen = sessionGeneration
        val params = earlierOperationsParams(session, operationIds, beforeSequence, epoch)
            ?: return onError("Invalid operation query")
        client.call(
            "agentSession.earlierOperations",
            params,
            bot.host.id,
            onError = { if (!closed && gen == sessionGeneration && sessionId == session) onError(it) },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            val parsed = EarlierOperationsResult.parse(result)
            if (parsed != null) onResult(parsed) else onError("Couldn't read earlier operations")
        }
    }

    /** Reads a visual image for the active chat via `agentSession.readVisualImage`, fetching all pages when [offset] is 0. */
    fun readVisualImage(
        src: String,
        knownRevision: String? = null,
        offset: Int = 0,
        maxBytes: Int = VISUAL_IMAGE_DEFAULT_MAX_BYTES,
        onError: (String) -> Unit = {},
        onDone: (AgentSessionVisualImageResult) -> Unit,
    ) {
        readVisualImageInternal(
            src = src,
            knownRevision = knownRevision,
            offset = offset,
            maxBytes = maxBytes,
            encodeBase64 = true,
            onError = onError,
        ) { res, _ -> onDone(res) }
    }

    /** Reads a visual image as decoded bytes via `agentSession.readVisualImage` without Base64 re-encoding. */
    fun readVisualImageBytes(
        src: String,
        knownRevision: String? = null,
        maxBytes: Int = VISUAL_IMAGE_DEFAULT_MAX_BYTES,
        onError: (String) -> Unit = {},
        onDone: (AgentSessionVisualImageResult, ByteArray?) -> Unit,
    ) {
        readVisualImageInternal(
            src = src,
            knownRevision = knownRevision,
            offset = 0,
            maxBytes = maxBytes,
            encodeBase64 = false,
            onError = onError,
            onDone = onDone,
        )
    }

    private fun readVisualImageInternal(
        src: String,
        knownRevision: String?,
        offset: Int,
        maxBytes: Int,
        encodeBase64: Boolean,
        onError: (String) -> Unit,
        onDone: (AgentSessionVisualImageResult, ByteArray?) -> Unit,
    ) {
        if (closed) {
            onError("Chat closed")
            return
        }
        val session = sessionId ?: return onError("No active chat")
        val params = try {
            readVisualImageParams(session, src, knownRevision, offset, maxBytes)
        } catch (e: IllegalArgumentException) {
            return onError(e.message ?: "Invalid visual image request")
        }
        val gen = sessionGeneration
        var firstCallId: String? = null
        var firstFinished = false
        val id = client.callDetailed(
            "agentSession.readVisualImage",
            params,
            bot.host.id,
            onError = { err ->
                firstFinished = true
                val tracked = firstCallId?.let { visualImageCalls.remove(it) != null } ?: true
                if (closed || sessionGeneration != gen || sessionId != session) {
                    if (tracked) onError(if (closed) "Chat closed" else "Image request cancelled")
                    return@callDetailed
                }
                if (tracked) onError(err.message)
            },
        ) { result ->
            firstFinished = true
            val tracked = firstCallId?.let { visualImageCalls.remove(it) != null } ?: true
            if (closed || sessionGeneration != gen || sessionId != session) {
                if (tracked) onError(if (closed) "Chat closed" else "Image request cancelled")
                return@callDetailed
            }
            if (!tracked) return@callDetailed
            val first = AgentSessionVisualImageResult.parse(result)
            if (!first.ok || first.unchanged || offset > 0) {
                onDone(first, null)
                return@callDetailed
            }
            val firstRevision = first.revision ?: return@callDetailed onError("Invalid visual image response")
            val expectedSize = first.sizeBytes ?: return@callDetailed onError("Invalid visual image response")
            if (first.offset != 0) return@callDetailed onError("Invalid visual image offset")
            if (expectedSize < 0) return@callDetailed onError("Invalid visual image response")
            if (expectedSize > maxBytes) return@callDetailed onError("Image too large")
            fun decodeChunk(page: AgentSessionVisualImageResult, fail: (String) -> Unit): ByteArray? {
                val raw = page.base64 ?: run {
                    fail("Invalid visual image data")
                    return null
                }
                return try {
                    Base64.getDecoder().decode(raw)
                } catch (_: IllegalArgumentException) {
                    fail("Invalid visual image data")
                    null
                }
            }
            val chunk = decodeChunk(first, onError) ?: return@callDetailed
            if (expectedSize > 0 && chunk.isEmpty()) return@callDetailed onError("Image download stalled")
            if (chunk.size.toLong() > maxBytes.toLong()) return@callDetailed onError("Image too large")
            if (chunk.size > expectedSize) return@callDetailed onError("Image size mismatch")
            if (chunk.size == expectedSize) {
                val doneResult = if (encodeBase64) {
                    first.copy(offset = 0, sizeBytes = chunk.size)
                } else {
                    first.copy(offset = 0, sizeBytes = chunk.size, base64 = null)
                }
                onDone(doneResult, chunk)
                return@callDetailed
            }
            var assembled: ByteArray? = ByteArray(expectedSize)
            val failPage: (String) -> Unit = { msg ->
                assembled = null
                onError(msg)
            }
            System.arraycopy(chunk, 0, assembled!!, 0, chunk.size)
            var written = chunk.size
            fun fetchPage(nextOffset: Int, pagesFetched: Int) {
                if (closed || sessionGeneration != gen || sessionId != session) {
                    failPage(if (closed) "Chat closed" else "Image request cancelled")
                    return
                }
                if (pagesFetched >= VISUAL_IMAGE_MAX_PAGES) {
                    failPage("Image took too many pages")
                    return
                }
                val pageParams = try {
                    readVisualImageParams(session, src, knownRevision = null, offset = nextOffset, maxBytes = maxBytes)
                } catch (e: IllegalArgumentException) {
                    failPage(e.message ?: "Invalid visual image request")
                    return
                }
                var pageCallId: String? = null
                var pageFinished = false
                val pid = client.callDetailed(
                    "agentSession.readVisualImage",
                    pageParams,
                    bot.host.id,
                    onError = { err ->
                        pageFinished = true
                        val pageTracked = pageCallId?.let { visualImageCalls.remove(it) != null } ?: true
                        if (closed || sessionGeneration != gen || sessionId != session) {
                            if (pageTracked) failPage(if (closed) "Chat closed" else "Image request cancelled")
                            return@callDetailed
                        }
                        if (pageTracked) failPage(err.message)
                    },
                ) { nextResult ->
                    pageFinished = true
                    val pageTracked = pageCallId?.let { visualImageCalls.remove(it) != null } ?: true
                    if (closed || sessionGeneration != gen || sessionId != session) {
                        if (pageTracked) failPage(if (closed) "Chat closed" else "Image request cancelled")
                        return@callDetailed
                    }
                    if (!pageTracked) return@callDetailed
                    val buf = assembled ?: return@callDetailed
                    val page = AgentSessionVisualImageResult.parse(nextResult)
                    if (!page.ok) {
                        assembled = null
                        onDone(page, null)
                        return@callDetailed
                    }
                    if (page.unchanged || page.revision != firstRevision) {
                        failPage("Image changed while loading")
                        return@callDetailed
                    }
                    val pageChunk = decodeChunk(page, failPage) ?: return@callDetailed
                    if (expectedSize > 0 && pageChunk.isEmpty()) return@callDetailed failPage("Image download stalled")
                    if (page.offset != nextOffset) return@callDetailed failPage("Image changed while loading")
                    if (page.sizeBytes != null && page.sizeBytes != expectedSize) {
                        return@callDetailed failPage("Image changed while loading")
                    }
                    if (written.toLong() + pageChunk.size.toLong() > maxBytes.toLong()) {
                        return@callDetailed failPage("Image too large")
                    }
                    if (written + pageChunk.size > expectedSize) return@callDetailed failPage("Image size mismatch")
                    System.arraycopy(pageChunk, 0, buf, written, pageChunk.size)
                    written += pageChunk.size
                    if (written >= expectedSize) {
                        assembled = null
                        val doneResult = if (encodeBase64) {
                            first.copy(
                                offset = 0,
                                sizeBytes = written,
                                base64 = Base64.getEncoder().encodeToString(buf),
                            )
                        } else {
                            first.copy(offset = 0, sizeBytes = written, base64 = null)
                        }
                        onDone(doneResult, buf)
                    } else {
                        fetchPage(written, pagesFetched + 1)
                    }
                }
                pageCallId = pid
                if (!pageFinished) {
                    if (closed || sessionGeneration != gen || sessionId != session) {
                        client.forget(pid)
                        failPage(if (closed) "Chat closed" else "Image request cancelled")
                    } else {
                        visualImageCalls[pid] = failPage
                    }
                }
            }
            fetchPage(written, 1)
        }
        firstCallId = id
        if (!firstFinished) {
            if (closed || sessionGeneration != gen || sessionId != session) {
                client.forget(id)
                onError(if (closed) "Chat closed" else "Image request cancelled")
            } else {
                visualImageCalls[id] = onError
            }
        }
    }

    /** Stages or clears the next-turn target agent via `agentSession.setTargetSelection`. */
    fun setTargetSelection(
        agent: String?,
        onError: (String) -> Unit = {},
        onDone: (AgentSessionTargetSelectionResult) -> Unit,
    ) {
        if (closed) return
        val session = sessionId ?: return onError("No active chat")
        if (STAGED_TARGET_SELECTION_CAP !in bot.host.capabilities) {
            return onError("Switching agent not supported on this host")
        }
        val fence = state.fence ?: return onError("Chat is still loading")
        val cleanAgent = agent?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanAgent != null && !STRUCTURED_AGENT_ID.matches(cleanAgent)) {
            return onError("Invalid agent")
        }
        val targetSelection: Any = if (cleanAgent == null) {
            JSONObject.NULL
        } else {
            JSONObject().put("agent", cleanAgent)
        }
        val fields = JSONObject().put("targetSelection", targetSelection)
        val envelope = JSONObject()
            .put("sessionId", session)
            .put("clientOperationId", Mutations.newOperationId())
            .put("expectedRuntimeFence", fence.toLong())
            .put("payloadFingerprint", Mutations.fingerprint("agentSession.setTargetSelection", session, fields))
        val params = JSONObject()
            .put("envelope", envelope)
            .put("targetSelection", targetSelection)
        val gen = sessionGeneration
        client.callDetailed(
            "agentSession.setTargetSelection",
            params,
            bot.host.id,
            onError = { err ->
                if (closed || sessionGeneration != gen || sessionId != session) return@callDetailed
                onError(err.message)
            },
        ) { result ->
            if (closed || sessionGeneration != gen || sessionId != session) return@callDetailed
            onDone(AgentSessionTargetSelectionResult.parse(result))
        }
    }

    /** Reads a bounded text attachment chunk via `agentSessionAttachment.readTextChunk`. */
    fun readTextAttachmentChunk(
        path: String,
        offset: Int = 0,
        length: Int = 32_768,
        expectedSnapshot: String? = null,
        onError: (String) -> Unit = {},
        onDone: (TextAttachmentChunkResult) -> Unit,
    ) {
        if (closed) return
        if (TEXT_ATTACHMENT_READ_CAP !in bot.host.capabilities) {
            return onError("Attachment preview not supported on this host")
        }
        val params = try {
            textAttachmentChunkParams(path, offset, length, expectedSnapshot)
        } catch (e: IllegalArgumentException) {
            return onError(e.message ?: "Invalid attachment chunk request")
        }
        client.callDetailed(
            "agentSessionAttachment.readTextChunk",
            params,
            bot.host.id,
            onError = { err ->
                if (closed) return@callDetailed
                onError(err.message)
            },
        ) { result ->
            if (closed) return@callDetailed
            val parsed = TextAttachmentChunkResult.parse(result)
            if (parsed == null) {
                onError("Invalid attachment chunk")
                return@callDetailed
            }
            onDone(parsed)
        }
    }

    /** Quietly reports whether this chat's live text is currently shown on screen. */
    fun setLiveTextShown(shown: Boolean) {
        if (closed) return
        liveTextDesired = shown
        val session = sessionId ?: return
        if (LIVE_TEXT_VIEWER_CAP !in bot.host.capabilities) return
        val viewerId = liveTextViewerId ?: return
        if (!liveTextRegistered || shown == liveTextTold) return
        val seq = ++liveTextViewerSeq
        liveTextTold = shown
        val params = JSONObject()
            .put("sessionId", session)
            .put("viewerId", viewerId)
            .put("shown", shown)
            .put("seq", seq)
        client.callDetailed("agentSession.liveTextShown", params, bot.host.id, onError = {}) {}
    }

    /** Best-effort `agentSession.hold` keep-alive for the active session. */
    fun hold(holderId: String) {
        if (closed) return
        val session = sessionId ?: return
        val cleanHolder = holderId.trim().ifEmpty { return }
        heldSessionId = session
        heldHolderId = cleanHolder
        val params = JSONObject()
            .put("sessionId", session)
            .put("holderId", cleanHolder)
        client.callDetailed("agentSession.hold", params, bot.host.id, onError = {}) {}
    }

    /** Best-effort `agentSession.release` paired with an earlier [hold]. */
    fun release(holderId: String) {
        val session = heldSessionId ?: sessionId ?: return
        val cleanHolder = holderId.trim().ifEmpty { return }
        if (heldSessionId == session && heldHolderId == cleanHolder) {
            heldSessionId = null
            heldHolderId = null
        }
        val params = JSONObject()
            .put("sessionId", session)
            .put("holderId", cleanHolder)
        client.callDetailed("agentSession.release", params, bot.host.id, onError = {}) {}
    }

    /** Closes the active session on the execution host via `agentSession.close`. */
    fun closeSession(onError: (String) -> Unit, onDone: (AgentSessionMutationAck) -> Unit) {
        if (closed) return
        val session = sessionId ?: return onError("No active chat")
        val gen = sessionGeneration
        client.call(
            "agentSession.close",
            JSONObject().put("sessionId", session),
            bot.host.id,
            onError = { why ->
                if (!closed && sessionGeneration == gen && sessionId == session) onError(why)
            },
        ) { result ->
            if (!closed && sessionGeneration == gen && sessionId == session) {
                onDone(AgentSessionMutationAck.parse(result))
            }
        }
    }

    /** Ensures the active session is attached on the execution host via `agentSession.ensure`. */
    fun ensureSession(
        location: JSONObject,
        provider: String,
        agent: String,
        accountHome: JSONObject,
        providerHandle: JSONObject,
        onError: (String) -> Unit,
        onDone: (AgentSessionMutationAck) -> Unit,
    ) {
        if (closed) return
        val session = sessionId ?: return onError("No active chat")
        val cleanProvider = provider.trim().ifEmpty { return onError("Missing provider") }
        val cleanAgent = agent.trim().ifEmpty { return onError("Missing agent") }
        val params = Mutations.ensureSession(
            sessionId = session,
            expectedRuntimeFence = state.fence?.toLong(),
            operationId = Mutations.newOperationId(),
            location = location,
            provider = cleanProvider,
            agent = cleanAgent,
            accountHome = accountHome,
            providerHandle = providerHandle,
        )
        val gen = sessionGeneration
        client.call(
            "agentSession.ensure",
            params,
            bot.host.id,
            onError = { why ->
                if (!closed && sessionGeneration == gen && sessionId == session) onError(why)
            },
        ) { result ->
            if (!closed && sessionGeneration == gen && sessionId == session) {
                onDone(AgentSessionMutationAck.parse(result))
            }
        }
    }

    /** Silent best-effort `orchestration.workerChatTouch` ping on the execution host. */
    fun touchWorkerChat(paneKey: String? = null) {
        if (closed) return
        val params = buildWorkerSubjectParams(paneKey = paneKey, sessionId = sessionId) ?: return
        client.callDetailed("orchestration.workerChatTouch", params, bot.host.id, onError = {}) {}
    }

    /** Saves native chat option picks on the paired desktop via `settings.mutateNativeChatSessionOptions`. */
    fun rememberOptionPicks(
        agent: String,
        picks: List<NativeChatOptionPick>,
        onError: (String) -> Unit = {},
        onDone: () -> Unit = {},
    ) {
        if (closed) return
        val params = buildMutateNativeChatSessionOptionsParams(
            agent = agent,
            sessionId = sessionId,
            picks = picks,
        ) ?: return onError("Invalid option selection")
        val gen = sessionGeneration
        val session = sessionId
        client.call(
            "settings.mutateNativeChatSessionOptions",
            params,
            host = null,
            onError = { why ->
                if (!closed && sessionGeneration == gen && sessionId == session) onError(why)
            },
        ) { result ->
            if (!closed && sessionGeneration == gen && sessionId == session) {
                if (result.has("ok") && !result.optBoolean("ok")) {
                    onError("Could not save option picks")
                } else {
                    onDone()
                }
            }
        }
    }

    private fun runThreadGoalAction(
        session: String,
        params: JSONObject,
        onError: (String) -> Unit,
        onDone: () -> Unit,
    ) {
        val gen = sessionGeneration
        updatingGoal = true
        problem = null
        onChange(this)
        if (closed || gen != sessionGeneration || sessionId != session) return
        client.call(
            "agentSession.threadGoal",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                updatingGoal = false
                problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
            },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            updatingGoal = false
            if (!result.optBoolean("ok")) {
                val why = result.optJSONObject("refusal")?.text("message") ?: refusal(result)
                problem = why
                onChange(this)
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                onError(why)
                return@call
            }
            readOptions(session)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            onChange(this)
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            onDone()
        }
    }

    fun answer(approval: Approval, allow: Boolean) = respond { session, fence ->
        val params = Mutations.answerApproval(session, fence, Mutations.newOperationId(), approval, if (allow) approval.allowId else approval.denyId)
        write("agentSession.respondToApproval", params)
    }

    fun answerWorker(approval: WorkerApproval, allow: Boolean) {
        if (closed) return
        val session = sessionId ?: return
        val gen = sessionGeneration
        onlyLooking = false
        problem = null
        val params = JSONObject()
            .put("dispatch", approval.dispatchId)
            .put("prompt", approval.approvalId)
            .put("decision", if (allow) "allow" else "deny")
        if (!allow) params.put("reason", "Denied by the owner.")
        client.call(
            "orchestration.approvalAnswer",
            params,
            bot.host.id,
            onError = { why ->
                if (closed || gen != sessionGeneration || sessionId != session) return@call
                problem = why
                onChange(this)
            },
        ) {
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            workerApprovals = workerApprovals.filterNot { it.approvalId == approval.approvalId }
            rawWorkerDock?.let { workers = WorkerDockEntry.parseSnapshot(it, workerApprovals) }
            onChange(this)
        }
    }

    fun answer(question: Prompt.Question, answers: Map<Int, Answer>) = respond { session, fence ->
        write("agentSession.respondToQuestion", Mutations.answerQuestion(session, fence, Mutations.newOperationId(), question, answers))
    }

    /** Has the bot stop what it is doing in this chat. */
    fun halt() {
        val turn = state.runningTurn ?: return
        val session = sessionId ?: return
        val fence = state.fence ?: return
        val gen = sessionGeneration
        stopping = true
        problem = null
        client.call(
            "agentSession.cancel",
            Mutations.cancel(session, fence, Mutations.newOperationId(), turn),
            bot.host.id,
            onError = { if (!closed && gen == sessionGeneration && sessionId == session) notStopped(it) },
        ) {
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            stopping = false
            if (it.optBoolean("ok")) onChange(this) else notStopped(refusal(it))
        }
        onChange(this)
    }

    /** The bot is still at work, so what was asked of it stays followed. */
    private fun notStopped(why: String) {
        stopping = false
        problem = "Not stopped. $why"
        onChange(this)
    }

    private fun refusal(result: JSONObject) =
        "Orca refused: ${(result.optJSONObject("refusal")?.text("code") ?: "unknown reason").replace('_', ' ')}"

    private fun respond(send: (String, Int) -> Unit) {
        val session = sessionId ?: return
        val fence = state.fence ?: return
        onlyLooking = false
        problem = null
        send(session, fence)
    }

    private fun write(method: String, params: JSONObject) {
        val session = sessionId ?: return
        val gen = sessionGeneration
        client.call(
            method,
            params,
            bot.host.id,
            onError = { why -> if (!closed && gen == sessionGeneration && sessionId == session) stop(why) },
        ) { result ->
            if (closed || gen != sessionGeneration || sessionId != session) return@call
            if (!result.optBoolean("ok")) stop(refusal(result))
        }
    }

    private fun stop(why: String) {
        if (closed) return
        currentRequests.reset()
        releaseActiveEditHold()
        bumpGeneration()
        clearWorkers()
        runningCommand = false
        continuing = false
        stopping = false
        queueBusy = false
        updatingGoal = false
        rewinding = false
        lastRewindNote = null
        awaitingRewindEpoch = null
        awaitingRewindSeq = null
        preRewindSeq = null
        if (sessionId == null || onlyLooking) {
            workerDockGen++
            slackMirror = null
            slackMirrorLoadedFor = null
            handoffStatus = null
            handoffLoadedFor = null
            workerDockSeq = 0
            latestAppliedDockSeq = 0
        }
        if (onlyLooking) {
            // Nothing was asked of it, so there is nothing to report; a message may still start it.
            detach()
            subscription = null
            sessionId = null
            threadGoalReport = null
            optionsLoaded = false
            sessionMcp = null
            sessionCommands = null
            olderHistoryError = null
            loadedOlderPages = false
            rewindSupport = null
            state = ChatState()
            return onChange(this)
        }
        problem = why
        opening = false
        if (unsent != null) lastStoppedUnsent = unsent
        unsentQueue.clear()
        // It never began, so the next message must begin it.
        if (sessionId == null) onlyLooking = true
        messageId = null
        onChange(this)
    }

    private fun clearWorkers() {
        workerDockGen++
        workerApprovalsGen++
        workerSubscription?.let { id ->
            workerSubscription = null
            client.forget(id)
            client.call("orchestration.workerApprovalsUnsubscribe", JSONObject().put("subscriptionId", id), bot.host.id, onError = {}) {}
        }
        cancelWorkerDockSubscription()
        workerApprovals = emptyList()
        pendingWorkers = null
    }

    private fun cancelWorkerDockSubscription() {
        workerDockGen++
        workerDockSubscription?.let { id ->
            workerDockSubscription = null
            client.forget(id)
            client.call("orchestration.workerApprovalsUnsubscribe", JSONObject().put("subscriptionId", id), bot.host.id, onError = {}) {}
        }
    }

    private fun cancelSessionMcpCall() {
        sessionMcpSeq++
        sessionMcpCallId?.let(client::forget)
        sessionMcpCallId = null
        sessionMcpLoading = false
        sessionMcpBusyServer = null
    }

    private fun cancelSessionCommandsCall() {
        sessionCommandsSeq++
        sessionCommandsCallId?.let(client::forget)
        sessionCommandsCallId = null
        sessionCommandsLoading = false
    }

    private fun cancelHistoryCall() {
        historySeq++
        historyCallId?.let(client::forget)
        historyCallId = null
        loadingOlderHistory = false
        olderHistoryError = null
    }

    fun cancelRewindCheckpointCall() {
        rewindCheckpointSeq++
        rewindCheckpointCallId?.let(client::forget)
        rewindCheckpointCallId = null
    }

    private fun cancelVisualImageCalls(reason: String) {
        val pending = visualImageCalls.entries.toList()
        visualImageCalls.clear()
        pending.forEach { (id, onError) ->
            client.forget(id)
            onError(reason)
        }
    }

    private fun bumpGeneration(visualImageCancelReason: String = "Image request cancelled") {
        sessionGeneration++
        backgroundOnly = false
        handoffLoadedFor = null
        activeSendOp = null
        sendSeq = 0
        lastSettledSendSeq = 0
        accountUsageLoadingFor = null
        cancelSessionMcpCall()
        cancelSessionCommandsCall()
        cancelHistoryCall()
        cancelRewindCheckpointCall()
        cancelVisualImageCalls(visualImageCancelReason)
        val pending = probeCalls.toList()
        probeCalls.clear()
        pending.forEach(client::forget)
    }

    fun close() {
        closed = true
        workerDockGen++
        workerApprovalsGen++
        slackMirror = null
        slackMirrorLoadedFor = null
        handoffStatus = null
        handoffLoadedFor = null
        workerDockSeq = 0
        latestAppliedDockSeq = 0
        currentRequests.reset()
        releaseActiveEditHold()
        bumpGeneration(visualImageCancelReason = "Chat closed")
        detach()
    }

    private fun protectedItemIds(): Set<String> {
        val items = currentRequests.state.items ?: return emptySet()
        if (items.isEmpty()) return emptySet()
        val ids = HashSet<String>(items.size * 2)
        for (item in items) {
            item.text("itemId")?.let(ids::add)
            item.optJSONObject("turnScope")?.text("turnItemId")?.let(ids::add)
        }
        return ids
    }

    private fun detach() {
        clearWorkers()
        val prevHeldSession = heldSessionId
        val prevHeldHolder = heldHolderId
        heldSessionId = null
        heldHolderId = null
        if (prevHeldSession != null && prevHeldHolder != null) {
            val releaseParams = JSONObject()
                .put("sessionId", prevHeldSession)
                .put("holderId", prevHeldHolder)
            client.callDetailed("agentSession.release", releaseParams, bot.host.id, onError = {}) {}
        }
        liveTextRegistered = false
        liveTextViewerId = null
        liveTextViewerSeq = 0
        val id = subscription ?: return
        subscription = null
        client.forget(id)
        val params = JSONObject().put("subscriptionId", id)
        sessionId?.let { params.put("sessionId", it) }
        client.call("agentSession.unsubscribe", params, bot.host.id, onError = {}) {}
    }

    companion object {
        const val WORKER_APPROVALS = "orchestration.paired-worker-approvals.v1"
        const val ACCOUNT_USAGE = "agent-session.account-usage.phone.v1"
        const val CONTINUE_INTERRUPTED = "agent-session.continue-interrupted.phone.v1"
        const val QUEUED_MESSAGES = "agent-session.queued-messages.v2"
        const val QUEUED_MESSAGE_EDIT = "agent-session.queued-message-edit.v1"
        const val QUEUED_MESSAGE_REORDER = "agent-session.queued-message-reorder.v1"
        const val QUEUE_BATCH = "agent-session.queue-batch.v1"
        const val QUEUE_BATCH_LIVE = "agent-session.queue-batch-live.v1"
        const val SEND_RECORDED = "agent-session.send-recorded.v1"
        const val ITEM_DETAIL = "agent-session.item-detail.v1"
        const val SKIP_ASYNC_QUESTIONS = "agent-session.skip-async-questions.v1"
        const val USAGE_LIMIT_CANCEL = "agent-session.usage-limit-auto-continue.phone-cancel.v1"
        const val USAGE_LIMIT_RESUME = "agent-session.usage-limit-auto-continue.phone-resume.v1"
        const val THREAD_GOAL = "agent-session.thread-goal.phone.v1"
        const val RENAME = "agent-session.rename.phone.v1"
        const val SESSION_MCP = "agent-session.mcp.v1"
        const val PHONE_REWIND = "agent-session.rewind.phone.v1"
        const val REWIND_FILES = "agent-session.rewind-files.v1"
        const val REWIND_FILES_PARTIAL_NOTE = "Files partly restored — check Orca"
        const val REWIND_FILES_FAILED_NOTE = "Files couldn't be restored — check Orca"
        private val CONVERSATION_COMMANDS = setOf("clear", "compact")
        private val UNCERTAIN_DELIVERY_MARKERS = listOf(
            "too long",
            "lost the connection",
            "disconnected",
            "closed",
            "timed out",
        )
        private val UNCERTAIN_REWIND_MARKERS = listOf(
            "too long",
            "lost the connection",
            "disconnected",
            "timed out",
        )
        private const val MAX_ACCEPTED_QUEUED_OPS = 64
        private const val MAX_ITEM_DETAIL_CHARS = 12_000
        private const val MAX_HISTORY = 40
        private const val MAX_PROMPT_BYTES = 262_144
        private const val VISUAL_IMAGE_DEFAULT_MAX_BYTES = 4 * 1024 * 1024
        private const val VISUAL_IMAGE_MAX_PAGES = 64
        private val EDIT_HOLD_ENDED_STATUSES = setOf("released", "expired", "changed", "gone", "not-editable")
        private val STRUCTURED_AGENT_ID = Regex("^[A-Za-z][A-Za-z0-9_-]{0,63}$")
    }
}

internal fun queuedMoveError(result: JSONObject): String? {
    val status = result.optJSONObject("value")?.optString("status")
    return if (status == "moved" || status == "unchanged") null else "Queue changed. Try again."
}

private val MAX_CONTEXT_INT_BIG: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())
private val MAX_CONTEXT_INT_DEC: BigDecimal = BigDecimal.valueOf(Int.MAX_VALUE.toLong())

private fun finiteNonNegDouble(raw: Any?): Double? = when (raw) {
    is Byte -> raw.toDouble().takeIf { it >= 0.0 }
    is Short -> raw.toDouble().takeIf { it >= 0.0 }
    is Int -> raw.toDouble().takeIf { it >= 0.0 }
    is Long -> raw.toDouble().takeIf { it >= 0.0 }
    is Float -> raw.toDouble().takeIf { it.isFinite() && it >= 0.0 }
    is Double -> raw.takeIf { it.isFinite() && it >= 0.0 }
    is BigInteger -> if (raw.signum() >= 0) raw.toDouble().takeIf { it.isFinite() } else null
    is BigDecimal -> if (raw.signum() >= 0) raw.toDouble().takeIf { it.isFinite() } else null
    else -> null
}

private fun roundedNonNegPercent(value: Double): Int? {
    if (!value.isFinite() || value < 0.0 || value > Int.MAX_VALUE.toDouble()) return null
    val rounded = Math.round(value)
    return if (rounded in 0L..Int.MAX_VALUE.toLong()) rounded.toInt() else null
}

internal fun parseContextPercent(options: JSONObject): Int? {
    val current = options.optJSONObject("contextUsage")?.optJSONObject("current") ?: return null
    val used = current.optJSONObject("used") ?: return null
    return when (used.opt("kind") as? String) {
        "report", "percentage" -> {
            val raw = used.opt("percentage")
            if (raw is BigInteger && raw > MAX_CONTEXT_INT_BIG) return null
            if (raw is BigDecimal && raw.compareTo(MAX_CONTEXT_INT_DEC) > 0) return null
            val percentage = finiteNonNegDouble(raw) ?: return null
            roundedNonNegPercent(percentage)
        }
        "estimate" -> {
            val windowTokens = finiteNonNegDouble(current.optJSONObject("window")?.opt("tokens"))
                ?.takeIf { it > 0.0 }
                ?: return null
            val usage = used.optJSONObject("usage") ?: return null
            val inputTokens = finiteNonNegDouble(usage.opt("inputTokens")) ?: return null
            val cacheCreationTokens = finiteNonNegDouble(usage.opt("cacheCreationInputTokens")) ?: return null
            val cacheReadTokens = finiteNonNegDouble(usage.opt("cacheReadInputTokens")) ?: return null
            val usedTokens = inputTokens + cacheCreationTokens + cacheReadTokens
            if (!usedTokens.isFinite() || usedTokens < 0.0) return null
            val scaled = usedTokens * 100.0
            val percentage = if (scaled.isFinite()) scaled / windowTokens else (usedTokens / windowTokens) * 100.0
            roundedNonNegPercent(percentage)
        }
        else -> null
    }
}
