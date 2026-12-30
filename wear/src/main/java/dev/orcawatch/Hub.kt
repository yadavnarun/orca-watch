package dev.orcawatch

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotChat
import dev.orcawatch.orca.BotDirectory
import dev.orcawatch.orca.BotState
import dev.orcawatch.orca.Coder
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.Item
import dev.orcawatch.orca.News
import dev.orcawatch.orca.PairedServerAsk
import dev.orcawatch.orca.Progress
import dev.orcawatch.orca.Prompt
import org.json.JSONArray
import org.json.JSONObject

class OrcaApp : Application() {
    val hub by lazy { Hub(this) }

    override fun onCreate() {
        super.onCreate()
        CheckJob.schedule(this)
    }
}

/** A message sent to a bot whose reply has not come yet. [asked] is the chat it was opened by; null is the Home chat. */
data class Task(
    val bot: Bot,
    val title: String,
    val asked: String?,
    val session: String,
    val message: String,
    val createdAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().put("host", bot.host.id).put("hostName", bot.host.name)
        .put("hostCan", JSONArray(bot.host.capabilities))
        .put("bot", bot.id).put("name", bot.name)
        .put("title", title).put("asked", asked).put("session", session).put("message", message)
        .apply { if (createdAt > 0L) put("createdAt", createdAt) }

    companion object {
        fun parse(json: JSONObject): Task {
            fun text(name: String) = if (json.isNull(name)) null else json.optString(name)
            val canJson = json.optJSONArray("hostCan")
            val hostCan = if (canJson == null) {
                emptySet()
            } else {
                buildSet {
                    for (i in 0 until canJson.length()) {
                        val item = if (canJson.isNull(i)) null else canJson.optString(i)
                        if (!item.isNullOrEmpty()) add(item)
                    }
                }
            }
            val bot = Bot(Host(text("host"), json.getString("hostName"), hostCan), json.getString("bot"), json.getString("name"), paused = false, asksBeforeActing = false)
            val createdAt = if (json.isNull("createdAt")) 0L else json.optLong("createdAt", 0L).coerceAtLeast(0L)
            return Task(bot, json.getString("title"), text("asked"), json.getString("session"), json.getString("message"), createdAt)
        }
    }
}

/** What the app keeps doing whether or not it is on screen: the connection, and messages still being worked on. */
class Hub(private val app: Context) {
    /** The screen, while it can be seen. */
    interface Screen {
        fun connected()
        fun linkChanged()
        fun chatChanged(chat: BotChat)
        fun shows(chat: BotChat): Boolean
        fun rescueDrafts() {}
    }

    /** [fresh] is a chat of its own that has no session yet, not the Home chat. [background] is a light resume until opened. */
    private data class Open(val title: String, val asked: String?, val fresh: Boolean = false, val background: Boolean = false)

    private class PendingSend(val deed: Deed, var sentMessageId: String? = null, val timeout: Runnable)

    private val main = Handler(Looper.getMainLooper())
    private val saved = app.getSharedPreferences("hub", Context.MODE_PRIVATE)
    private val alerts = Alerts(app)
    private val chats = LinkedHashMap<BotChat, Open>()
    private val pendingDrops = HashSet<BotChat>()
    private val pendingResumes = ArrayDeque<Task>()
    private val activeResumes = HashSet<BotChat>()
    private val resumeTimeouts = HashMap<BotChat, Runnable>()
    private var drainingResumes = false
    private val pendingSends = HashMap<BotChat, PendingSend>()
    private var manyPosted = false
    private var lastDirectory: BotDirectory? = null
    private var retries = 0
    private var onChecked: (() -> Unit)? = null
    private val closeWhenIdle = Runnable {
        if (screen == null && !following && !standing && onChecked == null) {
            closeIdleConnection()
        }
    }
    private val retry = Runnable { link.open() }
    private val giveUpChecking = Runnable {
        // One silent computer must not keep back what the others said.
        val directory = link.directory
        if (directory != null) tellNew()
        val reconnect = standing && screen == null && !following && directory?.loading == true && !directory.primaryAnsweredThisRound
        checked()
        if (reconnect) link.reconnect()
    }

    val link = OrcaLink(app, ::connected, ::linkChanged)

    /** By chat session. Saved, so a reply is not missed if the watch ends the app. */
    private val tasks = LinkedHashMap<String, Task>()

    /** True while the service keeps the watch awake for a reply. */
    private var following = false

    /** Answers given on alerts and not passed on yet. */
    private val deeds = ArrayList<Deed>()
    private val startedDeeds = HashSet<String>()
    private val deedDeadlines = HashMap<String, Long>()
    private val tooLate = Runnable {
        val now = SystemClock.elapsedRealtime()
        expiredDeeds(deeds, deedDeadlines, now).forEach { failed(it, "Orca could not be reached") }
        scheduleTooLate(now)
    }

    /** Connected all day, waiting to be told. */
    val standing: Boolean get() = link.instant && link.isPaired
    private var hearing = false
    private var news: News? = null
    private var lastNotifEpoch: String? = null
    private var lastNotifSeq: Long? = null
    private val readNews = Runnable { readNews() }

    val idle: Boolean get() = tasks.isEmpty() && deeds.isEmpty() && pendingSends.isEmpty()
    val working: List<Task> get() = tasks.values.toList()

    var screen: Screen? = null
        set(value) {
            field = value
            main.removeCallbacks(closeWhenIdle)
            if (value != null) {
                retries = 0
                if (link.directory != null) hear()
            } else if (!following && !standing) {
                main.removeCallbacks(retry)
            }
            if (value == null) main.postDelayed(closeWhenIdle, LINGER_MS)
        }

    init {
        lastNotifEpoch = safeStringPref(saved, NOTIF_EPOCH)?.trim()?.ifEmpty { null }
        lastNotifSeq = if (lastNotifEpoch != null && saved.contains(NOTIF_SEQ)) {
            runCatching { saved.getLong(NOTIF_SEQ, -1L) }.getOrNull()?.takeIf { it >= 0L }
        } else {
            null
        }
        try {
            val list = JSONArray(safeStringPref(saved, TASKS, "[]") ?: "[]")
            for (i in 0 until list.length()) {
                try {
                    Task.parse(list.getJSONObject(i)).let { tasks[it.session] = it }
                } catch (e: Exception) {
                    Log.w(TAG, "dropping unreadable saved task", e)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "dropping unreadable saved tasks list", e)
        }
        if (pruneTasks(tasks, System.currentTimeMillis(), MAX_TASKS, TASK_TTL_MS)) save()
    }

    // Chats

    /** Opens a chat, or hands back the one still being followed. With no [asked] it is the bot's Home chat, last known as [home]. */
    fun openChat(bot: Bot, title: String, asked: String?, home: String? = null, track: String? = null): BotChat? {
        chats.entries.find { (chat, open) -> chat.bot.key == bot.key && (!open.fresh && open.asked == asked || asked != null && chat.sessionId == asked) }?.let { (chat, open) ->
            alerts.settled(chat)
            if (open.background) {
                chats[chat] = open.copy(background = false)
                val freed = releaseResumeSlot(chat)
                val session = chat.sessionId ?: asked ?: home
                when {
                    session == null -> chat.lookHome(home)
                    track != null -> chat.resume(session, track, fromEarlier = false)
                    else -> chat.open(session)
                }
                if (freed) drainPendingResumes()
            }
            return chat
        }
        val chat = link.chat(bot, ::chatChanged) ?: return null
        pendingResumes.removeAll {
            shouldRemovePendingResumeOnOpen(
                taskBotKey = it.bot.key,
                taskSession = it.session,
                taskAsked = it.asked,
                openBotKey = bot.key,
                openAsked = asked,
                openHome = home,
            )
        }
        chats[chat] = Open(title, asked)
        when {
            asked == null -> chat.lookHome(home)
            track != null -> chat.resume(asked, track, fromEarlier = false)
            else -> chat.open(asked)
        }
        return chat
    }

    /** A new chat beside the others, which begins with its first message. */
    fun newChat(bot: Bot, title: String): BotChat? {
        val chat = link.chat(bot, ::chatChanged) ?: return null
        chats[chat] = Open(title, null, fresh = true)
        chat.startNew()
        return chat
    }

    /** Replaces [old] with a new [BotChat] bound to [newBot] and [newSessionId]. */
    fun reopenClearedChat(old: BotChat, newBot: Bot, title: String, newSessionId: String): BotChat? {
        drop(old)
        val next = link.chat(newBot, ::chatChanged) ?: return null
        chats[next] = Open(title, newSessionId)
        next.open(newSessionId)
        return next
    }

    /** Updates the cached title for any open chat matching [sessionId]. */
    fun updateChatTitle(sessionId: String, title: String) {
        chats.entries.toList().forEach { (chat, open) ->
            if (chat.sessionId == sessionId || open.asked == sessionId) {
                chats[chat] = open.copy(title = title)
            }
        }
    }

    /** The screen is done with [chat]; it stays open while a reply is due. */
    fun leaveChat(chat: BotChat) {
        val session = chat.sessionId
        val hasSessionDeed = session != null && deeds.any {
            it.target.uid == null && it.target.pairedAskId == null && it.dispatchId == null && it.target.session == session
        }
        if (
            shouldLeaveChat(
                unsentNull = chat.unsent == null,
                working = chat.progress == Progress.Working,
                pendingSend = chat in pendingSends,
                hasActiveEditHold = chat.hasActiveEditHold,
                awaitingCurrentRequests = chat.awaitingCurrentRequests,
                hasSessionDeed = hasSessionDeed,
            )
        ) {
            drop(chat)
        }
    }

    /** Returns the first non-blank stopped or queued unsent text held by a retained chat for [botKey] and [sessionId]. */
    fun unsentTextFor(botKey: String, sessionId: String?, fresh: Boolean = false): String? {
        for ((chat, open) in chats) {
            val matches = chat.bot.key == botKey && (
                (sessionId == null && open.asked == null && open.fresh == fresh) ||
                    (sessionId != null && (chat.sessionId == sessionId || open.asked == sessionId))
                )
            if (!matches) continue
            val text = chat.takeStoppedUnsent()?.takeIf { it.isNotBlank() }
                ?: chat.unsent?.takeIf { it.isNotBlank() }
            if (text != null) return text
        }
        return null
    }

    private fun releaseResumeSlot(chat: BotChat): Boolean {
        resumeTimeouts.remove(chat)?.let(main::removeCallbacks)
        return activeResumes.remove(chat)
    }

    private fun clearActiveResumes() {
        resumeTimeouts.values.forEach(main::removeCallbacks)
        resumeTimeouts.clear()
        activeResumes.clear()
    }

    private fun drop(chat: BotChat) {
        clearPendingSend(chat, reason = "Chat was closed before sending")
        pendingDrops.remove(chat)
        val freed = releaseResumeSlot(chat)
        chat.close()
        chats.remove(chat)
        if (freed) drainPendingResumes()
    }

    private fun clearPendingSend(chat: BotChat, reason: String? = null): Boolean {
        val pending = pendingSends.remove(chat) ?: return false
        main.removeCallbacks(pending.timeout)
        if (reason != null) {
            alerts.notSent(pending.deed, pendingSendFailureReason(pending.sentMessageId != null, reason))
        }
        return true
    }

    private fun clearPendingSends(reason: String? = null) {
        if (pendingSends.isEmpty()) return
        val dropped = pendingSends.values.toList()
        pendingSends.clear()
        dropped.forEach { pending ->
            main.removeCallbacks(pending.timeout)
            if (reason != null) {
                alerts.notSent(pending.deed, pendingSendFailureReason(pending.sentMessageId != null, reason))
            }
        }
    }

    private fun chatChanged(chat: BotChat) {
        val session = chat.sessionId
        val previous = chats[chat] ?: return
        val staleTaskRemoved = session != null && previous.asked != null && previous.asked != session && tasks.remove(previous.asked) != null
        if (staleTaskRemoved) save()
        val open = if (session != null && (previous.fresh || (previous.asked != null && previous.asked != session))) {
            previous.copy(asked = session).also { chats[chat] = it }
        } else {
            previous
        }
        val message = chat.messageId
        val shown = screen?.shows(chat) == true
        if (shown) alerts.settled(chat)
        val matchingDeeds = if (session != null) {
            deeds.filter { it.target.uid == null && it.target.pairedAskId == null && it.dispatchId == null && it.target.session == session }
        } else {
            emptyList()
        }
        val taskFinished = if (session != null && message != null && chat.progress == Progress.Working) {
            if (tasks[session]?.message != message) {
                val now = System.currentTimeMillis()
                tasks[session] = Task(chat.bot, open.title, open.asked, session, message, createdAt = now)
                pruneTasks(tasks, now, MAX_TASKS, TASK_TTL_MS)
                save()
                follow()
            }
            if (!shown) {
                when (val prompt = chat.prompt) {
                    is Prompt.Approve -> alerts.chat(chat, open.title, open.asked, "Needs your approval", listOf(prompt.approval.title, prompt.approval.detail).filter(String::isNotBlank).joinToString("\n"), approval = prompt.approval)
                    is Prompt.WorkerApprove -> alerts.chat(chat, open.title, open.asked, "${prompt.approval.workerName} needs approval", listOf(prompt.approval.title, prompt.approval.detail).filter(String::isNotBlank).joinToString("\n"), workerApproval = prompt.approval)
                    is Prompt.Question -> alerts.chat(chat, open.title, open.asked, "Asks you", prompt.asks.first().prompt)
                    is Prompt.InOrca -> alerts.chat(chat, open.title, open.asked, "Needs you", prompt.why)
                    null -> if (shouldSettleChatAlert(chat.awaitingCurrentRequests)) alerts.settled(chat)
                }
            }
            false
        } else if (session != null) {
            val removed = tasks.remove(session)
            if (removed != null) {
                save()
                val wasQueued = chat.wasQueued(removed.message)
                if (!shown && !wasQueued) {
                    when (val progress = chat.progress) {
                        is Progress.Done -> alerts.chat(chat, open.title, open.asked, "Replied", progress.reply, canReply = true)
                        is Progress.Failed -> alerts.chat(chat, open.title, open.asked, "Stopped", progress.why)
                        else -> alerts.chat(chat, open.title, open.asked, "Stopped", chat.problem ?: "Look in Orca")
                    }
                }
                true
            } else {
                false
            }
        } else {
            false
        }
        val pending = pendingSends[chat]
        val clearedPending = if (pending != null) {
            val recordedTask = session != null && message != null && chat.progress == Progress.Working &&
                pending.sentMessageId != null && message == pending.sentMessageId
            val acceptedQueued = pending.sentMessageId?.let(chat::wasQueued) == true
            val finishedNewTurn = message != null && message == pending.sentMessageId &&
                (chat.progress is Progress.Done || chat.progress is Progress.Failed)
            val clearedMessage = pending.sentMessageId != null && message == null && chat.unsent == null
            val accepted = shouldAcceptPendingSend(
                recordedTask = recordedTask,
                acceptedQueued = acceptedQueued,
                finishedNewTurn = finishedNewTurn,
                clearedMessage = clearedMessage,
            )
            when {
                accepted -> clearPendingSend(chat)
                chat.problem != null -> {
                    clearPendingSend(chat, reason = chat.problem.orEmpty().ifBlank { "Orca could not be reached" })
                }
                else -> false
            }
        } else {
            false
        }
        for (deed in matchingDeeds) {
            carryOut(deed, chat)
        }
        val hasSessionDeed = session != null && deeds.any {
            it.target.uid == null && it.target.pairedAskId == null && it.dispatchId == null && it.target.session == session
        }
        if (shown || chat.progress == Progress.Working) pendingDrops.remove(chat)
        val finished = taskFinished || chat in pendingDrops
        if (
            shouldDropFinishedChat(
                taskFinished = finished,
                shown = shown,
                matchingDeedsEmpty = matchingDeeds.isEmpty(),
                hasSessionDeed = hasSessionDeed,
                unsentNull = chat.unsent == null,
                working = chat.progress == Progress.Working,
                pendingSend = chat in pendingSends,
                hasActiveEditHold = chat.hasActiveEditHold,
                awaitingCurrentRequests = chat.awaitingCurrentRequests,
            )
        ) {
            drop(chat)
        } else if (finished && !shown && chat.progress != Progress.Working && chat in chats) {
            pendingDrops.add(chat)
        }
        if (taskFinished || staleTaskRemoved || clearedPending) stopIfIdle()
        val freedResume = if (chat in activeResumes && (taskFinished || chat.loaded || chat.problem != null)) {
            releaseResumeSlot(chat)
        } else {
            false
        }
        screen?.chatChanged(chat)
        if (freedResume) drainPendingResumes()
        checkIfDone()
    }

    // Answers given on alerts

    /** Passes on what was tapped or said on an alert, connecting first if need be. */
    fun perform(deed: Deed) {
        if (!addDeedIfNew(deeds, deed)) return
        alerts.answered(deed)
        following = true
        val now = SystemClock.elapsedRealtime()
        deedDeadlines[deed.requestId] = now + DEED_MS
        main.removeCallbacks(closeWhenIdle)
        scheduleTooLate(now)
        val directory = link.directory
        when {
            directory == null -> link.open()
            !directory.loading -> startPendingDeeds()
            // Directory is already refreshing; linkChanged() will start pending deeds once loaded.
        }
    }

    private fun scheduleTooLate(now: Long = SystemClock.elapsedRealtime()) {
        main.removeCallbacks(tooLate)
        val delay = nextDeedExpiryDelayMs(deeds, deedDeadlines, now) ?: return
        main.postDelayed(tooLate, delay)
    }

    private fun startPendingDeeds() {
        for (deed in deeds.toList()) {
            if (startedDeeds.add(deed.requestId)) begin(deed)
        }
    }

    private fun begin(deed: Deed) {
        val target = deed.target
        val bot = resolveDeedBot(
            target = target,
            bots = link.bots.map { it.bot },
            coders = link.directory?.coders,
            openChats = chats.keys.map { it.bot },
            hostFor = { link.directory?.host(it) },
        ) ?: return failed(deed, "This bot is gone")
        if (deed.dispatchId != null && deed.approvalId != null) {
            val directory = link.directory ?: return
            return directory.answerWorker(bot, deed.dispatchId, deed.approvalId, deed.allow, onError = { failed(deed, it) }) {
                done(deed)
                directory.refresh()
            }
        }
        if (deed.isPairedAsk) {
            val directory = link.directory ?: return
            val messageId = target.pairedAskId ?: return failed(deed, "This ask is gone")
            val decision = deed.pairedAskDecision ?: return failed(deed, "Invalid decision")
            return directory.decidePairedServerAsk(
                bot.host,
                messageId,
                decision,
                onError = { why ->
                    failed(deed, why)
                    if ("already answered" in why.lowercase()) directory.refresh()
                },
            ) {
                done(deed)
                directory.refresh()
            }
        }
        if (target.uid != null) return answerItem(deed, bot, target.uid)
        val chat = target.session?.let { openChat(bot, target.title, it) } ?: return failed(deed, "This chat is gone")
        carryOut(deed, chat)
    }

    private fun answerItem(deed: Deed, bot: Bot, uid: String) {
        if (Coder.isCoder(bot.id)) return failed(deed, "This agent has no item")
        val directory = link.directory ?: return
        directory.loadItem(bot, uid, onError = { failed(deed, it) }) { detail ->
            val question = detail.question
            if (question == null || question.eventId != deed.eventId) return@loadItem failed(deed, "It asks something else now")
            directory.comment(bot, uid, deed.text.orEmpty(), question, deed.requestId, onError = { failed(deed, it) }) {
                done(deed)
                directory.refresh()
            }
        }
    }

    /** Runs again with every change to the [chat], until it has loaded and taken the answer. */
    private fun carryOut(deed: Deed, chat: BotChat) {
        if (chat.problem != null) return failed(deed, chat.problem.orEmpty())
        if (shouldWaitForCarryOut(chat.loaded, chat.awaitingCurrentRequests)) return
        // Removed first: sending changes the chat, which leads back here.
        if (!done(deed)) return
        if (deed.approvalId == null) {
            val timeout = Runnable {
                val pending = pendingSends.remove(chat) ?: return@Runnable
                alerts.notSent(pending.deed, "Orca did not confirm sending")
                stopIfIdle()
            }
            clearPendingSend(chat, reason = "Superseded by another answer")
            val entry = PendingSend(deed = deed, timeout = timeout)
            pendingSends[chat] = entry
            main.postDelayed(timeout, DEED_MS)
            val opId = chat.sendTracked(deed.text.orEmpty())
            if (pendingSends[chat] === entry) {
                entry.sentMessageId = opId
                if (chat.problem != null) {
                    clearPendingSend(chat, reason = chat.problem.orEmpty().ifBlank { "Orca could not be reached" })
                    stopIfIdle()
                }
            }
            return
        }
        val approval = (chat.prompt as? Prompt.Approve)?.approval
        if (approval == null || !deed.answers(approval)) return alerts.notSent(deed, "It no longer waits for this approval")
        chat.answer(approval, deed.allow)
    }

    private fun done(deed: Deed): Boolean {
        startedDeeds.remove(deed.requestId)
        deedDeadlines.remove(deed.requestId)
        val was = deeds.remove(deed)
        scheduleTooLate()
        main.post(::stopIfIdle) // a message just sent becomes a task first
        return was
    }

    private fun failed(deed: Deed, why: String) {
        if (done(deed)) alerts.notSent(deed, why)
    }

    /** Reuses the Hub's single [Alerts] instance so background failures share channel setup and caps. */
    internal fun alertNotSent(deed: Deed, why: String) {
        alerts.notSent(deed, why)
    }

    private fun stopIfIdle() {
        if (idle && following) stopFollowing()
    }

    // The connection

    private fun connected() {
        retries = 0
        lastDirectory = link.directory
        clearPendingSends(reason = "Connection lost before sending")
        screen?.rescueDrafts()
        pendingDrops.clear()
        pendingResumes.clear()
        clearActiveResumes()
        chats.clear()
        val (active, deferred) = selectTasksToResume(tasks.values, MAX_CONCURRENT_RESUMES)
        pendingResumes.addAll(active)
        pendingResumes.addAll(deferred)
        drainPendingResumes()
        startedDeeds.clear()
        stopHearing(unsubscribe = false)
        if (standing || screen != null) hear()
        // Refresh bots and coders first so background notification actions resolve cleanly once loaded.
        screen?.connected() ?: link.directory?.refresh()
        if (link.directory?.loading == false && deeds.isNotEmpty()) startPendingDeeds()
    }

    private fun drainPendingResumes() {
        if (drainingResumes) return
        if (link.directory == null) {
            pendingResumes.clear()
            clearActiveResumes()
            return
        }
        drainingResumes = true
        try {
            while (activeResumes.size < MAX_CONCURRENT_RESUMES && pendingResumes.isNotEmpty()) {
                val task = pendingResumes.removeFirst()
                if (task.session !in tasks) continue
                if (chats.entries.any { (chat, open) ->
                        isDuplicateResumeChat(
                            openBotKey = chat.bot.key,
                            openFresh = open.fresh,
                            openSessionId = chat.sessionId,
                            openAsked = open.asked,
                            taskBotKey = task.bot.key,
                            taskSession = task.session,
                            taskAsked = task.asked,
                        )
                    }
                ) {
                    continue
                }
                val chat = link.chat(task.bot, ::chatChanged) ?: break
                chats[chat] = Open(task.title, task.asked, background = true)
                activeResumes.add(chat)
                lateinit var timeout: Runnable
                timeout = Runnable {
                    if (resumeTimeouts[chat] !== timeout) return@Runnable
                    val open = chats[chat]
                    val session = chat.sessionId
                    val hasSessionDeed = session != null && deeds.any {
                        it.target.uid == null && it.target.pairedAskId == null && it.dispatchId == null && it.target.session == session
                    }
                    if (open != null &&
                        shouldDropTimedOutResume(
                            openBackground = open.background,
                            shown = screen?.shows(chat) == true,
                            pendingSend = chat in pendingSends,
                            hasSessionDeed = hasSessionDeed,
                            unsentNull = chat.unsent == null,
                        )
                    ) {
                        drop(chat)
                        checkIfDone()
                    } else if (releaseResumeSlot(chat)) {
                        drainPendingResumes()
                        checkIfDone()
                    } else {
                        checkIfDone()
                    }
                }
                resumeTimeouts[chat] = timeout
                main.postDelayed(timeout, RESUME_SLOT_TIMEOUT_MS)
                chat.resumeBackground(task.session, task.message)
            }
        } finally {
            drainingResumes = false
        }
    }

    private fun linkChanged() {
        val now = SystemClock.elapsedRealtime()
        if (deeds.isNotEmpty()) {
            expiredDeeds(deeds, deedDeadlines, now).forEach { failed(it, "Orca could not be reached") }
            scheduleTooLate(now)
        } else if (deedDeadlines.isNotEmpty()) {
            deedDeadlines.clear()
            main.removeCallbacks(tooLate)
        }
        val currentDirectory = link.directory
        if (currentDirectory == null || (lastDirectory != null && lastDirectory !== currentDirectory)) {
            // The connection took its chats with it. Tasks stay, and are picked up on the next one.
            main.removeCallbacks(readNews)
            WorkService.relaxNews()
            stopHearing(unsubscribe = false)
            screen?.rescueDrafts()
            pendingDrops.clear()
            pendingResumes.clear()
            clearActiveResumes()
            chats.clear()
            startedDeeds.clear()
            clearPendingSends(reason = link.problem?.takeIf { it.isNotBlank() } ?: "Connection lost before sending")
            lastDirectory = currentDirectory
            if (link.problem == null && currentDirectory == null) {
                screen?.linkChanged()
                return
            }
        } else if (lastDirectory == null) {
            lastDirectory = currentDirectory
        }
        if (link.problem != null) {
            screen?.linkChanged()
            // Someone looking on gets a few tries too: Wi-Fi may only just be waking up.
            val tries = if (following && !idle) RETRIES else if (screen != null) SCREEN_RETRIES else 0
            main.removeCallbacks(retry)
            val canRetry = shouldRetryLink(link.isPaired, link.problem)
            if (canRetry && retries < tries) {
                main.postDelayed(retry, RETRY_MS * ++retries)
            } else if (canRetry && standing) {
                // Out of the house this can go on for hours, so ever more rarely; each regular check tries too.
                val shift = (retries++ - tries).coerceIn(0, 10)
                val delay = (RETRY_MS shl shift).coerceAtMost(LONGEST_RETRY_MS)
                main.postDelayed(retry, delay)
                if (deeds.isEmpty() && delay > RELAX_REPLY_BACKOFF_MS && following) stopFollowing()
            } else if (deeds.isEmpty() && following) {
                stopFollowing()
            }
            stopIfIdle()
            if (onChecked != null) checked()
            return
        }
        if (currentDirectory?.loading == false) {
            tellNew()
            if (deeds.isNotEmpty()) startPendingDeeds()
            // A computer that is off keeps what was last known of it.
            if (link.bots.isNotEmpty() || currentDirectory.coders != null) glance().save(app)
            if (!main.hasCallbacks(readNews)) WorkService.relaxNews()
        }
        screen?.linkChanged()
        checkIfDone()
    }

    private fun glance(): Glance = buildGlance(
        bots = link.bots,
        coders = link.directory?.coders,
        updatedAt = if (link.directory?.problems?.isEmpty() == true && link.directory?.coderProblems?.isEmpty() == true) {
            System.currentTimeMillis()
        } else {
            Glance.read(app)?.updatedAt ?: 0L
        },
    )

    /** Alerts about questions that came up while nobody was looking. */
    private fun tellNew() {
        val directory = link.directory ?: return
        val waiting = link.bots.flatMap { state ->
            state.needsYou.map { Waiting(state.bot, "${state.bot.key}/${it.uid}/${it.askedIn}", it.gist ?: it.title, it) } +
                state.waitingChats.map { Waiting(state.bot, "${state.bot.key}/chat/${it.sessionId}/${it.lastActiveAt}", it.title, null, it.sessionId) } +
                state.chats.filterNot { it.closed }.flatMap { chat ->
                    chat.waitingWorkers.map { worker ->
                        Waiting(state.bot, "${state.bot.key}/chat/worker/${chat.sessionId}/$worker", "Worker “$worker” needs approval", null, chat.sessionId)
                    }
                } +
                state.pairedAsks.map { ask ->
                    val detail = buildString {
                        append(ask.serverName)
                        if (ask.waitingCount > 1) append(" (${ask.waitingCount} waiting)")
                    }
                    Waiting(state.bot, "${state.bot.key}/paired-ask/${ask.messageId}", detail, null, null, pairedAsk = ask)
                }
        } + directory.waitingCoders.map { Waiting(it.asBot, "${it.asBot.key}/${it.since}", "${it.title}\n${it.workspace}", null, it.sessionId) }
        val told = safeStringSetPref(saved, TOLD)
        // On first sight of a computer everything there is old news.
        val hosts = safeStringSetPref(saved, HOSTS)
        val new = waiting.filter { it.key !in told && it.bot.host.id.toString() in hosts }
        val keys = waiting.map { it.key }.toSet()
        // Answered elsewhere, or put off: its alert goes, and should it come back it is told again.
        val gone = told.filter { it !in keys && directory.covers(it) }.toSet()
        // Clear resolved alerts (and stale MANY_KEY once remaining fits individually) before posting new ones.
        val cancelMany = shouldCancelManyAlert(waiting.size, directory.problems.isEmpty() && directory.coderProblems.isEmpty())
        alerts.gone(gone, all = cancelMany)
        if (cancelMany) manyPosted = false
        val didGone = gone.isNotEmpty() || cancelMany
        val keysToMark = if (screen == null) {
            val manyActive = alerts.effectiveManyActive(manyPosted, refresh = !didGone)
            if (alerts.hasManyActive() == false) manyPosted = false
            val collapse = shouldPostManyAlert(new.size, waiting.size, manyActive)
            val posted = alerts.waiting(
                new = new,
                totalWaiting = waiting.size,
                manyActive = manyActive,
                allBotNames = waiting.map { it.bot.name }.distinct(),
            )
            if (collapse && posted.isNotEmpty()) manyPosted = true
            val unposted = new.mapTo(HashSet()) { it.key } - posted
            keys - unposted
        } else {
            keys
        }
        val nextTold = nextToldKeys(told, gone, keysToMark, MAX_TOLD, directory::covers)
        val nextHosts = nextKnownHosts(
            existing = hosts,
            active = link.bots.map { it.bot.host.id.toString() } + directory.coders.orEmpty().map { it.host.id.toString() },
            maxHosts = MAX_HOSTS,
        )
        if (nextTold != told || nextHosts != hosts) {
            saved.edit().apply {
                if (nextTold != told) putStringSet(TOLD, nextTold)
                if (nextHosts != hosts) putStringSet(HOSTS, nextHosts)
            }.apply()
        }
    }

    /** [session] is the chat that waits, when it is not an item. */
    class Waiting(
        val bot: Bot,
        val key: String,
        val text: String,
        val item: Item?,
        val session: String? = null,
        val pairedAsk: PairedServerAsk? = null,
    )

    // Working with the screen off

    private fun follow() {
        following = WorkService.start(app)
    }

    private fun stopFollowing() {
        following = false
        WorkService.stop()
        if (screen == null) main.postDelayed(closeWhenIdle, LINGER_MS)
    }

    /** The service has entered foreground work and is keeping the watch awake. */
    fun onServiceFollowing() {
        following = true
        main.removeCallbacks(closeWhenIdle)
    }

    /** The service stopped or could not enter the foreground; release following state if active. */
    fun onServiceStopped() {
        if (following) stopWaiting()
    }

    /** The service has kept the watch awake long enough; [CheckJob] looks in from here on. */
    fun stopWaiting() {
        following = false
        if (!standing) main.removeCallbacks(retry)
        main.post(closeWhenIdle)
    }

    /** Turns alerts that come at once on or off. */
    fun instant(on: Boolean) {
        link.instant = on
        if (on) {
            WorkService.start(app)
        } else {
            main.removeCallbacks(readNews)
            if (screen == null) stopHearing()
            if (!following && screen == null) main.removeCallbacks(retry)
            if (!following) stopFollowing()
        }
        if (on && link.directory != null) hear()
    }

    /** The service stands by; make sure there is a connection to hear from. */
    fun standBy() {
        if (link.directory == null) link.open()
    }

    private fun updateNotifCursor(epoch: String?, seq: Long?) {
        val (nextEpoch, nextSeq) = mergeNotifCursor(lastNotifEpoch, lastNotifSeq, epoch, seq)
        if (nextEpoch == lastNotifEpoch && nextSeq == lastNotifSeq) return
        lastNotifEpoch = nextEpoch
        lastNotifSeq = nextSeq
        saved.edit().apply {
            if (nextEpoch != null) putString(NOTIF_EPOCH, nextEpoch) else remove(NOTIF_EPOCH)
            if (nextSeq != null) putLong(NOTIF_SEQ, nextSeq) else remove(NOTIF_SEQ)
        }.apply()
    }

    private fun hear() {
        if (hearing) return
        news = link.news(lastNotifEpoch, lastNotifSeq, onCursor = ::updateNotifCursor) {
            if (!standing && screen == null) return@news
            if (standing && screen == null) WorkService.stayAwake(NEWS_AWAKE_MS)
            // Changes come in bursts; read once they have settled.
            if (!main.hasCallbacks(readNews)) main.postDelayed(readNews, NEWS_MS)
        }?.also { it.start() }
        hearing = news != null
    }

    private fun stopHearing(unsubscribe: Boolean = true) {
        news?.let {
            updateNotifCursor(it.lastEpoch, it.lastSeenSeq)
            if (unsubscribe) it.stop()
        }
        news = null
        hearing = false
    }

    private fun readNews() {
        val directory = link.directory ?: return
        if (directory.loading) main.postDelayed(readNews, NEWS_MS) else directory.refresh()
    }

    /** One quick look at Orca for new questions and finished work. */
    fun check(onDone: () -> Unit): Boolean {
        if (!link.isPaired || screen != null || following) return false
        onChecked = onDone
        main.removeCallbacks(giveUpChecking)
        main.postDelayed(giveUpChecking, CHECK_MS)
        // When Alerts right away is healthy, reuse the live E2EE socket instead of tearing it down every 15m.
        if (standing && link.directory != null && link.problem == null) {
            if (!hearing) hear()
            link.directory?.refresh()
            return true
        }
        link.close()
        link.open()
        return true
    }

    private fun checkIfDone() {
        if (onChecked == null || link.directory?.loading != false) return
        if (pendingResumes.isEmpty() && chats.keys.all { it.loaded || it.problem != null }) checked()
    }

    private fun closeIdleConnection() {
        stopHearing(unsubscribe = false)
        clearPendingSends(reason = "Connection closed before sending")
        pendingDrops.clear()
        pendingResumes.clear()
        clearActiveResumes()
        val openChats = chats.keys.toList()
        chats.clear()
        openChats.forEach(BotChat::close)
        lastDirectory = null
        link.close()
    }

    fun cancelCheck() {
        onChecked = null
        main.removeCallbacks(giveUpChecking)
        if (shouldCloseIdleAfterCheck(screenOpen = screen != null, following = following, standing = standing)) {
            closeIdleConnection()
        }
    }

    fun checked() {
        val done = onChecked ?: return
        onChecked = null
        main.removeCallbacks(giveUpChecking)
        Log.i(TAG, "checked problem=${link.problem} tasks=${tasks.size}")
        // Something may have been sent from the screen since the check began.
        if (shouldCloseIdleAfterCheck(screenOpen = screen != null, following = following, standing = standing)) {
            closeIdleConnection()
        }
        done()
    }

    private fun save() {
        saved.edit().putString(TASKS, JSONArray(tasks.values.map { it.toJson() }).toString()).apply()
    }

    private companion object {
        const val TAG = "OrcaWatch"
        const val TASKS = "tasks"
        const val TOLD = "told"
        const val HOSTS = "hosts"
        const val NOTIF_EPOCH = "notifEpoch"
        const val NOTIF_SEQ = "notifSeq"
        const val MAX_TOLD = 500
        const val MAX_HOSTS = 64
        const val MAX_TASKS = 50
        const val TASK_TTL_MS = 24 * 60 * 60_000L
        const val LINGER_MS = 60_000L
        const val RETRY_MS = 3_000L
        const val RETRIES = 8
        const val SCREEN_RETRIES = 3
        const val DEED_MS = 90_000L
        const val NEWS_MS = 1_500L
        const val NEWS_AWAKE_MS = 15_000L
        const val LONGEST_RETRY_MS = 10 * 60_000L
        const val RELAX_REPLY_BACKOFF_MS = 30_000L
        const val CHECK_MS = 40_000L
    }
}

/** Returns true when a finished or cancelled background check should tear down the connection. */
internal fun shouldCloseIdleAfterCheck(
    screenOpen: Boolean,
    following: Boolean,
    standing: Boolean,
): Boolean = !screenOpen && !following && !standing

/** Maximum number of background task chats resumed concurrently on reconnect. */
internal const val MAX_CONCURRENT_RESUMES = 6

/** Timeout before a hung background resume subscribe yields its slot in [Hub.activeResumes]. */
internal const val RESUME_SLOT_TIMEOUT_MS = 30_000L

/** Returns true when opening a chat for [openBotKey] supersedes a queued background resume for [taskBotKey]. */
internal fun shouldRemovePendingResumeOnOpen(
    taskBotKey: String,
    taskSession: String,
    taskAsked: String?,
    openBotKey: String,
    openAsked: String?,
    openHome: String?,
): Boolean {
    if (taskBotKey != openBotKey) return false
    val targetSession = openAsked ?: openHome
    return (targetSession != null && taskSession == targetSession) ||
        (openAsked == null && taskAsked == null)
}

/** Returns true when an open chat already covers a queued background resume for [taskBotKey]. */
internal fun isDuplicateResumeChat(
    openBotKey: String,
    openFresh: Boolean,
    openSessionId: String?,
    openAsked: String?,
    taskBotKey: String,
    taskSession: String,
    taskAsked: String?,
): Boolean {
    if (openBotKey != taskBotKey) return false
    if (openSessionId == taskSession || openAsked == taskSession) return true
    return !openFresh && openAsked == null && taskAsked == null
}

/** Returns true when a timed-out background resume chat may be closed and removed without disturbing active UI or sends. */
internal fun shouldDropTimedOutResume(
    openBackground: Boolean,
    shown: Boolean,
    pendingSend: Boolean,
    hasSessionDeed: Boolean,
    unsentNull: Boolean,
): Boolean =
    openBackground &&
        !shown &&
        !pendingSend &&
        !hasSessionDeed &&
        unsentNull

/** Splits [tasks] into `(active, deferred)` ordered newest-first, capping [active] at [limit]. */
internal fun selectTasksToResume(
    tasks: Collection<Task>,
    limit: Int = MAX_CONCURRENT_RESUMES,
): Pair<List<Task>, List<Task>> {
    val ordered = tasks.sortedByDescending { it.createdAt }
    val cap = limit.coerceAtLeast(0)
    if (ordered.size <= cap) return ordered to emptyList()
    return ordered.take(cap) to ordered.drop(cap)
}

/** Returns the delay until the soonest deadline among [deeds], or null when none are tracked. */
internal fun nextDeedExpiryDelayMs(
    deeds: List<Deed>,
    deadlines: Map<String, Long>,
    now: Long,
): Long? {
    var soonest: Long? = null
    for (deed in deeds) {
        val deadline = deadlines[deed.requestId] ?: continue
        val remaining = (deadline - now).coerceAtLeast(0L)
        if (soonest == null || remaining < soonest) soonest = remaining
    }
    return soonest
}

/** Returns all [deeds] whose tracked monotonic deadline has reached or passed [now]. */
internal fun expiredDeeds(
    deeds: List<Deed>,
    deadlines: Map<String, Long>,
    now: Long,
): List<Deed> = deeds.filter { deed ->
    val deadline = deadlines[deed.requestId] ?: return@filter false
    deadline - now <= 0L
}

/** Rewrites pre-send disconnect/close wording once a send has already been dispatched. */
internal fun pendingSendFailureReason(alreadyDispatched: Boolean, baseReason: String): String {
    if (!alreadyDispatched) return baseReason
    val trimmed = baseReason.trim()
    val isDisconnect = trimmed.contains("before sending", ignoreCase = true) ||
        trimmed.startsWith("Connection lost", ignoreCase = true) ||
        trimmed.startsWith("Connection closed", ignoreCase = true) ||
        trimmed.startsWith("Chat was closed", ignoreCase = true)
    return if (isDisconnect) "Connection lost before confirming — check Orca" else baseReason
}

/** Returns true when a stopping [WorkService] has no newer pending start request to preserve. */
internal fun shouldClearFollowingOnServiceStop(handledGen: Long, startGen: Long): Boolean = handledGen >= startGen

/** Merges a new notification cursor into the persisted cursor, keeping sequence numbers monotonic per epoch. */
internal fun mergeNotifCursor(
    curEpoch: String?,
    curSeq: Long?,
    nextEpoch: String?,
    nextSeq: Long?,
): Pair<String?, Long?> {
    val cleanEpoch = nextEpoch?.trim()?.ifEmpty { null }
    val cleanSeq = nextSeq?.takeIf { it >= 0L }
    if (cleanEpoch == null) {
        return if (curEpoch == null) null to null else curEpoch to curSeq
    }
    if (cleanEpoch != curEpoch) {
        return cleanEpoch to cleanSeq
    }
    val mergedSeq = if (cleanSeq != null && (curSeq == null || cleanSeq > curSeq)) cleanSeq else curSeq
    return curEpoch to mergedSeq
}

/** Returns true when a queued alert deed must wait before being sent to the chat. */
internal fun shouldWaitForCarryOut(loaded: Boolean, awaitingCurrentRequests: Boolean): Boolean =
    !loaded || awaitingCurrentRequests

/** Returns true when a working chat with no visible prompt may clear its previous alert. */
internal fun shouldSettleChatAlert(awaitingCurrentRequests: Boolean): Boolean =
    !awaitingCurrentRequests

/** Returns true when a pending alert send was accepted and can be dropped silently. */
internal fun shouldAcceptPendingSend(
    recordedTask: Boolean,
    acceptedQueued: Boolean,
    finishedNewTurn: Boolean,
    clearedMessage: Boolean,
): Boolean = recordedTask || acceptedQueued || finishedNewTurn || clearedMessage

/** Returns true when leaving a chat may safely close and remove it immediately. */
internal fun shouldLeaveChat(
    unsentNull: Boolean,
    working: Boolean,
    pendingSend: Boolean,
    hasActiveEditHold: Boolean,
    awaitingCurrentRequests: Boolean,
    hasSessionDeed: Boolean,
): Boolean =
    unsentNull &&
        !working &&
        !pendingSend &&
        !hasActiveEditHold &&
        !awaitingCurrentRequests &&
        !hasSessionDeed

/** Returns true when a connection failure should schedule a retry. */
internal fun shouldRetryLink(isPaired: Boolean, problem: String?): Boolean =
    isPaired && shouldRetryHomeOrScan(problem.orEmpty())

/** Returns true when [Alerts.gone] may clear the collapsed [Alerts.MANY_KEY] summary alert. */
internal fun shouldCancelManyAlert(
    waitingCount: Int,
    problemsEmpty: Boolean,
    maxIndividual: Int = Alerts.MANY,
): Boolean = waitingCount <= maxIndividual && problemsEmpty

/** Returns true when a finished background chat can be closed and removed without losing state. */
internal fun shouldDropFinishedChat(
    taskFinished: Boolean,
    shown: Boolean,
    matchingDeedsEmpty: Boolean,
    hasSessionDeed: Boolean,
    unsentNull: Boolean,
    working: Boolean,
    pendingSend: Boolean,
    hasActiveEditHold: Boolean,
    awaitingCurrentRequests: Boolean,
): Boolean =
    taskFinished &&
        !shown &&
        matchingDeedsEmpty &&
        !hasSessionDeed &&
        unsentNull &&
        !working &&
        !pendingSend &&
        !hasActiveEditHold &&
        !awaitingCurrentRequests

/** Adds [deed] unless another queued deed already shares its [Deed.requestId]. */
internal fun addDeedIfNew(deeds: MutableList<Deed>, deed: Deed): Boolean {
    if (deeds.any { it.requestId == deed.requestId }) return false
    deeds += deed
    return true
}

/** Reads a string preference, returning [default] if the stored value has an unexpected type. */
internal fun safeStringPref(prefs: SharedPreferences, key: String, default: String? = null): String? = try {
    prefs.getString(key, default)
} catch (_: ClassCastException) {
    default
}

/** Reads an immutable copy of a string-set preference, returning an empty set on type mismatch. */
internal fun safeStringSetPref(prefs: SharedPreferences, key: String): Set<String> = try {
    prefs.getStringSet(key, emptySet())?.toSet().orEmpty()
} catch (_: ClassCastException) {
    emptySet()
}

/** Expires tasks older than [ttlMs], stamps legacy zero timestamps once, and trims oldest past [maxTasks]. */
internal fun pruneTasks(
    tasks: LinkedHashMap<String, Task>,
    now: Long,
    maxTasks: Int = 50,
    ttlMs: Long = 24 * 60 * 60_000L,
): Boolean {
    var changed = false
    val it = tasks.entries.iterator()
    while (it.hasNext()) {
        val entry = it.next()
        val task = entry.value
        when {
            task.createdAt <= 0L -> {
                entry.setValue(task.copy(createdAt = now))
                changed = true
            }
            now - task.createdAt > ttlMs -> {
                it.remove()
                changed = true
            }
        }
    }
    val cap = maxTasks.coerceAtLeast(0)
    if (tasks.size > cap) {
        val victims = tasks.entries
            .sortedBy { it.value.createdAt }
            .take(tasks.size - cap)
            .map { it.key }
        victims.forEach { tasks.remove(it) }
        if (victims.isNotEmpty()) changed = true
    }
    return changed
}

/** Merges known host IDs while keeping [active] hosts ahead of older entries and capping size at [maxHosts]. */
internal fun nextKnownHosts(
    existing: Set<String>,
    active: Iterable<String>,
    maxHosts: Int = 64,
): Set<String> {
    if (maxHosts <= 0) return emptySet()
    val activeSet = active.toCollection(LinkedHashSet())
    if (activeSet.size >= maxHosts) {
        return activeSet.toList().takeLast(maxHosts).toCollection(LinkedHashSet())
    }
    val oldOnly = existing.filterNot { it in activeSet }
    val keepOld = maxHosts - activeSet.size
    val keptOld = if (oldOnly.size <= keepOld) oldOnly else oldOnly.takeLast(keepOld)
    return LinkedHashSet<String>(keptOld.size + activeSet.size).apply {
        addAll(keptOld)
        addAll(activeSet)
    }
}

/** Updates stored alert keys, pruning covered keys before evicting uncovered ones if over [maxTold]. */
internal fun nextToldKeys(
    told: Set<String>,
    gone: Set<String>,
    keys: Set<String>,
    maxTold: Int,
    covers: (String) -> Boolean,
): Set<String> {
    if (maxTold <= 0) return emptySet()
    val updated = told - gone + keys
    if (updated.size <= maxTold) return updated
    if (keys.size >= maxTold) return keys.toList().takeLast(maxTold).toSet()
    val uncovered = updated.filterNot { it in keys || covers(it) }
    val keepUncovered = maxTold - keys.size
    val retained = if (uncovered.size <= keepUncovered) uncovered else uncovered.takeLast(keepUncovered)
    return (keys + retained).toSet()
}

/** Summarizes current waiting asks and active work for the watch face tile and complication. */
internal fun buildGlance(bots: List<BotState>, coders: List<Coder>?, updatedAt: Long): Glance {
    val waiting = bots.filter { it.waitingCount > 0 }
    val firstWaiting = waiting.flatMap { state ->
        state.pairedAsks.map { "${it.serverName} asks ${state.bot.name}" } +
            state.needsYou.map { it.gist ?: it.title } +
            state.waitingChats.map { it.title } +
            state.waitingWorkers
    }
    val waitingCoders = coders.orEmpty().filter { it.needsYou && !it.isTerminal }
    val workingBots = bots.filter { state -> state.chats.any { it.working && !it.closed } }
    val workingCoders = coders.orEmpty().filter { it.status == Coder.Status.WORKING }
    val working = workingBots.size + workingCoders.size
    val waitingCount = waiting.sumOf { it.waitingCount } + waitingCoders.size
    val summaryLines = if (waitingCount > 0) {
        firstWaiting + waitingCoders.map { it.title }
    } else {
        workingCoders.map { coder ->
            coder.doing?.let { "${coder.workspace}: $it" } ?: "${coder.workspace}: ${coder.title}"
        } + workingBots.map { state ->
            val busy = state.chats.firstOrNull { it.working && !it.closed }?.busyWith?.firstOrNull()
            if (busy != null) "${state.bot.name}: $busy" else "${state.bot.name} is working"
        }
    }
    return Glance(
        count = waitingCount,
        first = summaryLines.take(2).map { it.plain().shorten(60) },
        working = working,
        updatedAt = updatedAt,
    )
}

/** Resolves the bot or coding agent that a notification [target] refers to once the directory has loaded. */
internal fun resolveDeedBot(
    target: Target,
    bots: List<Bot>,
    coders: List<Coder>?,
    openChats: Collection<Bot>,
    hostFor: (String?) -> Host? = { null },
): Bot? {
    bots.find { it.key == target.botKey }?.let { return it }
    coders?.find { it.asBot.key == target.botKey }?.let { return it.asBot }
    openChats.find { it.key == target.botKey }?.let { return it }
    val botId = target.botKey.substringAfter('/', "")
    if (!Coder.isCoder(botId)) return null
    val hostId = target.botKey.substringBefore('/')
    val realHostId = if (hostId == "null") null else hostId
    val host = hostFor(realHostId)
        ?: bots.map { it.host }.find { "${it.id}" == hostId }
        ?: coders?.map { it.host }?.find { "${it.id}" == hostId }
        ?: if (hostId == "null") Host(null, "") else return null
    return Bot(host, botId, "Agent", paused = false, asksBeforeActing = false)
}
