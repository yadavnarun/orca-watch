package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Live rate-limit quota windows for a chat's provider account, from `agentSession.accountUsage`. */
data class AccountUsage(val summary: String, val detail: String?, val high: Boolean) {
    companion object {
        fun parse(json: JSONObject): AccountUsage? {
            if (json.text("status") != "ok") return null
            val limits = json.optJSONObject("rateLimits") ?: return null
            val status = limits.text("status")
            if (status != null && status != "ok") return null
            fun pct(window: JSONObject?): Int? {
                if (window == null || !window.has("usedPercent") || window.isNull("usedPercent")) return null
                val raw = window.optDouble("usedPercent")
                if (!raw.isFinite()) return null
                return kotlin.math.round(raw).toInt().coerceIn(0, 100)
            }
            val session = limits.optJSONObject("session")
            val weekly = limits.optJSONObject("weekly")
            val monthly = limits.optJSONObject("monthly")
            val sessionPct = pct(session)
            val weeklyPct = pct(weekly)
            val monthlyPct = pct(monthly)
            val parts = ArrayList<String>()
            val percents = ArrayList<Int>()
            sessionPct?.let { parts += "5h $it%"; percents += it }
            weeklyPct?.let { parts += "7d $it%"; percents += it }
            var showedMonthly = false
            if (parts.isEmpty() && monthlyPct != null) {
                parts += "30d $monthlyPct%"
                percents += monthlyPct
                showedMonthly = true
            }
            if (parts.isEmpty()) return null
            val accountObj = json.optJSONObject("account")
            val accountLabel = accountObj?.text("displayName") ?: accountObj?.text("email")
            val resetLabel = (if (sessionPct != null) session?.text("resetDescription") else null)
                ?: (if (weeklyPct != null) weekly?.text("resetDescription") else null)
                ?: (if (showedMonthly) monthly?.text("resetDescription") else null)
            val detail = listOfNotNull(
                accountLabel,
                resetLabel?.let { "resets $it" },
            ).joinToString(" · ").ifEmpty { null }
            return AccountUsage(
                summary = parts.joinToString(" · "),
                detail = detail,
                high = (percents.maxOrNull() ?: 0) >= 80,
            )
        }
    }
}

/** Status of a single MCP server attached to a chat session, from `agentSession.mcp`. */
data class SessionMcpServer(
    val name: String,
    val status: String,
    val source: String?,
    val toolCount: Int?,
    val error: String?,
    val canReconnect: Boolean,
    val canToggle: Boolean,
    val orcaChange: String?,
) {
    companion object {
        fun parse(json: JSONObject): SessionMcpServer? {
            val name = json.text("name") ?: return null
            val status = json.text("status") ?: return null
            val toolCount = json.nonNegLong("toolCount")?.takeIf { it <= Int.MAX_VALUE }?.toInt()
            return SessionMcpServer(
                name = name,
                status = status,
                source = json.text("source"),
                toolCount = toolCount,
                error = json.text("error"),
                canReconnect = json.optBoolean("canReconnect", false),
                canToggle = json.optBoolean("canToggle", false),
                orcaChange = json.text("orcaChange"),
            )
        }
    }
}

/** Live MCP server list for a chat session, from `agentSession.mcp`. */
data class SessionMcpResult(
    val status: String,
    val servers: List<SessionMcpServer>,
    val message: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SessionMcpResult {
            val status = json.text("status") ?: "failed"
            val servers = json.optJSONArray("servers").objects().mapNotNull(SessionMcpServer::parse)
            return SessionMcpResult(
                status = status,
                servers = servers,
                message = json.text("message"),
            )
        }
    }
}

/** A slash command or skill reported for a chat session, from `agentSession.commands`. */
data class SessionSlashCommand(
    val name: String,
    val kind: String,
    val kindUnspecified: Boolean = false,
    val description: String? = null,
    val argumentHint: String? = null,
    val builtin: Boolean = false,
    val path: String? = null,
    val unavailableReason: String? = null,
    val mcp: Boolean = false,
) {
    val isSkill: Boolean get() = kind == "skill" && !kindUnspecified
    val isAvailable: Boolean get() = unavailableReason == null
    val slashText: String get() = "/${name.trimStart('/')}"

    companion object {
        fun parse(json: JSONObject): SessionSlashCommand? {
            val name = json.text("name")?.trim()?.takeIf { it.trimStart('/').isNotBlank() } ?: return null
            val kind = if (json.text("kind") == "skill") "skill" else "command"
            return SessionSlashCommand(
                name = name,
                kind = kind,
                kindUnspecified = json.optBoolean("kindUnspecified", false),
                description = json.text("description"),
                argumentHint = json.text("argumentHint"),
                builtin = json.optBoolean("builtin", false),
                path = json.text("path"),
                unavailableReason = json.text("unavailableReason"),
                mcp = json.optBoolean("mcp", false),
            )
        }
    }
}

/** Slash commands and skills available for a chat session, from `agentSession.commands`. */
data class SessionCommandsResult(
    val commands: List<SessionSlashCommand>,
    val commandsPending: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): SessionCommandsResult = SessionCommandsResult(
            commands = json.optJSONArray("commands").objects().mapNotNull(SessionSlashCommand::parse),
            commandsPending = json.optBoolean("commandsPending", false),
        )
    }
}

/** A pending yes/no from the agent. [allowId]/[denyId] apply to this one action only, never a standing rule. */
data class Approval(
    val itemId: String,
    val revision: Int,
    val title: String,
    val detail: String,
    val allowId: String,
    val denyId: String,
)

/** A worker's permission prompt surfaced in its coordinator chat. */
data class WorkerApproval(
    val approvalId: String,
    val dispatchId: String,
    val workerName: String,
    val title: String,
    val detail: String,
    val canAllow: Boolean,
    val canDeny: Boolean,
) {
    companion object {
        fun parse(entry: JSONObject): WorkerApproval? {
            val approval = entry.optJSONObject("approval") ?: return null
            if (approval.optString("state") != "open") return null
            val actions = approval.optJSONArray("allowedActions")?.let { all -> (0 until all.length()).map(all::optString).toSet() }.orEmpty()
            val canAllow = "allow" in actions
            val canDeny = "deny" in actions
            if (!canAllow && !canDeny) return null
            val worker = approval.optJSONObject("worker") ?: return null
            val dispatchId = worker.text("dispatchId") ?: return null
            val approvalId = approval.text("approvalId") ?: return null
            val summary = approval.optJSONObject("summary")
            val workerInfo = entry.optJSONObject("worker")
            val workerName = workerInfo?.text("label") ?: workerInfo?.optJSONObject("task")?.text("title") ?: "Worker"
            val title = summary?.text("title") ?: summary?.text("tool") ?: "Approve this action?"
            val detail = listOfNotNull(summary?.text("detail"), summary?.text("reason")).distinct().joinToString("\n\n")
            return WorkerApproval(approvalId, dispatchId, workerName, title, detail, canAllow, canDeny)
        }
    }
}

/** A message waiting in, or returned from, a chat's queue. */
data class QueuedMessage(
    val messageId: String,
    val position: Int,
    val text: String,
    val state: String,
    val paused: Boolean,
    val pausedReason: String?,
    val returnedReason: String?,
    val queuePaused: Boolean?,
    val unattended: Boolean,
    val isCommand: Boolean,
    val origin: String?,
    val rawBody: JSONObject? = null,
    val editableText: String? = null,
    val imageCount: Int = 0,
) {
    val isReturned: Boolean get() = state == "returned"
    val isResumeEligible: Boolean get() = state == "waiting" && !paused
    val isEditable: Boolean get() = editableText != null && rawBody != null
    val statusLabel: String
        get() = when {
            isReturned -> returnedReason?.takeIf { it.isNotBlank() } ?: "Returned"
            paused -> if (pausedReason == "send_failed") "Failed to send" else "Paused"
            else -> "Queued"
        }

    companion object {
        fun parse(json: JSONObject): QueuedMessage? {
            val messageId = json.text("messageId") ?: return null
            val body = json.optJSONObject("body")
            val origin = body?.text("origin")
            val cmdName = body?.optJSONObject("command")?.text("name")
            val blocks = body?.optJSONArray("blocks").objects()
            val rawText = blocks.filter { it.optString("type") == "text" }
                .joinToString("\n") { (it.opt("text") as? String).orEmpty() }
            val blockText = rawText.trim()
            val imageCount = blocks.count { it.optString("type") == "image-ref" }
            val text = when {
                blockText.isNotEmpty() -> blockText
                imageCount == 1 -> "[Image]"
                imageCount > 1 -> "$imageCount images"
                cmdName != null -> "/$cmdName"
                else -> "(message)"
            }
            val rawBody = body?.let { JSONObject(it.toString()) }
            val editableText = when {
                body == null -> null
                body.has("command") && !body.isNull("command") -> null
                body.optString("origin") == "automation-run" -> null
                blocks.any { val type = it.optString("type"); type != "text" && type != "image-ref" } -> null
                else -> rawText
            }
            return QueuedMessage(
                messageId = messageId,
                position = json.optInt("position"),
                text = text,
                state = json.text("state") ?: "waiting",
                paused = json.optBoolean("paused", false),
                pausedReason = json.text("pausedReason"),
                returnedReason = json.text("returnedReason"),
                queuePaused = if (json.has("queuePaused") && !json.isNull("queuePaused")) json.optBoolean("queuePaused") else null,
                unattended = json.optBoolean("unattended", false),
                isCommand = cmdName != null,
                origin = origin,
                rawBody = rawBody,
                editableText = editableText,
                imageCount = imageCount,
            )
        }
    }
}

/** A goal attached to a chat thread. */
data class ThreadGoal(
    val objective: String,
    val status: String,
    val tokenBudget: Long?,
    val tokensUsed: Long,
    val timeUsedSeconds: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val checks: Int = 0,
    val lastCheck: String? = null,
) {
    val isOpen: Boolean get() = status != "complete"
    val nextStatusChange: String?
        get() = when (status) {
            "active" -> "paused"
            "paused", "blocked", "usageLimited" -> "active"
            else -> null
        }
    val needsAttention: Boolean get() = status in ATTENTION_STATUSES

    fun statusLabel(working: Boolean): String? = when (status) {
        "active" -> if (working) "Pursuing goal" else "Goal set"
        "paused" -> "Paused goal"
        "blocked" -> "Goal blocked"
        "usageLimited", "budgetLimited" -> "Goal limited"
        else -> null
    }

    fun elapsedSeconds(nowMs: Long, turnRunning: Boolean, runningTurnStartedAt: Long?): Long {
        val base = timeUsedSeconds.coerceAtLeast(0L)
        if (status != "active" || !turnRunning || runningTurnStartedAt == null || nowMs <= runningTurnStartedAt) {
            return base
        }
        return base + ((nowMs - runningTurnStartedAt) / 1000L).coerceAtLeast(0L)
    }

    companion object {
        private val KNOWN_STATUSES = setOf("active", "paused", "blocked", "usageLimited", "budgetLimited", "complete")
        private val ATTENTION_STATUSES = setOf("blocked", "usageLimited", "budgetLimited")

        fun parse(json: JSONObject): ThreadGoal? {
            val objective = json.text("objective") ?: return null
            val status = json.text("status")?.takeIf { it in KNOWN_STATUSES } ?: return null
            val tokenBudget = if (!json.has("tokenBudget") || json.isNull("tokenBudget")) {
                null
            } else {
                json.nonNegLong("tokenBudget")
            }
            val tokensUsed = json.nonNegLong("tokensUsed") ?: return null
            val timeUsedSeconds = json.nonNegLong("timeUsedSeconds") ?: return null
            val createdAt = json.nonNegLong("createdAt") ?: return null
            val updatedAt = json.nonNegLong("updatedAt") ?: return null
            return ThreadGoal(
                objective = objective,
                status = status,
                tokenBudget = tokenBudget,
                tokensUsed = tokensUsed,
                timeUsedSeconds = timeUsedSeconds,
                createdAt = createdAt,
                updatedAt = updatedAt,
            )
        }

        fun formatElapsed(totalSeconds: Long): String {
            val s = totalSeconds.coerceAtLeast(0L)
            return when {
                s < 60L -> "${s}s"
                s < 3600L -> "${s / 60L}m"
                else -> "${s / 3600L}h ${(s % 3600L) / 60L}m"
            }
        }
    }
}

/** Thread goal fallback and context floor reported by `agentSession.options`. */
data class ThreadGoalOptionReport(
    val current: ThreadGoal?,
    val contextFloorEpoch: String?,
    val contextFloorSequence: Long,
    val hostChanges: Boolean,
) {
    companion object {
        fun parse(options: JSONObject): ThreadGoalOptionReport? {
            val host = options.optJSONObject("threadGoal")
            val obj = host ?: options.optJSONObject("reportedThreadGoal") ?: return null
            val floor = obj.optJSONObject("contextFloor")
            return ThreadGoalOptionReport(
                current = obj.optJSONObject("current")?.let(ThreadGoal::parse),
                contextFloorEpoch = floor?.text("epoch"),
                contextFloorSequence = floor?.nonNegLong("sequence") ?: 0L,
                hostChanges = host != null,
            )
        }
    }
}

/** A journal pagination cursor pinning an epoch and non-negative sequence. */
data class JournalCursor(val epoch: String, val sequence: Long)

/** Rewind capability and context floor reported by `agentSession.options`. */
data class RewindSupport(
    val supported: Boolean,
    val portable: Boolean = false,
    val reason: String? = null,
    val contextFloorEpoch: String? = null,
    val contextFloorSequence: Long = 0L,
) {
    companion object {
        fun parse(options: JSONObject): RewindSupport? {
            val rewind = options.optJSONObject("rewind") ?: return null
            val floor = options.optJSONObject("contextUsage")?.optJSONObject("contextFloor")
                ?: options.optJSONObject("threadGoal")?.optJSONObject("contextFloor")
            return RewindSupport(
                supported = rewind.optBoolean("supported", false),
                portable = rewind.optBoolean("portable", false),
                reason = rewind.text("reason"),
                contextFloorEpoch = floor?.text("epoch"),
                contextFloorSequence = floor?.nonNegLong("sequence") ?: 0L,
            )
        }
    }
}

/** Text attachment reference extracted from a message's `@path` tokens. */
data class TextAttachmentRef(
    val path: String,
    val name: String,
)

/** Stalled bot automation run card projected from `body.kind == "automation-run-not-started"`. */
data class StalledAutomationRun(
    val itemId: String,
    val runId: String,
    val automationName: String?,
    val error: String?,
    val text: String?,
    val at: Long?,
    val sentAgain: Boolean,
)

/** Offer card projected from a status row (`connector-offer`, `bot-create-offer`, `bot-import-plan`). */
data class BotOfferCard(
    val itemId: String,
    val presentation: String,
    val botId: String?,
    val title: String,
    val summary: String?,
    val canImportAccept: Boolean,
)

/** Bot request card projected from a status row (`presentation == "bot-request"`). */
data class BotRequestCard(
    val itemId: String,
    val messageId: String?,
    val toBotName: String?,
    val purpose: String?,
    val subject: String?,
    val text: String?,
    val refusal: String?,
    val onClient: Boolean,
)

/** What a chat waits on the person for. */
sealed interface Prompt {
    data class Approve(val approval: Approval) : Prompt
    data class WorkerApprove(val approval: WorkerApproval) : Prompt
    data class Question(val itemId: String, val revision: Int, val asks: List<Ask>) : Prompt
    /** Something the watch cannot show in full or answer; the person must open Orca. */
    data class InOrca(val why: String) : Prompt
}

/** How a sent message is getting on. */
sealed interface Progress {
    data object Working : Progress
    data class Done(val reply: String) : Progress
    data class Failed(val why: String) : Progress
}

/** One Orca chat, rebuilt from its event stream. */
class ChatState {
    private val items = LinkedHashMap<String, JSONObject>()
    private val submissions = HashMap<String, JSONObject>()
    private var rawQueued: List<QueuedMessage> = emptyList()
    var queuePauseReason: String? = null
        private set
    var queueBatchRevision: String? = null
        private set
    var queueBatchBlock: String? = null
        private set
    var fence: Int? = null
        private set
    var epoch: String? = null
        private set
    var sequence: Long? = null
        private set
    var hasOlder: Boolean = false
        private set
    var oldestCursor: JournalCursor? = null
        private set
    private var evictedOlderItems = false
    private var reachedOlderCap = false
    private var retainedItemCap = MAX_RETAINED_ITEMS

    fun apply(
        event: JSONObject,
        activeMessageId: String? = null,
        protectedItemIds: Set<String> = emptySet(),
    ) {
        val type = event.optString("type")
        when (type) {
            "snapshot", "reset" -> {
                val page = event.optJSONObject("page") ?: return
                val curEpoch = page.text("epoch")
                epoch = curEpoch
                val window = page.optJSONObject("window")
                sequence = page.optJSONObject("liveCursor")?.matchingEpochSeq(curEpoch)
                    ?: window?.optJSONObject("nextCursor")?.matchingEpochSeq(curEpoch)
                    ?: page.optJSONObject("cursor")?.matchingEpochSeq(curEpoch)
                    ?: page.nonNegLong("sequence")
                items.clear()
                submissions.clear()
                evictedOlderItems = false
                reachedOlderCap = false
                retainedItemCap = MAX_RETAINED_ITEMS
                merge(page)
                oldestCursor = parseCursor(window?.optJSONObject("oldest"))?.takeIf { curEpoch == null || it.epoch == curEpoch }
                    ?: curEpoch?.let { ep -> items.values.mapNotNull { it.nonNegLong("sequence") }.minOrNull()?.let { JournalCursor(ep, it) } }
                    ?: parseCursor(window?.optJSONObject("nextCursor"))?.takeIf { curEpoch == null || it.epoch == curEpoch }
                hasOlder = page.optBoolean("hasOlder", false) && !hasRootContextClear() && oldestCursor != null
                val qSrc = when {
                    event.has("queuedMessages") -> event
                    page.has("queuedMessages") -> page
                    else -> null
                }
                if (qSrc != null) {
                    applyQueue(qSrc)
                } else {
                    rawQueued = emptyList()
                    queuePauseReason = null
                    queueBatchRevision = null
                    queueBatchBlock = null
                }
            }
            "batch" -> {
                val batch = event.optJSONObject("batch") ?: return
                val nextEpoch = batch.optJSONObject("cursor")?.text("epoch")
                val prevEpoch = epoch ?: oldestCursor?.epoch
                val epochChanged = nextEpoch != null && prevEpoch != null && nextEpoch != prevEpoch
                if (epochChanged) {
                    items.clear()
                    submissions.clear()
                    oldestCursor = null
                    hasOlder = false
                    evictedOlderItems = false
                    reachedOlderCap = false
                    retainedItemCap = MAX_RETAINED_ITEMS
                }
                nextEpoch?.let { epoch = it }
                val nextSeq = batch.optJSONObject("cursor")?.nonNegLong("sequence")
                if (nextSeq != null) {
                    val curSeq = sequence
                    sequence = if (epochChanged || curSeq == null || nextSeq >= curSeq) nextSeq else curSeq
                }
                merge(batch, isBatch = true)
                oldestCursor?.let { current ->
                    val minSeq = items.values.mapNotNull { it.nonNegLong("sequence") }.minOrNull()
                    if (minSeq != null && minSeq > current.sequence) {
                        oldestCursor = epoch?.let { JournalCursor(it, minSeq) } ?: current
                    }
                }
                if (hasRootContextClear()) hasOlder = false
                if (event.has("queuedMessages")) applyQueue(event)
                trimRetained(activeMessageId, protectedItemIds)
            }
        }
        val eventFence = event.optionalInt("fence")
        if (eventFence != null) {
            val curFence = fence
            if (type == "snapshot" || type == "reset" || curFence == null || eventFence >= curFence) {
                fence = eventFence
            }
        }
    }

    /** Merges an older transcript page fetched at [requestedEpoch]/[requestedSeq], returning whether it was applied. */
    fun applyOlderPage(
        requestedEpoch: String,
        requestedSeq: Long,
        result: JSONObject,
        activeMessageId: String? = null,
        protectedItemIds: Set<String> = emptySet(),
    ): Boolean {
        if (!result.optBoolean("ok", false)) return false
        val page = result.optJSONObject("page") ?: return false
        if (epoch != requestedEpoch || page.text("epoch") != requestedEpoch) return false
        val currentOldestSeq = items.values.mapNotNull { it.nonNegLong("sequence") }.minOrNull()
        if (currentOldestSeq != null && currentOldestSeq > requestedSeq) return false
        page.optJSONArray("items").objects().forEach { incoming ->
            val id = incoming.text("itemId") ?: return@forEach
            val prior = items[id]
            if (prior == null || incoming.optInt("revision", 0) > prior.optInt("revision", 0)) {
                items[id] = incoming
            }
        }
        page.optJSONArray("removedItemIds")?.let { ids ->
            for (i in 0 until ids.length()) {
                val id = (ids.opt(i) as? String)?.takeIf { it.isNotBlank() } ?: continue
                items.remove(id)
            }
        }
        page.optJSONArray("submissions").objects().forEach { sub ->
            val id = sub.text("clientMessageId") ?: return@forEach
            submissions.putIfAbsent(id, sub)
        }
        val window = page.optJSONObject("window")
        val candidate = parseCursor(window?.optJSONObject("oldest"))
            ?: parseCursor(window?.optJSONObject("nextCursor"))
        if (candidate == null || candidate.epoch != requestedEpoch || candidate.sequence >= requestedSeq) {
            hasOlder = false
        } else {
            oldestCursor = candidate
            hasOlder = !reachedOlderCap && page.optBoolean("hasOlder", false) && !hasRootContextClear()
        }
        retainedItemCap = maxOf(retainedItemCap, items.size).coerceAtMost(MAX_LOADED_OLDER_ITEMS)
        trimRetained(activeMessageId, protectedItemIds, fromOlderPage = true)
        return true
    }

    private fun parseCursor(obj: JSONObject?): JournalCursor? {
        val ep = obj?.text("epoch") ?: return null
        val seq = obj.nonNegLong("sequence") ?: return null
        return JournalCursor(ep, seq)
    }

    private fun hasRootContextClear(): Boolean = items.values.any { !it.isSubagent() && it.body().isContextClear() }

    private fun applyQueue(src: JSONObject) {
        val rawObjects = if (src.isNull("queuedMessages")) {
            emptyList()
        } else {
            src.optJSONArray("queuedMessages").objects()
        }
        val sortedRaw = rawObjects
            .withIndex()
            .sortedBy { (idx, obj) -> obj.optInt("position", idx) }
            .map { it.value }
        val sortedPairs = sortedRaw
            .mapNotNull { raw -> QueuedMessage.parse(raw)?.let { raw to it } }
            .sortedBy { it.second.position }
        rawQueued = sortedPairs.map { it.second }
        queuePauseReason = src.optJSONObject("queuePause")?.text("reason")
        if (rawQueued.isEmpty()) {
            queueBatchRevision = null
            queueBatchBlock = null
        } else {
            val handedOff = handedOffIds()
            val firstRaw = sortedPairs
                .firstOrNull { isVisibleQueued(it.second, handedOff) }
                ?.first
                ?: sortedRaw.firstOrNull()
            queueBatchRevision = firstRaw?.text("batchRevision")
            queueBatchBlock = firstRaw?.text("batchBlock")
        }
    }

    private fun handedOffIds(): Set<String> = submissions.values
        .filter { it.optString("dispatchState") != "rejected" && it.optString("state") != "rejected" }
        .mapNotNull { it.text("queuedMessageId") }
        .toSet()

    private fun isVisibleQueued(msg: QueuedMessage, handedOff: Set<String>): Boolean {
        if (msg.state == "waiting" && msg.messageId in handedOff) return false
        return if (msg.origin in INTERNAL_QUEUE_ORIGINS) {
            msg.isReturned || msg.paused || (queuePauseReason != null && (!msg.unattended || msg.queuePaused != false))
        } else {
            true
        }
    }

    /** Queued messages projected with Orca's hand-off deduplication and internal-origin rules. */
    val queuedMessages: List<QueuedMessage>
        get() {
            val handedOff = handedOffIds()
            return rawQueued.filter { isVisibleQueued(it, handedOff) }
        }

    val hasResumeEligibleQueue: Boolean
        get() = queuePauseReason != null && queuedMessages.any { it.isResumeEligible }

    private fun merge(page: JSONObject, isBatch: Boolean = false) {
        page.optJSONArray("items").objects().forEach { incoming ->
            val id = incoming.text("itemId") ?: return@forEach
            val prior = items[id]
            if (!isBatch || prior == null || incoming.optInt("revision", 0) >= prior.optInt("revision", 0)) {
                items[id] = incoming
            }
        }
        page.optJSONArray("removedItemIds")?.let { ids ->
            for (i in 0 until ids.length()) {
                (ids.opt(i) as? String)?.takeIf { it.isNotBlank() }?.let(items::remove)
            }
        }
        page.optJSONArray("submissions").objects().forEach { sub ->
            val id = sub.text("clientMessageId") ?: return@forEach
            submissions[id] = sub
        }
    }

    private fun trimRetained(
        activeMessageId: String? = null,
        protectedItemIds: Set<String> = emptySet(),
        fromOlderPage: Boolean = false,
    ) {
        if (submissions.size > MAX_RETAINED_SUBMISSIONS) {
            val handedOff = handedOffIds()
            val liveQueuedIds = rawQueued.mapTo(HashSet()) { it.messageId }
            val candidateIds = submissions.entries
                .filter { (id, sub) -> !isProtectedSubmission(id, sub, activeMessageId, handedOff, liveQueuedIds) }
                .sortedWith(SUBMISSION_ORDER)
                .map { it.key }
            var excess = submissions.size - MAX_RETAINED_SUBMISSIONS
            for (id in candidateIds) {
                if (excess <= 0) break
                submissions.remove(id)
                excess--
            }
        }
        if (items.size > retainedItemCap) {
            val protected = HashSet<String>(protectedItemIds)
            running?.text("itemId")?.let(protected::add)
            for (item in items.values) {
                if (isPendingPromptRow(item)) {
                    item.text("itemId")?.let(protected::add)
                    item.turnId()?.let(protected::add)
                }
            }
            if (activeMessageId != null) {
                submissions[activeMessageId]?.let { sub ->
                    sub.text("providerItemId")?.let(protected::add)
                    sub.optJSONObject("answeredInTurn")?.text("turnItemId")?.let(protected::add)
                    turnFor(sub)?.text("itemId")?.let(protected::add)
                }
            }
            val candidateIds = items.entries
                .sortedWith { a, b -> IN_ORDER.compare(a.value, b.value) }
                .map { it.key }
            var excess = items.size - retainedItemCap
            var removedAny = false
            var maxEvictedSeq: Long? = null
            for (id in candidateIds) {
                if (excess <= 0) break
                if (id in protected) continue
                val removed = items.remove(id) ?: continue
                removed.nonNegLong("sequence")?.let { seq ->
                    val prev = maxEvictedSeq
                    if (prev == null || seq > prev) maxEvictedSeq = seq
                }
                excess--
                removedAny = true
            }
            if (removedAny) {
                evictedOlderItems = true
                if (fromOlderPage) {
                    reachedOlderCap = true
                }
                val curEpoch = epoch ?: oldestCursor?.epoch
                if (curEpoch != null) {
                    val maxEvicted = maxEvictedSeq
                    val minSeq = items.values.mapNotNull { it.nonNegLong("sequence") }.minOrNull()
                    val newOldestSeq = if (maxEvicted != null && (minSeq == null || minSeq <= maxEvicted)) {
                        val floor = if (maxEvicted < Long.MAX_VALUE) maxEvicted + 1L else maxEvicted
                        val maxKnownSeq = sequence
                        if (maxKnownSeq != null && floor > maxKnownSeq) minSeq else floor
                    } else {
                        minSeq
                    }
                    if (newOldestSeq != null) {
                        val curOldest = oldestCursor
                        if (curOldest == null || newOldestSeq > curOldest.sequence) {
                            oldestCursor = JournalCursor(curEpoch, newOldestSeq)
                        }
                    }
                }
                hasOlder = !reachedOlderCap && !hasRootContextClear() && oldestCursor != null
            }
        }
    }

    private fun isProtectedSubmission(
        id: String,
        sub: JSONObject,
        activeMessageId: String?,
        handedOff: Set<String>,
        liveQueuedIds: Set<String>,
    ): Boolean {
        if (id == activeMessageId) return true
        val qid = sub.text("queuedMessageId")
        if (qid != null && qid in handedOff && qid in liveQueuedIds) return true
        return when (sub.optString("dispatchState")) {
            "pending", "unknown" -> true
            "accepted" -> {
                val notAnswered = sub.text("notAnswered")
                if (notAnswered == "stop" || notAnswered == "close") return false
                val turn = turnFor(sub)
                if (turn != null) return turn.isRunning()
                val answeredElsewhere = sub.optJSONObject("answeredInTurn")?.text("turnItemId") != null &&
                    !working &&
                    (hasOlder || evictedOlderItems || hasLaterTurn(sub))
                !answeredElsewhere
            }
            else -> false
        }
    }

    fun knows(messageId: String): Boolean = messageId in submissions

    /** How the message sent as [messageId] is getting on. */
    fun progressOf(messageId: String): Progress {
        val submission = submissions[messageId] ?: return Progress.Working
        val dispatchState = submission.optString("dispatchState")
        when (dispatchState) {
            "rejected" -> return Progress.Failed(submission.text("reason") ?: "Orca could not deliver the message")
            "unknown" -> return Progress.Failed("Delivery not confirmed. Check Orca before trying again.")
            "pending" -> {
                val curFence = fence
                if (curFence != null &&
                    submission.has("fence") &&
                    !submission.isNull("fence") &&
                    submission.optionalInt("fence")?.let { it < curFence } == true &&
                    submission.opt("handoverRecorded") != true
                ) {
                    return Progress.Failed("Delivery not confirmed. Check Orca before trying again.")
                }
            }
            "accepted" -> when (submission.text("notAnswered")) {
                "stop" -> return Progress.Failed("Stopped before replying")
                "close" -> return Progress.Failed("Closed before replying")
            }
        }
        val turn = turnFor(submission)
        if (turn == null) {
            if (dispatchState == "accepted" &&
                submission.optJSONObject("answeredInTurn")?.text("turnItemId") != null &&
                !working &&
                (hasOlder || evictedOlderItems || hasLaterTurn(submission))
            ) {
                return Progress.Done("Finished")
            }
            return Progress.Working
        }
        if (turn.isRunning()) return Progress.Working
        val reply = turn.text("itemId")?.let(::replyOf).orEmpty()
        return when {
            reply.isNotBlank() -> Progress.Done(reply)
            turn.body().optString("state") == "completed" -> Progress.Done("Done, with no reply.")
            else -> Progress.Failed("The agent stopped before replying")
        }
    }

    private fun hasLaterTurn(submission: JSONObject): Boolean {
        val sentAt = submission.nonNegLong("submittedSequence") ?: return false
        return items.values.any {
            it.body().optString("kind") == "turn" &&
                !it.isSubagent() &&
                (it.nonNegLong("sequence") ?: -1L) > sentAt
        }
    }

    private fun turnFor(submission: JSONObject): JSONObject? {
        submission.optJSONObject("answeredInTurn")?.let { return it.text("turnItemId")?.let { id -> items[id] } }
        val turns = items.values.filter { it.body().optString("kind") == "turn" && !it.isSubagent() }
        val sentAt = submission.optLong("submittedSequence", Long.MAX_VALUE)
        // The turn names the message that opened it; otherwise it is the first one after the send.
        return submission.text("providerItemId")?.let { own -> turns.find { it.body().text("userItemId") == own } }
            ?: turns.filter { it.optLong("sequence") > sentAt }.minByOrNull { it.optLong("sequence") }
    }

    val working: Boolean get() = running != null

    /** Orca's id of the turn at work now, for stopping it. */
    val runningTurn: String? get() = running?.body()?.text("turnId")

    /** Alias of [runningTurn] for callers needing the active turn id (e.g. live queue batching). */
    val activeTurnId: String? get() = runningTurn

    /** Start timestamp (ms) of the currently running root turn, if finite and positive. */
    val runningTurnStartedAt: Long?
        get() = running?.optJSONObject("body")?.nonNegLong("startedAt")?.takeIf { it > 0L }

    /** Current thread goal derived from the transcript tail and `agentSession.options` fallback. */
    fun threadGoal(report: ThreadGoalOptionReport?): ThreadGoal? {
        val floor = if (report?.contextFloorEpoch != null && (epoch == null || report.contextFloorEpoch == epoch)) {
            report.contextFloorSequence
        } else {
            0L
        }
        var checks = 0
        var lastCheck: String? = null
        for (item in items.values.sortedWith(IN_ORDER).asReversed()) {
            val seq = item.nonNegLong("sequence") ?: continue
            if (seq <= floor) break
            val body = item.body()
            if (body.isContextClear()) return null
            if (body.isCrossProviderHarnessSwitch()) break
            if (item.has("agentId") && !item.isNull("agentId")) continue
            if (body.optString("kind") == "status" && body.optString("presentation") == "goal-check") {
                checks++
                if (lastCheck == null) {
                    lastCheck = body.text("text")?.removePrefix("Stop hook feedback: ")?.takeIf { it.isNotBlank() }
                }
                continue
            }
            if (body.isThreadGoalRow()) {
                val tg = body.optJSONObject("threadGoal")
                val goal = if (tg?.text("state") == "set") tg.optJSONObject("goal")?.let(ThreadGoal::parse) else null
                return goal?.copy(checks = checks, lastCheck = lastCheck)
            }
        }
        return report?.current?.copy(checks = checks, lastCheck = lastCheck)
    }

    /** The latest root turn itemId cut by an Orca stop/update/crash/reboot, eligible for Continue. */
    val interruptedTurnItemId: String?
        get() {
            if (submissions.values.any { it.optString("dispatchState") == "pending" }) return null
            val causes = HashMap<String, String>()
            for (item in items.values) {
                if (item.isSubagent()) continue
                val body = item.body()
                if (body.optString("kind") == "status") {
                    val cause = body.optJSONObject("orcaStop")?.text("cause")
                    val tid = item.turnId()
                    if (cause != null && cause in ORCA_STOP_CAUSES && tid != null) {
                        causes[tid] = cause
                    }
                }
            }
            val ordered = items.values.sortedWith(IN_ORDER)
            for (i in ordered.lastIndex downTo 0) {
                val item = ordered[i]
                if (item.isSubagent()) continue
                val body = item.body()
                val isSteer = body.optString("kind") == "message" &&
                    body.optString("role") == "user" &&
                    item.optJSONObject("turnScope")?.optString("kind") == "turn"
                if (isSteer) continue
                if (body.optString("kind") == "message" && body.optString("role") == "user") {
                    return null
                }
                if (body.optString("kind") == "turn") {
                    val state = body.optString("state")
                    val outcome = body.optString("outcome")
                    val interrupted = state == "interrupted" || (state != "running" && outcome == "interrupted")
                    val itemId = item.text("itemId")
                    return if (interrupted && itemId != null && itemId in causes) itemId else null
                }
            }
            return null
        }

    private val running: JSONObject?
        get() = items.values.filter { it.isRunning() && !it.isSubagent() }.maxWithOrNull(IN_ORDER)

    /** The tool in use now, said plainly. */
    val doing: String? get() {
        val turn = running?.text("itemId") ?: return null
        val call = items.values.filter { it.turnId() == turn && !it.isSubagent() && it.body().optString("kind") == "tool-call" }
            .maxWithOrNull(IN_ORDER)?.body() ?: return null
        return if (call.optString("state") == "running") step(call.optString("name"), call.opt("input")) else null
    }

    private fun isPendingPromptRow(item: JSONObject): Boolean =
        item.body().optJSONObject("resolution")?.optString("state") == "pending" &&
            // One left behind by a turn that has ended can no longer be answered.
            item.turnId()?.let { items[it] }?.isRunning() != false

    private fun pendingPromptItem(): JSONObject? =
        items.values.filter(::isPendingPromptRow).maxWithOrNull(IN_ORDER)

    fun prompt(): Prompt? = pendingPromptItem()?.let(::parsePromptItem)

    internal fun hasRetainablePendingPrompt(): Boolean = pendingPromptItem()?.let(::isRetainablePromptItem) == true

    /** Root user message itemIds eligible as rewind targets under [support]. */
    fun rewindTargetIds(support: RewindSupport?): Set<String> {
        if (support?.supported != true || epoch == null) return emptySet()
        var floor = if (support.contextFloorEpoch == epoch) support.contextFloorSequence else 0L
        val turnOpeners = HashMap<String, String>()
        for (item in items.values) {
            if (item.isSubagent()) continue
            val body = item.body()
            val isBoundary = body.isContextClear() ||
                (body.optString("kind") == "status" && body.optString("presentation") == "forked-from")
            if (isBoundary) {
                val seq = item.nonNegLong("sequence")
                if (seq != null && seq > floor) floor = seq
            }
            if (body.optString("kind") == "turn") {
                val turnItemId = item.text("itemId")
                val userItemId = body.text("userItemId")
                if (turnItemId != null && userItemId != null) {
                    turnOpeners[turnItemId] = userItemId
                }
            }
        }
        val byProviderId = HashMap<String, JSONObject>()
        val bySubmissionKey = HashMap<String, JSONObject>()
        for ((clientMessageId, sub) in submissions) {
            bySubmissionKey[agentJournalSubmissionKey(clientMessageId)] = sub
            sub.text("providerItemId")?.let { byProviderId[it] = sub }
        }
        val targets = HashSet<String>()
        for (item in items.values) {
            if (item.isSubagent()) continue
            val seq = item.nonNegLong("sequence") ?: continue
            if (seq <= floor) continue
            val itemId = item.text("itemId") ?: continue
            val body = item.body()
            if (body.optString("kind") != "message" || body.optString("role") != "user") continue
            if (body.optString("origin") == "automation-run") continue
            if (body.text("from") != null || (body.has("from") && !body.isNull("from"))) continue
            val scope = item.optJSONObject("turnScope")
            val scopeKind = scope?.optString("kind")
            if (scopeKind == "unknown") continue
            if (scopeKind == "turn") {
                val isOpener = scope.text("turnItemId")?.let { turnOpeners[it] == itemId } == true
                if (!isOpener) continue
            }
            val submission = bySubmissionKey[itemId] ?: byProviderId[itemId] ?: submissions[itemId]
            val dispatchState = submission?.optString("dispatchState")
            val state = submission?.optString("state")
            val isRejected = dispatchState == "rejected" || state == "rejected"
            val isQueued = submission != null && isQueuedAgentJournalSubmission(submission)
            if (isRejected || isQueued) continue
            if (!support.portable) {
                val effectiveKey = if (submission != null && dispatchState == "accepted") {
                    submission.text("providerItemId") ?: itemId
                } else {
                    itemId
                }
                if (!isProviderRewindableKey(effectiveKey)) continue
            }
            targets.add(itemId)
        }
        return targets
    }

    /** The latest messages, oldest first (up to [limit]). */
    fun lines(botName: String, limit: Int = LINES, rewindTargets: Set<String> = emptySet()): List<Line> =
        items.values.filter { !it.isSubagent() && it.body().optString("kind") == "message" && !it.isItemNotice() }
            .sortedWith(IN_ORDER)
            .mapNotNull { item ->
                val body = item.optJSONObject("body")
                val who = when (body?.optString("role")) {
                    "user" -> body.optJSONObject("from")?.let(::sender) ?: "You"
                    "assistant" -> botName
                    else -> return@mapNotNull null
                }
                val pictures = extractMessagePictures(body)
                val (displayText, textAttachments) = extractTextAttachments(item.words())
                if (displayText.isBlank() && pictures.isEmpty() && textAttachments.isEmpty()) {
                    return@mapNotNull null
                }
                val itemId = item.text("itemId")
                Line(
                    who = who,
                    text = displayText.trim(),
                    pictures = pictures,
                    itemId = itemId,
                    shortened = item.optBoolean("shortened", false) ||
                        body.optJSONObject("output")?.optBoolean("truncated", false) == true ||
                        body.optJSONObject("patch")?.optBoolean("truncated", false) == true,
                    canRewind = who == "You" && itemId != null && itemId in rewindTargets,
                    textAttachments = textAttachments,
                )
            }.takeLast(limit)

    /** Stalled automation run cards in transcript order, marking `sentAgain` when a later message carries the same `runId`. */
    fun stalledAutomationRuns(): List<StalledAutomationRun> {
        val ordered = items.values.filter { !it.isSubagent() }.sortedWith(IN_ORDER)
        val laterRunIds = HashSet<String>()
        val stalled = ArrayList<StalledAutomationRun>()
        for (i in ordered.lastIndex downTo 0) {
            val item = ordered[i]
            val body = item.optJSONObject("body") ?: continue
            when (body.optString("kind")) {
                "message" -> {
                    body.optJSONObject("automationRun")?.text("runId")?.let(laterRunIds::add)
                }
                "automation-run-not-started" -> {
                    val itemId = item.text("itemId") ?: continue
                    val run = body.optJSONObject("run") ?: continue
                    val runId = run.text("runId") ?: continue
                    stalled.add(
                        StalledAutomationRun(
                            itemId = itemId,
                            runId = runId,
                            automationName = run.optJSONObject("automation")?.text("name"),
                            error = body.text("error"),
                            text = body.text("text"),
                            at = body.nonNegLong("at"),
                            sentAgain = runId in laterRunIds,
                        ),
                    )
                }
            }
        }
        stalled.reverse()
        return stalled
    }

    /** Bot offer cards projected from status items in transcript order. */
    fun botOfferCards(): List<BotOfferCard> =
        items.values.filter { !it.isSubagent() }
            .sortedWith(IN_ORDER)
            .mapNotNull { item ->
                val body = item.optJSONObject("body") ?: return@mapNotNull null
                if (body.optString("kind") != "status") return@mapNotNull null
                val presentation = body.text("presentation") ?: return@mapNotNull null
                if (presentation !in BOT_OFFER_PRESENTATIONS) return@mapNotNull null
                val itemId = item.text("itemId") ?: return@mapNotNull null
                when (presentation) {
                    "connector-offer" -> {
                        val offer = body.optJSONObject("connectorOffer") ?: return@mapNotNull null
                        val source = offer.text("source")
                        val sourceLabel = when (source) {
                            "slack" -> "Slack"
                            "linear" -> "Linear"
                            "github" -> "GitHub"
                            "google" -> "Google"
                            "webhook" -> "Webhooks"
                            else -> source?.replaceFirstChar { it.uppercaseChar() } ?: "Connector"
                        }
                        val workspace = offer.text("workspace")?.takeIf { source == "github" }
                        val title = when {
                            offer.opt("signIn") == true || source == "webhook" -> "Sign in for $sourceLabel"
                            offer.opt("addAccess") == true -> "Add access · $sourceLabel"
                            workspace != null -> "Connect $sourceLabel ($workspace)"
                            else -> "Connect $sourceLabel"
                        }
                        BotOfferCard(
                            itemId = itemId,
                            presentation = presentation,
                            botId = offer.text("botId"),
                            title = title,
                            summary = body.text("text"),
                            canImportAccept = false,
                        )
                    }
                    "bot-create-offer" -> {
                        val offer = body.optJSONObject("botCreateOffer")
                            ?: body.optJSONObject("botCreateOfferWithAgent")
                            ?: return@mapNotNull null
                        val proposal = offer.optJSONObject("proposal")
                        BotOfferCard(
                            itemId = itemId,
                            presentation = presentation,
                            botId = offer.text("botId"),
                            title = proposal?.text("name")?.let { "Create bot · $it" } ?: "Create bot",
                            summary = proposal?.text("purpose") ?: body.text("text"),
                            canImportAccept = false,
                        )
                    }
                    "bot-import-plan" -> {
                        val plan = body.optJSONObject("botImportPlan") ?: return@mapNotNull null
                        val name = plan.text("name")
                        val app = plan.text("app")
                        val title = when {
                            name != null && app != null -> "Import $name from $app"
                            name != null -> "Import $name"
                            app != null -> "Import from $app"
                            else -> "Import bot"
                        }
                        BotOfferCard(
                            itemId = itemId,
                            presentation = presentation,
                            botId = plan.text("botId"),
                            title = title,
                            summary = body.text("text"),
                            canImportAccept = true,
                        )
                    }
                    else -> null
                }
            }

    /** Bot request cards projected from status items with `presentation == "bot-request"`. */
    fun botRequestCards(): List<BotRequestCard> =
        items.values.filter { !it.isSubagent() }
            .sortedWith(IN_ORDER)
            .mapNotNull { item ->
                val body = item.optJSONObject("body") ?: return@mapNotNull null
                if (body.optString("kind") != "status" || body.text("presentation") != "bot-request") {
                    return@mapNotNull null
                }
                val itemId = item.text("itemId") ?: return@mapNotNull null
                val request = body.optJSONObject("botRequest") ?: return@mapNotNull null
                BotRequestCard(
                    itemId = itemId,
                    messageId = request.text("messageId"),
                    toBotName = request.text("toBotName"),
                    purpose = request.text("purpose"),
                    subject = request.text("subject"),
                    text = body.text("text"),
                    refusal = request.text("refusal"),
                    onClient = request.optJSONObject("client") != null,
                )
            }

    /** Orca writes to a chat for other agents too, in the person's place; only `from` tells them apart. */
    private fun sender(from: JSONObject): String =
        "From " + from.optJSONArray("senders").objects().mapNotNull { it.text("name") }.distinct().joinToString(", ").ifEmpty { "Orca" }

    /** The agent's words after its last tool use; earlier words are commentary on the work. */
    private fun replyOf(turnId: String): String {
        val rows = items.values.filter { it.turnId() == turnId && !it.isSubagent() }
            .sortedWith(IN_ORDER)
        val lastTool = rows.indexOfLast { it.body().optString("kind") in setOf("tool-call", "diff") }
        val after = rows.drop(lastTool + 1).map(::prose).filter(String::isNotBlank)
        return if (after.isNotEmpty()) after.joinToString("\n\n") else rows.map(::prose).lastOrNull(String::isNotBlank).orEmpty()
    }

    private fun prose(item: JSONObject): String =
        if (item.body().optString("kind") == "message" && item.body().optString("role") == "assistant") item.words() else ""

    private companion object {
        const val LINES = 6
        val ORCA_STOP_CAUSES = setOf("update", "quit", "crash", "reboot")
        val INTERNAL_QUEUE_ORIGINS = setOf("bot-created", "card-answer", "took-over", "automation-run")
        val BOT_OFFER_PRESENTATIONS = setOf("connector-offer", "bot-create-offer", "bot-import-plan")
        val IN_ORDER = compareBy<JSONObject>({ it.optLong("sequence") }, { it.optInt("sequenceIndex") })
        val SUBMISSION_ORDER = compareBy<Map.Entry<String, JSONObject>>(
            { it.value.nonNegLong("submittedSequence") ?: 0L },
            { it.value.nonNegLong("submittedAt") ?: 0L },
        )
    }
}

private const val MAX_RETAINED_ITEMS = 600
private const val MAX_LOADED_OLDER_ITEMS = 1_200
private const val MAX_RETAINED_SUBMISSIONS = 200
private val EMPTY_JSON = JSONObject()

/** Orca's id for a question that carries none. */
private const val SINGLE_QUESTION = "q1"

/** Parses a prompt item without checking whether its turn row is still running in [ChatState.items]. */
internal fun parsePromptItem(waiting: JSONObject): Prompt? {
    val body = waiting.optJSONObject("body") ?: return null
    // Never offer an answer to something the watch only has part of.
    val whole = !waiting.optBoolean("shortened") && (!body.has("subject") || body.isNull("subject"))
    return when (body.optString("kind")) {
        "approval" -> approval(waiting, body).takeIf { whole } ?: Prompt.InOrca("This needs approval. Review it in Orca.")
        "question" -> question(waiting, body).takeIf { whole } ?: Prompt.InOrca("This chat has a question. Answer it in Orca.")
        else -> Prompt.InOrca("This chat waits on you. Open it in Orca.")
    }
}

/** Whether a pending prompt item may be retained while waiting for authoritative `currentRequests`. */
internal fun isRetainablePromptItem(item: JSONObject): Boolean {
    if (item.optBoolean("shortened", false)) return false
    val body = item.optJSONObject("body") ?: return false
    if (body.optJSONObject("resolution")?.text("state") != "pending") return false
    return when (body.text("kind")) {
        "question" -> true
        "approval" -> !body.has("subject") || body.isNull("subject") || body.optJSONObject("subject")?.text("kind") == "plan"
        else -> false
    }
}

private fun approval(waiting: JSONObject, body: JSONObject): Prompt? {
    val itemId = waiting.text("itemId") ?: return null
    val revision = waiting.optionalInt("revision") ?: return null
    val options = body.optJSONArray("options").objects()
    fun option(intent: String) = options.find { it.optString("intent") == intent }?.text("id")
    return Prompt.Approve(
        Approval(
            itemId = itemId,
            revision = revision,
            title = body.text("title") ?: body.text("toolName") ?: "Approve this action?",
            detail = listOfNotNull(body.text("description"), body.text("detail"), body.text("blockedPath"))
                .distinct().joinToString("\n\n"),
            allowId = option("allow_once") ?: return null,
            denyId = option("reject_once") ?: return null,
        ),
    )
}

private fun question(waiting: JSONObject, body: JSONObject): Prompt? {
    val itemId = waiting.text("itemId") ?: return null
    val revision = waiting.optionalInt("revision") ?: return null
    val grouped = if (body.has("questions")) body.optJSONArray("questions").objects() else listOf(body)
    val asks = grouped.map { question ->
        val prompt = question.text("question") ?: return null
        val options = question.optJSONArray("options").objects().map { option ->
            val label = option.text("label") ?: return null
            val id = option.text("id") ?: return null
            Ask.Option(label, option.text("description"), id = id)
        }
        val canSpeak = question.text("freeTextQuestionId") != null &&
            (question.optJSONObject("freeTextInput")?.let { !it.has("typedValue") || it.isNull("typedValue") } ?: true)
        Ask(
            prompt = prompt,
            options = options,
            multi = question.optBoolean("multiSelect"),
            canSpeak = canSpeak,
            id = question.text("id") ?: question.text("freeTextQuestionId") ?: SINGLE_QUESTION,
        )
    }
    if (asks.isEmpty() || asks.any { it.options.isEmpty() && !it.canSpeak }) return null
    return Prompt.Question(itemId, revision, asks)
}

/** Extracts plain detail text from an `agentSession.item` payload for display on the watch. */
internal fun extractItemDetailText(item: JSONObject): String? {
    val body = item.optJSONObject("body") ?: return null
    return when (body.optString("kind")) {
        "message" -> body.optJSONArray("blocks").objects()
            .filter { it.optString("type") == "text" }
            .joinToString("\n") { (it.opt("text") as? String).orEmpty() }
            .takeIf { it.isNotBlank() }
        "tool-call" -> body.optJSONObject("output")?.text("head")
        "diff" -> body.optJSONObject("patch")?.text("head")
        else -> null
    }
}

/** One step of a bot's work for a small screen: "Reading Hub.kt". Agents name their tools differently. */
internal fun step(tool: String, input: Any?): String {
    val raw = input as? String
    val given = input as? JSONObject ?: raw?.takeIf { it.startsWith("{") }?.let {
        try {
            JSONObject(it)
        } catch (_: JSONException) {
            null
        }
    }
    val plainInput = raw?.takeIf { given == null && !it.trimStart().startsWith("{") && it.isNotBlank() }?.trim()
    val file = (given?.let { it.text("file_path") ?: it.text("path") ?: it.text("filePath") ?: it.text("Path") } ?: plainInput)
        ?.trimEnd('/')?.substringAfterLast('/')
    val name = tool.trim().lowercase()
    return when {
        name.startsWith("mcp__") -> {
            val server = tool.trim().split("__").getOrNull(1)?.takeIf(String::isNotBlank)?.replace('_', ' ')
            if (server != null) "Using $server" else "Using a tool"
        }
        name in setOf("read", "read_file", "view") -> "Reading ${file ?: "a file"}"
        name in setOf("edit", "write", "multiedit", "notebookedit", "apply_patch", "write_file", "edit_file") -> "Editing ${file ?: "files"}"
        name in setOf("grep", "glob", "search", "find", "ls", "toolsearch") -> "Searching"
        name in setOf("websearch", "web_search", "search_web") -> "Searching the web"
        name in setOf("webfetch", "web_fetch") -> "Reading a web page"
        name in setOf("task", "agent", "invoke_subagent") -> given?.text("description") ?: given?.text("Role") ?: "Working with a helper"
        name in COMMANDS -> given?.text("toolSummary") ?: given?.text("description") ?: "Running a command"
        name.isEmpty() -> "Working"
        else -> "Using ${tool.trim()}"
    }
}

private val COMMANDS = setOf(
    "bash", "shell", "powershell", "terminal", "execute", "run_command", "run_commands", "run_shell_command",
    "shell_command", "exec_command", "run_terminal_cmd", "run_terminal_command",
)

internal fun JSONObject.isSubagent(): Boolean = has("agentId") && !isNull("agentId")

private fun JSONObject.isRunning(): Boolean = body().optString("kind") == "turn" && body().optString("state") == "running"

private fun JSONObject.words(): String =
    body().optJSONArray("blocks").objects().filter { it.optString("type") == "text" }.joinToString("\n") { (it.opt("text") as? String).orEmpty() }
        .lineSequence().filterNot { line -> line.contains("NO_REPLY") && QUIET.matches(line) }.joinToString("\n").trim()

/** How a bot says it has nothing to say; Orca hides it too. A model may dress it up or add a few letters. */
private val QUIET = Regex("""[\s*_`"'.]*NO_REPLY[^\s_]{0,4}\s*""")

private const val MAX_ATTACHMENT_TOKEN_LENGTH = 8192
private val ABSOLUTE_CHAT_PATH_REGEX = Regex("""^(?:/|[a-z]:[\\/]|\\\\)""", RegexOption.IGNORE_CASE)
private val ATTACHMENT_STORE_PATH_REGEX = Regex(
    """(?:^|[\\/])agent-session-attachments[\\/][0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}[\\/][^\\/]+$""",
    RegexOption.IGNORE_CASE,
)
private val ATTACHMENT_TOKEN_REGEX = Regex("""@"(?:\\"|[^"])*"|@'[^']*'|@[^\s]+""")
private val FENCE_LINE_REGEX = Regex("""[ ]{0,3}(`{3,}|~{3,})""")
private val BACKTICK_RUN_REGEX = Regex("""`+""")
private val BLANK_LINE_BREAK_REGEX = Regex("""(?:\r?\n|\r)[ \t]*(?:\r?\n|\r)""")
private val EDGE_BLANK_LINES_REGEX = Regex("""^(?:[ \t]*\r?\n)+|(?:\r?\n[ \t]*)+$""")
private val PASTE_ATTACHMENT_NAME_REGEX = Regex("""^orca-paste-.*\.txt$""")

// Mirrors ORCA_SRC/src/shared/file-preview/binary-file-extensions.ts (SVG intentionally excluded as text).
private val BINARY_ATTACHMENT_EXTENSIONS = setOf(
    // Images (excluding .svg)
    ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".ico",
    // Archives
    ".7z", ".bz2", ".gz", ".jar", ".rar", ".tar", ".tgz", ".war", ".xz", ".zip", ".zst",
    // Audio and video
    ".aac", ".avi", ".flac", ".m4a", ".mkv", ".mov", ".mp3", ".mp4", ".ogg", ".wav", ".webm",
    // Documents
    ".doc", ".docx", ".pdf", ".ppt", ".pptx", ".xls", ".xlsx",
    // Fonts
    ".eot", ".otf", ".ttc", ".ttf", ".woff", ".woff2",
    // Compiled artifacts and datastores
    ".a", ".bin", ".class", ".dll", ".dylib", ".exe", ".idx", ".lockb", ".node", ".o",
    ".pack", ".pyc", ".pyd", ".so", ".sqlite", ".sqlite3", ".wasm",
)

private fun extractMessagePictures(body: JSONObject): List<Picture> =
    body.optJSONArray("blocks").objects().mapNotNull { block ->
        if (block.optString("type") != "image-ref") return@mapNotNull null
        val path = block.text("path")?.trim()?.ifEmpty { null } ?: return@mapNotNull null
        val name = block.text("alt")?.trim()?.ifEmpty { null }
            ?: block.text("name")?.trim()?.ifEmpty { null }
            ?: path.substringAfterLast('/').substringAfterLast('\\').ifEmpty { "Image" }
        Picture(path = path, name = name)
    }

private fun hasBinaryAttachmentExtension(path: String): Boolean {
    val lower = path.lowercase()
    val dotIndex = lower.lastIndexOf('.')
    val sepIndex = maxOf(lower.lastIndexOf('/'), lower.lastIndexOf('\\'))
    if (dotIndex <= sepIndex + 1) return false
    return lower.substring(dotIndex) in BINARY_ATTACHMENT_EXTENSIONS
}

private fun isCommittedTextAttachmentPath(path: String): Boolean {
    if (!ABSOLUTE_CHAT_PATH_REGEX.containsMatchIn(path)) return false
    if (!ATTACHMENT_STORE_PATH_REGEX.containsMatchIn(path)) return false
    val basename = path.substringAfterLast('/').substringAfterLast('\\')
    if (basename == ".upload.part") return false
    return !hasBinaryAttachmentExtension(path)
}

private fun textAttachmentDisplayName(path: String): String {
    val basename = path.substringAfterLast('/').substringAfterLast('\\').ifEmpty { path }
    return if (PASTE_ATTACHMENT_NAME_REGEX.matches(basename)) "Pasted text" else basename
}

private fun hasClosingFenceSuffix(content: String, start: Int, end: Int): Boolean {
    var sawWhitespace = false
    for (i in start until end) {
        val ch = content[i]
        if (ch == ' ') {
            sawWhitespace = true
        } else if ((ch == '~' || ch == '`') && !sawWhitespace) {
            continue
        } else {
            return false
        }
    }
    return true
}

private fun blankMarkdownFences(text: String): String {
    val ranges = ArrayList<IntRange>()
    var fenceMarker = '\u0000'
    var fenceLength = 0
    var openStart = -1
    var lineStart = 0
    val len = text.length
    while (true) {
        var lineEnd = lineStart
        while (lineEnd < len && text[lineEnd] != '\n' && text[lineEnd] != '\r') {
            lineEnd++
        }
        val nextLineStart = when {
            lineEnd < len && text[lineEnd] == '\r' && lineEnd + 1 < len && text[lineEnd + 1] == '\n' -> lineEnd + 2
            lineEnd < len -> lineEnd + 1
            else -> len
        }
        val match = FENCE_LINE_REGEX.matchAt(text, lineStart)
        if (match != null && match.range.last < lineEnd) {
            val markerRun = match.groupValues[1]
            val marker = markerRun[0]
            val markerLen = markerRun.length
            val suffixStart = match.range.last + 1
            if (fenceLength > 0) {
                if (marker == fenceMarker && markerLen >= fenceLength && hasClosingFenceSuffix(text, suffixStart, lineEnd)) {
                    fenceMarker = '\u0000'
                    fenceLength = 0
                    ranges.add(openStart until nextLineStart)
                    openStart = -1
                }
            } else if (marker != '`' || text.indexOf('`', suffixStart).let { it == -1 || it >= lineEnd }) {
                fenceMarker = marker
                fenceLength = markerLen
                openStart = lineStart
            }
        }
        if (lineEnd >= len) break
        lineStart = nextLineStart
    }
    if (openStart != -1) {
        ranges.add(openStart until len)
    }
    if (ranges.isEmpty()) return text
    val chars = text.toCharArray()
    for (range in ranges) {
        for (i in range) {
            chars[i] = ' '
        }
    }
    return String(chars)
}

private fun blankInlineBacktickSpans(prose: String): String {
    if (!prose.contains('`')) return prose
    val matches = BACKTICK_RUN_REGEX.findAll(prose).toList()
    if (matches.size < 2) return prose
    val byLength = HashMap<Int, MutableList<Pair<Int, Int>>>()
    val runParagraph = HashMap<Int, Int>()
    var paragraph = 0
    var prevEnd = 0
    for (m in matches) {
        val start = m.range.first
        val runLen = m.value.length
        if (prevEnd > 0 && BLANK_LINE_BREAK_REGEX.containsMatchIn(prose.substring(prevEnd, start))) {
            paragraph++
        }
        prevEnd = m.range.last + 1
        runParagraph[start] = paragraph
        byLength.getOrPut(runLen) { ArrayList() }.add(start to paragraph)
    }
    val cursors = HashMap<Int, Int>()
    val chars = prose.toCharArray()
    var modified = false
    var pos = 0
    for (m in matches) {
        val openStart = m.range.first
        if (openStart < pos) continue
        val runLen = m.value.length
        val openParagraph = runParagraph[openStart] ?: continue
        val bucket = byLength[runLen] ?: continue
        var cursor = cursors[runLen] ?: 0
        while (cursor < bucket.size && bucket[cursor].first <= openStart) cursor++
        cursors[runLen] = cursor
        if (cursor < bucket.size && bucket[cursor].second == openParagraph) {
            val closeEnd = bucket[cursor].first + runLen
            for (i in openStart until closeEnd) {
                chars[i] = ' '
            }
            modified = true
            pos = closeEnd
        }
    }
    return if (modified) String(chars) else prose
}

private fun extractTextAttachments(text: String): Pair<String, List<TextAttachmentRef>> {
    if (!text.contains('@')) return text to emptyList()
    val prose = blankInlineBacktickSpans(blankMarkdownFences(text))
    val seen = LinkedHashSet<String>()
    val touchedLines = HashSet<Int>()
    val stripped = StringBuilder(text.length)
    var offset = 0
    var line = 0
    var justDropped = false
    for (match in ATTACHMENT_TOKEN_REGEX.findAll(prose)) {
        val token = match.value
        if (token.length > MAX_ATTACHMENT_TOKEN_LENGTH) continue
        val path = when {
            token.length >= 3 && token[1] == '"' && token.endsWith('"') ->
                token.substring(2, token.length - 1).replace("\\\"", "\"")
            token.length >= 3 && token[1] == '\'' && token.endsWith('\'') ->
                token.substring(2, token.length - 1)
            else -> token.substring(1)
        }
        if (!isCommittedTextAttachmentPath(path)) continue
        val matchStart = match.range.first
        if (matchStart > offset) {
            val chunk = text.substring(offset, matchStart)
            stripped.append(
                if (justDropped && (stripped.isEmpty() || stripped.last() == ' ' || stripped.last() == '\t' || stripped.last() == '\n')) {
                    chunk.trimStart(' ', '\t')
                } else {
                    chunk
                },
            )
            for (ch in chunk) {
                if (ch == '\n') line++
            }
        }
        seen.add(path)
        touchedLines.add(line)
        justDropped = true
        offset = match.range.last + 1
    }
    if (seen.isEmpty()) return text to emptyList()
    if (offset < text.length) {
        val tail = text.substring(offset)
        stripped.append(
            if (justDropped && (stripped.isEmpty() || stripped.last() == ' ' || stripped.last() == '\t' || stripped.last() == '\n')) {
                tail.trimStart(' ', '\t')
            } else {
                tail
            },
        )
    }
    val display = stripped.toString()
        .split('\n')
        .mapIndexedNotNull { index, entry ->
            if (index !in touchedLines) {
                entry
            } else {
                entry.removeSuffix("\r").trim().ifEmpty { null }
            }
        }
        .joinToString("\n")
        .replace(EDGE_BLANK_LINES_REGEX, "")
    return display to seen.map { TextAttachmentRef(path = it, name = textAttachmentDisplayName(it)) }
}

/** Orca's own mail to a bot about its items, which the watch shows as items. */
private fun JSONObject.isItemNotice(): Boolean {
    val mail = body().optJSONObject("from")?.optJSONObject("orchestration")?.takeIf { it.optString("message") == "mail-notice" }
    val messages = mail?.optJSONArray("messages").objects()
    return messages.isNotEmpty() && messages.all { it.optString("from") == "orca:items" }
}

private fun JSONObject.body(): JSONObject = optJSONObject("body") ?: EMPTY_JSON

private fun JSONObject.turnId(): String? = optJSONObject("turnScope")?.text("turnItemId")

private fun JSONObject.isContextClear(): Boolean {
    if (optString("kind") != "status") return false
    val boundary = optJSONObject("contextClear") ?: return false
    val opId = boundary.opt("operationId") as? String ?: return false
    if (opId.length !in 1..512) return false
    return boundary.nonNegLong("afterFence") != null && boundary.nonNegLong("clearedAt") != null
}

private fun JSONObject.isCrossProviderHarnessSwitch(): Boolean {
    if (optString("kind") != "status" || optString("presentation") != "harness-switched") return false
    val hs = optJSONObject("harnessSwitch") ?: return true
    val fromAgent = hs.text("fromAgent")
    val toAgent = hs.text("toAgent")
    return fromAgent == null || toAgent == null || fromAgent != toAgent
}

private val GOAL_FRAME_KINDS = setOf("notification:thread/goal/updated", "notification:thread/goal/cleared")

private fun JSONObject.isThreadGoalRow(): Boolean {
    if (optString("kind") != "status") return false
    if (has("threadGoal") && !isNull("threadGoal")) return true
    val frame = optJSONObject("providerFrame") ?: return false
    return frame.text("provider") == "codex" && frame.text("kind") in GOAL_FRAME_KINDS
}

private fun isProviderRewindableKey(key: String): Boolean {
    val parts = key.split(':')
    return when (parts.firstOrNull()) {
        "claude" -> parts.size == 3 && parts[1].isNotBlank() && parts[2].isNotBlank()
        "codex" -> parts.size == 4 &&
            parts[1].isNotBlank() &&
            parts[2].isNotBlank() &&
            parts[3].isNotEmpty() &&
            parts[3].all { it in '0'..'9' } &&
            parts[3].toLongOrNull() != null
        else -> false
    }
}

private fun JSONObject.matchingEpochSeq(expected: String?): Long? {
    val cursorEpoch = text("epoch")
    return if (cursorEpoch == null || expected == null || cursorEpoch == expected) nonNegLong("sequence") else null
}

private val MIN_INT_BIG_INT: BigInteger = BigInteger.valueOf(Int.MIN_VALUE.toLong())
private val MAX_INT_BIG_INT: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())
private val MAX_LONG_BIG_INT: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
private const val MAX_JOURNAL_KEY_COMPONENT_CHARS = 1024
private const val VERBATIM_BOUNDED_COMPONENT_TAG = "%FF"
private val BOUNDED_COMPONENT_PATTERN = Regex("^[\\s\\S]{0,40}~orca-oversized~(?:[1-9][0-9]*)~[0-9a-f]{16}$")
private const val HEX_UPPER = "0123456789ABCDEF"

private fun isQueuedAgentJournalSubmission(submission: JSONObject): Boolean =
    submission.opt("handoverRecorded") == true &&
        submission.optString("dispatchState") == "pending" &&
        (!submission.has("handedOverAt") || submission.isNull("handedOverAt"))

internal fun agentJournalSubmissionKey(clientMessageId: String): String =
    "orca:${encodeJournalKeyPart(clientMessageId)}"

private fun encodeJournalKeyPart(value: String): String {
    val bounded = boundJournalKeyComponent(value)
    val encoded = encodeUriComponent(bounded)
    return if (value == bounded && BOUNDED_COMPONENT_PATTERN.matches(value)) {
        "$VERBATIM_BOUNDED_COMPONENT_TAG$encoded"
    } else {
        encoded
    }
}

private fun boundJournalKeyComponent(value: String): String {
    if (value.length <= MAX_JOURNAL_KEY_COMPONENT_CHARS && !hasLoneSurrogate(value)) {
        return value
    }
    val h1 = Integer.toUnsignedString(fnv1a32(value, 0x811c9dc5.toInt()), 16).padStart(8, '0')
    val h2 = Integer.toUnsignedString(fnv1a32(value, 0x01000193), 16).padStart(8, '0')
    return "${wellFormedBoundedHead(value, 40)}~orca-oversized~${value.length}~$h1$h2"
}

private fun wellFormedBoundedHead(value: String, maxUnits: Int): String = buildString {
    var i = 0
    while (i < value.length && i < maxUnits) {
        val unit = value[i]
        if (unit.isHighSurrogate()) {
            val next = if (i + 1 < value.length) value[i + 1] else '\u0000'
            if (next.isLowSurrogate()) {
                if (i + 1 >= maxUnits) break
                append(unit)
                append(next)
                i += 2
                continue
            }
            append('\uFFFD')
            i++
            continue
        }
        append(if (unit.isLowSurrogate()) '\uFFFD' else unit)
        i++
    }
}

private fun hasLoneSurrogate(value: String): Boolean {
    var i = 0
    while (i < value.length) {
        val unit = value[i]
        if (unit.isHighSurrogate()) {
            if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return true
            i += 2
            continue
        }
        if (unit.isLowSurrogate()) return true
        i++
    }
    return false
}

private fun fnv1a32(value: String, seed: Int): Int {
    var hash = seed
    for (i in 0 until value.length) {
        hash = (hash xor value[i].code) * 0x01000193
    }
    return hash
}

private fun isUriComponentUnescaped(b: Int): Boolean =
    b in 'A'.code..'Z'.code ||
        b in 'a'.code..'z'.code ||
        b in '0'.code..'9'.code ||
        b == '-'.code ||
        b == '_'.code ||
        b == '.'.code ||
        b == '!'.code ||
        b == '~'.code ||
        b == '*'.code ||
        b == '\''.code ||
        b == '('.code ||
        b == ')'.code

private fun encodeUriComponent(value: String): String {
    val bytes = value.toByteArray(Charsets.UTF_8)
    return buildString(bytes.size) {
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            if (isUriComponentUnescaped(b)) {
                append(b.toChar())
            } else {
                append('%')
                append(HEX_UPPER[b ushr 4])
                append(HEX_UPPER[b and 0x0F])
            }
        }
    }
}

private fun JSONObject.optionalInt(name: String): Int? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Int -> raw
        is Short -> raw.toInt()
        is Byte -> raw.toInt()
        is Long -> raw.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
        is BigInteger -> raw.takeIf { it in MIN_INT_BIG_INT..MAX_INT_BIG_INT }?.toInt()
        is BigDecimal -> {
            if (raw.signum() == 0) return 0
            val msbExp = raw.precision().toLong() - raw.scale().toLong() - 1L
            if (msbExp !in 0L..9L) return null
            try {
                raw.intValueExact()
            } catch (_: ArithmeticException) {
                null
            }
        }
        is Double -> raw
            .takeIf { it.isFinite() && Math.rint(it) == it && it >= Int.MIN_VALUE.toDouble() && it <= Int.MAX_VALUE.toDouble() }
            ?.toInt()
        is Float -> raw.toDouble()
            .takeIf { it.isFinite() && Math.rint(it) == it && it >= Int.MIN_VALUE.toDouble() && it <= Int.MAX_VALUE.toDouble() }
            ?.toInt()
        else -> null
    }
}

private fun JSONObject.nonNegLong(name: String): Long? = when (val raw = opt(name)) {
    is Long -> raw.takeIf { it >= 0L }
    is Int -> raw.takeIf { it >= 0 }?.toLong()
    is Short -> raw.takeIf { it >= 0 }?.toLong()
    is Byte -> raw.takeIf { it >= 0 }?.toLong()
    is BigInteger -> raw.takeIf { it.signum() >= 0 && it <= MAX_LONG_BIG_INT }?.toLong()
    is BigDecimal -> {
        val sign = raw.signum()
        if (sign == 0) {
            0L
        } else if (sign < 0) {
            null
        } else {
            val msbExp = raw.precision().toLong() - raw.scale().toLong() - 1L
            if (msbExp !in 0L..18L) {
                null
            } else {
                try {
                    raw.longValueExact()
                } catch (_: ArithmeticException) {
                    null
                }
            }
        }
    }
    is Double -> if (raw.isFinite() && raw >= 0.0 && Math.rint(raw) == raw && raw < 9223372036854775808.0) raw.toLong() else null
    is Float -> {
        val d = raw.toDouble()
        if (d.isFinite() && d >= 0.0 && Math.rint(d) == d && d < 9223372036854775808.0) d.toLong() else null
    }
    else -> null
}

internal fun JSONObject.text(name: String): String? = (opt(name) as? String)?.takeIf { it.isNotBlank() }

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { i ->
    (opt(i) as? String)?.trim()?.ifEmpty { null }
}
