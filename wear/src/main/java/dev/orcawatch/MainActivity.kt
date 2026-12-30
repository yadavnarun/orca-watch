package dev.orcawatch

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.orcawatch.orca.Answer
import dev.orcawatch.orca.ArtifactListPage
import dev.orcawatch.critter.Critter
import dev.orcawatch.critter.Look
import dev.orcawatch.critter.Mood
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotChat
import dev.orcawatch.orca.BotDirectory
import dev.orcawatch.orca.BotGroup
import dev.orcawatch.orca.BotState
import dev.orcawatch.orca.Coder
import dev.orcawatch.orca.DiffLine
import dev.orcawatch.orca.GitHubOwnerRepo
import dev.orcawatch.orca.GitHubProjectItemRow
import dev.orcawatch.orca.GitHubProjectSummary
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.HostShellAvailability
import dev.orcawatch.orca.HostUpdateStatus
import dev.orcawatch.orca.LinearCurrentIssueLink
import dev.orcawatch.orca.McpServerRow
import dev.orcawatch.orca.McpServerWorkspaces
import dev.orcawatch.orca.Mutations
import dev.orcawatch.orca.PartyLocation
import dev.orcawatch.orca.Picture
import dev.orcawatch.orca.PrChangedFile
import dev.orcawatch.orca.Progress
import dev.orcawatch.orca.Project
import dev.orcawatch.orca.Prompt
import dev.orcawatch.orca.PullRequest
import dev.orcawatch.orca.RestartResumeResult
import dev.orcawatch.orca.UpdateRestartImpact
import dev.orcawatch.orca.WorkerDockEntry
import dev.orcawatch.orca.AccountsStreamEvent
import dev.orcawatch.orca.BROWSER_EXPECT_URL_CAP
import dev.orcawatch.orca.BROWSER_MOBILE_STOP_CAP
import dev.orcawatch.orca.BROWSER_STOP_HARD_RELOAD_CAP
import dev.orcawatch.orca.FEATURE_INTERACTION_QUICK_COMMANDS
import dev.orcawatch.orca.FEATURE_INTERACTION_TERMINAL_TABS
import dev.orcawatch.orca.FEATURE_INTERACTION_USAGE_TRACKING
import dev.orcawatch.orca.FILES_EXPLORER_MUTATIONS_CAP
import dev.orcawatch.orca.FILES_WRITE_IF_UNCHANGED_CAP
import dev.orcawatch.orca.FilePreview
import dev.orcawatch.orca.GOOGLE_CONNECT_CAP
import dev.orcawatch.orca.GoogleBotEntry
import dev.orcawatch.orca.HOST_NOTIFICATION_SETTINGS_CAP
import dev.orcawatch.orca.HostNotificationSettingsPatch
import dev.orcawatch.orca.MOBILE_PROJECT_ADMISSION_CAP
import dev.orcawatch.orca.NativeChatOptionPick
import dev.orcawatch.orca.NativeChatSubscription
import dev.orcawatch.orca.NativeChatTranscriptEvent
import dev.orcawatch.orca.NativeChatTranscriptMessage
import dev.orcawatch.orca.OrcaAccountStreamEvent
import dev.orcawatch.orca.PairedUiFilters
import dev.orcawatch.orca.RepoSafeUpdates
import dev.orcawatch.orca.SessionTabSummary
import dev.orcawatch.orca.SessionTabsAllStreamEvent
import dev.orcawatch.orca.SessionTabsStreamEvent
import dev.orcawatch.orca.SettingsUpdatePatch
import dev.orcawatch.orca.UiFilterPatch
import dev.orcawatch.orca.WorkspaceFileReadResult
import dev.orcawatch.orca.diskBaselineSignature
import dev.orcawatch.orca.isConcreteLinearWorkspaceId
import dev.orcawatch.orca.isRasterDataUrl
import dev.orcawatch.orca.isSvgDataUrl
import dev.orcawatch.orca.normalizeSafeBrowserUrl
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Every Orca bot on the watch, side by side: talk to one in its Home chat, or open what it asks. */
class MainActivity : Activity(), Actions, Hub.Screen, Screen.Gestures {
    private lateinit var hub: Hub
    private lateinit var voice: Voice
    private val link: OrcaLink get() = hub.link
    private lateinit var view: PageView
    private lateinit var screen: Screen
    private val main = Handler(Looper.getMainLooper())

    /** The current bot's own page, and whatever was opened from it. */
    private val pages = ArrayDeque<Page>().apply { add(Page.Empty()) }
    private val homes = HashMap<String, Page.ChatPage>()
    private val critters = HashMap<String, Critter>()
    private val stranger = Critter(Look.WATCH)
    private var dressed: List<Bot> = emptyList()
    private var looks: Map<String, Look> = emptyMap()
    private val page: Page get() = pages.last()
    private var onHeard: ((String) -> Unit)? = null
    private var externalSpeechPending = false

    /** What a tapped alert asked for, until its bot is known. */
    private var target: Target? = null

    /** Opened to talk before any bot was known. */
    private var listenLater = false
    private var assistantHeld: Boolean? = null

    /** A passing mood of the current bot, and when it is over. */
    private var passing: Mood? = null
    private val pass = Runnable {
        passing = null
        redraw()
    }
    private val lookAgain = Runnable { lookAgain() }
    private var lastDirectory: BotDirectory? = null
    private val groupPoll = Runnable {
        val current = page
        if (current is Page.GroupChatPage && !current.sending && !current.stopping && !current.creatingThread && current.transcript?.anyWorking == true) {
            refreshGroup(current)
        }
    }

    /** Hands-free: sends what was heard, unless something is tapped first. */
    private val sendHeard = Runnable {
        val page = page
        if (page is Page.ChatPage) page.draft?.let { sendChat(page, it) }
    }
    private val drawPart = Runnable { redraw() }
    private var drawScheduled = false
    private var drawDueAtMs = 0L
    private val pendingRecycle = ArrayList<Bitmap>()
    private val drawSoon = Runnable {
        drawScheduled = false
        drawDueAtMs = 0L
        if (!destroyed) redraw()
    }
    private val photoLoader: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "orca-photo-loader").apply { isDaemon = true }
    }
    private val goBack = OnBackInvokedCallback { back() }
    private var catchesBack = false
    @Volatile
    private var destroyed = false
    private var started = false
    private var screenResumed = false
    private class TrackedSub(var rpcId: String = "", var serverSubId: String? = null, var cancelled: Boolean = false)
    private val accountsSubs = WeakHashMap<Page.AccountsPage, TrackedSub>()
    private val orcaAccountSubs = WeakHashMap<Page.AccountsPage, TrackedSub>()
    private val nativeChatSubs = WeakHashMap<Page.TerminalPage, NativeChatSubscription>()
    private val terminalClientId: String = "watch-${UUID.randomUUID().toString().replace("-", "").take(16)}"
    private var awaySeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hub = (application as OrcaApp).hub
        view = PageView(this, hub, this)
        screen = Screen(this, view, this)
        setContentView(screen)
        voice = Voice(this, onChange = ::redraw, onWord = { critter().word() }, onLevel = { critter().level = it })
        arrange()
        // A recreated activity keeps its old intent; don't open the mic again for it.
        if (savedInstanceState == null) handleLaunch(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunch(intent)
    }

    override fun onStart() {
        super.onStart()
        started = true
        hub.screen = this
        assistantHeld = null
        val dirChanged = lastDirectory != null && link.directory !== lastDirectory
        lastDirectory = link.directory
        if (dirChanged) {
            rescueActiveChatDraft()
            resetTransientLoading()
        }
        if (pages.any { it is Page.ChatPage && it.editingQueueEditId != null && it.editHoldOpenedWrite && !it.savingQueueEdit }) {
            main.removeCallbacks(renewQueueEditHold)
            main.post(renewQueueEditHold)
        }
        main.removeCallbacks(lookAgain)
        main.postDelayed(lookAgain, LOOK_MS)
        // Chats may have moved on, or closed, while the screen was off.
        if (link.directory != null) enter(page) else link.open()
        redraw()
    }

    override fun onResume() {
        super.onResume()
        if (!screenResumed) {
            screenResumed = true
            screen.onResume()
        }
        val current = page
        if (current is Page.ChatPage) {
            current.chat?.setLiveTextShown(true)
        }
        if (current is Page.RelayedWorktreesPage && current.watchReleased && link.directory != null) {
            current.watchReleased = false
            refreshRelayedWorktrees(current)
        }
    }

    override fun onPause() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (screenResumed) {
            screenResumed = false
            screen.onPause()
        }
        super.onPause()
    }

    override fun onStop() {
        started = false
        val current = page
        unsubscribePageStreams(current)
        if (current is Page.RelayedWorktreesPage && !current.watchReleased) {
            link.directory?.unwatchRelayedHostRows()
            current.watchReleased = true
        }
        if (current is Page.ToolsPage && current.checking) {
            current.checkSeq++
            link.directory?.cancelBotToolProblems(current.bot.host, botId = current.bot.id)
            current.checking = false
        }
        if (current is Page.ChatPage) {
            current.chat?.setLiveTextShown(false)
        }
        if (current is Page.McpServersPage && current.checkingProblems) {
            link.directory?.cancelMcpServerProblems(current.host, current.problemRequestId)
            current.checkingProblems = false
            current.problemRequestId = null
        }
        main.removeCallbacks(sendHeard)
        main.removeCallbacks(pass)
        main.removeCallbacks(drawPart)
        main.removeCallbacks(drawSoon)
        drawScheduled = false
        drawDueAtMs = 0L
        voice.stopListening()
        voice.hush()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!externalSpeechPending) onHeard = null
        if (screenResumed) {
            screenResumed = false
            screen.onPause()
        }
        main.removeCallbacks(lookAgain)
        main.removeCallbacks(groupPoll)
        main.removeCallbacks(renewQueueEditHold)
        main.removeCallbacks(tickAutoClose)
        rescueActiveChatDraft(includeLiveUnsent = false)
        hub.screen = null
        super.onStop()
    }

    private val renewQueueEditHold = object : Runnable {
        override fun run() {
            if (!started) return
            val chatPage = pages.filterIsInstance<Page.ChatPage>().lastOrNull { it.editingQueueEditId != null } ?: return
            val chat = chatPage.chat ?: return
            val msgId = chatPage.editingQueueMessageId ?: return
            val editId = chatPage.editingQueueEditId ?: return
            val expectedFp = chatPage.editingQueueExpectedFingerprint ?: return
            chat.renewQueuedEditHold(msgId, editId) { outcome, err ->
                if (destroyed || chatPage.chat !== chat || chatPage.editingQueueEditId != editId) return@renewQueuedEditHold
                when (outcome) {
                    is dev.orcawatch.orca.QueuedEditHoldOutcome.Held -> {
                        if (started) {
                            main.removeCallbacks(this)
                            main.postDelayed(this, 30_000L)
                        }
                    }
                    is dev.orcawatch.orca.QueuedEditHoldOutcome.Ended -> {
                        if (outcome.status == "expired") {
                            if (!started) return@renewQueuedEditHold
                            chat.acquireQueuedEditHold(msgId, editId, expectedFp) { retry, _ ->
                                if (destroyed || chatPage.chat !== chat || chatPage.editingQueueEditId != editId) return@acquireQueuedEditHold
                                when (retry) {
                                    is dev.orcawatch.orca.QueuedEditHoldOutcome.Held -> {
                                        if (!started) {
                                            chat.releaseQueuedEditHold(msgId, editId)
                                            return@acquireQueuedEditHold
                                        }
                                        main.removeCallbacks(this)
                                        main.postDelayed(this, 30_000L)
                                    }
                                    is dev.orcawatch.orca.QueuedEditHoldOutcome.Ended -> handleQueueEditInterrupted(chatPage, retry.status)
                                    null -> {
                                        if (started) {
                                            main.removeCallbacks(this)
                                            main.postDelayed(this, 30_000L)
                                        }
                                    }
                                }
                            }
                        } else if (outcome.status != "released") {
                            handleQueueEditInterrupted(chatPage, outcome.status)
                        }
                    }
                    null -> if (err != null && started) {
                        main.removeCallbacks(this)
                        main.postDelayed(this, 30_000L)
                    }
                }
            }
        }
    }

    private val tickAutoClose = object : Runnable {
        override fun run() {
            if (destroyed || !started) return
            val p = page
            if (p is Page.ChatPage && p.workerAutoClose?.let { !it.keepOpen && it.closesAtMs != null } == true) {
                redraw()
                main.removeCallbacks(this)
                main.postDelayed(this, 1000L)
            }
        }
    }

    private fun scheduleAutoCloseTick(target: Page.ChatPage) {
        main.removeCallbacks(tickAutoClose)
        if (!destroyed && started && this.page === target && target.workerAutoClose?.let { !it.keepOpen && it.closesAtMs != null } == true) {
            main.postDelayed(tickAutoClose, 1000L)
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(renewQueueEditHold)
        pages.filterIsInstance<Page.ChatPage>().forEach { cancelQueueEdit(it, redrawNow = false) }
        destroyed = true
        main.removeCallbacks(drawSoon)
        drawScheduled = false
        drawDueAtMs = 0L
        photoLoader.shutdownNow()
        main.removeCallbacksAndMessages(null)
        if (catchesBack) {
            catchesBack = false
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(goBack)
        }
        externalSpeechPending = false
        leave()
        view.clear()
        while (pages.size > 1) {
            val removed = pages.removeLast()
            unsubscribePageStreams(removed, cancelTerminalWait = true)
            releaseBitmaps(removed)
        }
        pages.firstOrNull()?.let {
            unsubscribePageStreams(it, cancelTerminalWait = true)
            releaseBitmaps(it)
        }
        drainPendingRecycle()
        accountsSubs.values.forEach { it.cancelled = true }
        accountsSubs.clear()
        orcaAccountSubs.values.forEach { it.cancelled = true }
        orcaAccountSubs.clear()
        nativeChatSubs.clear()
        voice.close()
        super.onDestroy()
    }

    private fun releaseBitmaps(p: Page) {
        when (p) {
            is Page.ItemPage -> {
                val shown = pages.filterIsInstance<Page.PicturePage>().map { it.bitmap }.toSet()
                p.pictures.values.filterIsInstance<Shot.Here>().forEach { shot ->
                    if (shot.bitmap !in shown && !shot.bitmap.isRecycled) shot.bitmap.recycle()
                }
                p.pictures.clear()
            }
            is Page.FilePreviewPage -> {
                val shot = p.cachedShot
                p.cachedShot = null
                if (shot is Shot.Here) {
                    val stillShown = pages.any { it is Page.PicturePage && it.bitmap === shot.bitmap }
                    if (!stillShown && !shot.bitmap.isRecycled) shot.bitmap.recycle()
                }
            }
            is Page.Projects -> {
                p.repoIconBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
                p.repoIconBitmaps.clear()
            }
            is Page.PicturePage -> {
                val shared = pages.any { other ->
                    when (other) {
                        is Page.PicturePage -> other !== p && other.bitmap === p.bitmap
                        is Page.ItemPage -> other.pictures.values.any { it is Shot.Here && it.bitmap === p.bitmap }
                        is Page.FilePreviewPage -> (other.cachedShot as? Shot.Here)?.bitmap === p.bitmap
                        else -> false
                    }
                }
                if (!shared && !p.bitmap.isRecycled) p.bitmap.recycle()
            }
            else -> Unit
        }
    }

    private fun setPreviewShot(page: Page.FilePreviewPage, next: Shot) {
        val previous = page.cachedShot
        page.cachedShot = next
        if (previous is Shot.Here && previous !== next && !previous.bitmap.isRecycled) {
            val sameBitmap = next is Shot.Here && next.bitmap === previous.bitmap
            val stillShown = sameBitmap || pages.any { it is Page.PicturePage && it.bitmap === previous.bitmap }
            if (!stillShown) {
                if (view.isDeferring(page)) pendingRecycle += previous.bitmap else previous.bitmap.recycle()
            }
        }
    }

    private fun drainPendingRecycle() {
        if (pendingRecycle.isEmpty() || pages.any { view.isDeferring(it) }) return
        val referenced = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Bitmap, Boolean>())
        for (p in pages) {
            when (p) {
                is Page.PicturePage -> referenced += p.bitmap
                is Page.ItemPage -> p.pictures.values.forEach { if (it is Shot.Here) referenced += it.bitmap }
                is Page.FilePreviewPage -> (p.cachedShot as? Shot.Here)?.let { referenced += it.bitmap }
                is Page.Projects -> referenced += p.repoIconBitmaps.values
                else -> Unit
            }
        }
        pendingRecycle.forEach { bitmap ->
            if (!bitmap.isRecycled && bitmap !in referenced) bitmap.recycle()
        }
        pendingRecycle.clear()
    }

    private fun handleLaunch(intent: Intent) {
        val source = LaunchSource.fromAction(intent.action)
        Log.i(TAG, "launch source=$source")
        target = Target.from(intent)
        openTarget()
        if (intent.getBooleanExtra(CODERS, false)) {
            toRoot()
            open(Page.Coders())
            return
        }
        if (source.startsListening || intent.getBooleanExtra(TALK, false)) pages.first().let { if (it is Page.ChatPage) toRoot().also { _ -> talk(it) } else listenLater = true }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val bezel = event.action == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
        if (!bezel) return super.dispatchGenericMotionEvent(event)
        screen.turned(event)
        return true
    }

    // Moving between pages

    override fun open(page: Page) {
        val keepQueueEditChat = page is Page.Write && (this.page as? Page.ChatPage)?.editingQueueEditId != null
        leave(keepQueueEditChat = keepQueueEditChat, pushingChild = true)
        pages += page
        enter(page)
    }

    override fun back() {
        val current = page
        if (current is Page.StartCoder && current.selectedRepoRootPath != null) {
            current.selectedRepoRootPath = null
            view.post {
                if (!destroyed && this.page === current) view.scrollTo(0, current.repoReturnScroll)
            }
            return redraw()
        }
        if (current is Page.StartCoder && current.pickingAgent) {
            current.pickingAgent = false
            return redraw()
        }
        if (current is Page.StartCoder && current.showingChanges) {
            stopDraftCommit(current, notifyHost = true)
            current.showingChanges = false
            return redraw()
        }
        if (current is Page.StartCoder && current.confirmingForkSync) {
            current.confirmingForkSync = false
            return redraw()
        }
        if (current is Page.StartCoder && current.creatingPr) {
            stopDraftPr(current, notifyHost = true)
            current.creatingPr = false
            current.confirmingCreatePr = false
            view.scrollTo(0, 0)
            return redraw()
        }
        if (current is Page.ChatPage && current.showingGoal) {
            current.showingGoal = false
            current.goalDraft = null
            current.confirmingClearGoal = false
            view.scrollTo(0, 0)
            return redraw()
        }
        if (current is Page.ChatPage && current.showingQueue) {
            if (current.editingQueueEditId != null && !current.savingQueueEdit) {
                cancelQueueEdit(current, redrawNow = false)
            }
            current.showingQueue = false
            current.queueNotice = null
            view.scrollTo(0, 0)
            return redraw()
        }
        if (current is Page.ChatPage && current.showingMcp) {
            current.showingMcp = false
            current.expandedMcpServer = null
            view.scrollTo(0, 0)
            return redraw()
        }
        if (current is Page.ChatPage && current.showingCommands) {
            current.showingCommands = false
            view.scrollTo(0, 0)
            return redraw()
        }
        if (current is Page.ChatPage && current.showingWorkers) {
            current.showingWorkers = false
            current.openingWorkerId = null
            view.scrollTo(0, 0)
            return redraw()
        }
        if (current is Page.ChatPage && current.pickingOptions) {
            current.pickingOptions = false
            current.confirmingCommand = null
            view.scrollTo(0, 0)
            return redraw()
        }
        if (current is Page.SshTargetsPage && current.confirmingManagedUpdate != null) {
            current.confirmingManagedUpdate = null
            return redraw()
        }
        if (current is Page.SshTargetsPage && current.confirmingConnectId != null) {
            current.confirmingConnectId = null
            return redraw()
        }
        if (current is Page.UpdatesPage && (current.confirmingInstallHostId != null || current.confirmingCliUpdate != null)) {
            current.confirmingInstallHostId = null
            current.confirmingCliUpdate = null
            return redraw()
        }
        if (current is Page.LinearIssuePage && (current.pickingLabels || current.pickingAssignee || current.pickingPriority)) {
            current.pickingLabels = false
            current.pickingAssignee = false
            current.pickingPriority = false
            return redraw()
        }
        if (current is Page.Write) {
            val prev = pages.getOrNull(pages.size - 2) as? Page.ChatPage
            if (prev?.editingQueueEditId != null && !prev.savingQueueEdit) {
                cancelQueueEdit(prev, redrawNow = false)
            }
        }
        if (current is Page.Coders && current.confirmingClearActivity) {
            current.confirmingClearActivity = false
            return redraw()
        }
        if (current is Page.SharedBotsPage && current.confirming != null) {
            current.confirming = null
            return redraw()
        }
        if (current is Page.WebhookPage && current.confirmingSample) {
            current.confirmingSample = false
            return redraw()
        }
        if (current is Page.McpServersPage && current.confirmingRestartStale) {
            current.confirmingRestartStale = false
            return redraw()
        }
        if (current is Page.GitHubProjectPage) {
            if (current.pickingIssueType || current.pickingFieldId != null || current.pickingLabels || current.pickingAssignees) {
                current.pickingIssueType = false
                current.pickingFieldId = null
                current.pickingLabels = false
                current.pickingAssignees = false
                return redraw()
            }
            if (current.detailItem != null || current.loadingDetail || current.selectedItemRow != null) {
                current.detailSeq++
                current.loadingDetail = false
                current.detailItem = null
                current.detailTitle = null
                current.selectedItemRow = null
                current.mutatingItem = false
                return redraw()
            }
        }
        if (current is Page.LinearProjectsPage && current.confirmingCreateProject) {
            current.confirmingCreateProject = false
            current.pendingProjectName = null
            current.pendingProjectTeamId = null
            current.pendingProjectWorkspaceId = null
            return redraw()
        }
        if (current is Page.ChatPage && current.confirmingRewindItemId != null) {
            current.clearRewindConfirm()
            return redraw()
        }
        if (pages.size == 1) return finish()
        leave()
        val popped = pages.removeLast()
        enter(page)
        releaseBitmaps(popped)
    }

    override fun refresh() {
        link.open(searchAgain = true)
        enter(page)
    }

    private fun leave(keepQueueEditChat: Boolean = false, pushingChild: Boolean = false) {
        main.removeCallbacks(sendHeard)
        main.removeCallbacks(groupPoll)
        main.removeCallbacks(tickAutoClose)
        voice.stopListening()
        voice.hush()
        if (!externalSpeechPending) onHeard = null
        (page as? Page.ChatPage)?.run {
            if (keepQueueEditChat) {
                chat?.setLiveTextShown(false)
                tell = false
                return@run
            }
            if (editingQueueEditId != null) cancelQueueEdit(this, redrawNow = false)
            chat?.let { c ->
                val willRetain = c.unsent != null || c.progress == Progress.Working || c.hasActiveEditHold
                if (willRetain) c.setLiveTextShown(false)
                hub.leaveChat(c)
            }
            chat = null
            tell = false
            pickingOptions = false
            confirmingCommand = null
            commandNote = null
            clearRewindConfirm()
            pendingRewindNote = null
            lastSeenSessionId = null
            showingWorkers = false
            openingWorkerId = null
            showingMcp = false
            expandedMcpServer = null
            showingCommands = false
            showingQueue = false
            queueNotice = null
            showingGoal = false
            goalDraft = null
            confirmingClearGoal = false
            confirmCloseSession = false
        }
        (page as? Page.PairedServerAskPage)?.confirmingAlways = false
        (page as? Page.AccessRequestPage)?.confirmingAllow = false
        (page as? Page.RestartResumablePage)?.confirmingDismissAll = false
        (page as? Page.WebhookPage)?.confirmingSample = false
        (page as? Page.StartCoder)?.confirmingForkSync = false
        (page as? Page.McpServersPage)?.confirmingRestartStale = false
        (page as? Page.SessionTabsPage)?.confirmCloseTabId = null
        (page as? Page.WorktreeInfoPage)?.confirmRevokeHookTrust = false
        (page as? Page.AccountsPage)?.let {
            it.confirmSelectOrgId = null
            it.confirmGoogleDefault = null
        }
        (page as? Page.LinearProjectsPage)?.let {
            if (!pushingChild) {
                it.confirmingCreateProject = false
                it.pendingProjectName = null
                it.pendingProjectTeamId = null
                it.pendingProjectWorkspaceId = null
            }
        }
        val current = page
        unsubscribePageStreams(current, cancelTerminalWait = !pushingChild)
        if (current is Page.RelayedWorktreesPage && !pushingChild && !current.watchReleased) {
            link.directory?.unwatchRelayedHostRows()
            current.watchReleased = true
        }
        if (current is Page.ToolsPage && current.checking && !pushingChild) {
            current.checkSeq++
            link.directory?.cancelBotToolProblems(current.bot.host, botId = current.bot.id)
            current.checking = false
        }
        if (current is Page.McpServersPage && current.checkingProblems && !pushingChild) {
            link.directory?.cancelMcpServerProblems(current.host, current.problemRequestId)
            current.checkingProblems = false
            current.problemRequestId = null
        }
    }

    private fun toRoot() {
        if (pages.size == 1) return
        leave()
        val poppedPages = ArrayList<Page>()
        while (pages.size > 1) {
            val removed = pages.removeLast()
            if (removed is Page.ChatPage) releaseOrphanedChatPage(removed, leaveChat = true)
            unsubscribePageStreams(removed, cancelTerminalWait = true)
            poppedPages += removed
        }
        val root = pages[0]
        if (root is Page.ChatPage && shouldCancelSurvivingQueueEdit(root.editingQueueEditId, root.savingQueueEdit, poppedPages.any { it is Page.Write })) {
            cancelQueueEdit(root, redrawNow = false)
        }
        enter(page)
        poppedPages.forEach(::releaseBitmaps)
    }

    // The row of bots

    private val index: Int get() = link.bots.indexOfFirst { it.bot.key == (pages.first() as? Page.ChatPage)?.bot?.key }

    private fun critter(): Critter = (pages.first() as? Page.ChatPage)?.let { critterOf(it.bot) } ?: stranger

    /** One for each bot, made anew when its owner dresses it differently. */
    private fun critterOf(bot: Bot): Critter {
        val bots = link.bots.map { it.bot }
        if (bots != dressed) {
            dressed = bots
            looks = Look.of(bots)
        }
        val look = looks[bot.key] ?: Look.WATCH
        return critters[bot.key]?.takeIf { it.look == look } ?: Critter(look).also { critters[bot.key] = it }
    }

    private fun homeOf(bot: Bot) = homes.getOrPut(bot.key) { Page.ChatPage(bot, "Home chat", null) }.also { it.bot = bot }

    /** Stands on a bot that exists: the last one looked at, or the first. Returns whether that changed the page. */
    private fun arrange(): Boolean {
        val bots = link.bots
        val home = pages.first()
        if (home is Page.ChatPage && index >= 0) {
            homeOf(bots[index].bot)
            return false
        }
        val state = bots.find { it.bot.key == link.lastBot } ?: bots.firstOrNull()
        if (state == null && home is Page.Empty) return false
        if (pages.size == 1) {
            leave()
        } else if (home is Page.ChatPage) {
            releaseOrphanedChatPage(home, leaveChat = true)
        }
        pages[0] = state?.let { homeOf(it.bot) } ?: Page.Empty()
        return pages.size == 1
    }

    override fun switchTo(index: Int) {
        val bot = link.bots.getOrNull(index)?.bot ?: return
        val oldRoot = pages.firstOrNull()
        val nextRoot = homeOf(bot)
        leave()
        passing = null
        val poppedPages = ArrayList<Page>()
        while (pages.size > 1) {
            val removed = pages.removeLast()
            if (removed is Page.ChatPage) releaseOrphanedChatPage(removed, leaveChat = true)
            unsubscribePageStreams(removed, cancelTerminalWait = true)
            poppedPages += removed
        }
        if (oldRoot is Page.ChatPage) {
            if (oldRoot !== nextRoot) {
                releaseOrphanedChatPage(oldRoot, leaveChat = true)
            } else if (shouldCancelSurvivingQueueEdit(oldRoot.editingQueueEditId, oldRoot.savingQueueEdit, poppedPages.any { it is Page.Write })) {
                cancelQueueEdit(oldRoot, redrawNow = false)
            }
        }
        pages[0] = nextRoot.apply { scroll = 0 }
        link.lastBot = bot.key
        enter(page)
        poppedPages.forEach(::releaseBitmaps)
    }

    override fun tapSmall() {
        when {
            voice.speaking -> {
                voice.hush()
                redraw()
            }
            page.isDetail -> spoken(page)?.let(::readAloud)
            else -> view.smoothScrollTo(0, 0)
        }
    }

    override fun stroke() = feel(Mood.LOVE, 2_600)

    /** What the page would say aloud. */
    private fun spoken(page: Page): String? = when (page) {
        is Page.ItemPage -> page.detail?.let { detail ->
            val question = detail.question ?: return@let detail.item.title
            val asks = question.asks.joinToString("\n") { ask -> ask.prompt.plain() + ask.options.joinToString(", or ", prefix = " ", postfix = "?") { it.label.plain() } }
            asks.ifBlank { question.context.plain() }.ifBlank { detail.item.title }
        }
        is Page.PairedServerAskPage -> "${page.ask.serverName} wants to message ${page.botName}"
        is Page.ChatPage -> page.chat?.let { chat -> words(chat.prompt) ?: chat.lines.lastOrNull { it.who == page.bot.name }?.text }
        else -> null
    }

    private fun words(prompt: Prompt?): String? = when (prompt) {
        is Prompt.Approve -> "Approval needed. ${prompt.approval.title}"
        is Prompt.WorkerApprove -> "${prompt.approval.workerName} needs approval. ${prompt.approval.title}"
        is Prompt.Question -> prompt.asks.joinToString("\n") { it.prompt }
        is Prompt.InOrca -> prompt.why
        null -> null
    }

    /** What the bubble opens: the one question, or a list of them. */
    override fun showAsks(bot: Bot) {
        val needs = view.needs(bot, link.bots.find { it.bot.key == bot.key }, homeOf(bot))
        val only = needs.singleOrNull()?.open?.invoke()
        if (only != null) {
            if (only is Page.ItemPage) only.tell = true
            if (only is Page.ChatPage) only.tell = true
            return open(only)
        }
        open(Page.Asks(bot.key, homeOf(bot)))
        val first = needs.take(3).joinToString(". ") { it.words.plain().shorten(MAX_GIST) }
        say(if (needs.size == 1) first else "I have ${needs.size} things for you. $first")
    }

    override fun runAutomation(page: Page.AutomationPage) = automation(page, "Started") { directory, onError, onDone ->
        directory.runAutomation(page.bot, page.id, onError, onDone)
    }

    override fun enableAutomation(page: Page.AutomationPage, on: Boolean) = automation(page, if (on) "On again" else "Paused") { directory, onError, onDone ->
        directory.enableAutomation(page.bot, page.id, on, onError, onDone)
    }

    override fun deleteAutomation(page: Page.AutomationPage) {
        if (page.sending) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.sending = directory != null
        page.confirmingDelete = false
        redraw()
        directory?.deleteAutomation(
            page.bot,
            page.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@deleteAutomation
                page.sending = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@deleteAutomation
            page.sending = false
            if (page in pages) cheer()
            directory.loadAutomations(page.bot)
            if (pages.lastOrNull() === page && pages.size > 1) back() else redraw()
        }
    }

    override fun refreshAutomationDetail(page: Page.AutomationPage) {
        if (page.loadingDetail) return
        val directory = link.directory ?: run {
            page.detailProblem = "Not connected to Orca"
            return redraw()
        }
        page.loadingDetail = true
        page.detailProblem = null
        redraw()
        directory.showAutomation(
            page.bot.host,
            page.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@showAutomation
                page.loadingDetail = false
                page.detailProblem = why
                redraw()
            },
        ) { detail ->
            if (destroyed || link.directory !== directory) return@showAutomation
            page.loadingDetail = false
            page.detail = detail
            redraw()
        }
    }

    override fun createAutomation(page: Page.NewAutomationPage) {
        if (page.creating) return
        val prompt = page.prompt?.trim().orEmpty()
        if (prompt.isEmpty()) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val name = page.name?.trim()?.ifEmpty { null } ?: prompt.shorten(32)
        page.confirming = false
        page.problem = null
        page.createdNote = null
        page.creating = true
        redraw()
        directory.createAutomation(
            page.bot.host,
            page.bot,
            name,
            prompt,
            page.rrule,
            System.currentTimeMillis(),
            page.bot.agent ?: "claude",
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createAutomation
                page.creating = false
                page.problem = why
                buzzError()
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            },
        ) { detail ->
            if (destroyed || link.directory !== directory) return@createAutomation
            page.creating = false
            page.prompt = null
            page.name = null
            page.createdNote = "Created ${detail.name}"
            directory.loadAutomations(page.bot)
            cheer()
            if (this.page === page) view.scrollTo(0, 0)
            redraw()
        }
    }

    override fun startSuggestion(page: Page.SuggestionPage) {
        if (page.sending) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.sending = directory != null
        redraw()
        directory?.startSuggestion(
            page.bot,
            page.suggestion.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@startSuggestion
                page.sending = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { ask ->
            if (destroyed || link.directory !== directory) return@startSuggestion
            page.sending = false
            if (page in pages) {
                val words = ask.ifBlank { page.suggestion.ask }.ifBlank { page.suggestion.title }
                val home = homeOf(page.bot)
                home.draft = words
                home.scroll = 0
                cheer()
                toRoot()
            }
        }
    }

    override fun dismissSuggestion(page: Page.SuggestionPage) {
        if (page.sending) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.sending = directory != null
        redraw()
        directory?.dismissSuggestion(
            page.bot,
            page.suggestion.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@dismissSuggestion
                page.sending = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@dismissSuggestion
            page.sending = false
            if (page in pages) cheer()
            if (this.page === page) back() else redraw()
        }
    }

    override fun pauseBot(page: Page.More, bot: Bot, paused: Boolean) {
        if (page.pausing) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.pausing = directory != null
        redraw()
        directory?.setPaused(
            bot,
            paused,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setPaused
                page.pausing = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setPaused
            page.pausing = false
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setAsksBeforeActing(page: Page.More, bot: Bot, asks: Boolean) {
        if (page.savingPermission) return
        val directory = link.directory
        page.confirmingFullAccess = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savingPermission = directory != null
        redraw()
        directory?.setAsksBeforeActing(
            bot,
            asks,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setAsksBeforeActing
                page.savingPermission = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setAsksBeforeActing
            page.savingPermission = false
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun searchChats(page: Page.SearchChatsPage, query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val directory = link.directory
        page.query = trimmed
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.searching = directory != null
        page.results = null
        page.more = 0
        redraw()
        directory?.searchChats(
            page.bot,
            trimmed,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.query != trimmed) return@searchChats
                page.searching = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { found, more ->
            if (destroyed || link.directory !== directory || page.query != trimmed) return@searchChats
            page.searching = false
            page.results = found
            page.more = more
            redraw()
        }
    }

    override fun revealAgentSession(page: Page.SearchChatsPage, sessionId: String) {
        if (page.revealingSessionId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.revealingSessionId = sessionId
        page.problem = null
        redraw()
        directory.revealAgentSession(
            host = page.bot.host,
            sessionId = sessionId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@revealAgentSession
                page.revealingSessionId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@revealAgentSession
            page.revealingSessionId = null
            if (res.ok) {
                if (page in pages) cheer()
            } else {
                page.problem = res.refusal ?: "Couldn't reveal session"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    private fun loadMemoryHistory(page: Page.MemoryPage, directory: BotDirectory) {
        directory.loadMemoryHistory(
            page.bot,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadMemoryHistory
                page.problem = why
                redraw()
            },
        ) { rows ->
            if (destroyed || link.directory !== directory) return@loadMemoryHistory
            page.rows = rows
            redraw()
        }
    }

    override fun rememberFact(page: Page.MemoryPage, text: String) {
        if (page.saving) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savedNote = null
        page.saving = directory != null
        redraw()
        directory?.rememberFact(
            page.bot,
            text,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@rememberFact
                page.saving = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { already ->
            if (destroyed || link.directory !== directory) return@rememberFact
            page.saving = false
            page.draft = null
            page.savedNote = if (already) "Already in memory" else "Saved to memory"
            if (page in pages) cheer()
            redraw()
            if (page in pages) {
                loadMemoryFacts(page, directory)
                loadMemoryHistory(page, directory)
            }
        }
    }

    override fun forgetMemoryFact(page: Page.MemoryPage, fact: String) {
        if (page.forgetting != null) return
        val directory = link.directory
        page.confirmingForget = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savedNote = null
        page.forgetting = if (directory != null) fact else null
        redraw()
        directory?.forgetMemoryFact(
            page.bot,
            fact,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@forgetMemoryFact
                page.forgetting = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@forgetMemoryFact
            page.forgetting = null
            page.facts = page.facts?.filterNot { it.text == fact }
            page.savedNote = "Forgotten"
            if (page in pages) cheer()
            redraw()
            if (page in pages) {
                loadMemoryFacts(page, directory)
                loadMemoryHistory(page, directory)
            }
        }
    }

    override fun rewordMemoryFact(page: Page.MemoryPage, oldFact: String, newText: String) {
        if (page.rewording != null) return
        val directory = link.directory
        page.confirmingForget = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savedNote = null
        page.rewording = if (directory != null) oldFact else null
        redraw()
        directory?.rememberFact(
            page.bot,
            newText,
            replacing = oldFact,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@rememberFact
                page.rewording = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@rememberFact
            page.rewording = null
            page.savedNote = "Memory updated"
            if (page in pages) cheer()
            redraw()
            if (page in pages) {
                loadMemoryFacts(page, directory)
                loadMemoryHistory(page, directory)
            }
        }
    }

    private fun loadMemoryFacts(page: Page.MemoryPage, directory: BotDirectory) {
        directory.loadMemoryFacts(
            page.bot,
            onError = {
                if (destroyed || link.directory !== directory) return@loadMemoryFacts
                if (page.facts == null) page.facts = emptyList()
                redraw()
            },
        ) { facts ->
            if (destroyed || link.directory !== directory) return@loadMemoryFacts
            page.facts = facts
            redraw()
        }
    }

    private fun loadMemoryTopics(page: Page.MemoryPage, directory: BotDirectory) {
        directory.loadMemoryTopics(
            page.bot,
            onError = {
                if (destroyed || link.directory !== directory) return@loadMemoryTopics
                if (page.topics == null) page.topics = emptyList()
                redraw()
            },
        ) { topics ->
            if (destroyed || link.directory !== directory) return@loadMemoryTopics
            page.topics = topics
            redraw()
        }
    }

    private fun loadBotNote(page: Page.BotNotePage, directory: BotDirectory) {
        page.problem = null
        page.missing = false
        directory.loadBotNote(
            page.bot,
            page.relativePath,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadBotNote
                page.problem = why
                redraw()
            },
        ) { text ->
            if (destroyed || link.directory !== directory) return@loadBotNote
            page.content = text
            page.missing = text == null
            redraw()
        }
    }

    override fun undoMemoryChange(page: Page.MemoryPage, changeId: String) {
        if (page.undoing != null) return
        val directory = link.directory
        page.confirmingUndo = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savedNote = null
        page.undoing = if (directory != null) changeId else null
        redraw()
        directory?.undoMemoryChange(
            page.bot,
            changeId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@undoMemoryChange
                page.undoing = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { undone ->
            if (destroyed || link.directory !== directory) return@undoMemoryChange
            page.undoing = null
            page.savedNote = if (undone) "Change undone" else "Already undone"
            if (page in pages) cheer()
            redraw()
            if (page in pages) loadMemoryHistory(page, directory)
        }
    }

    private fun loadTidyUp(page: Page.MemoryPage, directory: BotDirectory) {
        directory.loadTidyUp(page.bot, onError = {}) { status ->
            if (destroyed || link.directory !== directory) return@loadTidyUp
            page.tidyUp = status
            redraw()
        }
    }

    override fun tidyUpNow(page: Page.MemoryPage) {
        if (page.tidying) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savedNote = null
        page.tidying = directory != null
        redraw()
        directory?.tidyUpNow(
            page.bot,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@tidyUpNow
                page.tidying = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@tidyUpNow
            page.tidying = false
            page.savedNote = "Tidy-up started"
            if (page in pages) cheer()
            redraw()
            if (page in pages) loadTidyUp(page, directory)
        }
    }

    override fun undoTidyUp(page: Page.MemoryPage, rowId: String) {
        if (page.tidying) return
        val directory = link.directory
        page.confirmingUndoTidy = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savedNote = null
        page.tidying = directory != null
        redraw()
        directory?.undoTidyUp(
            page.bot,
            rowId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@undoTidyUp
                page.tidying = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { undone, updated ->
            if (destroyed || link.directory !== directory) return@undoTidyUp
            page.tidying = false
            if (updated != null) page.tidyUp = updated
            page.savedNote = if (undone) "Tidy-up undone" else "Already undone"
            if (page in pages) cheer()
            redraw()
            if (page in pages) loadMemoryHistory(page, directory)
        }
    }

    private fun loadBotTools(page: Page.ToolsPage, directory: BotDirectory) {
        directory.loadBotTools(
            page.bot,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadBotTools
                page.problem = why
                redraw()
            },
        ) { view ->
            if (destroyed || link.directory !== directory) return@loadBotTools
            page.tools = view
            redraw()
            if (view.own.isNotEmpty() && page.problems == null && !page.checking && page in pages) {
                checkBotTools(page)
            }
        }
    }

    override fun refreshSkills(page: Page.SkillsPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.loading = true
        page.problem = null
        redraw()
        val wsId = page.bot.folderWorkspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (it.startsWith("folder:")) it else "folder:$it"
        }
        directory.discoverSkills(
            page.bot.host,
            wsId,
            true,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@discoverSkills
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { found ->
            if (destroyed || link.directory !== directory) return@discoverSkills
            page.loading = false
            page.skills = found
            redraw()
        }
    }

    override fun checkBotTools(page: Page.ToolsPage) {
        if (page.checking) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.checkSeq
        page.problem = null
        page.checking = true
        redraw()
        directory.loadBotToolProblems(
            page.bot,
            onError = { why ->
                if (destroyed || link.directory !== directory || !page.checking || page.checkSeq != seq) return@loadBotToolProblems
                page.checking = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { found ->
            if (destroyed || link.directory !== directory || !page.checking || page.checkSeq != seq) return@loadBotToolProblems
            page.checking = false
            page.problems = found
            redraw()
        }
    }

    override fun selectBotTool(page: Page.ToolsPage, name: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        if (page.selectedToolName == cleanName) {
            page.toolDetailSeq++
            page.selectedToolName = null
            page.selectedToolDetails = null
            page.selectedToolSignIn = null
            page.loadingToolDetails = false
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.toolDetailSeq
        page.selectedToolName = cleanName
        page.selectedToolDetails = null
        page.selectedToolSignIn = null
        page.loadingToolDetails = true
        page.problem = null
        redraw()
        directory.loadBotToolDetails(
            page.bot.host,
            cleanName,
            botId = page.bot.id,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.toolDetailSeq != seq || page.selectedToolName != cleanName) return@loadBotToolDetails
                page.loadingToolDetails = false
                page.problem = why
                redraw()
            },
        ) { details ->
            if (destroyed || link.directory !== directory || page.toolDetailSeq != seq || page.selectedToolName != cleanName) return@loadBotToolDetails
            page.loadingToolDetails = false
            page.selectedToolDetails = details
            redraw()
        }
        directory.loadBotToolSignInStatus(
            page.bot.host,
            cleanName,
            botId = page.bot.id,
            onError = {},
        ) { status ->
            if (destroyed || link.directory !== directory || page.toolDetailSeq != seq || page.selectedToolName != cleanName) return@loadBotToolSignInStatus
            page.selectedToolSignIn = status
            redraw()
        }
    }

    override fun cancelBotToolCheck(page: Page.ToolsPage) {
        if (!page.checking) return
        page.checkSeq++
        page.checking = false
        link.directory?.cancelBotToolProblems(page.bot.host, botId = page.bot.id)
        redraw()
    }

    override fun toggleShowAllBotChats(page: Page.More) {
        val seq = ++page.chatsSeq
        page.showingAllChats = !page.showingAllChats
        if (!page.showingAllChats) return redraw()
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val bot = link.bots.find { it.bot.key == page.key }?.bot ?: run {
            page.problem = "Bot unavailable"
            return redraw()
        }
        page.problem = null
        redraw()
        directory.loadBotChats(
            bot.host,
            botId = bot.id,
            all = true,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || page.chatsSeq != seq || !page.showingAllChats) return@loadBotChats
                page.problem = why
                redraw()
            },
        ) { chats ->
            if (destroyed || link.directory !== directory || page !in pages || page.chatsSeq != seq || !page.showingAllChats) return@loadBotChats
            page.allChats = chats
            redraw()
        }
    }

    override fun loadGroupTurnRows(page: Page.GroupChatPage, operationId: String) {
        val cleanOpId = operationId.trim()
        if (cleanOpId.isEmpty()) return
        if (page.expandedTurnOpId == cleanOpId) {
            page.expandedTurnOpId = null
            page.expandedTurnRows = null
            page.loadingTurnRows = false
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val requestedThread = page.threadId
        page.expandedTurnOpId = cleanOpId
        page.expandedTurnRows = null
        page.loadingTurnRows = true
        page.problem = null
        redraw()
        directory.loadBotGroupTurnRows(
            page.host,
            page.group.id,
            cleanOpId,
            threadId = requestedThread,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.expandedTurnOpId != cleanOpId || page.threadId != requestedThread) return@loadBotGroupTurnRows
                page.loadingTurnRows = false
                page.problem = why
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory || page.expandedTurnOpId != cleanOpId || page.threadId != requestedThread) return@loadBotGroupTurnRows
            page.loadingTurnRows = false
            page.expandedTurnRows = result.items
            redraw()
        }
    }

    override fun reorderBotGroup(page: Page.GroupsPage, groupId: String, newOrder: Int) {
        if (page.reorderingGroupId != null || newOrder < 0) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val sorted = page.groups.orEmpty()
            .sortedWith(compareBy<BotGroup>({ it.sidebarOrder?.toLong() ?: Long.MIN_VALUE }, { -it.createdAt }))
            .toMutableList()
        val currentIndex = sorted.indexOfFirst { it.id == groupId }
        val updates: List<Pair<String, Int>> = if (currentIndex >= 0 && sorted.size > 1) {
            val targetIndex = newOrder.coerceIn(0, sorted.lastIndex)
            if (targetIndex == currentIndex) return
            val tmp = sorted[currentIndex]
            sorted[currentIndex] = sorted[targetIndex]
            sorted[targetIndex] = tmp
            sorted.mapIndexedNotNull { index, group ->
                if (group.sidebarOrder != index) group.id to index else null
            }.ifEmpty { listOf(groupId to targetIndex) }
        } else {
            listOf(groupId to newOrder)
        }
        page.reorderingGroupId = groupId
        page.problem = null
        redraw()
        fun refreshGroups() {
            directory.loadGroups(page.host, onError = {}) { groups ->
                if (destroyed || link.directory !== directory) return@loadGroups
                page.groups = groups
                redraw()
            }
        }
        fun sendNext(idx: Int) {
            if (idx >= updates.size) {
                page.reorderingGroupId = null
                if (page in pages) cheer()
                refreshGroups()
                return redraw()
            }
            val (id, order) = updates[idx]
            directory.reorderBotGroup(
                page.host,
                id,
                order,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@reorderBotGroup
                    page.reorderingGroupId = null
                    page.problem = why
                    if (page in pages) buzzError()
                    if (idx > 0) refreshGroups()
                    redraw()
                },
            ) { ok ->
                if (destroyed || link.directory !== directory) return@reorderBotGroup
                if (ok) {
                    sendNext(idx + 1)
                } else {
                    page.reorderingGroupId = null
                    page.problem = "Couldn't reorder group"
                    if (page in pages) buzzError()
                    if (idx > 0) refreshGroups()
                    redraw()
                }
            }
        }
        sendNext(0)
    }

    override fun setBotHostMcp(page: Page.ToolsPage, enabled: Boolean) {
        if (page.togglingHostMcp) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.togglingHostMcp = directory != null
        redraw()
        directory?.setBotHostMcpServers(
            page.bot,
            enabled,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setBotHostMcpServers
                page.togglingHostMcp = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setBotHostMcpServers
            page.togglingHostMcp = false
            page.tools = page.tools?.copy(hostMcpServers = enabled)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun refreshGroup(page: Page.GroupChatPage) {
        val directory = link.directory ?: return
        val requestedThread = page.threadId
        page.problem = null
        main.removeCallbacks(groupPoll)
        directory.readGroup(
            page.host,
            page.group.id,
            requestedThread,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.threadId != requestedThread) return@readGroup
                page.problem = why
                redraw()
            },
        ) { transcript ->
            if (destroyed || link.directory !== directory || page.threadId != requestedThread) return@readGroup
            transcript.group?.let { page.group = it }
            page.transcript = transcript
            if (this.page === page && hub.screen === this && transcript.anyWorking) {
                main.postDelayed(groupPoll, GROUP_POLL_MS)
            }
            redraw()
        }
    }

    override fun sendGroupMessage(page: Page.GroupChatPage, text: String) {
        if (page.sending) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.sending = directory != null
        redraw()
        directory?.sendGroup(
            page.host,
            page.group.id,
            page.group.revision,
            text,
            page.threadId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@sendGroup
                page.sending = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@sendGroup
            page.sending = false
            page.draft = null
            if (page in pages) cheer()
            redraw()
            if (page in pages) refreshGroup(page)
        }
    }

    override fun stopGroup(page: Page.GroupChatPage) {
        if (page.stopping) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.stopping = directory != null
        redraw()
        directory?.stopGroup(
            page.host,
            page.group.id,
            page.threadId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@stopGroup
                page.stopping = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@stopGroup
            page.stopping = false
            redraw()
            if (page in pages) refreshGroup(page)
        }
    }

    override fun selectGroupThread(page: Page.GroupChatPage, threadId: String?) {
        if (page.threadId == threadId) return
        page.threadId = threadId
        page.transcript = null
        page.draft = null
        page.problem = null
        page.expandedTurnOpId = null
        page.expandedTurnRows = null
        page.loadingTurnRows = false
        redraw()
        refreshGroup(page)
    }

    override fun newGroupThread(page: Page.GroupChatPage) {
        if (page.creatingThread) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.creatingThread = directory != null
        redraw()
        directory?.newGroupThread(
            page.host,
            page.group.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@newGroupThread
                page.creatingThread = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated, threadId ->
            if (destroyed || link.directory !== directory) return@newGroupThread
            page.creatingThread = false
            updated?.let { page.group = it }
            page.threadId = threadId
            page.transcript = null
            page.draft = null
            if (page in pages) cheer()
            redraw()
            if (page in pages) refreshGroup(page)
        }
    }

    override fun renameGroupThread(page: Page.GroupChatPage, title: String) {
        if (page.renamingThread) return
        val threadId = page.threadId ?: return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.renamingThread = directory != null
        redraw()
        directory?.renameGroupThread(
            page.host,
            page.group.id,
            threadId,
            title,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@renameGroupThread
                page.renamingThread = false
                if (page.threadId != threadId) return@renameGroupThread redraw()
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory) return@renameGroupThread
            page.renamingThread = false
            if (page.threadId != threadId) return@renameGroupThread redraw()
            updated?.let { page.group = it }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setGroupReplyMode(page: Page.GroupChatPage, mentionsOnly: Boolean) {
        if (page.updatingRoom) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.updatingRoom = directory != null
        redraw()
        directory?.setGroupReplyMode(
            page.host,
            page.group.id,
            page.group.revision,
            mentionsOnly,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setGroupReplyMode
                page.updatingRoom = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory) return@setGroupReplyMode
            page.updatingRoom = false
            updated?.let { next ->
                page.group = next
                pages.filterIsInstance<Page.GroupsPage>()
                    .filter { it.host.id == page.host.id }
                    .forEach { listPage ->
                        listPage.groups = listPage.groups?.map { g -> if (g.id == next.id) next else g }
                    }
            }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun deleteGroup(page: Page.GroupChatPage) {
        if (page.deletingRoom) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.deletingRoom = directory != null
        page.confirmingDelete = false
        redraw()
        directory?.deleteGroup(
            page.host,
            page.group.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@deleteGroup
                page.deletingRoom = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@deleteGroup
            page.deletingRoom = false
            pages.filterIsInstance<Page.GroupsPage>()
                .filter { it.host.id == page.host.id }
                .forEach { listPage ->
                    listPage.groups = listPage.groups?.filterNot { it.id == page.group.id }
                }
            if (page in pages) cheer()
            if (pages.lastOrNull() === page && pages.size > 1) back() else redraw()
        }
    }

    override fun refreshVault(page: Page.VaultPage) {
        val directory = link.directory ?: return
        page.problem = null
        val primaryHost = directory.host(null) ?: Host(null, "")
        directory.loadVaultSessions(
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadVaultSessions
                page.problem = why
                redraw()
            },
        ) { sessions ->
            if (destroyed || link.directory !== directory) return@loadVaultSessions
            page.sessions = sessions
            redraw()
            directory.resolveVaultSessionTitles(primaryHost, sessions, onError = {}) { resolved ->
                if (!destroyed && link.directory === directory && resolved.isNotEmpty()) {
                    page.resolvedTitles = page.resolvedTitles + resolved.associate { "${it.agent.trim().lowercase(Locale.ROOT)}:${it.sessionId.trim()}" to it.title }
                    redraw()
                }
            }
        }
    }

    override fun searchVault(page: Page.VaultPage, query: String?) {
        val cleaned = query?.trim()?.ifEmpty { null }
        page.query = cleaned
        page.searchNotice = null
        page.problem = null
        if (cleaned == null) {
            page.searching = false
            page.results = null
            redraw()
            return
        }
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            redraw()
            return
        }
        page.searching = true
        page.results = null
        redraw()
        directory.searchVaultSessions(
            cleaned,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || page.query != cleaned) return@searchVaultSessions
                page.searching = false
                page.problem = why
                redraw()
            },
        ) { found ->
            if (destroyed || link.directory !== directory || page !in pages || page.query != cleaned) return@searchVaultSessions
            page.searching = false
            page.results = found.sessions
            page.searchNotice = found.unavailable
            redraw()
            val primaryHost = directory.host(null) ?: Host(null, "")
            directory.resolveVaultSessionTitles(primaryHost, found.sessions, onError = {}) { resolved ->
                if (!destroyed && link.directory === directory && page in pages && resolved.isNotEmpty()) {
                    page.resolvedTitles = page.resolvedTitles + resolved.associate { "${it.agent.trim().lowercase(Locale.ROOT)}:${it.sessionId.trim()}" to it.title }
                    redraw()
                }
            }
        }
    }

    override fun refreshVaultSearchStatus(page: Page.VaultPage) {
        loadVaultSearchStatus(page, userInitiated = true)
    }

    private fun loadVaultSearchStatus(page: Page.VaultPage, userInitiated: Boolean) {
        val directory = link.directory
        if (directory == null) {
            if (userInitiated) {
                page.searchStatusError = "Not connected to Orca"
                redraw()
            }
            return
        }
        if (userInitiated) {
            page.searchStatusError = null
            redraw()
        }
        directory.loadVaultSearchStatus(
            directory.host(null) ?: Host(null, ""),
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadVaultSearchStatus
                if (userInitiated) {
                    page.searchStatusError = why
                    redraw()
                }
            },
        ) { status ->
            if (destroyed || link.directory !== directory) return@loadVaultSearchStatus
            page.searchStatus = status
            page.searchStatusError = null
            redraw()
        }
    }

    override fun prepareVaultHandoff(page: Page.VaultSessionPage) {
        if (page.loadingHandoff) return
        val directory = link.directory ?: run {
            page.handoffError = "Not connected to Orca"
            return redraw()
        }
        page.loadingHandoff = true
        page.handoffError = null
        redraw()
        val previewMessages = page.session.preview.map { msg ->
            org.json.JSONObject().put("role", msg.role).put("text", msg.text)
        }
        directory.prepareVaultHandoffPrompt(
            host = page.session.host,
            session = page.session,
            previewMessages = previewMessages,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@prepareVaultHandoffPrompt
                page.loadingHandoff = false
                page.handoffError = why
                redraw()
            },
        ) { prompts ->
            if (destroyed || link.directory !== directory) return@prepareVaultHandoffPrompt
            page.loadingHandoff = false
            page.handoffPrompts = prompts
            redraw()
        }
    }

    override fun refreshSharedBots(page: Page.SharedBotsPage) = loadSharedBots(page, force = false)

    private fun loadSharedBots(page: Page.SharedBotsPage, force: Boolean = false) {
        if (page.loading && !force) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.loadSharedBots(
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadSharedBots
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { list ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadSharedBots
            page.loading = false
            page.list = list
            redraw()
        }
    }

    override fun answerSharedBot(page: Page.SharedBotsPage, shareId: String, accept: Boolean) {
        if (page.answeringId != null) return
        val directory = link.directory ?: run {
            page.confirming = null
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.answeringId = shareId
        page.problem = null
        page.notice = null
        redraw()
        directory.answerSharedBot(
            shareId = shareId,
            accept = accept,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@answerSharedBot
                page.answeringId = null
                page.confirming = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { answered ->
            if (destroyed || link.directory !== directory) return@answerSharedBot
            page.answeringId = null
            page.confirming = null
            page.list = page.list?.let { current ->
                current.copy(requests = current.requests.filterNot { it.shareId == shareId })
            }
            page.notice = if (answered) {
                if (accept) "Accepted" else "Declined"
            } else {
                "Already handled"
            }
            if (page in pages) cheer()
            redraw()
            if (page in pages) loadSharedBots(page, force = true)
        }
    }

    override fun refreshRelayedWorktrees(page: Page.RelayedWorktreesPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.loadRelayedHostWorktrees(
            hostId = page.hostId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRelayedHostWorktrees
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRelayedHostWorktrees
            page.loading = false
            page.result = result
            redraw()
        }
    }

    override fun refreshSessionTabs(page: Page.SessionTabsPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        reloadSessionTabSnapshot(page, directory)
    }

    private fun reloadSessionTabSnapshot(page: Page.SessionTabsPage, directory: BotDirectory) {
        page.loading = true
        page.problem = null
        redraw()
        directory.loadSessionTabSnapshot(
            host = page.project.host.id.orEmpty(),
            worktree = page.project.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadSessionTabSnapshot
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { snapshot ->
            if (destroyed || link.directory !== directory) return@loadSessionTabSnapshot
            page.loading = false
            page.snapshot = snapshot
            page.tabs = snapshot.tabs
            redraw()
        }
    }

    override fun activateSessionTab(page: Page.SessionTabsPage, tabId: String) {
        if (page.activatingTabId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.activatingTabId = tabId
        page.problem = null
        redraw()
        directory.activateSessionTab(
            host = page.project.host,
            worktreeId = page.project.id,
            tabId = tabId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@activateSessionTab
                page.activatingTabId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { _ ->
            if (destroyed || link.directory !== directory) return@activateSessionTab
            page.activatingTabId = null
            if (page in pages) {
                cheer()
                refreshSessionTabs(page)
            }
            redraw()
        }
    }

    override fun reopenClosedSessionTab(page: Page.SessionTabsPage) {
        if (page.reopeningClosed) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.reopeningClosed = true
        page.problem = null
        redraw()
        directory.reopenClosedSessionTab(
            host = page.project.host,
            worktreeId = page.project.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@reopenClosedSessionTab
                page.reopeningClosed = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@reopenClosedSessionTab
            page.reopeningClosed = false
            when {
                res.reopened -> if (page in pages) {
                    cheer()
                    refreshSessionTabs(page)
                }
                res.clientReopen -> {
                    page.problem = "Reopen browser tab in Orca"
                    if (page in pages) buzzError()
                }
                else -> {
                    page.problem = "No closed tab to reopen"
                    if (page in pages) buzzError()
                }
            }
            redraw()
        }
    }

    override fun refreshMarkdownTab(page: Page.MarkdownTabPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.loading = true
        page.problem = null
        redraw()
        directory.readMarkdownTab(
            project = page.project,
            tabId = page.tabId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@readMarkdownTab
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { doc ->
            if (destroyed || link.directory !== directory) return@readMarkdownTab
            page.loading = false
            page.doc = doc
            redraw()
        }
    }

    override fun refreshWebhooks(page: Page.WebhooksPage) {
        val directory = link.directory ?: return
        page.problem = null
        directory.loadWebhooks(
            page.bot,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadWebhooks
                page.problem = why
                redraw()
            },
        ) { hooks ->
            if (destroyed || link.directory !== directory || page !in pages) return@loadWebhooks
            page.hooks = hooks
            redraw()
        }
    }

    override fun refreshWebhookCalls(page: Page.WebhookPage) {
        val directory = link.directory ?: return
        page.problem = null
        directory.loadWebhookCalls(
            page.bot,
            page.hook.hookId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadWebhookCalls
                page.problem = why
                redraw()
            },
        ) { calls ->
            if (destroyed || link.directory !== directory || page !in pages) return@loadWebhookCalls
            page.calls = calls
            redraw()
        }
    }

    override fun refreshWebhookCard(page: Page.WebhookPage) {
        if (page.refreshingCard) return
        val directory = link.directory ?: run {
            page.cardProblem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.cardSeq
        page.refreshingCard = true
        page.cardProblem = null
        redraw()
        directory.loadWebhookCard(
            page.bot.host,
            page.hook.hookId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.cardSeq) return@loadWebhookCard
                page.refreshingCard = false
                page.cardProblem = why
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory || seq != page.cardSeq) return@loadWebhookCard
            page.refreshingCard = false
            if (updated != null) {
                page.hook = updated
                pages.filterIsInstance<Page.WebhooksPage>()
                    .filter { it.bot.key == page.bot.key }
                    .forEach { listPage ->
                        listPage.hooks = listPage.hooks?.map { h ->
                            if (h.hookId == updated.hookId) updated else h
                        }
                    }
            } else {
                page.cardProblem = "Card unavailable"
            }
            redraw()
        }
    }

    override fun sendWebhookSample(page: Page.WebhookPage) {
        if (page.sendingSample) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val operationId = UUID.randomUUID().toString()
        page.confirmingSample = false
        page.sendingSample = true
        page.problem = null
        page.sampleCallId = null
        redraw()
        directory.sendWebhookSample(
            page.bot.host,
            page.hook.hookId,
            operationId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@sendWebhookSample
                page.sendingSample = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory) return@sendWebhookSample
            page.sendingSample = false
            page.sampleCallId = result?.callId
            if (page in pages) {
                cheer()
                refreshWebhookCalls(page)
            }
            redraw()
        }
    }

    override fun refreshAgents(page: Page.AgentsPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.loadAgentConversations(
            page.host,
            worktreeId = page.worktreeId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadAgentConversations
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadAgentConversations
            page.loading = false
            page.result = result
            redraw()
        }
    }

    override fun refreshAgentConversation(page: Page.AgentConversationPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.showAgentConversation(page.host, page.id, onError = {}) { show ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq || show == null) return@showAgentConversation
            page.show = show
            redraw()
        }
        directory.readAgentConversation(
            page.host,
            page.id,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@readAgentConversation
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { transcript ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@readAgentConversation
            page.loading = false
            if (transcript != null) page.transcript = transcript else page.problem = "Conversation unavailable"
            redraw()
        }
    }

    override fun refreshWorktrees(page: Page.WorktreeListPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.listWorktrees(
            page.host,
            repoId = page.repoId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listWorktrees
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listWorktrees
            page.loading = false
            page.result = result
            redraw()
        }
    }

    override fun refreshWorktreeInfo(page: Page.WorktreeInfoPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.loadingRepoHooks = false
        page.problem = null
        redraw()
        directory.loadRepos {
            if (!destroyed && link.directory === directory && page in pages) redraw()
        }
        var requestedRepoId: String? = null
        val linkedNumber = page.project.linkedPr?.number ?: page.project.linkedIssue
        val linkedType = when {
            page.project.linkedPr != null -> "pr"
            page.project.linkedIssue != null -> "issue"
            else -> null
        }
        fun loadRepoMetadata(repoId: String) {
            if (repoId == requestedRepoId) return
            requestedRepoId = repoId
            loadWorktreeRepoHooks(page, directory, repoId)
            directory.loadRetiredWorktreeNames(page.project.host, repoId, onError = {}) { retired ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRetiredWorktreeNames
                page.retired = retired
                redraw()
            }
            directory.loadGitHubRepoSlug(page.project.host, repoId, onError = {}) { slug ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubRepoSlug
                page.repoSlug = slug
                redraw()
            }
            directory.loadGitHubIssueSource(page.project.host, repoId, onError = {}) { source ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubIssueSource
                page.issueSource = source
                redraw()
            }
            directory.loadRepoBaseRefDefault(page.project.host, repoId, onError = {}) { ref ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRepoBaseRefDefault
                page.baseRefDefault = ref
                redraw()
            }
            directory.loadRepoSparsePresets(page.project.host, repoId, onError = {}) { presets ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRepoSparsePresets
                page.sparsePresets = presets
                redraw()
            }
            if (linkedNumber != null && linkedNumber > 0) {
                directory.loadGitHubWorkItem(page.project.host, repoId, linkedNumber, type = linkedType, onError = {}) { item ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubWorkItem
                    page.linkedWorkItem = item
                    redraw()
                }
            }
        }
        page.project.repoId?.let(::loadRepoMetadata)
        directory.showWorktree(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@showWorktree
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { detail ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@showWorktree
            page.loading = false
            if (detail != null) {
                page.detail = detail
                loadRepoMetadata(detail.worktree.repoId)
                val fallbackLink = (detail.worktree.linkedLinearIdentifier ?: page.project.linkedLinear)
                    ?.trim()
                    ?.ifEmpty { null }
                    ?.let { LinearCurrentIssueLink(identifier = it) }
                val worktreePath = detail.worktree.path
                if (worktreePath != null) {
                    directory.resolveCurrentLinearIssue(
                        page.project.host,
                        cwd = worktreePath,
                        onError = {
                            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@resolveCurrentLinearIssue
                            page.linkedLinear = fallbackLink
                            redraw()
                        },
                    ) { linearLink ->
                        if (destroyed || link.directory !== directory || seq != page.loadSeq) return@resolveCurrentLinearIssue
                        page.linkedLinear = linearLink ?: fallbackLink
                        redraw()
                    }
                } else {
                    page.linkedLinear = fallbackLink
                }
            }
            redraw()
        }
    }

    override fun refreshLinearViews(page: Page.LinearViewsPage, model: String, force: Boolean) {
        if (page.loading && !force && page.model == model) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        if (page.model != model) page.result = null
        page.model = model
        page.loading = true
        page.problem = null
        redraw()
        directory.listLinearCustomViews(
            page.host,
            model = model,
            workspaceId = page.workspaceId,
            force = force,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq || page.model != model) return@listLinearCustomViews
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq || page.model != model) return@listLinearCustomViews
            page.loading = false
            page.result = result
            redraw()
        }
    }

    override fun refreshLinearCustomView(page: Page.LinearCustomViewPage, force: Boolean) {
        if (page.loading && !force) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val wsId = page.view.workspaceId?.trim()?.takeIf(::isConcreteLinearWorkspaceId)
            ?: page.fallbackWorkspaceId?.trim()?.takeIf(::isConcreteLinearWorkspaceId)
            ?: run {
                page.problem = "Linear workspace unavailable"
                return redraw()
            }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        page.hasMore = false
        redraw()
        directory.getLinearCustomView(page.host, page.view.id, page.view.model, wsId, force = force, onError = {}) { detail ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq || detail == null) return@getLinearCustomView
            page.detail = detail
            redraw()
        }
        when (page.view.model) {
            "issue" -> directory.listLinearCustomViewIssues(
                page.host,
                page.view.id,
                wsId,
                force = force,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listLinearCustomViewIssues
                    page.loading = false
                    page.problem = why
                    redraw()
                },
            ) { items, hasMore ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listLinearCustomViewIssues
                page.loading = false
                page.issues = items
                page.hasMore = hasMore
                redraw()
            }
            "project" -> directory.listLinearCustomViewProjects(
                page.host,
                page.view.id,
                wsId,
                force = force,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listLinearCustomViewProjects
                    page.loading = false
                    page.problem = why
                    redraw()
                },
            ) { items, hasMore ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listLinearCustomViewProjects
                page.loading = false
                page.projects = items
                page.hasMore = hasMore
                redraw()
            }
            else -> {
                page.loading = false
                page.problem = "Unsupported view model: ${page.view.model}"
                redraw()
            }
        }
    }

    override fun refreshGitHubWorkItemPreview(page: Page.GitHubWorkItemPreviewPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.loadGitHubWorkItemByOwnerRepo(
            host = page.host,
            repoId = page.repoId,
            owner = page.owner,
            ownerRepo = page.ownerRepo,
            number = page.number,
            type = page.type,
            hostName = page.hostName,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubWorkItemByOwnerRepo
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { item ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubWorkItemByOwnerRepo
            page.loading = false
            if (item != null) page.item = item else page.problem = "Work item unavailable"
            redraw()
        }
    }

    override fun openGitHubWorkItemPreview(
        host: Host,
        repoId: String,
        owner: String,
        ownerRepo: String,
        number: Int,
        type: String,
        hostName: String?,
    ) {
        open(
            Page.GitHubWorkItemPreviewPage(
                host = host,
                repoId = repoId,
                owner = owner,
                ownerRepo = ownerRepo,
                number = number,
                type = type,
                hostName = hostName,
            ),
        )
    }

    private fun refreshSlackMirrorLink(page: Page.ChatPage) {
        if (page.isHome || Coder.isCoder(page.bot.id)) return
        val directory = link.directory ?: return
        val chat = page.chat ?: return
        val sessionId = chat.sessionId?.trim()?.ifEmpty { null } ?: return
        val botId = chat.bot.id
        val preferredWorkspaceId = chat.bot.folderWorkspaceId?.trim()?.removePrefix("folder:")?.ifEmpty { null }
        directory.loadFolderWorkspaces(chat.bot.host, onError = {}) { workspaces ->
            if (destroyed || link.directory !== directory || page.chat !== chat || chat.sessionId != sessionId) return@loadFolderWorkspaces
            val eligible = workspaces.asSequence()
                .flatMap { ws ->
                    ws.externalConversations.asSequence()
                        .filter { it.isSlackMirrorEligible && it.botId == botId && it.sessionId == sessionId }
                        .map { ws.id.removePrefix("folder:") to it }
                }
                .toList()
            val match = (if (preferredWorkspaceId != null) {
                eligible.firstOrNull { it.first == preferredWorkspaceId }?.second
            } else {
                null
            }) ?: eligible.firstOrNull()?.second
            if (match == null) {
                page.slackMirrorOn = null
                page.slackMirrorBlocked = null
                page.failedSlackPosts = emptyList()
            } else {
                page.slackMirrorOn = match.effectiveMirrorOn
                page.slackMirrorBlocked = match.mirrorBlocked
                page.failedSlackPosts = match.failedMirrorPostIds
            }
            redraw()
        }
    }

    override fun toggleSlackMirror(page: Page.ChatPage, on: Boolean) {
        if (page.togglingSlackMirror) return
        val chat = page.chat ?: run {
            page.problem = "No active chat"
            return redraw()
        }
        val session = chat.sessionId
        page.togglingSlackMirror = true
        page.problem = null
        redraw()
        chat.setSlackMirror(
            on,
            onError = { why ->
                if (destroyed || page.chat !== chat) return@setSlackMirror
                page.togglingSlackMirror = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { ok ->
            if (destroyed || page.chat !== chat) return@setSlackMirror
            page.togglingSlackMirror = false
            if (ok) {
                page.slackMirrorOn = on
                if (page in pages) cheer()
                if (session != null && chat.sessionId == session) {
                    chat.loadSlackMirrorStatus(force = true)
                    refreshSlackMirrorLink(page)
                }
            } else {
                page.problem = "Couldn't update Slack mirror"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun actSlackMirrorPost(page: Page.ChatPage, itemId: String, action: String) {
        if (page.actingSlackPostId != null) return
        if (action != "retry" && action != "dismiss") {
            page.problem = "Unsupported action"
            return redraw()
        }
        val chat = page.chat ?: run {
            page.problem = "No active chat"
            return redraw()
        }
        page.actingSlackPostId = itemId
        page.problem = null
        redraw()
        chat.actOnSlackMirrorPost(
            itemId,
            action,
            onError = { why ->
                if (destroyed || page.chat !== chat) return@actOnSlackMirrorPost
                page.actingSlackPostId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { ok ->
            if (destroyed || page.chat !== chat) return@actOnSlackMirrorPost
            page.actingSlackPostId = null
            if (ok) {
                if (page in pages) cheer()
                refreshSlackMirrorLink(page)
            } else {
                page.problem = "Couldn't $action Slack post"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun readChatVisual(page: Page.ChatPage, file: String) {
        if (page.loadingVisual) return
        val chat = page.chat ?: run {
            page.problem = "No active chat"
            return redraw()
        }
        val sessionId = chat.sessionId?.trim()?.ifEmpty { null } ?: run {
            page.problem = "No active session"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val knownRevision = if (page.visualFileName == file) page.visualPreview?.revision else null
        page.loadingVisual = true
        page.problem = null
        redraw()
        directory.readAgentSessionVisual(
            host = chat.bot.host,
            sessionId = sessionId,
            file = file,
            knownRevision = knownRevision,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.chat !== chat || chat.sessionId != sessionId) return@readAgentSessionVisual
                page.loadingVisual = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.chat !== chat || chat.sessionId != sessionId) return@readAgentSessionVisual
            page.loadingVisual = false
            if (res.ok) {
                page.visualFileName = file
                if (!res.unchanged) page.visualPreview = res
                if (page in pages) cheer()
            } else {
                page.problem = res.error ?: "Visual unavailable"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun openMarkdownImage(page: Page.MarkdownTabPage, url: String, title: String) {
        if (page.loadingImageUrl != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val cleanUrl = url.trim()
        page.loadingImageUrl = cleanUrl
        page.problem = null
        redraw()
        directory.loadLinkPreviewImage(
            cleanUrl,
            onError = { why ->
                if (destroyed || link.directory !== directory) {
                    if (page.loadingImageUrl == cleanUrl) page.loadingImageUrl = null
                    return@loadLinkPreviewImage
                }
                page.loadingImageUrl = null
                page.problem = why
                buzzError()
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory) {
                if (page.loadingImageUrl == cleanUrl) page.loadingImageUrl = null
                return@loadLinkPreviewImage
            }
            val dataUri = result.dataUri
            if (!result.isSafeRaster || dataUri == null) {
                page.loadingImageUrl = null
                page.problem = "Unsupported image"
                buzzError()
                redraw()
                return@loadLinkPreviewImage
            }
            openRasterDataUrl(
                ownerPage = page,
                title = title,
                dataUrl = dataUri,
                isStillValid = { link.directory === directory && page.loadingImageUrl == cleanUrl },
                onClearLoading = { if (page.loadingImageUrl == cleanUrl) page.loadingImageUrl = null },
            )
        }
    }

    private fun prOwnerRepoOf(pr: dev.orcawatch.orca.PullRequest): GitHubOwnerRepo? {
        val owner = pr.prRepoOwner?.trim()?.ifEmpty { null } ?: return null
        val name = pr.prRepoName?.trim()?.ifEmpty { null } ?: return null
        return GitHubOwnerRepo(owner = owner, repo = name, host = pr.prRepoHost?.trim()?.ifEmpty { null })
    }

    private fun syncPrFileViewed(hostId: String?, repoId: String, prNumber: Int, path: String, viewed: Boolean) {
        pages.filterIsInstance<Page.PrPage>()
            .filter { it.project.host.id == hostId && it.project.repoId == repoId && it.pr.number == prNumber }
            .forEach { prPage ->
                prPage.pr = prPage.pr.copy(
                    files = prPage.pr.files.map { f -> if (f.path == path) f.copy(viewed = viewed) else f },
                )
            }
        pages.filterIsInstance<Page.PrFileDiffPage>()
            .filter { it.host.id == hostId && it.repoId == repoId && it.prNumber == prNumber && it.file.path == path }
            .forEach { diffPage ->
                diffPage.viewed = viewed
            }
    }

    override fun refreshPrFileDiff(page: Page.PrFileDiffPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.loadPrFileContents(
            host = page.host,
            repoId = page.repoId,
            prNumber = page.prNumber,
            path = page.file.path,
            oldPath = page.file.oldPath,
            status = page.file.status,
            headSha = page.headSha,
            baseSha = page.baseSha,
            prRepo = page.prRepo,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadPrFileContents
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { contents ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadPrFileContents
            page.loading = false
            if (contents != null) page.contents = contents else page.problem = "Diff unavailable"
            redraw()
        }
    }

    override fun togglePrFileViewed(page: Page.PrPage, file: PrChangedFile) {
        if (page.togglingFilePath != null) return
        val repoId = page.project.repoId ?: run {
            page.problem = "Repository unavailable"
            return redraw()
        }
        val prId = page.pr.pullRequestId?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Pull request ID unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val targetViewed = !file.viewed
        page.togglingFilePath = file.path
        page.problem = null
        redraw()
        directory.setPrFileViewed(
            host = page.project.host,
            repoId = repoId,
            pullRequestId = prId,
            path = file.path,
            viewed = targetViewed,
            prRepo = prOwnerRepoOf(page.pr),
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setPrFileViewed
                page.togglingFilePath = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { _ ->
            if (destroyed || link.directory !== directory) return@setPrFileViewed
            page.togglingFilePath = null
            syncPrFileViewed(page.project.host.id, repoId, page.pr.number, file.path, targetViewed)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun togglePrFileDiffViewed(page: Page.PrFileDiffPage) {
        if (page.togglingViewed) return
        val prId = page.pullRequestId?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Pull request ID unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val targetViewed = !page.viewed
        page.togglingViewed = true
        page.problem = null
        redraw()
        directory.setPrFileViewed(
            host = page.host,
            repoId = page.repoId,
            pullRequestId = prId,
            path = page.file.path,
            viewed = targetViewed,
            prRepo = page.prRepo,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setPrFileViewed
                page.togglingViewed = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { _ ->
            if (destroyed || link.directory !== directory) return@setPrFileViewed
            page.togglingViewed = false
            page.viewed = targetViewed
            syncPrFileViewed(page.host.id, page.repoId, page.prNumber, page.file.path, targetViewed)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun resolvePrCheckoutBase(page: Page.PrPage) {
        if (page.resolvingBase) return
        val repoId = page.project.repoId ?: run {
            page.problem = "Repository unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.resolvingBase = true
        page.problem = null
        redraw()
        directory.resolveWorktreePrBase(
            host = page.project.host,
            repoId = repoId,
            prNumber = page.pr.number,
            headRefName = page.pr.branchName,
            baseRefName = page.pr.baseRef,
            isCrossRepository = page.pr.isCrossRepository,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@resolveWorktreePrBase
                page.resolvingBase = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) { resolved ->
            if (destroyed || link.directory !== directory) return@resolveWorktreePrBase
            page.resolvingBase = false
            page.resolvedBase = resolved
            if (resolved.error != null) buzzError() else cheer()
            redraw()
        }
    }

    override fun resolveMrCheckoutBase(page: Page.GitLabWorkItemPage) {
        if (page.resolvingMrBase) return
        val repoId = page.project.repoId ?: run {
            page.problem = "Repository unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val item = page.details?.item ?: page.item
        val seq = ++page.resolveMrBaseSeq
        page.resolvingMrBase = true
        page.problem = null
        redraw()
        directory.resolveWorktreeMrBase(
            host = page.project.host,
            repoId = repoId,
            mrIid = page.iid,
            sourceBranch = item?.branchName,
            targetBranch = item?.baseRefName,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.resolveMrBaseSeq) return@resolveWorktreeMrBase
                page.resolvingMrBase = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) { resolved ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.resolveMrBaseSeq) return@resolveWorktreeMrBase
            page.resolvingMrBase = false
            page.resolvedMrBase = resolved
            if (resolved.error != null) buzzError() else cheer()
            redraw()
        }
    }

    override fun refreshGitHubProjects(page: Page.GitHubProjectsPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        redraw()
        directory.listAccessibleGitHubProjects(
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listAccessibleGitHubProjects
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listAccessibleGitHubProjects
            page.loading = false
            page.result = result
            if (!result.ok && result.error != null) page.problem = result.error
            redraw()
        }
    }

    override fun openGitHubProjectByRef(page: Page.GitHubProjectsPage) {
        if (page.resolvingRef) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        write(
            showPresets = false,
            hintText = "owner/1 or project URL",
        ) { raw ->
            if (destroyed || page !in pages || page.resolvingRef) return@write
            val input = raw.trim()
            if (input.isEmpty()) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            page.resolvingRef = true
            page.problem = null
            redraw()
            directory.resolveGitHubProjectRef(
                input = input,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@resolveGitHubProjectRef
                    page.resolvingRef = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory) return@resolveGitHubProjectRef
                page.resolvingRef = false
                val owner = res.owner
                val ownerType = res.ownerType
                val number = res.number
                if (!res.ok || owner == null || ownerType == null || number == null) {
                    page.problem = res.error ?: "Couldn't resolve project"
                    if (page in pages) buzzError()
                    return@resolveGitHubProjectRef redraw()
                }
                val summary = GitHubProjectSummary(
                    id = "$ownerType:$owner:$number",
                    owner = owner,
                    ownerType = ownerType,
                    host = res.host,
                    number = number,
                    title = res.title ?: "$owner #$number",
                )
                val targetPage = Page.GitHubProjectPage(summary).apply {
                    initialViewNumber = res.viewNumber
                }
                if (this.page === page) {
                    open(targetPage)
                } else if (this.page is Page.Write) {
                    main.post {
                        if (!destroyed && this.page === page) open(targetPage)
                    }
                } else {
                    redraw()
                }
            }
        }
    }

    override fun refreshGitHubProject(page: Page.GitHubProjectPage, viewId: String?) {
        if (page.loading && viewId == page.selectedViewId) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.detailSeq++
        page.loadingDetail = false
        page.detailItem = null
        page.detailTitle = null
        page.selectedItemRow = null
        page.pickingFieldId = null
        page.pickingLabels = false
        page.pickingAssignees = false
        page.pickingIssueType = false
        page.slugLabels = null
        page.slugAssignees = null
        page.slugIssueTypes = null
        page.mutatingItem = false
        val nextViewId = viewId ?: page.selectedViewId
        if (viewId != null) page.initialViewNumber = null
        page.selectedViewId = nextViewId
        page.loading = true
        page.problem = null
        if (viewId != null) page.table = null
        redraw()
        if (page.views == null) {
            directory.listGitHubProjectViews(
                page.project.owner,
                page.project.ownerType,
                page.project.number,
                hostName = page.project.host,
                onError = {},
            ) { res ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listGitHubProjectViews
                if (res.ok) {
                    page.views = res.views
                    val initNum = page.initialViewNumber
                    if (page.selectedViewId == null && initNum != null) {
                        res.views.firstOrNull { it.number == initNum }?.let { matched ->
                            page.selectedViewId = matched.id
                        }
                    }
                }
                redraw()
            }
        }
        val viewNumber = nextViewId?.let { id -> page.views?.firstOrNull { it.id == id }?.number }
            ?: if (nextViewId == null) page.initialViewNumber else null
        directory.loadGitHubProjectViewTable(
            page.project.owner,
            page.project.ownerType,
            page.project.number,
            hostName = page.project.host,
            viewId = nextViewId,
            viewNumber = viewNumber,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubProjectViewTable
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubProjectViewTable
            page.loading = false
            page.table = res
            if (!res.ok && res.error != null) page.problem = res.error
            redraw()
        }
    }

    override fun openGitHubProjectItemDetail(page: Page.GitHubProjectPage, item: GitHubProjectItemRow) {
        val owner = item.owner?.trim()?.ifEmpty { null }
        val repo = item.repo?.trim()?.ifEmpty { null }
        val number = item.number?.takeIf { it > 0 }
        val rawType = item.type?.trim()?.lowercase(Locale.US)
        val normalizedType = when (rawType) {
            "issue" -> "issue"
            "pr", "pull_request", "pullrequest" -> "pr"
            else -> null
        }
        if (owner == null || repo == null || number == null || normalizedType == null) {
            page.problem = "Item details unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val switchingItem = page.selectedItemRow?.id != item.id
        val dSeq = ++page.detailSeq
        page.selectedItemRow = item
        page.loadingDetail = true
        page.detailTitle = item.title
        page.detailItem = null
        page.pickingFieldId = null
        page.pickingLabels = false
        page.pickingAssignees = false
        page.pickingIssueType = false
        page.mutatingItem = false
        if (switchingItem) {
            page.mutationNote = null
            page.slugLabels = null
            page.slugAssignees = null
            page.slugIssueTypes = null
        }
        page.problem = null
        redraw()
        directory.loadGitHubProjectWorkItemDetails(
            owner = owner,
            repo = repo,
            number = number,
            type = normalizedType,
            hostName = item.host ?: page.project.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || dSeq != page.detailSeq) return@loadGitHubProjectWorkItemDetails
                page.loadingDetail = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || dSeq != page.detailSeq) return@loadGitHubProjectWorkItemDetails
            page.loadingDetail = false
            if (res.ok && res.details != null) {
                page.detailItem = res.details
                if (this.page === page) view.scrollTo(0, 0)
            } else {
                page.problem = res.error ?: "Item details unavailable"
            }
            redraw()
        }
    }

    override fun updateGitHubProjectItemField(
        page: Page.GitHubProjectPage,
        fieldId: String,
        valueKind: String,
        value: String,
    ) {
        if (page.mutatingItem) return
        val projectId = page.table?.projectId?.trim()?.ifEmpty { null }
            ?: page.project.id.takeIf { it.isNotBlank() }
            ?: run {
                page.problem = "Project ID unavailable"
                return redraw()
            }
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = page.detailSeq
        page.mutatingItem = true
        page.problem = null
        page.mutationNote = null
        page.pickingFieldId = null
        redraw()
        directory.updateGitHubProjectItemField(
            projectId = projectId,
            itemId = itemRow.id,
            fieldId = fieldId,
            valueKind = valueKind,
            value = value,
            hostName = itemRow.host ?: page.project.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectItemField
                page.mutatingItem = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectItemField
            page.mutatingItem = false
            if (res.ok) {
                page.mutationNote = "Field updated"
                if (page in pages) cheer()
                refreshGitHubProject(page, page.selectedViewId)
            } else {
                page.problem = res.error ?: "Couldn't update field"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun clearGitHubProjectItemField(page: Page.GitHubProjectPage, fieldId: String) {
        if (page.mutatingItem) return
        val projectId = page.table?.projectId?.trim()?.ifEmpty { null }
            ?: page.project.id.takeIf { it.isNotBlank() }
            ?: run {
                page.problem = "Project ID unavailable"
                return redraw()
            }
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = page.detailSeq
        page.mutatingItem = true
        page.problem = null
        page.mutationNote = null
        page.pickingFieldId = null
        redraw()
        directory.clearGitHubProjectItemField(
            projectId = projectId,
            itemId = itemRow.id,
            fieldId = fieldId,
            hostName = itemRow.host ?: page.project.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@clearGitHubProjectItemField
                page.mutatingItem = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@clearGitHubProjectItemField
            page.mutatingItem = false
            if (res.ok) {
                page.mutationNote = "Field cleared"
                if (page in pages) cheer()
                refreshGitHubProject(page, page.selectedViewId)
            } else {
                page.problem = res.error ?: "Couldn't clear field"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun updateGitHubProjectIssue(
        page: Page.GitHubProjectPage,
        state: String?,
        addLabels: List<String>?,
        removeLabels: List<String>?,
        addAssignees: List<String>?,
        removeAssignees: List<String>?,
    ) {
        if (page.mutatingItem) return
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val owner = itemRow.owner?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item owner unavailable"
            return redraw()
        }
        val repo = itemRow.repo?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item repository unavailable"
            return redraw()
        }
        val number = itemRow.number?.takeIf { it > 0 } ?: run {
            page.problem = "Item number unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = page.detailSeq
        page.mutatingItem = true
        page.problem = null
        page.mutationNote = null
        page.pickingLabels = false
        page.pickingAssignees = false
        redraw()
        directory.updateGitHubProjectIssue(
            owner = owner,
            repo = repo,
            number = number,
            state = state,
            addLabels = addLabels,
            removeLabels = removeLabels,
            addAssignees = addAssignees,
            removeAssignees = removeAssignees,
            hostName = itemRow.host ?: page.project.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectIssue
                page.mutatingItem = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectIssue
            page.mutatingItem = false
            if (res.ok) {
                page.mutationNote = "Issue updated"
                if (page in pages) cheer()
                openGitHubProjectItemDetail(page, itemRow)
                refreshGitHubProjectTableOnly(page, directory)
            } else {
                page.problem = res.error ?: "Couldn't update issue"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun updateGitHubProjectPrState(page: Page.GitHubProjectPage, state: String) {
        if (page.mutatingItem) return
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val owner = itemRow.owner?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item owner unavailable"
            return redraw()
        }
        val repo = itemRow.repo?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item repository unavailable"
            return redraw()
        }
        val number = itemRow.number?.takeIf { it > 0 } ?: run {
            page.problem = "Item number unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = page.detailSeq
        page.mutatingItem = true
        page.problem = null
        page.mutationNote = null
        redraw()
        directory.updateGitHubProjectPr(
            owner = owner,
            repo = repo,
            number = number,
            state = state,
            hostName = itemRow.host ?: page.project.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectPr
                page.mutatingItem = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectPr
            page.mutatingItem = false
            if (res.ok) {
                page.mutationNote = "PR updated"
                if (page in pages) cheer()
                openGitHubProjectItemDetail(page, itemRow)
                refreshGitHubProjectTableOnly(page, directory)
            } else {
                page.problem = res.error ?: "Couldn't update PR"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun commentGitHubProjectItem(page: Page.GitHubProjectPage) {
        if (page.mutatingItem) return
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val owner = itemRow.owner?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item owner unavailable"
            return redraw()
        }
        val repo = itemRow.repo?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item repository unavailable"
            return redraw()
        }
        val number = itemRow.number?.takeIf { it > 0 } ?: run {
            page.problem = "Item number unavailable"
            return redraw()
        }
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            hintText = "Comment",
        ) { raw ->
            if (destroyed || page !in pages) return@write
            val body = raw.trim()
            if (body.isEmpty()) return@write
            if (page.mutatingItem || page.selectedItemRow?.id != itemRow.id) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            val dSeq = page.detailSeq
            page.mutatingItem = true
            page.problem = null
            page.mutationNote = null
            redraw()
            directory.addGitHubProjectIssueComment(
                owner = owner,
                repo = repo,
                number = number,
                body = body,
                hostName = itemRow.host ?: page.project.host,
                onError = { why ->
                    if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@addGitHubProjectIssueComment
                    page.mutatingItem = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@addGitHubProjectIssueComment
                page.mutatingItem = false
                if (res.ok) {
                    page.mutationNote = "Comment added"
                    if (page in pages) cheer()
                    openGitHubProjectItemDetail(page, itemRow)
                } else {
                    page.problem = res.error ?: "Couldn't post comment"
                    if (page in pages) buzzError()
                    redraw()
                }
            }
        }
    }

    override fun loadGitHubProjectItemPickers(page: Page.GitHubProjectPage, labels: Boolean, assignees: Boolean) {
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val owner = itemRow.owner?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item owner unavailable"
            return redraw()
        }
        val repo = itemRow.repo?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item repository unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = page.detailSeq
        val hostName = itemRow.host ?: page.project.host
        if (labels) {
            page.pickingLabels = true
            page.pickingAssignees = false
            page.pickingFieldId = null
            page.pickingIssueType = false
            directory.listGitHubProjectLabels(
                owner = owner,
                repo = repo,
                hostName = hostName,
                onError = { why ->
                    if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@listGitHubProjectLabels
                    page.problem = why
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@listGitHubProjectLabels
                if (res.ok) page.slugLabels = res.labels else page.problem = res.error ?: "Couldn't load labels"
                redraw()
            }
        }
        if (assignees) {
            page.pickingAssignees = true
            if (!labels) page.pickingLabels = false
            page.pickingFieldId = null
            page.pickingIssueType = false
            directory.listGitHubProjectAssignees(
                owner = owner,
                repo = repo,
                hostName = hostName,
                onError = { why ->
                    if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@listGitHubProjectAssignees
                    page.problem = why
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@listGitHubProjectAssignees
                if (res.ok) page.slugAssignees = res.users else page.problem = res.error ?: "Couldn't load assignees"
                redraw()
            }
        }
        if (labels || assignees) redraw()
    }

    override fun refreshMcpServers(page: Page.McpServersPage) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.detailSeq++
        page.loadingDetails = false
        page.loading = true
        page.problem = null
        redraw()
        directory.listMcpServers(
            page.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listMcpServers
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { list ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@listMcpServers
            page.loading = false
            page.list = list
            redraw()
        }
        directory.loadStaleMcpSessions(page.host, onError = {}) { stale ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadStaleMcpSessions
            page.stale = stale
            redraw()
        }
        directory.discoverMcpServers(page.host, onError = {}) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@discoverMcpServers
            page.discovered = res.servers
            redraw()
        }
    }

    override fun selectMcpServer(page: Page.McpServersPage, id: String) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return
        if (page.selectedId == cleanId) {
            page.detailSeq++
            page.selectedId = null
            page.details = null
            page.loadingDetails = false
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = ++page.detailSeq
        page.selectedId = cleanId
        page.details = null
        page.loadingDetails = true
        page.problem = null
        redraw()
        directory.loadMcpServerDetails(
            page.host,
            cleanId,
            onError = { why ->
                if (destroyed || link.directory !== directory || dSeq != page.detailSeq || page.selectedId != cleanId) return@loadMcpServerDetails
                page.loadingDetails = false
                page.problem = why
                redraw()
            },
        ) { details ->
            if (destroyed || link.directory !== directory || dSeq != page.detailSeq || page.selectedId != cleanId) return@loadMcpServerDetails
            page.loadingDetails = false
            page.details = details
            redraw()
        }
    }

    private fun refreshStaleMcpAfterMutation(page: Page.McpServersPage, directory: BotDirectory) {
        val seq = ++page.loadSeq
        page.loading = false
        directory.loadStaleMcpSessions(page.host, onError = {}) { stale ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadStaleMcpSessions
            page.stale = stale
            redraw()
        }
    }

    private fun patchMcpServerRow(page: Page.McpServersPage, updated: McpServerRow?, directory: BotDirectory) {
        if (updated != null) {
            val current = page.list
            if (current != null) {
                page.list = current.copy(
                    servers = current.servers.map { if (it.id == updated.id) updated else it },
                )
            }
            refreshStaleMcpAfterMutation(page, directory)
        } else {
            page.loadSeq++
            page.loading = false
            refreshMcpServers(page)
        }
    }

    override fun checkMcpProblems(page: Page.McpServersPage, scope: String) {
        if (page.checkingProblems) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val reqId = "watch-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        page.checkingProblems = true
        page.problemRequestId = reqId
        page.problem = null
        redraw()
        directory.checkMcpServerProblems(
            page.host,
            scope = scope,
            requestId = reqId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.problemRequestId != reqId) return@checkMcpServerProblems
                page.checkingProblems = false
                page.problemRequestId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.problemRequestId != reqId) return@checkMcpServerProblems
            page.checkingProblems = false
            page.problemRequestId = null
            page.problems = res.problems
            redraw()
        }
    }

    override fun cancelMcpProblems(page: Page.McpServersPage) {
        val reqId = page.problemRequestId
        if (!page.checkingProblems && reqId == null) return
        page.checkingProblems = false
        page.problemRequestId = null
        link.directory?.cancelMcpServerProblems(page.host, reqId)
        redraw()
    }

    override fun toggleMcpServerAgent(page: Page.McpServersPage, serverId: String, agent: String, enabled: Boolean) {
        if (page.updatingServerId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.updatingServerId = serverId
        page.problem = null
        redraw()
        directory.setMcpServerAgentEnabled(
            page.host,
            serverId,
            agent,
            enabled,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setMcpServerAgentEnabled
                page.updatingServerId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory) return@setMcpServerAgentEnabled
            page.updatingServerId = null
            patchMcpServerRow(page, updated, directory)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun toggleMcpServerSharedProcess(page: Page.McpServersPage, serverId: String, enabled: Boolean) {
        if (page.updatingServerId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.updatingServerId = serverId
        page.problem = null
        redraw()
        directory.setMcpServerSharedProcess(
            page.host,
            serverId,
            enabled,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setMcpServerSharedProcess
                page.updatingServerId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory) return@setMcpServerSharedProcess
            page.updatingServerId = null
            patchMcpServerRow(page, updated, directory)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setMcpServerAllWorkspaces(page: Page.McpServersPage, serverId: String, allOn: Boolean) {
        if (page.updatingServerId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val current = page.list?.servers?.firstOrNull { it.id == serverId }?.workspaces
        val next = McpServerWorkspaces(later = allOn, on = emptyList(), off = emptyList())
        page.updatingServerId = serverId
        page.problem = null
        redraw()
        directory.setMcpServerWorkspaces(
            page.host,
            serverId,
            workspaces = next,
            base = current,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setMcpServerWorkspaces
                page.updatingServerId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory) return@setMcpServerWorkspaces
            page.updatingServerId = null
            patchMcpServerRow(page, updated, directory)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun toggleMcpAgentFileAllowed(page: Page.McpServersPage, agent: String, allowed: Boolean) {
        if (page.updatingServerId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.updatingServerId = "agentFile:$agent"
        page.problem = null
        redraw()
        directory.setMcpAgentFileAllowed(
            page.host,
            agent,
            allowed,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setMcpAgentFileAllowed
                page.updatingServerId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@setMcpAgentFileAllowed
            page.updatingServerId = null
            page.list = page.list?.copy(agentFiles = res.agentFiles)
            refreshStaleMcpAfterMutation(page, directory)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun restartStaleMcpSessions(page: Page.McpServersPage) {
        if (page.restartingStale) return
        val directory = link.directory ?: run {
            page.confirmingRestartStale = false
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.confirmingRestartStale = false
        page.restartingStale = true
        page.problem = null
        page.restartNote = null
        redraw()
        directory.restartStaleMcpSessions(
            page.host,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@restartStaleMcpSessions
                page.restartingStale = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@restartStaleMcpSessions
            page.restartingStale = false
            page.restartNote = "Restarted ${res.restarted}" + if (res.skipped > 0) " · ${res.skipped} skipped" else ""
            if (page in pages) {
                page.loadSeq++
                page.loading = false
                cheer()
                refreshMcpServers(page)
            } else {
                refreshStaleMcpAfterMutation(page, directory)
            }
            redraw()
        }
    }

    override fun setWebhookPaused(page: Page.WebhookPage, paused: Boolean) {
        if (page.toggling) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.toggling = directory != null
        if (directory != null) {
            page.cardSeq++
            page.refreshingCard = false
        }
        redraw()
        directory?.setWebhookPaused(
            page.bot,
            page.hook.hookId,
            paused,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setWebhookPaused
                page.toggling = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setWebhookPaused
            page.toggling = false
            page.cardSeq++
            page.refreshingCard = false
            page.hook = page.hook.copy(state = if (paused) "paused" else "live")
            pages.filterIsInstance<Page.WebhooksPage>()
                .filter { it.bot.key == page.bot.key }
                .forEach { listPage ->
                    listPage.hooks = listPage.hooks?.map { h ->
                        if (h.hookId == page.hook.hookId) page.hook else h
                    }
                }
            if (page in pages) cheer()
            redraw()
            refreshWebhookCalls(page)
        }
    }

    override fun refreshAccessRequests(page: Page.AccessRequestsPage) {
        val directory = link.directory ?: return
        if (page.loading) return
        page.problem = null
        page.loading = true
        redraw()
        var left = 2
        fun done() {
            left--
            if (left <= 0) page.loading = false
            redraw()
        }
        directory.loadAccessRequests(
            page.bot.host,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadAccessRequests
                page.problem = listOfNotNull(page.problem, why).joinToString(" · ")
                done()
            },
        ) { requests ->
            if (destroyed || link.directory !== directory) return@loadAccessRequests
            page.requests = requests
            done()
        }
        directory.loadPairedServerAsks(
            page.bot.host,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadPairedServerAsks
                page.problem = listOfNotNull(page.problem, why).joinToString(" · ")
                done()
            },
        ) { asks ->
            if (destroyed || link.directory !== directory) return@loadPairedServerAsks
            page.pairedAsks = asks
            done()
        }
    }

    override fun decidePairedServerAsk(page: Page.PairedServerAskPage, decision: String) {
        if (page.deciding || page.decided != null) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.deciding = directory != null
        page.confirmingAlways = false
        redraw()
        directory?.decidePairedServerAsk(
            page.host,
            page.ask.messageId,
            decision,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@decidePairedServerAsk
                page.deciding = false
                page.problem = why
                if ("already answered" in why.lowercase()) {
                    page.decided = "Already answered"
                    pages.filterIsInstance<Page.AccessRequestsPage>()
                        .filter { it.bot.host.id == page.host.id }
                        .forEach { listPage ->
                            listPage.pairedAsks = listPage.pairedAsks?.filterNot { it.messageId == page.ask.messageId }
                        }
                    directory.refresh()
                }
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@decidePairedServerAsk
            page.deciding = false
            page.decided = when (decision) {
                "once" -> "Allowed once"
                "not_now" -> "Dismissed for now"
                else -> "Always allowed"
            }
            pages.filterIsInstance<Page.AccessRequestsPage>()
                .filter { it.bot.host.id == page.host.id }
                .forEach { listPage ->
                    listPage.pairedAsks = listPage.pairedAsks?.filterNot { it.messageId == page.ask.messageId }
                }
            directory.refresh()
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun decideAccessRequest(page: Page.AccessRequestPage, allow: Boolean) {
        if (page.deciding || page.decided != null) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.deciding = directory != null
        page.confirmingAllow = false
        redraw()
        directory?.decideAccessRequest(
            page.host,
            page.request.requestId,
            allow,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@decideAccessRequest
                page.deciding = false
                page.problem = why
                val lower = why.lowercase()
                if ("already answered" in lower || "expired" in lower) {
                    page.decided = if ("expired" in lower) "Request expired" else "Already answered"
                    pages.filterIsInstance<Page.AccessRequestsPage>()
                        .filter { it.bot.host.id == page.host.id }
                        .forEach { listPage ->
                            listPage.requests = listPage.requests?.filterNot { it.requestId == page.request.requestId }
                        }
                }
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@decideAccessRequest
            page.deciding = false
            page.decided = if (allow) "Access allowed" else "Request declined"
            pages.filterIsInstance<Page.AccessRequestsPage>()
                .filter { it.bot.host.id == page.host.id }
                .forEach { listPage ->
                    listPage.requests = listPage.requests?.filterNot { it.requestId == page.request.requestId }
                }
            if (page in pages) cheer()
            redraw()
        }
    }

    private fun loadJiraIssues(page: Page.JiraIssuesPage, directory: BotDirectory) {
        val seq = ++page.loadSeq
        val wantedQuery = page.query
        val wantedFilter = page.filter
        val activeSavedJql = page.savedFilters?.activeFilterId?.let { activeId ->
            page.savedFilters?.filters?.firstOrNull { it.id == activeId }?.jql?.trim()?.ifEmpty { null }
        }
        val statuses = page.quickFilters?.statuses.orEmpty()
        page.loading = true
        page.problem = null
        redraw()
        val onErr: (String) -> Unit = { why ->
            if (!destroyed && link.directory === directory && page.loadSeq == seq && page.query == wantedQuery && page.filter == wantedFilter) {
                page.loading = false
                page.problem = why
                redraw()
            }
        }
        val onDone: (List<dev.orcawatch.orca.JiraIssue>) -> Unit = { list ->
            if (!destroyed && link.directory === directory && page.loadSeq == seq && page.query == wantedQuery && page.filter == wantedFilter) {
                page.loading = false
                page.issues = list
                redraw()
            }
        }
        if (wantedQuery != null) {
            directory.searchJiraIssues(wantedQuery, onError = onErr, onIssues = onDone)
        } else if (activeSavedJql != null) {
            directory.searchJiraIssuesByJql(activeSavedJql, onError = onErr, onIssues = onDone)
        } else {
            directory.loadJiraIssues(wantedFilter, statuses = statuses, onError = onErr, onIssues = onDone)
        }
    }

    override fun setJiraFilter(page: Page.JiraIssuesPage, filter: String) {
        val hasActiveSaved = page.savedFilters?.activeFilterId != null
        if (page.filter == filter && page.query == null && !hasActiveSaved) return
        page.filter = filter
        page.query = null
        page.issues = null
        if (hasActiveSaved) {
            page.filterSeq++
            page.savedFilters = page.savedFilters?.copy(activeFilterId = null)
        }
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        loadJiraIssues(page, directory)
    }

    override fun searchJiraIssues(page: Page.JiraIssuesPage, query: String?) {
        val cleaned = query?.trim()?.ifEmpty { null }
        page.query = cleaned
        page.issues = null
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            redraw()
            return
        }
        loadJiraIssues(page, directory)
    }

    override fun toggleJiraQuickFilter(page: Page.JiraIssuesPage, status: String) {
        if (page.savingFilters) return
        val clean = status.trim()
        if (clean.isEmpty()) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val current = page.quickFilters?.statuses.orEmpty()
        val next = if (current.any { it.equals(clean, ignoreCase = true) }) {
            current.filterNot { it.equals(clean, ignoreCase = true) }
        } else {
            current + clean
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        val fSeq = ++page.filterSeq
        page.savingFilters = true
        page.problem = null
        redraw()
        directory.setJiraQuickFilters(
            primaryHost,
            next,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.filterSeq != fSeq) return@setJiraQuickFilters
                page.savingFilters = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory || page.filterSeq != fSeq) return@setJiraQuickFilters
            page.savingFilters = false
            page.quickFilters = updated
            page.issues = null
            loadJiraIssues(page, directory)
        }
    }

    override fun selectJiraSavedFilter(page: Page.JiraIssuesPage, id: String?) {
        if (page.savingFilters) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        val fSeq = ++page.filterSeq
        page.savingFilters = true
        page.problem = null
        redraw()
        directory.selectJiraSavedFilter(
            primaryHost,
            id,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.filterSeq != fSeq) return@selectJiraSavedFilter
                page.savingFilters = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory || page.filterSeq != fSeq) return@selectJiraSavedFilter
            page.savingFilters = false
            page.savedFilters = updated
            page.issues = null
            loadJiraIssues(page, directory)
        }
    }

    override fun refreshJiraIssue(page: Page.JiraIssuePage) {
        val directory = link.directory ?: return
        page.problem = null
        directory.loadJiraIssue(
            page.key,
            page.siteId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadJiraIssue
                page.problem = why
                redraw()
            },
        ) { found ->
            if (destroyed || link.directory !== directory || page !in pages) return@loadJiraIssue
            if (found != null) page.issue = found
            else if (page.issue == null) page.problem = "Issue not found"
            redraw()
        }
        directory.loadJiraIssueComments(
            page.key,
            page.siteId,
            onError = {},
        ) { comments ->
            if (destroyed || link.directory !== directory || page !in pages) return@loadJiraIssueComments
            page.comments = comments
            redraw()
        }
    }

    override fun refreshActivity(page: Page.ActivityPage) {
        link.directory?.loadAutomations(page.bot)
    }

    override fun setLookAround(
        page: Page.LookAroundPage,
        on: Boolean?,
        every: String?,
        weekdaysOnly: Boolean?,
        focus: String?,
    ) {
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.saving = directory != null
        redraw()
        directory?.setLookAround(
            page.bot,
            on = on,
            every = every,
            weekdaysOnly = weekdaysOnly,
            focus = focus,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@setLookAround
                page.saving = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory || page !in pages) return@setLookAround
            page.saving = false
            page.bot = updated
            cheer()
            redraw()
        }
    }

    override fun createGroup(page: Page.NewGroupPage, name: String, botIds: List<String>) {
        if (page.creating) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.creating = directory != null
        redraw()
        directory?.createGroup(
            page.host,
            name,
            botIds,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createGroup
                page.creating = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { group ->
            if (destroyed || link.directory !== directory) return@createGroup
            page.creating = false
            pages.filterIsInstance<Page.GroupsPage>()
                .filter { it.host.id == page.host.id }
                .forEach { listPage ->
                    listPage.groups = listOf(group) + listPage.groups.orEmpty().filterNot { it.id == group.id }
                }
            if (page in pages) cheer()
            if (pages.lastOrNull() === page) {
                leave()
                pages.removeLast()
                pages += Page.GroupChatPage(page.host, group)
                enter(this.page)
            } else {
                redraw()
            }
        }
    }

    override fun lookNow(page: Page.More, bot: Bot) {
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.checking = directory != null
        page.checked = false
        redraw()
        directory?.lookNow(
            bot,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@lookNow
                page.checking = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory || page !in pages) return@lookNow
            page.checking = false
            page.checked = true
            cheer()
            redraw()
        }
    }

    override fun resetHomeChat(page: Page.More, bot: Bot) {
        val directory = link.directory
        page.confirmingReset = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.resetting = directory != null
        page.resetDone = false
        redraw()
        directory?.resetHomeChat(
            bot,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@resetHomeChat
                page.resetting = false
                page.problem = why
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@resetHomeChat
            page.resetting = false
            page.resetDone = true
            homes.remove(bot.key)
            if ((pages.firstOrNull() as? Page.ChatPage)?.bot?.key == bot.key) {
                pages[0] = homeOf(bot)
            }
            if (page in pages) cheer()
            redraw()
        }
    }

    private fun automation(page: Page.AutomationPage, said: String, change: (BotDirectory, (String) -> Unit, () -> Unit) -> Unit) {
        if (page.sending) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.said = null
        page.sending = directory != null
        redraw()
        change(directory ?: return, { why ->
            if (destroyed || link.directory !== directory) return@change
            page.sending = false
            page.problem = why
            if (page in pages) buzzError()
            redraw()
        }) {
            if (destroyed || link.directory !== directory) return@change
            page.sending = false
            page.said = said
            if (page in pages) cheer()
            directory.loadAutomations(page.bot)
            if (page in pages) loadAutomationRuns(page, directory) else redraw()
        }
    }

    private fun loadAutomationRuns(page: Page.AutomationPage, directory: BotDirectory) {
        directory.loadAutomationRuns(
            page.bot,
            page.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadAutomationRuns
                page.runsProblem = why
                redraw()
            },
        ) { runs ->
            if (destroyed || link.directory !== directory) return@loadAutomationRuns
            page.runsProblem = null
            page.runs = runs
            redraw()
        }
    }

    override fun openNeed(bot: Bot, page: Page) {
        val at = link.bots.indexOfFirst { it.bot.key == bot.key }
        if (at >= 0 && at != index) switchTo(at)
        open(page)
    }

    /** Opens what an alert was about, once its bot has been read. */
    private fun openTarget() {
        val wanted = target ?: return
        val at = link.bots.indexOfFirst { it.bot.key == wanted.botKey }
        // An agent in a project has no page of its own to stand on.
        val botId = wanted.botKey.substringAfter('/')
        if (at < 0 && Coder.isCoder(botId) && wanted.session != null) {
            val hostId = wanted.botKey.substringBefore('/')
            val found = link.directory?.coders?.find { it.sessionId == wanted.session && "${it.host.id}" == hostId }
            val host = found?.host
                ?: link.directory?.host(hostId.takeUnless { it == "null" })
                ?: link.bots.map { it.bot.host }.find { "${it.id}" == hostId }
                ?: link.directory?.projects?.map { it.host }?.find { "${it.id}" == hostId }
                ?: if (hostId == "null" && link.directory != null) Host(null, "") else return
            val primaryHostId = link.directory?.host(null)?.id
            val liveRows = if (host.id == primaryHostId) {
                pages.filterIsInstance<Page.Coders>().firstOrNull()?.liveTerminals?.terminals
            } else {
                null
            }
            target = null
            toRoot()
            if (found?.isTerminal == true && found.terminalHandle != null) {
                val incarnationId = liveRows?.find { it.handle == found.terminalHandle }?.incarnationId
                return open(Page.TerminalPage(found, found.terminalHandle, incarnationId = incarnationId))
            }
            if (wanted.session.startsWith("term_")) {
                val termCoder = found ?: Coder(host, wanted.session, wanted.title, "agent", Coder.Status.WORKING, wanted.title, 0L, terminalHandle = wanted.session)
                val incarnationId = liveRows?.find { it.handle == wanted.session }?.incarnationId
                return open(Page.TerminalPage(termCoder, wanted.session, incarnationId = incarnationId))
            }
            val bot = found?.asBot ?: Bot(host, botId, "Agent", paused = false, asksBeforeActing = false)
            return open(Page.ChatPage(bot, wanted.title, wanted.session).apply { tell = true })
        }
        if (at < 0) return
        val bot = link.bots[at].bot
        if (wanted.pairedAskId != null) {
            val state = link.bots[at]
            val ask = state.pairedAsks.find { it.messageId == wanted.pairedAskId }
                ?: link.directory?.pairedAsks(bot.host.id)?.find { it.messageId == wanted.pairedAskId }
            if (ask != null) {
                target = null
                switchTo(at)
                return open(Page.PairedServerAskPage(bot.host, bot.name, ask))
            }
            if (link.directory == null || link.directory?.loading == true) return
            target = null
            switchTo(at)
            return open(
                Page.AccessRequestsPage(bot).apply {
                    pairedAsks = link.directory?.pairedAsks(bot.host.id)
                },
            )
        }
        target = null
        switchTo(at)
        if (wanted.uid != null) {
            open(Page.ItemPage(bot, wanted.uid, wanted.number).apply { tell = true })
        } else if (wanted.session != null) {
            open(Page.ChatPage(bot, wanted.title, wanted.session).apply { tell = true })
        } else {
            (page as Page.ChatPage).tell = true
        }
    }

    /** Reads what [page] shows. It runs again after a reconnect, when chats must be opened afresh. */
    private fun enter(page: Page) {
        val directory = link.directory
        if (directory != null) {
            when (page) {
                is Page.Empty -> directory.refresh()
                is Page.Asks, is Page.Write, is Page.Away, is Page.PicturePage, is Page.AutomationRunPage, is Page.SearchChatsPage, is Page.SearchFilesPage, is Page.SearchCodePage -> Unit
                is Page.BrowserPage -> {
                    if (page.profiles.isEmpty()) {
                        directory.listBrowserProfiles(page.host, onError = {}) { bp ->
                            if (destroyed || link.directory !== directory) return@listBrowserProfiles
                            page.profiles = bp.profiles
                            if (page.profileId == null) {
                                page.profileId = bp.defaultProfileId ?: bp.profiles.firstOrNull { it.isDefault }?.id
                            }
                            redraw()
                        }
                    }
                }
                is Page.Connection -> {
                    directory.loadArtifactsAvailability(onError = {}) { avail ->
                        if (!destroyed && link.directory === directory && this.page === page) {
                            page.artifactsAvailable = avail
                            redraw()
                        }
                    }
                    if (!page.loadingDirectEndpoints && !page.directEndpointsChecked) {
                        refreshDirectEndpoints(page)
                    }
                }
                is Page.ArtifactsPage -> if (page.result == null && !page.loading) refreshArtifacts(page)
                is Page.HostHealthPage -> {
                    if (!page.loading && page.memory == null && page.stats == null) {
                        refreshHostHealth(page, force = false)
                    } else if (!page.loading && page.importSources == null) {
                        val seq = page.loadSeq
                        val primaryHost = directory.host(null) ?: Host(null, "")
                        directory.loadBotImportSources(primaryHost, onError = {}) { sources ->
                            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadBotImportSources
                            page.importSources = sources
                            redraw()
                        }
                    }
                }
                is Page.UpdatesPage -> if (!page.loading && page.statuses == null) refreshUpdates(page)
                is Page.PairedServersPage -> if (!page.loading && page.servers == null) refreshPairedServers(page)
                is Page.SshTargetsPage -> if (!page.loading && page.targets == null) refreshSshTargets(page)
                is Page.AccountsPage -> {
                    val primaryHost = directory.host(null) ?: Host(null, "")
                    if (!page.loading && page.overview == null) {
                        refreshAccounts(page, staleRefresh = false)
                    } else if (!page.loading && (page.antigravity == null || page.orcaAccount == null)) {
                        val seq = page.loadSeq
                        if (page.antigravity == null) {
                            directory.loadAntigravityAccounts(primaryHost, onError = {}) { state ->
                                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadAntigravityAccounts
                                page.antigravity = state
                                redraw()
                            }
                        }
                        if (page.orcaAccount == null) {
                            directory.loadOrcaAccountStatus(primaryHost, onError = {}) { status ->
                                if (destroyed || link.directory !== directory || seq != page.loadSeq || status == null) return@loadOrcaAccountStatus
                                page.orcaAccount = status
                                redraw()
                            }
                        }
                    }
                    if (accountsSubs[page] == null && page.accountsStreamId == null) {
                        val tracked = TrackedSub()
                        accountsSubs[page] = tracked
                        var streamEnded = false
                        val sid = directory.subscribeAccounts(
                            onError = {
                                streamEnded = true
                                tracked.cancelled = true
                                if (accountsSubs[page] === tracked) accountsSubs.remove(page)
                                if (destroyed || link.directory !== directory || page !in pages) return@subscribeAccounts
                                if (page.accountsStreamId == tracked.serverSubId || page.accountsStreamId == tracked.rpcId) {
                                    page.accountsStreamId = null
                                }
                            },
                        ) { event ->
                            when (event) {
                                is AccountsStreamEvent.Ready -> {
                                    if (tracked.cancelled || destroyed || link.directory !== directory || page !in pages) {
                                        directory.unsubscribeAccounts(event.subscriptionId, rpcId = tracked.rpcId)
                                        return@subscribeAccounts
                                    }
                                    tracked.serverSubId = event.subscriptionId
                                    page.accountsStreamId = event.subscriptionId
                                    if (event.overview != null) {
                                        page.overview = event.overview
                                        scheduleRedraw()
                                    }
                                }
                                is AccountsStreamEvent.Snapshot -> {
                                    if (tracked.cancelled || destroyed || link.directory !== directory || page !in pages) return@subscribeAccounts
                                    if (event.overview != null) {
                                        page.overview = event.overview
                                        scheduleRedraw()
                                    }
                                }
                                is AccountsStreamEvent.UsageDelta -> {
                                    if (tracked.cancelled || destroyed || link.directory !== directory || page !in pages) return@subscribeAccounts
                                    if (!page.loading && this.page === page) {
                                        refreshAccounts(page, staleRefresh = true)
                                    }
                                }
                                AccountsStreamEvent.Switching -> {
                                    if (tracked.cancelled || destroyed || link.directory !== directory || page !in pages) return@subscribeAccounts
                                    scheduleRedraw()
                                }
                                AccountsStreamEvent.End -> {
                                    streamEnded = true
                                    tracked.cancelled = true
                                    if (accountsSubs[page] === tracked) accountsSubs.remove(page)
                                    if (destroyed || link.directory !== directory || page !in pages) return@subscribeAccounts
                                    if (page.accountsStreamId == tracked.serverSubId || page.accountsStreamId == tracked.rpcId) {
                                        page.accountsStreamId = null
                                    }
                                }
                            }
                        }
                        tracked.rpcId = sid
                        if (streamEnded || sid.isEmpty()) {
                            tracked.cancelled = true
                            if (accountsSubs[page] === tracked) accountsSubs.remove(page)
                        } else if (tracked.cancelled) {
                            val serverId = tracked.serverSubId
                            if (serverId != null) {
                                directory.unsubscribeAccounts(serverId, rpcId = sid)
                            } else {
                                directory.forgetCall(sid)
                            }
                        } else if (page.accountsStreamId == null) {
                            page.accountsStreamId = sid
                        }
                    }
                    if (orcaAccountSubs[page] == null && page.orcaAccountStreamId == null) {
                        val tracked = TrackedSub()
                        orcaAccountSubs[page] = tracked
                        var streamEnded = false
                        val hostStr = primaryHost.id.orEmpty()
                        val sid = directory.subscribeOrcaAccount(
                            host = hostStr,
                            onError = {
                                streamEnded = true
                                tracked.cancelled = true
                                if (orcaAccountSubs[page] === tracked) orcaAccountSubs.remove(page)
                                if (destroyed || link.directory !== directory || page !in pages) return@subscribeOrcaAccount
                                if (page.orcaAccountStreamId == tracked.serverSubId || page.orcaAccountStreamId == tracked.rpcId) {
                                    page.orcaAccountStreamId = null
                                }
                            },
                        ) { event ->
                            when (event) {
                                is OrcaAccountStreamEvent.Ready -> {
                                    if (tracked.cancelled || destroyed || link.directory !== directory || page !in pages) {
                                        directory.unsubscribeOrcaAccount(hostStr, event.subscriptionId, rpcId = tracked.rpcId)
                                        return@subscribeOrcaAccount
                                    }
                                    tracked.serverSubId = event.subscriptionId
                                    page.orcaAccountStreamId = event.subscriptionId
                                    if (event.status != null) {
                                        page.orcaAccount = event.status
                                        scheduleRedraw()
                                    }
                                }
                                is OrcaAccountStreamEvent.Status -> {
                                    if (tracked.cancelled || destroyed || link.directory !== directory || page !in pages) return@subscribeOrcaAccount
                                    if (event.status != null) {
                                        page.orcaAccount = event.status
                                        scheduleRedraw()
                                    }
                                }
                                OrcaAccountStreamEvent.End -> {
                                    streamEnded = true
                                    tracked.cancelled = true
                                    if (orcaAccountSubs[page] === tracked) orcaAccountSubs.remove(page)
                                    if (destroyed || link.directory !== directory || page !in pages) return@subscribeOrcaAccount
                                    if (page.orcaAccountStreamId == tracked.serverSubId || page.orcaAccountStreamId == tracked.rpcId) {
                                        page.orcaAccountStreamId = null
                                    }
                                }
                            }
                        }
                        tracked.rpcId = sid
                        if (streamEnded || sid.isEmpty()) {
                            tracked.cancelled = true
                            if (orcaAccountSubs[page] === tracked) orcaAccountSubs.remove(page)
                        } else if (tracked.cancelled) {
                            val serverId = tracked.serverSubId
                            if (serverId != null) {
                                directory.unsubscribeOrcaAccount(hostStr, serverId, rpcId = sid)
                            } else {
                                directory.forgetCall(sid)
                            }
                        } else if (page.orcaAccountStreamId == null) {
                            page.orcaAccountStreamId = sid
                        }
                    }
                    if (GOOGLE_CONNECT_CAP in primaryHost.capabilities && page.googleStatus == null && !page.loadingGoogle) {
                        refreshGoogleStatus(page, check = false)
                    }
                    directory.recordFeatureInteraction(FEATURE_INTERACTION_USAGE_TRACKING)
                }
                is Page.LinearViewsPage -> if (page.result == null && !page.loading) refreshLinearViews(page, page.model, force = false)
                is Page.LinearCustomViewPage -> if (page.issues == null && page.projects == null && !page.loading) refreshLinearCustomView(page, force = false)
                is Page.AgentsPage -> if (page.result == null && !page.loading) refreshAgents(page)
                is Page.AgentConversationPage -> if (page.transcript == null && !page.loading) refreshAgentConversation(page)
                is Page.WorktreeListPage -> if (page.result == null && !page.loading) refreshWorktrees(page)
                is Page.WorktreeInfoPage -> {
                    if (page.detail == null && !page.loading) {
                        refreshWorktreeInfo(page)
                    } else if (page.repoHooks == null && !page.loadingRepoHooks) {
                        val repoId = page.detail?.worktree?.repoId ?: page.project.repoId
                        if (!repoId.isNullOrBlank()) loadWorktreeRepoHooks(page, directory, repoId)
                    }
                }
                is Page.GitHubWorkItemPreviewPage -> {
                    if (page.item == null && !page.loading && page.problem == null) refreshGitHubWorkItemPreview(page)
                }
                is Page.PrFileDiffPage -> {
                    if (page.contents == null && !page.loading && page.problem == null) refreshPrFileDiff(page)
                }
                is Page.GitHubProjectsPage -> {
                    if (page.result == null && !page.loading) refreshGitHubProjects(page)
                }
                is Page.GitHubProjectPage -> {
                    if (page.table == null && !page.loading) refreshGitHubProject(page, page.selectedViewId)
                }
                is Page.McpServersPage -> {
                    if (page.list == null && !page.loading) {
                        refreshMcpServers(page)
                    } else if (page.discovered == null && !page.loading) {
                        val seq = page.loadSeq
                        directory.discoverMcpServers(page.host, onError = {}) { res ->
                            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@discoverMcpServers
                            page.discovered = res.servers
                            redraw()
                        }
                    }
                }
                is Page.LinearProjectsPage -> {
                    if (page.projects == null && !page.loading) refreshLinearProjects(page, force = false)
                    if (page.status == null) {
                        val seq = page.loadSeq
                        directory.loadLinearStatus(onError = {}) { status ->
                            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadLinearStatus
                            page.status = status
                            redraw()
                        }
                    }
                }
                is Page.LinearProjectIssuesPage -> if (page.issues == null && !page.loading) refreshLinearProjectIssues(page, force = false)
                is Page.GitLabTodosPage -> if (page.todos == null && !page.loading) refreshGitLabTodos(page, wakeWsl = false)
                is Page.GitLabWorkItemsPage -> if (page.items == null && !page.loading) refreshGitLabWorkItems(page, wakeWsl = false)
                is Page.GitLabWorkItemPage -> if (page.details == null && !page.loading) refreshGitLabWorkItem(page, wakeWsl = false)
                is Page.GitLabMRReviewersPage -> {
                    if (page.users == null && !page.loading) refreshGitLabAssignableUsers(page)
                    if (!page.loadedDetails) {
                        val repoId = page.project.repoId
                        if (repoId != null) {
                            page.loadedDetails = true
                            val seq = ++page.detailsSeq
                            directory.loadGitLabWorkItemDetails(
                                page.project.host,
                                repoId,
                                "mr",
                                page.iid,
                                projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
                                wakeWslDistro = true,
                                onError = {},
                            ) { full ->
                                if (destroyed || link.directory !== directory || full == null || seq != page.detailsSeq || page.updatingUserId != null) return@loadGitLabWorkItemDetails
                                page.details = full
                                page.item = full.item
                                val ref = full.item.projectRef
                                pages.filterIsInstance<Page.GitLabWorkItemPage>().forEach { parent ->
                                    val parentRef = parent.details?.item?.projectRef ?: parent.item?.projectRef
                    val sameRef = ref == null || parentRef == null || parentRef == ref
                                    if (parent.project.host.id == page.project.host.id && parent.itemType == "mr" && parent.iid == page.iid && parent.project.repoId == repoId && sameRef) {
                                        parent.details = full
                                        parent.item = full.item
                                    }
                                }
                                redraw()
                            }
                        }
                    }
                }
                is Page.GitLabJobTracePage -> if (page.result == null && !page.loading) refreshGitLabJobTrace(page)
                is Page.SuggestionPage -> if (page.suggestion.isNew) directory.markUpNextSeen(page.bot)
                is Page.Coders -> {
                    if (!directory.loading) directory.loadCoders()
                    val primaryHost = directory.host(null) ?: Host(null, "")
                    directory.listTerminals(primaryHost, onError = {}) { terminals ->
                        if (destroyed || link.directory !== directory || page !in pages) return@listTerminals
                        page.liveTerminals = terminals
                        redraw()
                    }
                }
                is Page.RestartResumablePage -> refreshRestartResumable(page)
                is Page.SharedBotsPage -> if (page.list == null && !page.loading) refreshSharedBots(page)
                is Page.RelayedWorktreesPage -> if ((page.result == null || page.watchReleased) && !page.loading) {
                    page.watchReleased = false
                    refreshRelayedWorktrees(page)
                }
                is Page.SessionTabsPage -> {
                    if (page.snapshot == null && !page.loading) refreshSessionTabs(page)
                    val hostStr = page.project.host.id.orEmpty()
                    if (page.shellChoices.isEmpty()) {
                        directory.terminalShellChoices(hostStr, page.project.id, onError = {}) { choices ->
                            if (destroyed || link.directory !== directory || page !in pages) return@terminalShellChoices
                            page.shellChoices = choices.shells
                            redraw()
                        }
                    }
                    if (page.tabsStreamId == null) {
                        var streamEnded = false
                        val sid = directory.subscribeSessionTabs(
                            host = hostStr,
                            worktree = page.project.id,
                            onError = {
                                streamEnded = true
                                if (destroyed || link.directory !== directory || page !in pages) return@subscribeSessionTabs
                                page.tabsStreamId = null
                            },
                        ) { event ->
                            if (destroyed || link.directory !== directory || page !in pages) return@subscribeSessionTabs
                            when (event) {
                                is SessionTabsStreamEvent.Snapshot -> {
                                    page.snapshot = event.snapshot
                                    page.tabs = event.snapshot.tabs
                                    scheduleRedraw()
                                }
                                is SessionTabsStreamEvent.Updated -> {
                                    page.snapshot = event.snapshot
                                    page.tabs = event.snapshot.tabs
                                    scheduleRedraw()
                                }
                                SessionTabsStreamEvent.End -> {
                                    streamEnded = true
                                    page.tabsStreamId = null
                                }
                            }
                        }
                        if (!streamEnded && sid.isNotEmpty()) page.tabsStreamId = sid
                    }
                    directory.recordFeatureInteraction(FEATURE_INTERACTION_TERMINAL_TABS)
                }
                is Page.MarkdownTabPage -> if (page.doc == null && !page.loading) refreshMarkdownTab(page)
                is Page.Projects -> {
                    if (!directory.loading) directory.loadCoders(includeRestartResumable = false)
                    val primaryHost = directory.host(null) ?: Host(null, "")
                    fun maybeLoadRepoIcons() {
                        val ids = buildList {
                            directory.repos.orEmpty().mapNotNullTo(this) { directory.iconIdOf(it) }
                            directory.projects.orEmpty().mapNotNullTo(this) { directory.iconIdOf(it) }
                            addAll(directory.repoIconIds.values)
                        }.mapNotNull { it.trim().ifEmpty { null } }
                            .distinct()
                            .filter { it !in page.requestedIconIds }
                            .take(16)
                        if (ids.isEmpty()) return
                        page.requestedIconIds.addAll(ids)
                        directory.loadRepoIcons(
                            ids,
                            onError = {
                                if (destroyed || link.directory !== directory) return@loadRepoIcons
                                page.requestedIconIds.removeAll(ids.toSet())
                            },
                        ) { icons ->
                            if (destroyed || link.directory !== directory || page !in pages || icons.isEmpty()) return@loadRepoIcons
                            page.repoIcons = page.repoIcons + icons
                            for ((id, dataUrl) in icons) {
                                val existing = page.repoIconBitmaps[id]
                                if (existing != null && !existing.isRecycled) continue
                                if (dataUrl.length > MAX_REPO_ICON_BASE64_CHARS) continue
                                val bitmap = decodeRepoIcon(dataUrl) ?: continue
                                val previous = page.repoIconBitmaps.put(id, bitmap)
                                if (previous != null && previous !== bitmap && !previous.isRecycled) {
                                    previous.recycle()
                                }
                            }
                            redraw()
                        }
                    }
                    directory.loadRepos {
                        if (!destroyed && link.directory === directory && page in pages) maybeLoadRepoIcons()
                    }
                    maybeLoadRepoIcons()
                    directory.loadOrcaProjects(primaryHost, onError = {}) { projects ->
                        if (destroyed || link.directory !== directory) return@loadOrcaProjects
                        page.orcaProjects = projects
                        maybeLoadRepoIcons()
                        redraw()
                    }
                    directory.loadProjectGroups(primaryHost, onError = {}) { groups ->
                        if (destroyed || link.directory !== directory) return@loadProjectGroups
                        page.projectGroups = groups
                        redraw()
                    }
                    directory.loadProjectHostSetups(primaryHost, onError = {}) { setups ->
                        if (destroyed || link.directory !== directory) return@loadProjectHostSetups
                        page.hostSetups = setups
                        redraw()
                    }
                    directory.loadFolderWorkspaces(primaryHost, onError = {}) { workspaces ->
                        if (destroyed || link.directory !== directory) return@loadFolderWorkspaces
                        page.folderWorkspaces = workspaces
                        redraw()
                    }
                    directory.loadMobileProjectSections(onError = {}) { catalog ->
                        if (destroyed || link.directory !== directory) return@loadMobileProjectSections
                        page.projectSections = catalog
                        redraw()
                    }
                    directory.listAllSessionTabs(primaryHost, onError = {}) { tabs ->
                        if (destroyed || link.directory !== directory) return@listAllSessionTabs
                        page.allTabs = tabs
                        redraw()
                    }
                    if (!page.uiFiltersLoaded) {
                        directory.loadUiFilters(onError = {}) { filters ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadUiFilters
                            page.showActiveOnly = filters.showActiveOnly
                            page.hideSleepingWorkspaces = filters.hideSleepingWorkspaces
                            page.hideWorkspacesFromOtherDevices = filters.hideWorkspacesFromOtherDevices
                            page.otherDevicesFilterSupported = filters.otherDevicesSupported
                            page.uiFiltersLoaded = true
                            redraw()
                        }
                    }
                    directory.loadUnseenBotChats(primaryHost.id.orEmpty(), onError = {}) { unseen ->
                        if (destroyed || link.directory !== directory || page !in pages) return@loadUnseenBotChats
                        page.unseenByBotId = unseen.counts
                        redraw()
                    }
                    if (page.allTabsStreamId == null) {
                        var streamEnded = false
                        val sid = directory.subscribeAllSessionTabs(
                            host = primaryHost.id.orEmpty(),
                            onError = {
                                streamEnded = true
                                if (destroyed || link.directory !== directory || page !in pages) return@subscribeAllSessionTabs
                                page.allTabsStreamId = null
                            },
                        ) { event ->
                            if (destroyed || link.directory !== directory || page !in pages) return@subscribeAllSessionTabs
                            when (event) {
                                is SessionTabsAllStreamEvent.Snapshots -> {
                                    val next = if (event.authoritative) HashMap() else HashMap(page.liveTabCountsByWorktree)
                                    for (snap in event.snapshots) {
                                        val wt = snap.worktree?.trim()?.ifEmpty { null } ?: continue
                                        next[wt] = snap.tabs.size
                                    }
                                    page.liveTabCountsByWorktree = next
                                    scheduleRedraw()
                                }
                                is SessionTabsAllStreamEvent.Updated -> {
                                    val wt = event.snapshot.worktree?.trim()?.ifEmpty { null }
                                    if (wt != null) {
                                        page.liveTabCountsByWorktree = page.liveTabCountsByWorktree + (wt to event.snapshot.tabs.size)
                                        scheduleRedraw()
                                    }
                                }
                                is SessionTabsAllStreamEvent.Removed -> {
                                    page.liveTabCountsByWorktree = page.liveTabCountsByWorktree - event.worktree
                                    scheduleRedraw()
                                }
                                SessionTabsAllStreamEvent.End -> {
                                    streamEnded = true
                                    page.allTabsStreamId = null
                                }
                            }
                        }
                        if (!streamEnded && sid.isNotEmpty()) page.allTabsStreamId = sid
                    }
                }
                is Page.StartCoder -> {
                    loadAgents(page, directory)
                    if (page.project.createInRepo) {
                        val repoId = page.project.repoId ?: page.project.id
                        if (repoId.isNotBlank()) {
                            directory.prefetchWorktreeCreateBase(page.project.host, repoId, onError = {}, onDone = {})
                        }
                    }
                    val isFolder = page.project.id.startsWith("folder:") && !page.project.createInRepo
                    if (isFolder) {
                        if (!page.loadingTaskFolder) refreshTaskFolder(page)
                        page.gitLoaded = true
                        page.upstreamLoaded = true
                    } else {
                        if (!page.gitLoaded) {
                            page.gitLoaded = true
                            directory.loadGitStatus(page.project) { summary ->
                                if (destroyed || link.directory !== directory) return@loadGitStatus
                                page.git = summary
                                redraw()
                            }
                        }
                        if (!page.upstreamLoaded) {
                            refreshGitUpstream(page, directory)
                        }
                    }
                    if (!page.prLoaded) {
                        page.prLoaded = true
                        directory.loadPrForBranch(page.project) { pr ->
                            if (destroyed || link.directory !== directory) return@loadPrForBranch
                            page.pr = pr
                            redraw()
                        }
                    }
                    if (!page.hostedReviewLoaded) {
                        page.hostedReviewLoaded = true
                        directory.loadHostedReviewForBranch(
                            page.project,
                            onError = {},
                        ) { review ->
                            if (destroyed || link.directory !== directory) return@loadHostedReviewForBranch
                            page.hostedReview = review
                            if (page.pr == null && review != null && review.provider == "github") {
                                page.pr = review.toPullRequest()
                            }
                            redraw()
                        }
                    }
                    if (page.project.host.id == null && !page.project.createInRepo && !page.muteLoaded) {
                        page.muteLoaded = true
                        directory.loadUiMuteState(
                            onError = {
                                if (destroyed || link.directory !== directory) return@loadUiMuteState
                                page.muteLoaded = false
                            },
                        ) { map ->
                            if (destroyed || link.directory !== directory) return@loadUiMuteState
                            page.muteSupported = map != null
                            page.muted = map?.get(page.project.id) == true
                            redraw()
                        }
                    }
                }
                is Page.IssuesPage -> {
                    val wantedQuery = page.query
                    if (page.issues == null && page.problem == null) {
                        directory.loadRepoIssues(
                            page.project,
                            query = wantedQuery,
                            onError = { why ->
                                if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoIssues
                                page.problem = why
                                redraw()
                            },
                        ) { issues ->
                            if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoIssues
                            page.issues = issues
                            redraw()
                        }
                    }
                    if (page.totalCount == null && page.problem == null) {
                        val cSeq = ++page.countSeq
                        directory.countGitHubWorkItems(page.project, "issue", wantedQuery, onError = {}) { count ->
                            if (destroyed || link.directory !== directory || page.query != wantedQuery || cSeq != page.countSeq) return@countGitHubWorkItems
                            page.totalCount = count
                            redraw()
                        }
                    }
                }
                is Page.IssuePage -> {
                    if (page.issue == null && page.problem == null) {
                        directory.loadIssue(
                            page.project,
                            page.number,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadIssue
                                page.problem = why
                                redraw()
                            },
                        ) { issue ->
                            if (destroyed || link.directory !== directory) return@loadIssue
                            page.issue = issue
                            redraw()
                        }
                    }
                }
                is Page.IssueLabelsPage -> {
                    if (page.labels == null && page.problem == null) {
                        directory.loadRepoLabels(
                            page.project,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadRepoLabels
                                page.problem = why
                                redraw()
                            },
                        ) { labels ->
                            if (destroyed || link.directory !== directory) return@loadRepoLabels
                            page.labels = labels
                            redraw()
                        }
                    }
                }
                is Page.IssueAssigneesPage -> {
                    if (page.users == null && page.problem == null) {
                        directory.loadAssignableUsers(
                            page.project,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadAssignableUsers
                                page.problem = why
                                redraw()
                            },
                        ) { users ->
                            if (destroyed || link.directory !== directory) return@loadAssignableUsers
                            page.users = users
                            redraw()
                        }
                    }
                }
                is Page.LinearIssuesPage -> {
                    if (page.issues == null && page.problem == null && !page.loading) {
                        loadLinearIssues(page, directory)
                    }
                    if (page.teams == null) {
                        val tSeq = ++page.teamsSeq
                        directory.loadLinearTeams(onError = {}) { teams ->
                            if (destroyed || link.directory !== directory || tSeq != page.teamsSeq) return@loadLinearTeams
                            page.teams = teams
                            redraw()
                        }
                    }
                    if (!page.statusLoaded) {
                        page.statusLoaded = true
                        directory.loadLinearStatus(onError = {
                            if (destroyed || link.directory !== directory) return@loadLinearStatus
                            page.statusLoaded = false
                        }) { status ->
                            if (destroyed || link.directory !== directory) return@loadLinearStatus
                            page.status = status
                            redraw()
                        }
                    }
                }
                is Page.LinearIssuePage -> {
                    val loaded = page.issue
                    val trackerHost = directory.host(null) ?: Host(null, "")
                    fun loadIssueContext(wsId: String?) {
                        directory.loadLinearIssueContext(trackerHost, page.identifier, workspaceId = wsId, onError = {}) { ctx ->
                            if (destroyed || link.directory !== directory || page !in pages || ctx == null) return@loadLinearIssueContext
                            page.context = ctx
                            redraw()
                        }
                    }
                    if ((loaded == null || page.needsFullIssue) && page.problem == null) {
                        directory.loadLinearIssue(
                            page.identifier,
                            workspaceId = page.workspaceId ?: page.issue?.workspaceId,
                            onError = { why ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadLinearIssue
                                page.problem = why
                                redraw()
                            },
                        ) { issue ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadLinearIssue
                            page.issue = issue
                            page.needsFullIssue = false
                            if (page.workspaceId == null) page.workspaceId = issue.workspaceId
                            redraw()
                            loadIssueContext(issue.workspaceId ?: page.workspaceId)
                            directory.loadLinearComments(
                                issue,
                                onError = { why ->
                                    if (destroyed || link.directory !== directory || page !in pages) return@loadLinearComments
                                    page.commentsError = why
                                    redraw()
                                },
                            ) { comments ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadLinearComments
                                page.comments = comments
                                redraw()
                            }
                            directory.loadLinearTeamStates(issue, onError = {}) { states ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadLinearTeamStates
                                page.states = states
                                redraw()
                            }
                        }
                    } else if (loaded != null) {
                        if (page.context == null) {
                            loadIssueContext(page.workspaceId ?: loaded.workspaceId)
                        }
                        if (page.comments == null && page.commentsError == null) {
                            directory.loadLinearComments(
                                loaded,
                                onError = { why ->
                                    if (destroyed || link.directory !== directory || page !in pages) return@loadLinearComments
                                    page.commentsError = why
                                    redraw()
                                },
                            ) { comments ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadLinearComments
                                page.comments = comments
                                redraw()
                            }
                        }
                        if (page.states == null) {
                            directory.loadLinearTeamStates(loaded, onError = {}) { states ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadLinearTeamStates
                                page.states = states
                                redraw()
                            }
                        }
                    }
                }
                is Page.PrsPage -> {
                    if (page.prs == null && page.problem == null) {
                        refreshRepoPrs(page)
                    } else if (page.totalCount == null && page.problem == null) {
                        val wantedQuery = page.query
                        val cSeq = ++page.countSeq
                        directory.countGitHubWorkItems(page.project, "pr", wantedQuery, onError = {}) { count ->
                            if (destroyed || link.directory !== directory || page.query != wantedQuery || cSeq != page.countSeq) return@countGitHubWorkItems
                            page.totalCount = count
                            redraw()
                        }
                    }
                }
                is Page.PrPage -> {
                    if (page.needsDetails || (page.pr.files.isEmpty() && page.pr.pullRequestId == null)) {
                        val number = page.pr.number
                        directory.loadPrDetails(page.project, number, onError = {}) { full ->
                            if (destroyed || link.directory !== directory || page !in pages || page.pr.number != number) return@loadPrDetails
                            page.pr = mergePrDetails(page.pr, full)
                            page.needsDetails = false
                            redraw()
                        }
                    }
                    if (page.checks == null && page.problem == null) {
                        directory.loadPrChecks(
                            page.project,
                            page.pr,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadPrChecks
                                page.problem = why
                                redraw()
                            },
                        ) { checks ->
                            if (destroyed || link.directory !== directory) return@loadPrChecks
                            page.checks = checks
                            redraw()
                        }
                    }
                    if (page.comments == null && page.commentsError == null) {
                        directory.loadPrComments(
                            page.project,
                            page.pr,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadPrComments
                                page.commentsError = why
                                redraw()
                            },
                        ) { comments ->
                            if (destroyed || link.directory !== directory) return@loadPrComments
                            page.comments = comments
                            redraw()
                        }
                    }
                }
                is Page.PrReviewersPage -> {
                    if (page.users == null && page.problem == null) {
                        directory.loadAssignableUsers(
                            page.project,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadAssignableUsers
                                page.problem = why
                                redraw()
                            },
                        ) { users ->
                            if (destroyed || link.directory !== directory) return@loadAssignableUsers
                            page.users = users
                            redraw()
                        }
                    }
                    if (!page.loadedDetails) {
                        page.loadedDetails = true
                        val number = page.pr.number
                        directory.loadPrDetails(page.project, number, onError = {}) { full ->
                            if (destroyed || link.directory !== directory || page !in pages || page.pr.number != number) return@loadPrDetails
                            page.pr = mergePrDetails(page.pr, full)
                            (pages.getOrNull(pages.size - 2) as? Page.PrPage)?.let { parent ->
                                if (parent.pr.number == full.number) parent.pr = mergePrDetails(parent.pr, full)
                            }
                            redraw()
                        }
                    }
                }
                is Page.PrCheckPage -> {
                    if (page.details == null && page.problem == null) {
                        directory.loadPrCheckDetails(
                            page.project,
                            page.check,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadPrCheckDetails
                                page.problem = why
                                redraw()
                            },
                        ) { details ->
                            if (destroyed || link.directory !== directory) return@loadPrCheckDetails
                            page.details = details
                            redraw()
                        }
                    }
                }
                is Page.DiffPage -> {
                    if (page.lines == null && page.problem == null) {
                        val onErr: (String) -> Unit = { why ->
                            if (!destroyed && link.directory === directory) {
                                page.problem = why
                                redraw()
                            }
                        }
                        val onDone: (List<DiffLine>, String?) -> Unit = { lines, note ->
                            if (!destroyed && link.directory === directory) {
                                page.lines = lines
                                page.note = note
                                redraw()
                            }
                        }
                        if (page.memberRootPath != null) {
                            directory.loadTaskFolderMemberDiff(page.project, page.memberRootPath, page.file.path, page.oldPath, page.memberUntracked, onErr, onDone)
                        } else if (page.branchCompare != null) {
                            directory.loadBranchDiff(page.project, page.branchCompare, page.file.path, page.oldPath, onErr, onDone)
                        } else if (page.commitOid != null) {
                            directory.loadCommitDiff(page.project, page.commitOid, page.parentOid, page.file.path, page.oldPath, onErr, onDone)
                        } else {
                            directory.loadFileDiff(page.project, page.file, onErr, onDone)
                        }
                    }
                }
                is Page.BranchComparePage -> {
                    if (page.compare == null && page.problem == null) {
                        directory.loadBranchCompare(
                            page.project,
                            page.baseRef,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadBranchCompare
                                page.problem = why
                                redraw()
                            },
                        ) { compare ->
                            if (destroyed || link.directory !== directory) return@loadBranchCompare
                            page.compare = compare
                            redraw()
                        }
                    }
                }
                is Page.FilesPage -> {
                    if (page.entries == null && page.problem == null) {
                        directory.loadDir(
                            page.project,
                            page.relativePath,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadDir
                                page.problem = why
                                redraw()
                            },
                        ) { entries, hasMore ->
                            if (destroyed || link.directory !== directory) return@loadDir
                            page.entries = entries
                            page.hasMore = hasMore
                            redraw()
                            if (!page.project.createInRepo && !page.project.id.startsWith("folder:")) {
                                val prefix = page.relativePath.trim('/')
                                val paths = entries.take(40).map { item ->
                                    if (prefix.isEmpty()) item.name else "$prefix/${item.name}"
                                }
                                if (paths.isNotEmpty()) {
                                    directory.checkGitIgnored(page.project, paths, onError = {}) { ignored ->
                                        if (destroyed || link.directory !== directory) return@checkGitIgnored
                                        if (ignored != page.ignoredPaths) {
                                            page.ignoredPaths = ignored
                                            redraw()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                is Page.TerminalPage -> {
                    page.coder.paneKey?.let { directory.markCoderRead(page.coder.host, it, page.coder.sortAt) }
                    directory.touchWorkerTerminal(
                        host = page.coder.host.id.orEmpty(),
                        terminal = page.handle,
                        paneKey = page.coder.paneKey,
                        sessionId = page.coder.sessionId.takeIf { it != page.handle },
                    )
                    if (page.liveTranscriptOpen && page.transcriptStreamId == null) {
                        startTerminalTranscriptStream(page, directory)
                    }
                    if (page.output == null && page.problem == null && !page.loading) {
                        refreshTerminal(page)
                    } else {
                        val seq = page.loadSeq
                        if (page.agentStatus == null) {
                            directory.loadTerminalAgentStatus(page.coder.host, page.handle, onError = {}) { status ->
                                if (destroyed || link.directory !== directory || seq != page.loadSeq || status == null) return@loadTerminalAgentStatus
                                page.agentStatus = status
                                redraw()
                            }
                        }
                        if (page.linkedLinear == null) {
                            directory.resolveCurrentLinearIssue(page.coder.host, terminalHandle = page.handle, onError = {}) { linearLink ->
                                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@resolveCurrentLinearIssue
                                page.linkedLinear = linearLink
                                redraw()
                            }
                        }
                        if (page.runningAgentDirect == null) {
                            directory.isTerminalRunningAgent(page.coder.host, page.handle, onError = {}) { running ->
                                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@isTerminalRunningAgent
                                page.runningAgentDirect = running
                                redraw()
                            }
                        }
                    }
                    if (page.quickCommands == null) {
                        val seq = page.loadSeq
                        directory.loadTerminalQuickCommands(onError = {}) { commands ->
                            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadTerminalQuickCommands
                            page.quickCommands = commands
                            redraw()
                        }
                    }
                    if (!page.autoRestoreFitLoaded) {
                        val seq = ++page.autoRestoreFitSeq
                        directory.loadTerminalAutoRestoreFit(
                            onError = {
                                if (destroyed || link.directory !== directory || seq != page.autoRestoreFitSeq) return@loadTerminalAutoRestoreFit
                                page.autoRestoreFitLoaded = true
                                redraw()
                            },
                        ) { fit ->
                            if (destroyed || link.directory !== directory || seq != page.autoRestoreFitSeq) return@loadTerminalAutoRestoreFit
                            page.autoRestoreFitLoaded = true
                            page.autoRestoreFitMs = fit.ms
                            redraw()
                        }
                    }
                }
                is Page.FilePreviewPage -> {
                    val seq = ++page.loadSeq
                    page.loadingChunk = false
                    if (page.artifactGrantId == null) {
                        directory.statFile(page.project, page.relativePath, onError = {}) { info ->
                            if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq || info == null) return@statFile
                            page.stat = info
                            redraw()
                        }
                        fun loadRawFallback(previewError: String?) {
                            if (page.rawRead != null) {
                                if (previewError != null) {
                                    page.problem = previewError
                                    redraw()
                                }
                                return
                            }
                            directory.readWorkspaceFile(
                                page.project,
                                page.relativePath,
                                onError = {
                                    if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@readWorkspaceFile
                                    if (previewError != null) {
                                        page.problem = previewError
                                        redraw()
                                    }
                                },
                            ) { res ->
                                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@readWorkspaceFile
                                if (res != null) {
                                    page.rawRead = res
                                    page.chunkingAllowed = page.focusLine == null
                                    page.chunkOffset = res.content.toByteArray(Charsets.UTF_8).size
                                    page.chunkBytes = ByteArray(0)
                                    page.extraChunkText = ""
                                    page.chunkEof = !res.truncated
                                } else if (previewError != null) {
                                    page.problem = previewError
                                }
                                redraw()
                            }
                        }
                        if (page.preview == null && page.problem == null) {
                            directory.loadFilePreview(
                                page.project,
                                page.relativePath,
                                focusLine = page.focusLine,
                                onError = { why ->
                                    if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@loadFilePreview
                                    loadRawFallback(why)
                                },
                            ) { preview ->
                                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@loadFilePreview
                                page.preview = preview
                                val text = preview.text
                                if (!preview.isBinary && text != null) {
                                    page.chunkingAllowed = page.focusLine == null
                                    page.chunkOffset = if (page.focusLine == null) text.toByteArray(Charsets.UTF_8).size else 0
                                    page.chunkBytes = ByteArray(0)
                                    page.extraChunkText = ""
                                    page.chunkEof = !preview.truncated
                                } else if (!preview.isBinary) {
                                    loadRawFallback(null)
                                }
                                val b64 = preview.imageBase64
                                if (b64 != null) {
                                    if (destroyed || page !in pages || seq != page.loadSeq) return@loadFilePreview
                                    if (b64.length > MAX_RASTER_BASE64_CHARS) {
                                        setPreviewShot(page, Shot.Lost("This image is too large for the watch"))
                                    } else {
                                        setPreviewShot(page, Shot.Coming)
                                        val expectedPreview = preview
                                        val screenWidth = resources.displayMetrics.widthPixels
                                        try {
                                            photoLoader.execute {
                                                if (destroyed || page !in pages || seq != page.loadSeq) return@execute
                                                val bytes = try {
                                                    java.util.Base64.getDecoder().decode(b64)
                                                } catch (_: IllegalArgumentException) {
                                                    null
                                                } catch (_: OutOfMemoryError) {
                                                    null
                                                }
                                                val bitmap = bytes?.let {
                                                    try {
                                                        Photo.decode(it, screenWidth)
                                                    } catch (_: OutOfMemoryError) {
                                                        null
                                                    }
                                                }
                                                main.post {
                                                    if (destroyed || page !in pages || seq != page.loadSeq || page.preview !== expectedPreview) {
                                                        if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                                                        return@post
                                                    }
                                                    setPreviewShot(
                                                        page,
                                                        if (bitmap != null) Shot.Here(bitmap) else Shot.Lost("The watch can't show this image"),
                                                    )
                                                    redraw()
                                                }
                                            }
                                        } catch (_: RejectedExecutionException) {
                                            if (!destroyed && page in pages && seq == page.loadSeq && page.preview === expectedPreview) {
                                                setPreviewShot(page, Shot.Lost("The watch can't show this image"))
                                                redraw()
                                            }
                                        }
                                    }
                                }
                                redraw()
                            }
                        }
                    }
                }
                is Page.CommitsPage -> {
                    if (page.commits == null && page.problem == null) {
                        directory.loadCommits(
                            page.project,
                            onError = { why ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadCommits
                                page.problem = why
                                redraw()
                            },
                        ) { commits ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadCommits
                            page.commits = commits
                            redraw()
                        }
                    }
                }
                is Page.CommitPage -> {
                    val oid = page.commit.oid
                    if (page.compare == null && page.problem == null) {
                        if (oid == null) {
                            page.problem = "Commit details unavailable"
                            redraw()
                        } else {
                            directory.loadCommitCompare(
                                page.project,
                                oid,
                                onError = { why ->
                                    if (destroyed || link.directory !== directory || page !in pages) return@loadCommitCompare
                                    page.problem = why
                                    redraw()
                                },
                            ) { compare ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadCommitCompare
                                page.compare = compare
                                redraw()
                            }
                        }
                    }
                    if (page.remoteUrl == null && oid != null && FULL_OID.matches(oid)) {
                        directory.loadRemoteCommitUrl(page.project, oid, onError = {}) { url ->
                            if (destroyed || link.directory !== directory || page !in pages || url == null) return@loadRemoteCommitUrl
                            page.remoteUrl = url
                            redraw()
                        }
                    }
                }
                is Page.BranchesPage -> {
                    if (page.branches == null && page.problem == null) {
                        directory.loadBranches(
                            page.project,
                            onError = { why ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadBranches
                                page.problem = why
                                redraw()
                            },
                        ) { branches ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadBranches
                            page.branches = branches
                            redraw()
                        }
                    }
                }
                is Page.AutomationPage -> {
                    link.bots.find { it.bot.key == page.bot.key }?.let { directory.loadAutomations(it.bot) }
                    if (page.detail == null && !page.loadingDetail) refreshAutomationDetail(page)
                    if (page.runs == null && page.runsProblem == null) loadAutomationRuns(page, directory)
                }
                is Page.NewAutomationPage -> Unit
                is Page.MemoryPage -> {
                    if (page.facts == null) loadMemoryFacts(page, directory)
                    if (page.topics == null) loadMemoryTopics(page, directory)
                    if (page.rows == null && page.problem == null) loadMemoryHistory(page, directory)
                    if (page.tidyUp == null) loadTidyUp(page, directory)
                }
                is Page.BotNotePage -> {
                    if (page.content == null && !page.missing && page.problem == null) loadBotNote(page, directory)
                }
                is Page.ToolsPage -> {
                    if (page.tools == null && page.problem == null) loadBotTools(page, directory)
                    if (page.toolsContext == null) {
                        directory.loadBotToolsContext(page.bot.host, botId = page.bot.id, onError = {}) { ctx ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadBotToolsContext
                            page.toolsContext = ctx
                            redraw()
                        }
                    }
                    if (hasHostCap(directory, page.bot.host, GOOGLE_CONNECT_CAP) && page.googleStatus == null) {
                        directory.loadGoogleStatus(
                            host = page.bot.host.id.orEmpty(),
                            check = false,
                            onError = {},
                        ) { status ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadGoogleStatus
                            page.googleStatus = status
                            redraw()
                        }
                    }
                }
                is Page.SkillsPage -> {
                    if (page.skills == null && !page.loading) refreshSkills(page)
                    if (page.scannedSkillProjects == null) {
                        fun runScan() {
                            val repoIds = directory.repos.orEmpty()
                                .filter { it.host.id == page.bot.host.id }
                                .mapNotNull { it.repoId ?: it.id.takeIf { id -> id.isNotBlank() && !id.startsWith("folder:") } }
                                .distinct()
                            directory.scanBotSkillProjects(page.bot.host, repoIds, botId = page.bot.id, onError = {}) { scan ->
                                if (destroyed || link.directory !== directory || page !in pages) return@scanBotSkillProjects
                                page.scannedSkillProjects = scan
                                redraw()
                            }
                        }
                        if (directory.repos == null) {
                            directory.loadRepos {
                                if (!destroyed && link.directory === directory && page in pages && page.scannedSkillProjects == null) runScan()
                            }
                        } else {
                            runScan()
                        }
                    }
                }
                is Page.GroupsPage -> {
                    if (page.groups == null && page.problem == null) {
                        directory.loadGroups(
                            page.host,
                            onError = { why ->
                                if (destroyed || link.directory !== directory) return@loadGroups
                                page.problem = why
                                redraw()
                            },
                        ) { groups ->
                            if (destroyed || link.directory !== directory) return@loadGroups
                            page.groups = groups
                            redraw()
                        }
                    }
                }
                is Page.NewGroupPage -> Unit
                is Page.GroupChatPage -> {
                    if (page.transcript == null && page.problem == null) refreshGroup(page)
                }
                is Page.VaultPage -> {
                    if (page.sessions == null && page.problem == null) refreshVault(page)
                    if (page.searchStatus == null) loadVaultSearchStatus(page, userInitiated = false)
                }
                is Page.VaultSessionPage -> Unit
                is Page.WebhooksPage -> {
                    if (page.hooks == null && page.problem == null) refreshWebhooks(page)
                }
                is Page.WebhookPage -> {
                    if (page.calls == null && page.problem == null) refreshWebhookCalls(page)
                }
                is Page.AccessRequestsPage -> {
                    if ((page.requests == null || page.pairedAsks == null) && !page.loading) refreshAccessRequests(page)
                }
                is Page.AccessRequestPage -> Unit
                is Page.PairedServerAskPage -> Unit
                is Page.JiraIssuesPage -> {
                    if (page.issues == null && !page.loading && page.problem == null) loadJiraIssues(page, directory)
                    if (!page.statusLoaded) {
                        page.statusLoaded = true
                        directory.loadJiraStatus(onError = {
                            if (destroyed || link.directory !== directory) return@loadJiraStatus
                            page.statusLoaded = false
                        }) { status ->
                            if (destroyed || link.directory !== directory) return@loadJiraStatus
                            page.status = status
                            redraw()
                        }
                    }
                    if (!page.savingFilters) {
                        val primaryHost = directory.host(null) ?: Host(null, "")
                        val fSeq = ++page.filterSeq
                        directory.loadJiraQuickFilters(primaryHost, onError = {}) { filters ->
                            if (destroyed || link.directory !== directory || page.filterSeq != fSeq || page.savingFilters) return@loadJiraQuickFilters
                            val prevStatuses = page.quickFilters?.statuses.orEmpty()
                            page.quickFilters = filters
                            if (page.query == null && filters.statuses.isNotEmpty() && filters.statuses != prevStatuses) {
                                loadJiraIssues(page, directory)
                            } else {
                                redraw()
                            }
                        }
                        directory.loadJiraSavedFilters(primaryHost, onError = {}) { saved ->
                            if (destroyed || link.directory !== directory || page.filterSeq != fSeq || page.savingFilters) return@loadJiraSavedFilters
                            val prevActiveId = page.savedFilters?.activeFilterId
                            page.savedFilters = saved
                            if (page.query == null && saved.activeFilterId != null && saved.activeFilterId != prevActiveId) {
                                loadJiraIssues(page, directory)
                            } else {
                                redraw()
                            }
                        }
                    }
                }
                is Page.JiraIssuePage -> {
                    if (page.comments == null && page.problem == null) refreshJiraIssue(page)
                }
                is Page.ActivityPage -> directory.loadAutomations(page.bot)
                is Page.LookAroundPage -> link.bots.find { it.bot.key == page.bot.key }?.let { page.bot = it.bot }
                is Page.More -> link.bots.find { it.bot.key == page.key }?.let {
                    directory.loadItems(it.bot)
                    directory.loadAutomations(it.bot)
                    if (page.roster == null) {
                        directory.loadBotRoster(it.bot.host, onError = {}) { roster ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadBotRoster
                            page.roster = roster
                            redraw()
                        }
                    }
                    if (page.agentChoices == null) {
                        directory.loadBotAgentChoices(it.bot.host, onError = {}) { choices ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadBotAgentChoices
                            page.agentChoices = choices
                            redraw()
                        }
                    }
                    if (page.ownWork == null) {
                        directory.loadOwnBotChats(it.bot.host, botIds = listOf(it.bot.id), onError = {}) { own ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadOwnBotChats
                            page.ownWork = own
                            redraw()
                        }
                    }
                    if (page.shareStatus == null) {
                        directory.loadBotShareStatus(it.bot.host, botId = it.bot.id, onError = {}) { status ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadBotShareStatus
                            page.shareStatus = status
                            redraw()
                        }
                    }
                    if (page.importSources == null) {
                        directory.loadBotImportSources(it.bot.host, onError = {}) { sources ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadBotImportSources
                            page.importSources = sources
                            redraw()
                        }
                    }
                }
                is Page.ItemPage -> loadItem(page, directory)
                is Page.ChatPage -> {
                    val sid = page.sessionId
                    if (!page.isHome && sid != null && !Coder.isCoder(page.bot.id)) directory.markChatSeen(page.bot, sid)
                    page.paneKey?.let { directory.markCoderRead(page.bot.host, it, page.sortAt) }
                    directory.ensureStatusFeed(page.bot.host)
                    openChat(page)
                    if (!page.isHome && !Coder.isCoder(page.bot.id) && page.chat?.sessionId != null) refreshSlackMirrorLink(page)
                    maybeLoadWorkerAutoClose(page)
                    scheduleAutoCloseTick(page)
                }
            }
        }
        redraw()
    }

    override fun rescueDrafts() {
        rescueActiveChatDraft(includeLiveUnsent = true)
    }

    private fun rescueActiveChatDraft(includeLiveUnsent: Boolean = true) {
        (pages.filterIsInstance<Page.ChatPage>() + homes.values).distinct().forEach { p ->
            if (p.draft.isNullOrBlank()) {
                p.draft = p.chat?.takeStoppedUnsent()?.takeIf { it.isNotBlank() }
                    ?: if (includeLiveUnsent) {
                        p.chat?.unsent?.takeIf { it.isNotBlank() }
                            ?: hub.unsentTextFor(p.bot.key, p.sessionId, p.fresh)
                    } else {
                        null
                    }
            }
        }
    }

    override fun connected() {
        val swapped = lastDirectory != null && lastDirectory !== link.directory
        lastDirectory = link.directory
        if (swapped) {
            rescueActiveChatDraft()
            resetTransientLoading()
        }
        link.directory?.refresh()
        enter(page)
    }

    /** Bots change by themselves, so look again now and then while someone is watching. */
    private fun lookAgain() {
        if (destroyed || !started) return
        link.directory?.refresh()
        (page as? Page.GroupChatPage)?.let {
            if (!it.sending && !it.stopping && !it.creatingThread) refreshGroup(it)
        }
        main.postDelayed(lookAgain, LOOK_MS)
    }

    override fun linkChanged() {
        val currentDirectory = link.directory
        val directorySwapped = lastDirectory != null && currentDirectory !== lastDirectory
        lastDirectory = currentDirectory
        if (link.problem != null || directorySwapped) {
            rescueActiveChatDraft()
            resetTransientLoading()
        }
        if (arrange()) enter(this.page)
        if (listenLater && pages.firstOrNull() is Page.ChatPage) {
            listenLater = false
            talk(pages.first() as Page.ChatPage)
        }
        if (currentDirectory?.hasResolvedHosts == true) {
            when (val active = this.page) {
                is Page.UpdatesPage -> if (!active.loading && active.statuses == null && active.problem == null) refreshUpdates(active)
                is Page.GitLabTodosPage -> if (!active.loading && active.todos == null && active.problem == null) refreshGitLabTodos(active, wakeWsl = false)
                is Page.GitLabWorkItemsPage -> if (!active.loading && active.items == null && active.problem == null) refreshGitLabWorkItems(active, wakeWsl = false)
                else -> Unit
            }
        }
        if (currentDirectory?.loading == false) {
            openTarget()
            // Its Home chat is known only now.
            (this.page as? Page.ChatPage)?.let {
                val homeSession = link.bots.find { state -> state.bot.key == it.bot.key }?.home?.sessionId
                if (it.isHome && it.chat?.sessionId == null && it.chat?.unsent == null && (it.chat == null || homeSession != null || directorySwapped)) {
                    openChat(it)
                }
            }
        }
        // Lists arrive in pieces that reorder them, so draw them once, or part of them if a computer is slow.
        if (currentDirectory?.loading != true) redraw() else if (!destroyed && started && !main.hasCallbacks(drawPart)) main.postDelayed(drawPart, SLOW_MS)
    }

    private fun scheduleRedraw(delayMs: Long = 120L) {
        if (destroyed || !started) return
        val target = SystemClock.elapsedRealtime() + delayMs
        if (drawScheduled && target >= drawDueAtMs) return
        main.removeCallbacks(drawSoon)
        drawScheduled = true
        drawDueAtMs = target
        main.postDelayed(drawSoon, delayMs)
    }

    override fun redraw() {
        if (destroyed) return
        if (drawScheduled) {
            main.removeCallbacks(drawSoon)
            drawScheduled = false
        }
        drawDueAtMs = 0L
        main.removeCallbacks(drawPart)
        val heard = voice.partial.takeIf { voice.listening }
        view.missed = passing == Mood.CONFUSED
        val assistant = if (page is Page.More) assistantHeld ?: isAssistant().also { assistantHeld = it } else assistantHeld ?: false
        view.show(page, critter().look, assistant)
        drainPendingRecycle()
        setMoods()
        val row = link.bots.map { state ->
            Agent(state.bot.key, critterOf(state.bot), asks = view.needs(state.bot, state, homeOf(state.bot)).isNotEmpty(), busy = state.chats.any { it.working && !it.closed })
        }
        screen.update(row.ifEmpty { listOf(Agent("", stranger, asks = false, busy = false)) }, index.coerceAtLeast(0), page.isDetail, heard)
        // Bots carry on with the screen off, so only a conversation keeps it lit.
        val talking = voice.listening || voice.speaking
        if (talking) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // On the first page a swipe should leave the app as usual, unless a Home subpanel or rewind confirm is open.
        val catchBack = pages.size > 1 || page.isDetail || (page as? Page.ChatPage)?.confirmingRewindItemId != null
        if (catchBack != catchesBack) {
            catchesBack = catchBack
            if (catchBack) {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, goBack)
            } else {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(goBack)
            }
        }
    }

    private fun setMoods() {
        stranger.mood = if (link.problem != null) Mood.WORRIED else if (voice.listening) Mood.LISTENING else Mood.WAKING
        val now = System.currentTimeMillis()
        link.bots.forEachIndexed { i, state -> critterOf(state.bot).mood = (if (i == index) moodHere() else null) ?: moodOf(state, now) }
    }

    /** What any bot is up to, as Orca lists it, the most pressing thing first. */
    private fun moodOf(state: BotState, now: Long): Mood {
        val open = state.chats.filterNot { it.closed }
        return when {
            link.problem != null -> Mood.WORRIED
            state.waitingCount > 0 -> Mood.ASKING
            open.any { it.replying } -> Mood.THINKING
            open.any { it.busyWith.isNotEmpty() } -> Mood.WORKING
            state.bot.paused -> Mood.ASLEEP
            open.isNotEmpty() && open.all { now - it.lastActiveAt > QUIET_MS } -> Mood.DOZY
            else -> Mood.IDLE
        }
    }

    /** What the current bot does in this conversation, or null when nothing is going on in it. */
    private fun moodHere(): Mood? {
        val page = page
        val chat = (page as? Page.ChatPage)?.chat
        val prompt = chat?.prompt?.takeIf { it != (page as Page.ChatPage).answered }
        return when {
            voice.listening -> Mood.LISTENING
            voice.speaking -> Mood.TALKING
            link.problem != null -> Mood.WORRIED
            passing != null -> passing
            page.draft != null -> Mood.EAGER
            chat?.problem != null || chat?.progress is Progress.Failed || page.problem != null -> Mood.SAD
            prompt is Prompt.Approve || prompt is Prompt.WorkerApprove -> Mood.ALERT
            prompt != null -> Mood.ASKING
            chat != null && chat.working -> Mood.THINKING
            page is Page.ItemPage && page.sending -> Mood.THINKING
            page is Page.StartCoder && page.starting -> Mood.THINKING
            else -> null
        }
    }

    private fun feel(mood: Mood, forMs: Long) {
        if (destroyed || !started) return
        passing = mood
        main.removeCallbacks(pass)
        main.postDelayed(pass, forMs)
        redraw()
    }

    private fun cheer() {
        if (destroyed || !started) return
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        feel(Mood.HAPPY, 2_200)
    }

    private fun buzzError() {
        view.performHapticFeedback(HapticFeedbackConstants.REJECT)
    }

    // Items

    private fun loadItem(page: Page.ItemPage, directory: BotDirectory) {
        directory.loadItem(
            page.bot,
            page.uid,
            onError = {
                if (destroyed || link.directory !== directory) return@loadItem
                failed(page, it)
            },
        ) { detail ->
            if (destroyed || link.directory !== directory) return@loadItem
            page.detail = detail
            directory.markItemsOpened(page.bot, detail.item.lastEventId)
            // Away, pictures cost mobile data, so each waits for a tap.
            if (!link.isAway) detail.question?.pictures?.take(MAX_PICTURES)?.forEach { loadPicture(page, it) }
            if (page.tell) {
                page.tell = false
                spoken(page)?.let(::say)
            }
            redraw()
        }
    }

    override fun loadPicture(page: Page.ItemPage, picture: Picture) {
        val directory = link.directory ?: return
        if (page.pictures[picture.path].let { it != null && it !is Shot.Lost }) return
        fun now(shot: Shot) {
            page.pictures[picture.path] = shot
            redraw()
        }
        now(Shot.Coming)
        directory.loadPicture(
            page.bot,
            picture,
            onError = {
                if (destroyed || link.directory !== directory || page !in pages) return@loadPicture
                now(Shot.Lost(if ("too_large" in it) "A picture is too big for the watch. See it in Orca." else "No picture. $it"))
            },
        ) { bytes ->
            if (destroyed || link.directory !== directory || page !in pages) return@loadPicture
            // Unpacking a large one takes long enough to be felt.
            try {
                photoLoader.execute {
                    if (destroyed || page !in pages) return@execute
                    val bitmap = try {
                        Photo.decode(bytes, resources.displayMetrics.widthPixels)
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                    main.post {
                        if (destroyed || page !in pages) {
                            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                            return@post
                        }
                        now(if (bitmap != null) Shot.Here(bitmap) else Shot.Lost("The watch can't show this picture"))
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Activity is being destroyed.
            }
        }
    }

    override fun answerItem(page: Page.ItemPage, text: String, asAnswer: Boolean) {
        val directory = link.directory ?: return failed(page, "Not connected to Orca")
        val question = if (asAnswer) page.detail?.question ?: return else null
        val requestId = page.request?.takeIf { it.first == text }?.second ?: BotDirectory.newRequestId()
        page.request = text to requestId
        page.sending = true
        page.problem = null
        redraw()
        directory.comment(page.bot, page.uid, text, question, requestId, onError = { failed(page, "Not sent. $it") }) {
            page.sending = false
            page.sent = true
            page.draft = null
            page.request = null
            page.answers.clear()
            cheer()
            say("Sent")
            directory.refresh()
            loadItem(page, directory)
        }
    }

    override fun moveItem(page: Page.ItemPage, status: String) = changeItem(page) { directory, onError, onDone ->
        directory.setStatus(page.bot, page.uid, status, onError, onDone)
    }

    override fun snoozeItem(page: Page.ItemPage, until: Long?) {
        val item = page.detail?.item ?: return failed(page, "Item not loaded")
        changeItem(page) { directory, onError, onDone ->
            directory.snooze(page.bot, item, until, onError, onDone)
        }
    }

    override fun clearItemAlert(page: Page.ItemPage) {
        val item = page.detail?.item ?: return failed(page, "Item not loaded")
        changeItem(page) { directory, onError, onDone ->
            directory.clearItemAlert(page.bot, item, onError, onDone)
        }
    }

    private fun changeItem(page: Page.ItemPage, change: (BotDirectory, (String) -> Unit, () -> Unit) -> Unit) {
        val directory = link.directory ?: return failed(page, "Not connected to Orca")
        page.sure = null
        page.snoozing = false
        page.changeScrolled = false
        page.sending = true
        page.problem = null
        redraw()
        change(
            directory,
            { why ->
                if (!destroyed && link.directory === directory) failed(page, "Not changed. $why")
            },
        ) {
            if (destroyed || link.directory !== directory) return@change
            page.sending = false
            cheer()
            directory.refresh()
            loadItem(page, directory)
        }
    }

    private fun failed(page: Page.ItemPage, why: String) {
        page.sending = false
        page.problem = why
        buzzError()
        redraw()
    }

    // Starting a coding agent

    private fun decodeRepoIcon(dataUrl: String): Bitmap? = decodeBoundedRasterDataUrl(dataUrl, maxEdge = 64)

    private fun decodeBoundedRasterDataUrl(dataUrl: String, maxEdge: Int): Bitmap? {
        if (!isRasterDataUrl(dataUrl) || maxEdge <= 0) return null
        val payload = dataUrl.substringAfter(",", missingDelimiterValue = "")
        if (payload.isEmpty() || payload.length > MAX_RASTER_BASE64_CHARS) return null
        return try {
            val bytes = android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
            Photo.decode(bytes, maxEdge)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun loadStartCoderAgentMetadata(page: Page.StartCoder, directory: BotDirectory) {
        if (page.project.createInRepo || page.project.id.startsWith("folder:")) return
        val selectedAgent = page.agent?.trim()?.ifEmpty { null } ?: "claude"
        val requestedProjectId = page.project.id
        directory.loadAgentCreateSupport(page.project, selectedAgent, onError = {}) { support ->
            if (destroyed || link.directory !== directory || page.project.id != requestedProjectId || (page.agent?.trim()?.ifEmpty { null } ?: "claude") != selectedAgent) return@loadAgentCreateSupport
            if (support == null) return@loadAgentCreateSupport
            page.createSupport = support
            redraw()
        }
        directory.loadModelCatalog(
            page.project.host,
            selectedAgent,
            worktreeId = page.project.id,
            onError = {},
        ) { catalog ->
            if (destroyed || link.directory !== directory || page.project.id != requestedProjectId || (page.agent?.trim()?.ifEmpty { null } ?: "claude") != selectedAgent) return@loadModelCatalog
            if (catalog == null) return@loadModelCatalog
            page.modelCatalog = catalog
            redraw()
        }
    }

    override fun selectCoderAgent(page: Page.StartCoder, agent: String) {
        if (agent == page.agent) {
            page.pickingAgent = false
            return redraw()
        }
        page.agent = agent
        page.pickingAgent = false
        page.createSupport = null
        page.modelCatalog = null
        page.commitModels = null
        page.loadingCommitModels = false
        link.directory?.let { loadStartCoderAgentMetadata(page, it) }
        redraw()
    }

    override fun discoverCommitModels(page: Page.StartCoder) {
        if (page.loadingCommitModels) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val agentId = page.agent?.trim()?.ifEmpty { null } ?: "claude"
        val projectId = page.project.id
        page.loadingCommitModels = true
        page.problem = null
        redraw()
        directory.discoverCommitMessageModels(
            page.project,
            agentId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.project.id != projectId || (page.agent?.trim()?.ifEmpty { null } ?: "claude") != agentId) return@discoverCommitMessageModels
                page.loadingCommitModels = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.project.id != projectId || (page.agent?.trim()?.ifEmpty { null } ?: "claude") != agentId) return@discoverCommitMessageModels
            page.loadingCommitModels = false
            page.commitModels = res
            if (!res.success && res.error != null) page.problem = res.error
            redraw()
        }
    }

    override fun runForkSync(page: Page.StartCoder) {
        if (page.syncingFork) return
        val directory = link.directory ?: run {
            page.confirmingForkSync = false
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val repoId = page.project.repoId ?: run {
            page.confirmingForkSync = false
            page.problem = "Repository unavailable"
            return redraw()
        }
        val projectId = page.project.id
        page.confirmingForkSync = false
        page.syncingFork = true
        page.problem = null
        page.forkSyncResult = null
        redraw()
        fun submit(upstream: GitHubOwnerRepo) {
            directory.forkSync(
                page.project,
                upstream,
                onError = { why ->
                    if (destroyed || link.directory !== directory || page.project.id != projectId) return@forkSync
                    page.syncingFork = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || page.project.id != projectId) return@forkSync
                page.syncingFork = false
                page.forkSyncResult = res
                when (res.status) {
                    "synced", "up_to_date", "up-to-date" -> if (page in pages) cheer()
                    "blocked", "error" -> {
                        page.problem = res.reason ?: "Fork sync ${res.status}"
                        if (page in pages) buzzError()
                    }
                }
                redraw()
            }
        }
        val crossRepoUpstream = page.pr?.takeIf { it.isCrossRepository }?.let(::prOwnerRepoOf)
        if (crossRepoUpstream != null) {
            submit(crossRepoUpstream)
        } else {
            directory.loadGitHubIssueSource(
                page.project.host,
                repoId,
                onError = { why ->
                    if (destroyed || link.directory !== directory || page.project.id != projectId) return@loadGitHubIssueSource
                    page.syncingFork = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { source ->
                if (destroyed || link.directory !== directory || page.project.id != projectId) return@loadGitHubIssueSource
                if (source != null) {
                    submit(source)
                } else {
                    directory.loadGitHubRepoSlug(
                        page.project.host,
                        repoId,
                        onError = { why ->
                            if (destroyed || link.directory !== directory || page.project.id != projectId) return@loadGitHubRepoSlug
                            page.syncingFork = false
                            page.problem = why
                            if (page in pages) buzzError()
                            redraw()
                        },
                    ) { slug ->
                        if (destroyed || link.directory !== directory || page.project.id != projectId) return@loadGitHubRepoSlug
                        if (slug != null) {
                            submit(slug)
                        } else {
                            page.syncingFork = false
                            page.problem = "Upstream repository unavailable"
                            if (page in pages) buzzError()
                            redraw()
                        }
                    }
                }
            }
        }
    }

    private fun loadAgents(page: Page.StartCoder, directory: BotDirectory) {
        if (page.agents != null) {
            if (page.createSupport == null && page.modelCatalog == null) {
                loadStartCoderAgentMetadata(page, directory)
            }
            return
        }
        if (!directory.canLaunchCoder(page.project.host)) return
        page.problem = null
        directory.loadAgents(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadAgents
                page.problem = why
                redraw()
            },
        ) { found ->
            if (destroyed || link.directory !== directory) return@loadAgents
            page.agents = found
            if (page.agent !in found) page.agent = found.firstOrNull()
            loadStartCoderAgentMetadata(page, directory)
            redraw()
        }
    }

    override fun rerunPrChecks(page: Page.PrPage) {
        if (page.rerunning) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.rerunNote = null
        page.rerunning = directory != null
        redraw()
        directory?.rerunFailedPrChecks(
            page.project,
            page.pr,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@rerunFailedPrChecks
                page.rerunning = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { count ->
            if (destroyed || link.directory !== directory) return@rerunFailedPrChecks
            page.rerunning = false
            page.rerunNote = if (count > 0) "Rerunning $count ${if (count == 1) "check" else "checks"}" else "Rerun requested"
            if (page in pages) cheer()
            redraw()
            directory.loadPrChecks(page.project, page.pr, onError = {}) { checks ->
                if (destroyed || link.directory !== directory) return@loadPrChecks
                page.checks = checks
                redraw()
            }
        }
    }

    override fun commentOnPr(page: Page.PrPage, text: String) {
        if (page.posting) return
        val directory = link.directory
        page.commentsError = if (directory == null) "Not connected to Orca" else null
        page.postedNote = null
        page.posting = directory != null
        redraw()
        directory?.commentOnPr(
            page.project,
            page.pr,
            text,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@commentOnPr
                page.posting = false
                page.commentsError = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { posted ->
            if (destroyed || link.directory !== directory) return@commentOnPr
            page.posting = false
            page.draft = null
            page.postedNote = "Comment posted"
            if (posted != null) page.comments = page.comments.orEmpty() + posted
            if (page in pages) cheer()
            redraw()
            directory.loadPrComments(page.project, page.pr, noCache = true, onError = {}) { comments ->
                if (destroyed || link.directory !== directory) return@loadPrComments
                page.comments = comments
                redraw()
            }
        }
    }

    override fun resolvePrThread(page: Page.PrPage, threadId: String, resolve: Boolean) {
        if (page.resolvingThread != null) return
        val directory = link.directory
        page.commentsError = if (directory == null) "Not connected to Orca" else null
        page.resolvingThread = if (directory != null) threadId else null
        redraw()
        directory?.setReviewThreadResolved(
            page.project,
            threadId,
            resolve,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setReviewThreadResolved
                page.resolvingThread = null
                page.commentsError = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setReviewThreadResolved
            page.resolvingThread = null
            page.comments = page.comments?.map { if (it.threadId == threadId) it.copy(resolved = resolve) else it }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun refreshTerminal(page: Page.TerminalPage) {
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            page.loading = false
            return redraw()
        }
        val seq = ++page.loadSeq
        page.problem = null
        page.processInfo = null
        page.loading = true
        redraw()
        directory.loadTerminalRead(
            page.coder.host,
            page.handle,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadTerminalRead
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { output ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadTerminalRead
            page.loading = false
            page.output = output
            redraw()
        }
        directory.loadTerminalAgentStatus(page.coder.host, page.handle, onError = {}) { status ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq || status == null) return@loadTerminalAgentStatus
            page.agentStatus = status
            redraw()
        }
        directory.resolveCurrentLinearIssue(page.coder.host, terminalHandle = page.handle, onError = {}) { linearLink ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@resolveCurrentLinearIssue
            page.linkedLinear = linearLink
            redraw()
        }
        directory.isTerminalRunningAgent(page.coder.host, page.handle, onError = {}) { running ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@isTerminalRunningAgent
            page.runningAgentDirect = running
            redraw()
        }
    }

    override fun cycleTerminalAutoRestoreFit(page: Page.TerminalPage) {
        if (page.updatingAutoRestoreFit) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val nextMs: Long? = when (page.autoRestoreFitMs) {
            30_000L -> 120_000L
            120_000L -> 300_000L
            300_000L -> null
            else -> 30_000L
        }
        val seq = ++page.autoRestoreFitSeq
        page.updatingAutoRestoreFit = true
        page.problem = null
        redraw()
        directory.setTerminalAutoRestoreFit(
            nextMs,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.autoRestoreFitSeq) return@setTerminalAutoRestoreFit
                page.updatingAutoRestoreFit = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.autoRestoreFitSeq) return@setTerminalAutoRestoreFit
            page.updatingAutoRestoreFit = false
            page.autoRestoreFitLoaded = true
            page.autoRestoreFitMs = res.ms
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun refreshTaskFolder(page: Page.StartCoder) {
        if (page.loadingTaskFolder) return
        val directory = link.directory
        if (directory == null) {
            page.taskFolderError = "Not connected to Orca"
            return redraw()
        }
        page.loadingTaskFolder = true
        page.taskFolderError = null
        redraw()
        directory.loadTaskFolderStatus(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadTaskFolderStatus
                page.loadingTaskFolder = false
                page.taskFolderError = why
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory) return@loadTaskFolderStatus
            page.loadingTaskFolder = false
            page.taskFolder = status
            redraw()
        }
    }

    override fun refreshHostHealth(page: Page.HostHealthPage) = refreshHostHealth(page, force = true)

    private fun refreshHostHealth(page: Page.HostHealthPage, force: Boolean) {
        if (page.loading) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.refreshingAgents = false
        page.agentRefreshSeq++
        page.problem = null
        page.memoryError = null
        page.statsError = null
        page.loading = true
        redraw()
        var left = 2
        fun done() {
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return
            left--
            if (left <= 0) page.loading = false
            redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        directory.ensureAvailabilityFeed(primaryHost)
        directory.loadHostMemory(
            includeAgents = true,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadHostMemory
                page.memoryError = why
                done()
            },
        ) { mem ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadHostMemory
            page.memory = mem
            done()
        }
        directory.loadStatsSummary(
            onError = { why ->
                if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadStatsSummary
                page.statsError = why
                done()
            },
        ) { stats ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadStatsSummary
            page.stats = stats
            done()
        }
        directory.loadHostPlatform(primaryHost, onError = {}) { info ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq || info == null) return@loadHostPlatform
            page.platform = info
            redraw()
        }
        directory.loadHostWslAvailable(primaryHost, onError = {}) { available ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadHostWslAvailable
            page.shells = (page.shells ?: HostShellAvailability()).copy(wslAvailable = available)
            redraw()
        }
        directory.loadHostWslDistros(primaryHost, onError = {}) { distros ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadHostWslDistros
            page.shells = (page.shells ?: HostShellAvailability()).copy(wslDistros = distros)
            redraw()
        }
        directory.loadHostPwshAvailable(primaryHost, onError = {}) { available ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadHostPwshAvailable
            page.shells = (page.shells ?: HostShellAvailability()).copy(pwshAvailable = available)
            redraw()
        }
        directory.loadHostGitBashAvailable(primaryHost, onError = {}) { available ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadHostGitBashAvailable
            page.shells = (page.shells ?: HostShellAvailability()).copy(gitBashAvailable = available)
            redraw()
        }
        directory.loadPreflightCheck(primaryHost, onError = {}) { preflight ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq || preflight == null) return@loadPreflightCheck
            page.preflight = preflight
            redraw()
        }
        directory.detectAgents(primaryHost, onError = {}) { res ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@detectAgents
            page.detectedAgents = res.agents
            redraw()
        }
        directory.loadRegisteredAgents(primaryHost, onError = {}) { agents ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadRegisteredAgents
            page.registeredAgents = agents
            redraw()
        }
        directory.loadOrcaAccountStatus(primaryHost, onError = {}) { status ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq || status == null) return@loadOrcaAccountStatus
            page.orcaAccount = status
            redraw()
        }
        directory.loadAgentLaunchSettings(primaryHost, onError = {}) { settings ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadAgentLaunchSettings
            page.agentLaunch = settings
            redraw()
        }
        directory.loadTerminalQuickCommands(onError = {}) { commands ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadTerminalQuickCommands
            page.quickCommands = commands
            redraw()
        }
        directory.listAllSessionTabs(primaryHost, onError = {}) { tabs ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@listAllSessionTabs
            page.allTabs = tabs
            redraw()
        }
        directory.loadGlobalSettings(onError = {}) { settings ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadGlobalSettings
            page.globalSettings = settings
            redraw()
        }
        directory.loadRepoGitAvailable(primaryHost, onError = {}) { available ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadRepoGitAvailable
            page.gitAvailable = available
            redraw()
        }
        directory.loadRepoDefaultCreateParent(primaryHost, onError = {}) { path ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadRepoDefaultCreateParent
            page.defaultCreateParent = path
            redraw()
        }
        directory.loadStaleMcpSessions(primaryHost, onError = {}) { stale ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadStaleMcpSessions
            page.staleMcp = stale
            redraw()
        }
        directory.listBrowserProfiles(primaryHost, onError = {}) { profiles ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@listBrowserProfiles
            page.browserProfiles = profiles
            redraw()
        }
        directory.listSpeechModels(onError = {}) { models ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@listSpeechModels
            page.speechModels = models
            redraw()
        }
        directory.loadBotRoster(primaryHost, force = force, onError = {}) { roster ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadBotRoster
            page.roster = roster
            redraw()
        }
        directory.loadBotAgentChoices(primaryHost, force = force, onError = {}) { choices ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadBotAgentChoices
            page.botAgentChoices = choices
            redraw()
        }
        directory.loadTerminalAutoRestoreFit(
            force = force,
            onError = {
                if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadTerminalAutoRestoreFit
                page.autoRestoreFitLoaded = true
                redraw()
            },
        ) { fit ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadTerminalAutoRestoreFit
            page.autoRestoreFitLoaded = true
            page.autoRestoreFitMs = fit.ms
            redraw()
        }
        directory.loadBotImportSources(primaryHost, force = force, onError = {}) { sources ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadBotImportSources
            page.importSources = sources
            redraw()
        }
    }

    override fun refreshHostAgents(page: Page.HostHealthPage) {
        if (page.refreshingAgents) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        val refreshSeq = ++page.agentRefreshSeq
        page.refreshingAgents = true
        page.problem = null
        page.agentRefreshNote = null
        redraw()
        directory.refreshAgents(
            primaryHost,
            userInitiated = true,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.agentRefreshSeq != refreshSeq) return@refreshAgents
                page.refreshingAgents = false
                page.agentRefreshNote = why
                buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.agentRefreshSeq != refreshSeq) return@refreshAgents
            page.refreshingAgents = false
            if (res == null) {
                page.agentRefreshNote = "Refresh returned no result"
                buzzError()
            } else {
                page.detectedAgents = res.agents
                if (!res.shellHydrationOk) {
                    val reason = res.pathFailureReason?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) }
                    page.agentRefreshNote = if (reason != null) {
                        "Shell PATH failed ($reason) · ${res.agents.size} agent(s)"
                    } else {
                        "Shell PATH didn't hydrate · ${res.agents.size} agent(s)"
                    }
                    buzzError()
                } else {
                    page.agentRefreshNote = "Refreshed ${res.agents.size} agent(s)"
                    cheer()
                }
            }
            redraw()
        }
    }

    override fun refreshArtifacts(page: Page.ArtifactsPage, cursor: String?) {
        if (page.loading || page.loadingMore) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        val isMore = cursor != null
        page.problem = null
        if (isMore) {
            page.loadingMore = true
        } else {
            page.loading = true
            page.loadingMore = false
        }
        redraw()
        directory.loadArtifacts(
            cursor = cursor,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadArtifacts
                if (isMore) page.loadingMore = false else page.loading = false
                page.problem = why
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadArtifacts
            if (isMore) page.loadingMore = false else page.loading = false
            if (res == null) {
                page.problem = "Unexpected response"
                return@loadArtifacts redraw()
            }
            page.result = res
            when (res) {
                is ArtifactListPage.Ok -> {
                    page.items = if (isMore) {
                        val seen = page.items.mapTo(HashSet()) { it.slug }
                        page.items + res.artifacts.filter { seen.add(it.slug) }
                    } else {
                        val seen = HashSet<String>(res.artifacts.size)
                        res.artifacts.filter { seen.add(it.slug) }
                    }
                    page.nextCursor = res.nextCursor?.takeUnless { it == cursor }
                }
                ArtifactListPage.Disabled,
                ArtifactListPage.ReconnectRequired,
                ArtifactListPage.Unconfigured,
                -> {
                    page.items = emptyList()
                    page.nextCursor = null
                }
            }
            redraw()
        }
    }

    override fun refreshUpdates(page: Page.UpdatesPage, preserveNote: Boolean) {
        if (page.loading || page.busy) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        if (!directory.hasResolvedHosts) {
            page.problem = null
            page.loading = false
            if (!directory.loading) directory.refresh()
            return redraw()
        }
        val eligible = directory.connectedHosts.filter(directory::canReadUpdater)
        val cliEligible = directory.connectedHosts.filter(directory::canCheckCliUpdates)
        val seq = ++page.loadSeq
        page.problem = null
        if (!preserveNote) {
            page.note = null
            page.noteIsError = false
        }
        if (eligible.isEmpty() && cliEligible.isEmpty()) {
            page.statuses = emptyList()
            page.impacts = emptyMap()
            page.cliUpdates = emptyMap()
            page.cliError = null
            page.loading = false
            return redraw()
        }
        page.loading = true
        redraw()
        val eligibleIds = eligible.map { it.id }.toSet()
        val collected = ArrayList<Pair<Host, HostUpdateStatus>>()
        val impacts = LinkedHashMap<String?, UpdateRestartImpact>()
        val activeCliIds = cliEligible.map { it.id }.toSet()
        val cliUpdates = LinkedHashMap(page.cliUpdates.filterKeys { it in activeCliIds })
        var firstError: String? = null
        var firstCliError: String? = null
        var left = eligible.size + cliEligible.size
        fun finish() {
            if (seq != page.loadSeq) return
            left--
            if (left > 0) return
            page.loading = false
            if (collected.isNotEmpty() || firstError == null || page.statuses != null) {
                val collectedIds = collected.map { it.first.id }.toSet()
                val kept = page.statuses.orEmpty().filter { (h, _) -> h.id in eligibleIds && h.id !in collectedIds }
                kept.forEach { (h, _) -> page.impacts[h.id]?.let { impacts.putIfAbsent(h.id, it) } }
                page.statuses = (collected + kept).sortedBy { it.first.id ?: "" }
                page.impacts = impacts
            }
            page.cliUpdates = cliUpdates
            page.cliError = firstCliError
            page.restartingHostIds = page.restartingHostIds.filterNot { key ->
                collected.any { (h, status) -> (h.id ?: "__local__") == key && status.state != "installing" && !status.installing }
            }.toSet()
            page.problem = firstError
            redraw()
        }
        eligible.forEach { host ->
            directory.loadUpdaterStatus(
                host,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadUpdaterStatus
                    if (firstError == null) firstError = why
                    finish()
                },
            ) { status ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadUpdaterStatus
                if (status != null) {
                    collected += host to status
                    if (status.isDownloaded) {
                        directory.loadUpdaterRestartImpact(
                            host,
                            onError = {
                                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadUpdaterRestartImpact
                                page.impacts[host.id]?.let { impacts[host.id] = it }
                                finish()
                            },
                        ) { impact ->
                            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadUpdaterRestartImpact
                            impacts[host.id] = impact
                            finish()
                        }
                        return@loadUpdaterStatus
                    }
                }
                finish()
            }
        }
        cliEligible.forEach { host ->
            directory.loadCliUpdates(
                host,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadCliUpdates
                    if (firstCliError == null) firstCliError = why
                    finish()
                },
            ) { result ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadCliUpdates
                cliUpdates[host.id] = result
                finish()
            }
        }
    }

    override fun checkHostUpdate(page: Page.UpdatesPage, host: Host) {
        if (page.busy || page.loading) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.problem = null
        page.note = null
        page.noteIsError = false
        page.confirmingInstallHostId = null
        page.confirmingCliUpdate = null
        page.busy = true
        page.checkingHostId = host.id ?: "__local__"
        redraw()
        directory.checkForUpdates(
            host,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@checkForUpdates
                page.busy = false
                page.checkingHostId = null
                page.problem = why
                buzzError()
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@checkForUpdates
            page.busy = false
            page.checkingHostId = null
            if (status != null) {
                val updated = page.statuses.orEmpty().map { if (it.first.id == host.id) host to status else it }
                page.statuses = if (updated.any { it.first.id == host.id }) updated else (updated + (host to status)).sortedBy { it.first.id ?: "" }
                page.note = status.stateLabel
                if (status.isDownloaded) {
                    directory.loadUpdaterRestartImpact(host, onError = {}) { impact ->
                        if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadUpdaterRestartImpact
                        page.impacts = page.impacts + (host.id to impact)
                        redraw()
                    }
                } else {
                    page.impacts = page.impacts - host.id
                }
                if (status.state == "error") buzzError() else cheer()
            }
            redraw()
        }
    }

    override fun downloadHostUpdate(page: Page.UpdatesPage, host: Host) {
        if (page.busy || page.loading) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.problem = null
        page.note = null
        page.noteIsError = false
        page.confirmingInstallHostId = null
        page.confirmingCliUpdate = null
        page.busy = true
        page.downloadingHostId = host.id ?: "__local__"
        redraw()
        directory.downloadUpdate(
            host,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@downloadUpdate
                page.busy = false
                page.downloadingHostId = null
                page.problem = why
                buzzError()
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@downloadUpdate
            page.busy = false
            page.downloadingHostId = null
            if (status != null) {
                val updated = page.statuses.orEmpty().map { if (it.first.id == host.id) host to status else it }
                page.statuses = if (updated.any { it.first.id == host.id }) updated else (updated + (host to status)).sortedBy { it.first.id ?: "" }
                page.note = if (status.isDownloaded) "Update ready to install" else status.stateLabel
                if (status.isDownloaded) {
                    directory.loadUpdaterRestartImpact(host, onError = {}) { impact ->
                        if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadUpdaterRestartImpact
                        page.impacts = page.impacts + (host.id to impact)
                        redraw()
                    }
                } else {
                    page.impacts = page.impacts - host.id
                }
                if (status.state == "error") buzzError() else cheer()
            }
            redraw()
        }
    }

    override fun installHostUpdate(page: Page.UpdatesPage, host: Host, expectedVersion: String?) {
        if (page.busy || page.loading) return
        val directory = link.directory
        page.confirmingInstallHostId = null
        page.confirmingCliUpdate = null
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.problem = null
        page.note = null
        page.noteIsError = false
        page.busy = true
        page.installingHostId = host.id ?: "__local__"
        redraw()
        directory.installUpdate(
            host,
            expectedVersion = expectedVersion,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@installUpdate
                page.busy = false
                page.installingHostId = null
                page.problem = why
                if (page in pages) buzzError()
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@installUpdate
            page.busy = false
            page.installingHostId = null
            if (res.accepted) {
                page.restartingHostIds = page.restartingHostIds + (host.id ?: "__local__")
                page.note = "Restarting Orca to install…"
                page.noteIsError = false
                if (page in pages) cheer()
            } else {
                page.note = "Update wasn't accepted"
                page.noteIsError = true
                if (page in pages) buzzError()
            }
            if (this.page === page) view.scrollTo(0, 0)
            redraw()
        }
    }

    override fun runCliUpdate(page: Page.UpdatesPage, host: Host, agent: String) {
        if (page.busy || page.loading) return
        val directory = link.directory
        page.confirmingCliUpdate = null
        page.confirmingInstallHostId = null
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        val cliKey = "${host.id ?: "__local__"}:$agent"
        val label = agent.replaceFirstChar(Char::uppercase)
        page.problem = null
        page.note = null
        page.noteIsError = false
        page.busy = true
        page.updatingCliKey = cliKey
        redraw()
        directory.runCliUpdate(
            host,
            agent,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@runCliUpdate
                page.busy = false
                page.updatingCliKey = null
                page.problem = if (why.contains("too long", ignoreCase = true)) {
                    "$why — may still be updating on host; refresh to check"
                } else why
                if (page in pages) buzzError()
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@runCliUpdate
            page.busy = false
            page.updatingCliKey = null
            if (res.ok) {
                page.note = "$label updated"
                page.noteIsError = false
                if (page in pages) cheer()
                if (this.page === page) view.scrollTo(0, 0)
                if (page in pages) refreshUpdates(page, preserveNote = true) else redraw()
            } else {
                val tailLine = res.output?.lineSequence()?.map(String::trim)?.lastOrNull { it.isNotEmpty() }
                page.problem = tailLine?.shorten(120) ?: "Couldn't update $label"
                if (page in pages) buzzError()
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            }
        }
    }

    override fun activateWorktree(page: Page.StartCoder) {
        if (page.activating || page.project.createInRepo || page.project.id.startsWith("folder:")) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        page.started = null
        page.gitNote = null
        page.activating = true
        redraw()
        directory.activateWorktree(
            page.project.host,
            page.project.id,
            notifyClients = true,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@activateWorktree
                page.activating = false
                page.problem = why
                if (page in pages) buzzError()
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@activateWorktree
            page.activating = false
            when {
                !res.activated -> {
                    page.problem = "Couldn't open workspace in Orca"
                    if (page in pages) buzzError()
                }
                res.hostWindow == "none" || res.hostWindow == "unavailable" -> {
                    page.problem = "Workspace active (no desktop window)"
                }
                else -> {
                    page.started = if (page.project.host.id == null) "Opened on Mac" else "Opened in Orca"
                    if (page in pages) cheer()
                }
            }
            if (this.page === page) view.scrollTo(0, 0)
            redraw()
        }
    }

    override fun clearQuietActivity(page: Page.Coders) {
        if (page.clearingActivity) return
        page.confirmingClearActivity = false
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val grouped = directory.coders
            .orEmpty()
            .filter { it.status == Coder.Status.QUIET && it.clearable && !it.paneKey.isNullOrBlank() }
            .groupBy { it.host.id to maxOf(it.sortAt, it.since) }
        if (grouped.isEmpty()) {
            page.activityNote = "Nothing to clear"
            return redraw()
        }
        page.problem = null
        page.activityNote = null
        page.clearingActivity = true
        redraw()
        var remaining = grouped.size
        var succeededCount = 0
        var firstError: String? = null
        grouped.forEach { (keyPair, list) ->
            val host = list.first().host
            val keys = list.mapNotNull { it.paneKey?.takeIf(String::isNotBlank) }.distinct()
            val upTo = keyPair.second.takeIf { it > 0L }
            val finish = { ok: Boolean ->
                if (ok) succeededCount++
                remaining--
                if (remaining == 0 && !destroyed && link.directory === directory) {
                    page.clearingActivity = false
                    if (succeededCount > 0) directory.loadCoders()
                    when {
                        firstError != null && succeededCount > 0 -> {
                            page.problem = "Cleared some items; error: $firstError"
                            if (page in pages) buzzError()
                        }
                        firstError != null -> {
                            page.problem = firstError
                            if (page in pages) buzzError()
                        }
                        else -> {
                            page.activityNote = "Quiet activity cleared"
                            if (page in pages) cheer()
                        }
                    }
                    if (this.page === page) view.scrollTo(0, 0)
                    redraw()
                }
            }
            directory.clearCoderActivity(
                host,
                keys,
                upToTimestamp = upTo,
                onError = { why ->
                    if (firstError == null) firstError = why
                    finish(false)
                },
                onDone = { finish(true) },
            )
        }
    }

    private fun resolveGitLabProject(directory: BotDirectory, preferred: dev.orcawatch.orca.Project? = null): dev.orcawatch.orca.Project? {
        if (preferred?.repoId != null) return preferred
        return directory.projects?.firstOrNull { it.repoId != null && !it.createInRepo }
            ?: directory.projects?.firstOrNull { it.repoId != null }
            ?: directory.repos?.firstOrNull { it.repoId != null }
    }

    override fun refreshGitLabTodos(page: Page.GitLabTodosPage, wakeWsl: Boolean) {
        if (page.loading) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val project = resolveGitLabProject(directory)
        val repoId = project?.repoId
        if (project == null || repoId == null) {
            if (!directory.hasResolvedHosts || directory.projects == null || directory.repos == null) {
                if (!directory.hasResolvedHosts) {
                    page.problem = null
                    page.loading = false
                    if (!directory.loading) directory.refresh()
                    return redraw()
                }
                val bootSeq = ++page.bootstrapSeq
                page.problem = null
                page.loading = true
                redraw()
                val needCoders = directory.projects == null
                val needRepos = directory.repos == null
                var pendingLoads = (if (needCoders) 1 else 0) + (if (needRepos) 1 else 0)
                fun afterLoad() {
                    pendingLoads--
                    if (pendingLoads > 0) return
                    if (destroyed || page !in pages || link.directory !== directory || bootSeq != page.bootstrapSeq) return
                    page.loading = false
                    if (resolveGitLabProject(directory) != null) refreshGitLabTodos(page, wakeWsl)
                    else {
                        if (page.todos == null) page.problem = "No Git repository open in Orca"
                        redraw()
                    }
                }
                if (needCoders) directory.loadCoders(includeRestartResumable = false, onDone = ::afterLoad)
                if (needRepos) directory.loadRepos(onDone = ::afterLoad)
                return
            }
            page.problem = "No Git repository open in Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.resolvedProject = project
        page.problem = null
        page.loading = true
        redraw()
        directory.loadGitLabTodos(
            project.host,
            repoId,
            wakeWslDistro = wakeWsl,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitLabTodos
                page.loading = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { todos ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitLabTodos
            page.loading = false
            page.todos = todos
            redraw()
        }
    }

    override fun openGitLabTodo(page: Page.GitLabTodosPage, todo: dev.orcawatch.orca.GitLabTodo) {
        if (page.openingTodoId != null) return
        val iid = todo.targetIid ?: return
        val type = when {
            todo.targetType.equals("MergeRequest", ignoreCase = true) -> "mr"
            todo.targetType.equals("Issue", ignoreCase = true) -> "issue"
            else -> return
        }
        val directory = link.directory ?: return
        val project = page.resolvedProject ?: resolveGitLabProject(directory) ?: return
        val repoId = project.repoId
        val targetHost = todo.targetHost
        if (repoId != null && targetHost != null && todo.projectPath.isNotBlank()) {
            page.problem = null
            page.openingTodoId = todo.id
            redraw()
            directory.loadGitLabWorkItemByPath(
                project.host,
                repoId,
                targetHost,
                todo.projectPath,
                iid,
                type,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@loadGitLabWorkItemByPath
                    page.openingTodoId = null
                    if (this.page !== page) return@loadGitLabWorkItemByPath
                    page.problem = why
                    buzzError()
                    redraw()
                },
            ) { resolved ->
                if (destroyed || link.directory !== directory) return@loadGitLabWorkItemByPath
                page.openingTodoId = null
                if (this.page !== page) return@loadGitLabWorkItemByPath
                if (resolved != null) {
                    open(Page.GitLabWorkItemPage(project, type, iid, item = resolved))
                } else {
                    page.problem = "Item not found in ${todo.projectPath}"
                    buzzError()
                    redraw()
                }
            }
        } else {
            page.problem = "Can't determine GitLab project for this item"
            buzzError()
            redraw()
        }
    }

    override fun refreshGitLabWorkItems(page: Page.GitLabWorkItemsPage, wakeWsl: Boolean, force: Boolean) {
        if (page.loading && !force) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val project = resolveGitLabProject(directory, page.project)
        val repoId = project?.repoId
        if (project == null || repoId == null) {
            if (!directory.hasResolvedHosts || directory.projects == null || directory.repos == null) {
                if (!directory.hasResolvedHosts) {
                    page.problem = null
                    page.loading = false
                    if (!directory.loading) directory.refresh()
                    return redraw()
                }
                val bootSeq = ++page.bootstrapSeq
                page.problem = null
                page.loading = true
                redraw()
                val needCoders = directory.projects == null
                val needRepos = directory.repos == null
                var pendingLoads = (if (needCoders) 1 else 0) + (if (needRepos) 1 else 0)
                fun afterLoad() {
                    pendingLoads--
                    if (pendingLoads > 0) return
                    if (destroyed || page !in pages || link.directory !== directory || bootSeq != page.bootstrapSeq) return
                    page.loading = false
                    if (resolveGitLabProject(directory, page.project) != null) refreshGitLabWorkItems(page, wakeWsl, force = true)
                    else {
                        if (page.items == null) page.problem = "No Git repository open in Orca"
                        redraw()
                    }
                }
                if (needCoders) directory.loadCoders(includeRestartResumable = false, onDone = ::afterLoad)
                if (needRepos) directory.loadRepos(onDone = ::afterLoad)
                return
            }
            page.problem = "No Git repository open in Orca"
            return redraw()
        }
        val seq = ++page.requestSeq
        page.resolvedProject = project
        page.problem = null
        page.loading = true
        redraw()
        directory.loadGitLabWorkItems(
            project.host,
            repoId,
            state = page.state,
            query = page.query,
            wakeWslDistro = wakeWsl,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.requestSeq) return@loadGitLabWorkItems
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { paged ->
            if (destroyed || link.directory !== directory || seq != page.requestSeq) return@loadGitLabWorkItems
            page.loading = false
            page.items = paged.items
            page.problem = paged.errorMessage
            redraw()
        }
    }

    override fun refreshGitLabWorkItem(page: Page.GitLabWorkItemPage, wakeWsl: Boolean) {
        if (page.loading || page.mrActionBusy || page.retryingJobId != null || page.resolvingDiscussionId != null || page.postingComment) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val repoId = page.project.repoId
        if (repoId == null) {
            page.problem = "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.problem = null
        page.commentNote = null
        page.commentProblem = null
        page.loading = true
        redraw()
        directory.loadGitLabWorkItemDetails(
            page.project.host,
            repoId,
            page.itemType,
            page.iid,
            projectRef = page.item?.projectRef ?: page.details?.item?.projectRef,
            wakeWslDistro = wakeWsl,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@loadGitLabWorkItemDetails
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { details ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@loadGitLabWorkItemDetails
            page.loading = false
            if (details == null) {
                page.problem = "Item not found"
            } else {
                page.details = details
                page.item = details.item
                if (details.item.state != "opened") page.autoMergeEnabled = false
                page.confirmingMrAction = null
                page.confirmingRetryJobId = null
            }
            redraw()
        }
    }

    private fun updateParentGitLabWorkItemState(page: Page.GitLabWorkItemPage, state: String, newTitle: String? = null) {
        val ref = page.details?.item?.projectRef ?: page.item?.projectRef
        pages.filterIsInstance<Page.GitLabWorkItemsPage>().forEach { listPage ->
            val target = listPage.resolvedProject ?: listPage.project ?: return@forEach
            if (target.host.id != page.project.host.id || target.repoId != page.project.repoId) return@forEach
            if (listPage.loading && listPage.items != null) {
                listPage.requestSeq++
                listPage.loading = false
            }
            listPage.items = listPage.items?.map { item ->
                val sameRef = ref == null || item.projectRef == null || item.projectRef == ref
                if (item.type == page.itemType && item.number == page.iid && sameRef) {
                    item.copy(state = state, title = newTitle ?: item.title)
                } else item
            }
        }
    }

    override fun commentOnGitLabWorkItem(page: Page.GitLabWorkItemPage, body: String) {
        val text = body.trim()
        if (text.isEmpty() || page.postingComment || page.mrActionBusy || page.retryingJobId != null || page.resolvingDiscussionId != null) return
        val directory = link.directory
        val repoId = page.project.repoId
        page.commentNote = null
        page.commentProblem = null
        if (directory == null || repoId == null) {
            page.commentProblem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = false
        page.postingComment = true
        redraw()
        directory.addGitLabComment(
            page.project.host,
            repoId,
            page.itemType,
            page.iid,
            text,
            projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@addGitLabComment
                page.postingComment = false
                page.commentProblem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@addGitLabComment
            page.postingComment = false
            if (!res.ok) {
                page.commentProblem = res.error ?: "Couldn't post comment"
                if (page in pages) buzzError()
            } else {
                res.comment?.let { added ->
                    page.details = page.details?.let { d -> d.copy(comments = d.comments + added) }
                }
                page.commentNote = "Comment posted"
                if (page in pages) cheer()
            }
            redraw()
        }
    }

    override fun retryGitLabJob(page: Page.GitLabWorkItemPage, job: dev.orcawatch.orca.GitLabPipelineJob) {
        if (page.retryingJobId != null || page.mrActionBusy || page.resolvingDiscussionId != null || page.postingComment) return
        val directory = link.directory
        val repoId = page.project.repoId
        page.confirmingRetryJobId = null
        page.retryNote = null
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = false
        page.problem = null
        page.retryingJobId = job.id
        redraw()
        directory.retryGitLabJob(
            page.project.host,
            repoId,
            job.id,
            projectRef = job.projectRef ?: page.details?.item?.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@retryGitLabJob
                page.retryingJobId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@retryGitLabJob
            page.retryingJobId = null
            if (!result.ok) {
                page.problem = result.error ?: "Couldn't retry job"
                if (page in pages) buzzError()
            } else {
                val updated = result.job ?: job.copy(status = "pending", duration = null)
                page.details = page.details?.let { d ->
                    val nextJobs = d.pipelineJobs.map { if (it.id == updated.id) updated else it }
                        .sortedWith(compareBy({ it.sortOrder }, { it.stage.lowercase() }, { it.name.lowercase() }))
                    val nextPipe = d.pipeline?.let { p ->
                        if (p.status == "failed" && updated.status == "pending" && nextJobs.none { it.status == "failed" }) {
                            p.copy(status = "running")
                        } else {
                            p
                        }
                    }
                    d.copy(pipeline = nextPipe, pipelineJobs = nextJobs)
                }
                page.retryNote = "Retrying ${job.name}"
                if (page in pages) cheer()
            }
            redraw()
        }
    }

    override fun mergeGitLabMR(page: Page.GitLabWorkItemPage, method: String) {
        if (page.mrActionBusy || page.retryingJobId != null || page.resolvingDiscussionId != null || page.postingComment) return
        val directory = link.directory
        val repoId = page.project.repoId
        page.confirmingMrAction = null
        page.retryNote = null
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = false
        page.problem = null
        page.mrActionBusy = true
        redraw()
        directory.mergeGitLabMR(
            page.project.host,
            repoId,
            page.iid,
            method = method,
            projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@mergeGitLabMR
                page.mrActionBusy = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@mergeGitLabMR
            if (page !in pages) {
                if (res.ok && !res.autoMerge) {
                    updateParentGitLabWorkItemState(page, "merged")
                    redraw()
                }
                return@mergeGitLabMR
            }
            page.mrActionBusy = false
            if (!res.ok) {
                page.problem = res.error ?: "Couldn't merge MR"
                if (page in pages) buzzError()
            } else {
                if (res.autoMerge) {
                    page.autoMergeEnabled = true
                } else {
                    page.autoMergeEnabled = false
                    page.item = page.item?.copy(state = "merged")
                    page.details = page.details?.let { it.copy(item = it.item.copy(state = "merged")) }
                    updateParentGitLabWorkItemState(page, "merged")
                }
                page.retryNote = if (res.autoMerge) "Auto-merge enabled" else "MR merged"
                if (page in pages) cheer()
            }
            redraw()
        }
    }

    override fun markGitLabMRReady(page: Page.GitLabWorkItemPage) {
        if (page.mrActionBusy || page.retryingJobId != null || page.resolvingDiscussionId != null || page.postingComment) return
        val directory = link.directory
        val repoId = page.project.repoId
        page.confirmingMrAction = null
        page.retryNote = null
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = false
        page.problem = null
        page.mrActionBusy = true
        redraw()
        directory.markGitLabMRReady(
            page.project.host,
            repoId,
            page.iid,
            projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@markGitLabMRReady
                page.mrActionBusy = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@markGitLabMRReady
            if (page !in pages) {
                val currentTitle = (page.details?.item ?: page.item)?.title
                val cleanTitle = currentTitle?.replaceFirst(dev.orcawatch.orca.GITLAB_DRAFT_TITLE_PREFIX, "")?.trim()?.ifEmpty { currentTitle }
                updateParentGitLabWorkItemState(page, "opened", cleanTitle)
                redraw()
                return@markGitLabMRReady
            }
            page.mrActionBusy = false
            val currentTitle = (page.details?.item ?: page.item)?.title
            val cleanTitle = currentTitle?.replaceFirst(dev.orcawatch.orca.GITLAB_DRAFT_TITLE_PREFIX, "")?.trim()?.ifEmpty { currentTitle }
            page.item = page.item?.let { it.copy(state = "opened", title = cleanTitle ?: it.title) }
            page.details = page.details?.let { it.copy(item = it.item.copy(state = "opened", title = cleanTitle ?: it.item.title)) }
            updateParentGitLabWorkItemState(page, "opened", cleanTitle)
            page.retryNote = "Marked ready for review"
            if (page in pages) cheer()
            redraw()
            if (page in pages) refreshGitLabWorkItem(page, wakeWsl = false)
        }
    }

    override fun refreshGitLabAssignableUsers(page: Page.GitLabMRReviewersPage) {
        if (page.loading) return
        val directory = link.directory
        val repoId = page.project.repoId
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        page.problem = null
        page.loading = true
        redraw()
        directory.loadGitLabAssignableUsers(
            page.project.host,
            repoId,
            wakeWslDistro = true,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadGitLabAssignableUsers
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { users ->
            if (destroyed || link.directory !== directory) return@loadGitLabAssignableUsers
            page.loading = false
            page.users = users
            redraw()
        }
    }

    override fun toggleGitLabMRReviewer(page: Page.GitLabMRReviewersPage, user: dev.orcawatch.orca.GitLabUser, add: Boolean) {
        val userId = user.id ?: return
        if (page.updatingUserId != null) return
        val directory = link.directory
        val repoId = page.project.repoId
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        page.problem = null
        page.notice = null
        page.updatingUserId = userId
        val seq = ++page.detailsSeq
        redraw()
        directory.updateGitLabMRReviewers(
            page.project.host,
            repoId,
            page.iid,
            projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
            toggleUserId = userId,
            add = add,
            fallbackUsers = page.users.orEmpty(),
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.detailsSeq) return@updateGitLabMRReviewers
                page.updatingUserId = null
                page.problem = why
                buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.detailsSeq) return@updateGitLabMRReviewers
            val onStack = page in pages
            page.updatingUserId = null
            if (!res.ok) {
                if (!onStack) return@updateGitLabMRReviewers
                page.problem = res.error ?: "Couldn't update reviewers"
                buzzError()
            } else {
                val names = res.reviewers.map { it.displayName }
                val currentDetails = page.details
                if (onStack && currentDetails != null) {
                    page.details = currentDetails.copy(reviewers = res.reviewers, reviewerNames = names, legacyReviewerNames = emptyList(), hasUnparsedReviewer = false)
                }
                val ref = page.details?.item?.projectRef ?: page.item?.projectRef
                var updatedParent = false
                pages.filterIsInstance<Page.GitLabWorkItemPage>().forEach { parent ->
                    val parentRef = parent.details?.item?.projectRef ?: parent.item?.projectRef
                    val sameRef = ref == null || parentRef == null || parentRef == ref
                    if (parent.project.host.id == page.project.host.id && parent.itemType == "mr" && parent.iid == page.iid && parent.project.repoId == repoId && sameRef) {
                        if (parent.details != null) {
                            parent.details = parent.details?.copy(reviewers = res.reviewers, reviewerNames = names, legacyReviewerNames = emptyList(), hasUnparsedReviewer = false)
                            updatedParent = true
                        }
                    }
                }
                if (!onStack) {
                    if (updatedParent) redraw()
                    return@updateGitLabMRReviewers
                }
                page.notice = if (add) "Added ${user.displayName}" else "Removed ${user.displayName}"
                cheer()
                if (currentDetails == null) {
                    val seq = ++page.detailsSeq
                    directory.loadGitLabWorkItemDetails(
                        page.project.host,
                        repoId,
                        "mr",
                        page.iid,
                        projectRef = ref,
                        wakeWslDistro = false,
                        onError = {},
                    ) { full ->
                        if (destroyed || link.directory !== directory || page !in pages || full == null || seq != page.detailsSeq || page.updatingUserId != null) return@loadGitLabWorkItemDetails
                        page.details = full
                        page.item = full.item
                        pages.filterIsInstance<Page.GitLabWorkItemPage>().forEach { parent ->
                            val parentRef = parent.details?.item?.projectRef ?: parent.item?.projectRef
                            val sameRef = ref == null || parentRef == null || parentRef == ref
                            if (parent.project.host.id == page.project.host.id && parent.itemType == "mr" && parent.iid == page.iid && parent.project.repoId == repoId && sameRef) {
                                parent.details = full
                                parent.item = full.item
                            }
                        }
                        redraw()
                    }
                }
            }
            redraw()
        }
    }

    override fun updateGitLabMRState(page: Page.GitLabWorkItemPage, state: String) {
        if (page.mrActionBusy || page.retryingJobId != null || page.resolvingDiscussionId != null || page.postingComment) return
        val directory = link.directory
        val repoId = page.project.repoId
        page.confirmingMrAction = null
        page.retryNote = null
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = false
        page.problem = null
        page.mrActionBusy = true
        redraw()
        directory.updateGitLabMRState(
            page.project.host,
            repoId,
            page.iid,
            state = state,
            projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@updateGitLabMRState
                page.mrActionBusy = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@updateGitLabMRState
            if (page !in pages) {
                if (res.ok) {
                    updateParentGitLabWorkItemState(page, state)
                    redraw()
                }
                return@updateGitLabMRState
            }
            page.mrActionBusy = false
            if (!res.ok) {
                page.problem = res.error ?: "Couldn't update MR"
                if (page in pages) buzzError()
            } else {
                if (state == "closed") page.autoMergeEnabled = false
                page.item = page.item?.copy(state = state)
                page.details = page.details?.let { it.copy(item = it.item.copy(state = state)) }
                updateParentGitLabWorkItemState(page, state)
                page.retryNote = if (state == "closed") "MR closed" else "MR reopened"
                if (page in pages) cheer()
            }
            redraw()
        }
    }

    override fun resolveGitLabDiscussion(page: Page.GitLabWorkItemPage, discussionId: String, resolved: Boolean) {
        if (page.resolvingDiscussionId != null || page.mrActionBusy || page.retryingJobId != null || page.postingComment) return
        val directory = link.directory
        val repoId = page.project.repoId
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = false
        page.problem = null
        page.resolvingDiscussionId = discussionId
        redraw()
        directory.resolveGitLabDiscussion(
            page.project.host,
            repoId,
            page.iid,
            discussionId = discussionId,
            resolved = resolved,
            projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@resolveGitLabDiscussion
                page.resolvingDiscussionId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@resolveGitLabDiscussion
            page.resolvingDiscussionId = null
            if (!res.ok) {
                page.problem = res.error ?: "Couldn't update discussion"
                if (page in pages) buzzError()
            } else {
                page.details = page.details?.let { d ->
                    d.copy(comments = d.comments.map { c ->
                        if (c.threadId == discussionId) c.copy(isResolved = resolved) else c
                    })
                }
                if (page in pages) cheer()
            }
            redraw()
        }
    }

    override fun createGitLabIssue(page: Page.GitLabWorkItemsPage, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty() || page.creating) return
        val directory = link.directory
        val project = page.resolvedProject ?: page.project
        val repoId = project?.repoId
        page.createdNote = null
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        page.problem = null
        page.creating = true
        redraw()
        directory.createGitLabIssue(
            project.host,
            repoId,
            trimmed,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createGitLabIssue
                page.creating = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { number ->
            if (destroyed || link.directory !== directory) return@createGitLabIssue
            page.creating = false
            page.draft = null
            page.createdNote = "Created issue #$number"
            if (page in pages) cheer()
            if (page in pages) refreshGitLabWorkItems(page, wakeWsl = false, force = true)
            else redraw()
        }
    }

    override fun updateGitLabIssueState(page: Page.GitLabWorkItemPage, state: String) {
        if (page.mrActionBusy || page.retryingJobId != null || page.resolvingDiscussionId != null || page.postingComment) return
        val directory = link.directory
        val repoId = page.project.repoId
        page.confirmingMrAction = null
        page.retryNote = null
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = false
        page.problem = null
        page.mrActionBusy = true
        redraw()
        directory.updateGitLabIssueState(
            page.project.host,
            repoId,
            page.iid,
            state = state,
            projectRef = page.details?.item?.projectRef ?: page.item?.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.loadSeq) return@updateGitLabIssueState
                page.mrActionBusy = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@updateGitLabIssueState
            if (page !in pages) {
                if (res.ok) {
                    updateParentGitLabWorkItemState(page, state)
                    redraw()
                }
                return@updateGitLabIssueState
            }
            page.mrActionBusy = false
            if (!res.ok) {
                page.problem = res.error ?: "Couldn't update issue"
                if (page in pages) buzzError()
            } else {
                page.item = page.item?.copy(state = state)
                page.details = page.details?.let { it.copy(item = it.item.copy(state = state)) }
                updateParentGitLabWorkItemState(page, state)
                page.retryNote = if (state == "closed") "Issue closed" else "Issue reopened"
                if (page in pages) cheer()
            }
            redraw()
        }
    }

    override fun refreshGitLabJobTrace(page: Page.GitLabJobTracePage) {
        if (page.loading) return
        val directory = link.directory
        val repoId = page.project.repoId
        if (directory == null || repoId == null) {
            page.problem = if (directory == null) "Not connected to Orca" else "Repository unavailable"
            return redraw()
        }
        page.problem = null
        page.loading = true
        redraw()
        directory.loadGitLabJobTrace(
            page.project.host,
            repoId,
            page.job.id,
            projectRef = page.job.projectRef,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadGitLabJobTrace
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@loadGitLabJobTrace
            page.loading = false
            page.result = res
            if (!res.ok) page.problem = res.error ?: "Trace unavailable"
            redraw()
        }
    }

    override fun refreshPairedServers(page: Page.PairedServersPage) {
        if (page.loading) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        page.loading = true
        redraw()
        directory.loadPairedServers(
            page.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadPairedServers
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { servers ->
            if (destroyed || link.directory !== directory || page !in pages) return@loadPairedServers
            page.loading = false
            page.servers = servers
            redraw()
        }
    }

    override fun refreshSshTargets(page: Page.SshTargetsPage) {
        if (page.loading || page.connectingId != null || page.checkingStateId != null) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.confirmingConnectId = null
        page.problem = null
        page.managedErrors = emptyMap()
        page.loading = true
        redraw()
        directory.loadRemovedSshTargetLabels(page.host, onError = {}) { labels ->
            if (!destroyed && link.directory === directory) {
                page.removedLabels = labels
                redraw()
            }
        }
        directory.loadSshTargets(
            page.host,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadSshTargets
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { targets ->
            if (destroyed || link.directory !== directory) return@loadSshTargets
            page.loading = false
            page.targets = targets
            val availableHosts = if (page.host.id == null && hasHostCap(directory, page.host, dev.orcawatch.orca.MANAGED_SERVER_MOBILE)) {
                directory.managedServerHosts.filter { it.available }
            } else {
                emptyList()
            }
            val availableIds = availableHosts.mapTo(HashSet()) { it.environmentId }
            page.managedErrors = page.managedErrors.filterKeys { it in availableIds }
            redraw()
            availableHosts.forEach { mh ->
                loadManagedServerStatus(page, mh.environmentId, userInitiated = false)
            }
        }
    }

    override fun loadManagedServerStatus(page: Page.SshTargetsPage, environmentId: String, userInitiated: Boolean) {
        val directory = link.directory ?: return
        if (page.host.id != null || !hasHostCap(directory, page.host, dev.orcawatch.orca.MANAGED_SERVER_MOBILE)) return
        directory.loadManagedServerStatus(
            page.host,
            environmentId,
            skipTerminalCensus = true,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadManagedServerStatus
                page.managedErrors = page.managedErrors + (environmentId to why)
                if (userInitiated) {
                    page.problem = why
                    buzzError()
                }
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory) return@loadManagedServerStatus
            page.managedErrors = page.managedErrors - environmentId
            if (status != null) {
                page.managedStatuses = page.managedStatuses + (environmentId to status)
            }
            redraw()
        }
    }

    override fun updateManagedServer(
        page: Page.SshTargetsPage,
        environmentId: String,
        label: String,
        deferred: dev.orcawatch.orca.ManagedServerUpdateOutcome.Deferred?,
        incumbentVersion: String?,
        confirmation: dev.orcawatch.orca.ManagedServerDeferralConfirm?,
    ) {
        if (page.updatingManagedId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val mh = directory.managedServerHosts.find { it.environmentId == environmentId }
        if (mh != null && !mh.available) {
            page.problem = "${mh.label} is unavailable"
            buzzError()
            return redraw()
        }
        page.confirmingManagedUpdate = null
        page.problem = null
        page.notice = null
        page.updatingManagedId = environmentId
        redraw()
        val incumbent = incumbentVersion ?: page.managedStatuses[environmentId]?.activeVersion
        directory.updateManagedServer(
            page.host,
            environmentId,
            pastLiveTerminals = deferred != null,
            incumbentVersion = if (deferred != null) incumbent else null,
            uncounted = confirmation == dev.orcawatch.orca.ManagedServerDeferralConfirm.UNCOUNTED,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@updateManagedServer
                page.updatingManagedId = null
                page.problem = why
                if (page in pages) buzzError()
                loadManagedServerStatus(page, environmentId, userInitiated = false)
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            },
        ) { outcome ->
            if (destroyed || link.directory !== directory) return@updateManagedServer
            page.updatingManagedId = null
            when (outcome) {
                is dev.orcawatch.orca.ManagedServerUpdateOutcome.Applied -> {
                    page.notice = outcome.activeVersion?.let { "Server updated to $it" } ?: "Server up to date"
                    page.noticeIsOk = true
                    if (page in pages) cheer()
                    loadManagedServerStatus(page, environmentId, userInitiated = false)
                }
                is dev.orcawatch.orca.ManagedServerUpdateOutcome.Deferred -> {
                    loadManagedServerStatus(page, environmentId, userInitiated = false)
                    if (deferred != null) {
                        page.problem = outcome.reason ?: "Update still deferred — try in Orca"
                        if (page in pages) buzzError()
                    } else {
                        val kind = outcome.anywayConfirmation()
                        if (kind != null) {
                            page.confirmingManagedUpdate = ManagedServerConfirmState(environmentId, label, outcome, incumbent, kind)
                        } else {
                            page.problem = outcome.reason ?: "Update can't proceed from watch — open Orca"
                            if (page in pages) buzzError()
                        }
                    }
                }
            }
            if (this.page === page) view.scrollTo(0, 0)
            redraw()
        }
    }

    override fun checkRemoteSshAgents(page: Page.SshTargetsPage, targetId: String) {
        if (page.checkingRemoteAgentsId != null) return
        val directory = link.directory ?: run {
            page.notice = "Not connected to Orca"
            page.noticeIsOk = false
            return redraw()
        }
        page.checkingRemoteAgentsId = targetId
        page.notice = null
        redraw()
        directory.detectRemoteAgents(
            page.host,
            targetId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.checkingRemoteAgentsId != targetId) return@detectRemoteAgents
                page.checkingRemoteAgentsId = null
                page.notice = why
                page.noticeIsOk = false
                buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.checkingRemoteAgentsId != targetId) return@detectRemoteAgents
            page.checkingRemoteAgentsId = null
            page.remoteAgents = page.remoteAgents + (targetId to res.agents)
            page.notice = if (res.agents.isEmpty()) "No agents found" else "Found ${res.agents.size} agent(s)"
            page.noticeIsOk = true
            cheer()
            redraw()
        }
    }

    override fun refreshSshTargetState(page: Page.SshTargetsPage, targetId: String) {
        if (page.loading || page.checkingStateId != null || page.connectingId != null) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        page.notice = null
        page.checkingStateId = targetId
        redraw()
        directory.getSshState(
            page.host,
            targetId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@getSshState
                page.checkingStateId = null
                page.problem = why
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            },
        ) { state ->
            if (destroyed || link.directory !== directory) return@getSshState
            page.checkingStateId = null
            if (state != null) {
                page.targets = page.targets?.map { t ->
                    if (t.id == targetId) t.copy(connected = state.isConnected, connectionStatus = state.status) else t
                }
                page.notice = state.statusLabel
                page.noticeIsOk = state.isConnected
            } else {
                page.notice = "No live state"
                page.noticeIsOk = false
            }
            if (this.page === page) view.scrollTo(0, 0)
            redraw()
        }
    }

    override fun connectSshTarget(page: Page.SshTargetsPage, targetId: String) {
        if (page.loading || page.connectingId != null || page.checkingStateId != null) return
        val directory = link.directory
        page.confirmingConnectId = null
        page.notice = null
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        page.connectingId = targetId
        redraw()
        directory.connectSshTarget(
            page.host,
            targetId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@connectSshTarget
                page.connectingId = null
                page.problem = why
                if (page in pages) buzzError()
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            },
        ) { state ->
            if (destroyed || link.directory !== directory) return@connectSshTarget
            page.connectingId = null
            page.targets = page.targets?.map { t ->
                if (t.id == targetId) t.copy(connected = state.isConnected, connectionStatus = state.status) else t
            }
            when {
                state.isConnected -> {
                    page.notice = "Connected"
                    page.noticeIsOk = true
                    if (page in pages) cheer()
                }
                state.isAuthFailed -> {
                    page.problem = "Auth failed — connect in Orca"
                    if (page in pages) buzzError()
                }
                state.isFailed -> {
                    page.problem = state.error ?: state.statusLabel
                    if (page in pages) buzzError()
                }
                else -> {
                    page.notice = state.statusLabel
                    page.noticeIsOk = false
                }
            }
            if (this.page === page) view.scrollTo(0, 0)
            redraw()
        }
    }

    override fun refreshAccounts(
        page: Page.AccountsPage,
        staleRefresh: Boolean,
        force: Boolean,
        refreshUsage: Boolean,
        refreshProvider: String?,
    ) {
        if (page.loading && !force) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.problem = null
        page.loading = true
        redraw()
        directory.loadAccountsList(
            refreshStaleUsage = staleRefresh,
            refreshUsage = refreshUsage,
            refreshProvider = refreshProvider,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadAccountsList
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { overview ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadAccountsList
            page.loading = false
            page.overview = overview
            redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        directory.loadAntigravityAccounts(primaryHost, onError = {}) { state ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadAntigravityAccounts
            page.antigravity = state
            redraw()
        }
        directory.loadOrcaAccountStatus(primaryHost, onError = {}) { status ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq || status == null) return@loadOrcaAccountStatus
            page.orcaAccount = status
            redraw()
        }
    }

    override fun renameAccount(
        page: Page.AccountsPage,
        provider: String,
        accountId: String,
        displayName: String,
    ) {
        if (page.renamingAccountId != null || page.switching) return
        if (displayName.trim().length > 120) {
            page.problem = "Name must be 120 characters or fewer"
            buzzError()
            view.scrollTo(0, 0)
            return redraw()
        }
        val directory = link.directory
        page.notice = null
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        page.renamingAccountId = accountId
        redraw()
        val onErr: (String) -> Unit = { why ->
            if (!destroyed && link.directory === directory) {
                page.renamingAccountId = null
                page.problem = why
                if (page in pages) buzzError()
                if (this.page === page) view.scrollTo(0, 0)
                redraw()
            }
        }
        val onDone: () -> Unit = {
            if (!destroyed && link.directory === directory) {
                page.renamingAccountId = null
                page.notice = if (displayName.trim().isEmpty()) "Name cleared" else "Account renamed"
                if (page in pages) cheer()
                if (this.page === page) view.scrollTo(0, 0)
                if (page in pages) refreshAccounts(page, staleRefresh = false, force = true) else redraw()
            }
        }
        if (provider == "claude") {
            directory.renameClaudeAccount(accountId, displayName, onErr, onDone)
        } else {
            directory.renameCodexAccount(accountId, displayName, onErr, onDone)
        }
    }

    override fun selectAccount(
        page: Page.AccountsPage,
        provider: String,
        option: dev.orcawatch.orca.ManagedAccountOption,
    ) {
        if (page.switching) return
        val directory = link.directory
        page.confirming = null
        page.notice = null
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        page.switching = true
        redraw()
        val onErr: (String) -> Unit = { why ->
            if (!destroyed && link.directory === directory) {
                page.switching = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            }
        }
        val onSwitched: (String) -> Unit = { msg ->
            if (!destroyed && link.directory === directory) {
                page.switching = false
                page.pickingProvider = null
                page.notice = msg
                if (page in pages) cheer()
                redraw()
                if (page in pages) refreshAccounts(page, staleRefresh = false, force = true)
            }
        }
        if (provider == "claude") {
            directory.selectClaudeAccount(
                accountId = option.accountId,
                runtime = option.runtime,
                wslDistro = option.wslDistro,
                runningSessions = "keep",
                onError = onErr,
            ) { move ->
                val note = if (move != null && move.notMoved > 0) {
                    "Switched · ${move.notMoved} running kept prior login"
                } else {
                    "Switched Claude to ${option.label}"
                }
                onSwitched(note)
            }
        } else {
            directory.selectCodexAccount(
                accountId = option.accountId,
                runtime = option.runtime,
                wslDistro = option.wslDistro,
                onError = onErr,
            ) {
                onSwitched("Switched Codex to ${option.label}")
            }
        }
    }

    override fun selectDataAccount(page: Page.AccountsPage, provider: String, accountId: String?) {
        if (page.selectingDataProvider != null || page.switching) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.selectingDataProvider = provider
        page.problem = null
        page.notice = null
        redraw()
        directory.selectDataAccount(
            provider = provider,
            accountId = accountId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@selectDataAccount
                page.selectingDataProvider = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { activeId ->
            if (destroyed || link.directory !== directory) return@selectDataAccount
            page.selectingDataProvider = null
            page.notice = if (activeId != null) "Updated $provider account" else "Cleared $provider account"
            if (page in pages) {
                cheer()
                refreshAccounts(page, staleRefresh = false, force = true)
            }
            redraw()
        }
    }

    override fun refreshRestartResumable(page: Page.RestartResumablePage) {
        if (page.busy) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.note = null
        page.confirmingDismissAll = false
        if (directory == null) return redraw()
        val seq = ++page.loadSeq
        page.busy = true
        page.busySessionId = null
        redraw()
        directory.loadRestartResumable(
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRestartResumable
                page.busy = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRestartResumable
            page.busy = false
            redraw()
        }
    }

    override fun continueRestartOffers(page: Page.RestartResumablePage, host: Host?, sessionIds: List<String>?) {
        if (page.busy) return
        val directory = link.directory
        page.confirmingDismissAll = false
        page.note = null
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val targets = if (host != null) listOf(host) else directory.restartResumable.map { it.host }.distinctBy { it.id }
        if (targets.isEmpty()) return redraw()
        val seq = ++page.loadSeq
        page.problem = null
        page.busy = true
        page.busySessionId = sessionIds?.singleOrNull()
        redraw()
        var left = targets.size
        var resumed = 0
        var continued = 0
        var refused = 0
        var firstError: String? = null
        fun finish() {
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return
            left--
            if (left > 0) return
            page.busy = false
            page.busySessionId = null
            val result = RestartResumeResult(emptyList(), emptyList(), resumedCount = resumed, continuedCount = continued, refusedCount = refused)
            when {
                result.hasRefusalOnly -> {
                    page.problem = listOfNotNull(result.summary, firstError).joinToString(" · ")
                    if (page in pages) buzzError()
                }
                firstError != null && resumed + continued == 0 -> {
                    page.problem = firstError
                    if (page in pages) buzzError()
                }
                else -> {
                    page.selectedKey = null
                    page.note = result.summary
                    page.problem = firstError
                    if (page in pages) cheer()
                }
            }
            redraw()
        }
        targets.forEach { target ->
            directory.continueRestartOffers(
                target,
                sessionIds,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@continueRestartOffers
                    if (firstError == null) firstError = why
                    finish()
                },
            ) { result ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@continueRestartOffers
                resumed += result.resumedCount
                continued += result.continuedCount
                refused += result.refusedCount
                finish()
            }
        }
    }

    override fun dismissRestartOffers(page: Page.RestartResumablePage, host: Host?, sessionIds: List<String>?) {
        if (page.busy) return
        val directory = link.directory
        page.confirmingDismissAll = false
        page.note = null
        if (directory == null) {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val targets = if (host != null) listOf(host) else directory.restartResumable.map { it.host }.distinctBy { it.id }
        if (targets.isEmpty()) return redraw()
        val seq = ++page.loadSeq
        page.problem = null
        page.busy = true
        page.busySessionId = sessionIds?.singleOrNull()
        redraw()
        var left = targets.size
        var dismissed = 0
        var firstError: String? = null
        fun finish() {
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return
            left--
            if (left > 0) return
            page.busy = false
            page.busySessionId = null
            if (firstError != null && dismissed == 0) {
                page.problem = firstError
                if (page in pages) buzzError()
            } else {
                page.selectedKey = null
                page.note = RestartResumeResult(emptyList(), emptyList(), dismissed = dismissed).summary
                page.problem = firstError
                if (page in pages) cheer()
            }
            redraw()
        }
        targets.forEach { target ->
            directory.dismissRestartOffers(
                target,
                sessionIds,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@dismissRestartOffers
                    if (firstError == null) firstError = why
                    finish()
                },
            ) { result ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@dismissRestartOffers
                dismissed += result.dismissed
                finish()
            }
        }
    }

    private fun resetTransientLoading() {
        var interruptedQueueEditPage: Page.ChatPage? = null
        pages.forEach { p ->
            when (p) {
                is Page.More -> {
                    p.chatsSeq++
                    p.pausing = false
                    p.savingPermission = false
                    p.checking = false
                    p.resetting = false
                    p.retryingKickoff = false
                    p.loadingAvatar = false
                }
                is Page.ItemPage -> {
                    p.sending = false
                    p.pictures.entries.removeAll { it.value is Shot.Coming }
                }
                is Page.Away -> {
                    awaySeq++
                    p.sending = false
                }
                is Page.AutomationPage -> {
                    p.sending = false
                    p.loadingDetail = false
                }
                is Page.NewAutomationPage -> p.creating = false
                is Page.SuggestionPage -> p.sending = false
                is Page.SearchChatsPage -> {
                    p.searching = false
                    p.revealingSessionId = null
                }
                is Page.SearchFilesPage -> p.searching = false
                is Page.SearchCodePage -> p.searching = false
                is Page.VaultPage -> p.searching = false
                is Page.MemoryPage -> {
                    p.saving = false
                    p.forgetting = null
                    p.rewording = null
                    p.undoing = null
                    p.tidying = false
                }
                is Page.ToolsPage -> {
                    p.toolDetailSeq++
                    p.checkSeq++
                    p.integrationsSeq++
                    p.checking = false
                    p.togglingHostMcp = false
                    p.loadingToolDetails = false
                    p.updatingGoogleBot = false
                    p.loadingIntegrations = false
                    p.updatingIntegration = false
                }
                is Page.SkillsPage -> p.loading = false
                is Page.GroupsPage -> p.reorderingGroupId = null
                is Page.NewGroupPage -> p.creating = false
                is Page.GroupChatPage -> {
                    p.sending = false
                    p.stopping = false
                    p.creatingThread = false
                    p.renamingThread = false
                    p.updatingRoom = false
                    p.deletingRoom = false
                    p.loadingTurnRows = false
                }
                is Page.WebhookPage -> {
                    p.cardSeq++
                    p.toggling = false
                    p.refreshingCard = false
                    p.confirmingSample = false
                    p.sendingSample = false
                }
                is Page.LookAroundPage -> p.saving = false
                is Page.IssuesPage -> {
                    p.countSeq++
                    p.creating = false
                }
                is Page.IssuePage -> {
                    p.posting = false
                    p.updatingState = false
                    p.renamingTitle = false
                }
                is Page.IssueLabelsPage -> p.updatingLabel = null
                is Page.IssueAssigneesPage -> p.updatingLogin = null
                is Page.LinearIssuesPage -> {
                    p.loadSeq++
                    p.teamsSeq++
                    p.workspaceSeq++
                    p.loading = false
                    p.creating = false
                    p.statusLoaded = false
                    p.status = null
                    p.loadingMoreMcp = false
                    p.switchingWorkspace = false
                }
                is Page.LinearIssuePage -> {
                    p.mutationSeq++
                    p.updatingState = false
                    p.updatingPriority = false
                    p.posting = false
                    p.labelsLoading = false
                    p.updatingLabels = false
                    p.membersLoading = false
                    p.updatingAssignee = false
                }
                is Page.LinearProjectsPage -> {
                    p.loadSeq++
                    p.loading = false
                    p.creatingProject = false
                    p.confirmingCreateProject = false
                    p.pendingProjectName = null
                    p.pendingProjectTeamId = null
                    p.pendingProjectWorkspaceId = null
                }
                is Page.LinearProjectIssuesPage -> p.loading = false
                is Page.PrsPage -> p.countSeq++
                is Page.PrPage -> {
                    p.rerunning = false
                    p.posting = false
                    p.resolvingThread = null
                    p.replyingCommentId = null
                    p.markingReady = false
                    p.markingDraft = false
                    p.updatingPrState = false
                    p.renamingTitle = false
                    p.merging = false
                    p.togglingAutoMerge = false
                    p.resolvingBase = false
                    p.togglingFilePath = null
                    p.updatingPrBody = false
                }
                is Page.PrReviewersPage -> p.updatingLogin = null
                is Page.DiffPage -> {
                    p.staging = false
                    p.discarding = false
                }
                is Page.FilesPage -> {
                    p.serverDirSeq++
                    p.mutateSeq++
                    p.loadingFlat = false
                    p.loadingServerDir = false
                    p.mutatingFile = false
                }
                is Page.FilePreviewPage -> {
                    p.loadSeq++
                    p.docLinkSeq++
                    p.artifactSeq++
                    p.editSeq++
                    p.loadingChunk = false
                    p.loadingDocLink = false
                    p.openingOnHost = false
                    p.loadingArtifact = false
                    p.savingEdit = false
                }
                is Page.BranchesPage -> {
                    p.switchingTo = null
                    p.searchingRefs = false
                }
                is Page.JiraIssuesPage -> {
                    p.loadSeq++
                    p.filterSeq++
                    p.loading = false
                    p.statusLoaded = false
                    p.status = null
                    p.savingFilters = false
                }
                is Page.TerminalPage -> {
                    p.loadSeq++
                    p.autoRestoreFitSeq++
                    p.transcriptSeq++
                    p.resolvePathSeq++
                    p.terminalViewSeq++
                    p.waitSeq++
                    p.autoRestoreFitLoaded = false
                    p.loading = false
                    p.loadingProcess = false
                    p.updatingAutoRestoreFit = false
                    p.renamingTerminal = false
                    p.loadingTranscript = false
                    p.loadingScrollback = false
                    p.savingQuickCmd = false
                    p.resolvingPath = false
                    p.updatingTerminalView = false
                    p.waitingTerminal = false
                    p.waitCallId = null
                    p.terminalNotice = null
                    p.terminalNoticeIsError = false
                    nativeChatSubs.remove(p)
                    p.transcriptStreamId = null
                }
                is Page.ArtifactsPage -> {
                    p.loadSeq++
                    p.loading = false
                    p.loadingMore = false
                }
                is Page.HostHealthPage -> {
                    p.loadSeq++
                    p.agentRefreshSeq++
                    p.repoAdmissionSeq++
                    p.speechSetupSeq++
                    p.loading = false
                    p.refreshingAgents = false
                    p.autoRestoreFitLoaded = false
                    p.updatingSetting = null
                    p.repoAdmissionBusy = false
                    p.updatingSpeechSetup = false
                }
                is Page.BrowserPage -> {
                    p.loadSeq++
                    p.busy = false
                }
                is Page.UpdatesPage -> {
                    p.loadSeq++
                    if (p.restartingHostIds.isNotEmpty()) {
                        p.restartingHostIds = emptySet()
                        p.note = null
                        p.noteIsError = false
                        p.statuses = null
                    }
                    p.loading = false
                    p.busy = false
                    p.checkingHostId = null
                    p.downloadingHostId = null
                    p.installingHostId = null
                    p.confirmingInstallHostId = null
                    p.updatingCliKey = null
                    p.confirmingCliUpdate = null
                }
                is Page.Coders -> {
                    p.clearingActivity = false
                    p.confirmingClearActivity = false
                }
                is Page.PairedServersPage -> p.loading = false
                is Page.SshTargetsPage -> {
                    p.loading = false
                    p.confirmingConnectId = null
                    p.connectingId = null
                    p.checkingStateId = null
                    p.updatingManagedId = null
                    p.confirmingManagedUpdate = null
                    p.checkingRemoteAgentsId = null
                    p.notice = null
                }
                is Page.Connection -> {
                    p.loadingDirectEndpoints = false
                }
                is Page.AccountsPage -> {
                    p.loadSeq++
                    p.loading = false
                    p.switching = false
                    p.renamingAccountId = null
                    p.pickingProvider = null
                    p.confirming = null
                    p.selectingDataProvider = null
                    p.confirmSelectOrgId = null
                    p.selectingOrg = false
                    p.loadingGoogle = false
                    p.confirmGoogleDefault = null
                    p.updatingGoogleDefault = false
                    cancelTrackedAccounts(p, directory = null)
                    cancelTrackedOrcaAccount(p, directory = null)
                }
                is Page.GitLabTodosPage -> {
                    p.loadSeq++
                    p.bootstrapSeq++
                    p.loading = false
                    p.openingTodoId = null
                }
                is Page.GitLabWorkItemsPage -> {
                    p.requestSeq++
                    p.bootstrapSeq++
                    p.loading = false
                    p.creating = false
                }
                is Page.GitLabWorkItemPage -> {
                    p.loadSeq++
                    p.resolveMrBaseSeq++
                    p.loading = false
                    p.confirmingRetryJobId = null
                    p.retryingJobId = null
                    p.confirmingMrAction = null
                    p.mrActionBusy = false
                    p.resolvingDiscussionId = null
                    p.postingComment = false
                    p.resolvingMrBase = false
                }
                is Page.GitLabMRReviewersPage -> {
                    p.detailsSeq++
                    p.loading = false
                    p.updatingUserId = null
                    p.loadedDetails = false
                    p.notice = null
                }
                is Page.GitLabJobTracePage -> p.loading = false
                is Page.AccessRequestsPage -> p.loading = false
                is Page.RestartResumablePage -> {
                    p.loadSeq++
                    p.busy = false
                    p.busySessionId = null
                }
                is Page.StartCoder -> {
                    if (p.starting) {
                        p.starting = false
                        p.problem = "Lost the connection while starting. Tap Start to check."
                    }
                    p.loadingTaskFolder = false
                    p.loadingPrEligibility = false
                    p.prEligibilitySeq++
                    p.draftingPr = false
                    p.prDraftSeq++
                    p.prDraftCall = null
                    p.creatingPrNow = false
                    p.checkingAtRisk = false
                    p.syncingGit = false
                    p.confirmingPublish = false
                    p.gitLoaded = false
                    p.confirmingAbort = false
                    p.confirmingMergeComplete = false
                    p.activating = false
                    p.upstreamLoaded = false
                    p.upstreamInfo = null
                    p.upstreamSeq++
                    p.fetching = false
                    p.rebasing = false
                    p.completingMerge = false
                    p.abortingConflict = false
                    p.confirmingResolve = null
                    p.resolvingPath = null
                    p.stagingAll = false
                    p.unstagingAll = false
                    p.draftingCommit = false
                    p.commitDraftSeq++
                    p.commitDraftCall = null
                    p.committing = false
                    p.pinning = false
                    p.savingNote = false
                    p.savingMute = false
                    p.muteLoaded = false
                    p.sleeping = false
                    p.archiving = false
                    p.loadingCommitModels = false
                    p.confirmingForkSync = false
                    p.syncingFork = false
                    p.openingDiffPath = null
                    p.creatingDraftChat = false
                }
                is Page.Projects -> {
                    p.requestedIconIds.clear()
                    p.updatingUiFilter = false
                    p.allTabsStreamId = null
                    p.creatingFolderWorkspace = false
                }
                is Page.PairedServerAskPage -> p.deciding = false
                is Page.AccessRequestPage -> p.deciding = false
                is Page.SharedBotsPage -> {
                    p.loadSeq++
                    p.loading = false
                    p.answeringId = null
                    p.confirming = null
                    p.loadingShareReview = false
                }
                is Page.RelayedWorktreesPage -> {
                    p.loadSeq++
                    p.loading = false
                }
                is Page.SessionTabsPage -> {
                    p.loading = false
                    p.activatingTabId = null
                    p.reopeningClosed = false
                    p.movingTabId = null
                    p.creatingTerminal = false
                    p.confirmCloseTabId = null
                    p.closingTabId = null
                    p.tabsStreamId = null
                }
                is Page.MarkdownTabPage -> {
                    p.loading = false
                    p.loadingImageUrl = null
                    p.saving = false
                }
                is Page.VaultSessionPage -> {
                    p.loadingHandoff = false
                    p.preparingResume = false
                    p.loadingTranscript = false
                }
                is Page.AgentsPage -> {
                    p.loadSeq++
                    p.loading = false
                }
                is Page.AgentConversationPage -> {
                    p.loadSeq++
                    p.loading = false
                }
                is Page.WorktreeListPage -> {
                    p.loadSeq++
                    p.loading = false
                }
                is Page.WorktreeInfoPage -> {
                    p.loadSeq++
                    p.loading = false
                    p.loadingRepoHooks = false
                    p.confirmRevokeHookTrust = false
                    p.revokingHookTrust = false
                    p.savingSparsePreset = false
                    p.updatingRepoPrefs = false
                }
                is Page.LinearViewsPage -> {
                    p.loadSeq++
                    p.loading = false
                }
                is Page.LinearCustomViewPage -> {
                    p.loadSeq++
                    p.loading = false
                }
                is Page.GitHubWorkItemPreviewPage -> {
                    p.loadSeq++
                    p.loading = false
                }
                is Page.PrFileDiffPage -> {
                    p.loadSeq++
                    p.loading = false
                    p.togglingViewed = false
                    p.commentingLine = false
                }
                is Page.GitHubProjectsPage -> {
                    p.loadSeq++
                    p.loading = false
                    p.resolvingRef = false
                }
                is Page.GitHubProjectPage -> {
                    p.loadSeq++
                    p.detailSeq++
                    p.loading = false
                    p.loadingDetail = false
                    p.detailItem = null
                    p.detailTitle = null
                    p.selectedItemRow = null
                    p.pickingFieldId = null
                    p.pickingLabels = false
                    p.pickingAssignees = false
                    p.pickingIssueType = false
                    p.slugLabels = null
                    p.slugAssignees = null
                    p.slugIssueTypes = null
                    p.mutatingItem = false
                }
                is Page.McpServersPage -> {
                    p.loadSeq++
                    p.detailSeq++
                    p.loading = false
                    p.loadingDetails = false
                    p.checkingProblems = false
                    p.problemRequestId = null
                    p.confirmingRestartStale = false
                    p.restartingStale = false
                    p.updatingServerId = null
                    p.previewingPaste = false
                    p.copyingMcpKey = null
                }
                is Page.ChatPage -> {
                    p.loadingVisual = false
                    p.togglingSlackMirror = false
                    p.actingSlackPostId = null
                    p.savingOption = false
                    p.openingWorkerId = null
                    p.showingMcp = false
                    p.expandedMcpServer = null
                    p.showingCommands = false
                    p.pickingOptions = false
                    p.confirmingCommand = null
                    p.clearRewindConfirm()
                    p.pendingRewindNote = null
                    p.lastSeenSessionId = null
                    p.showingWorkers = false
                    p.showingQueue = false
                    p.queueNotice = null
                    val hadOpenedQueueWrite = p.editingQueueEditId != null && p.editHoldOpenedWrite
                    val preservedQueueDraft = p.editingQueueDraft
                    if (hadOpenedQueueWrite) {
                        val writeOnTop = this.page is Page.Write && pages.getOrNull(pages.size - 2) === p
                        if (!preservedQueueDraft.isNullOrBlank()) {
                            p.draft = mergeDraftText(p.draft, preservedQueueDraft)
                            p.queueNotice = "Connection lost — edit moved to chat box"
                            p.problem = "Connection lost — edit moved to chat box"
                        } else if (writeOnTop) {
                            p.queueNotice = "Connection lost — edit cancelled"
                            p.problem = "Connection lost — edit cancelled"
                        }
                        if (writeOnTop) interruptedQueueEditPage = p
                    }
                    cancelQueueEdit(p, redrawNow = false)
                    p.showingGoal = false
                    p.goalDraft = null
                    p.confirmingClearGoal = false
                    p.renamingChat = false
                    p.loadingItemId = null
                    p.statusActionKey = null
                    p.loadingKeepOpen = false
                    p.updatingKeepOpen = false
                    p.checkingRequestId = null
                    p.sendingRunId = null
                    p.answeringOffer = false
                    p.settingTargetAgent = false
                    p.loadingVisualImageSrc = null
                    p.loadingAttachmentPath = null
                    p.reopeningWorkerPaneKey = null
                    p.loadingChatImagePath = null
                    p.confirmCloseSession = false
                    p.closingSession = false
                    p.attachingSession = false
                }
                else -> Unit
            }
        }
        val interrupted = interruptedQueueEditPage
        if (interrupted != null && this.page is Page.Write && pages.getOrNull(pages.size - 2) === interrupted) {
            buzzError()
            back()
        }
    }

    override fun openCreatePr(page: Page.StartCoder) {
        val directory = link.directory
        val requestedBranch = page.project.branch
        val seq = ++page.prEligibilitySeq
        page.creatingPr = true
        page.confirmingCreatePr = false
        page.prCreateNote = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.prEligibility = null
        page.loadingPrEligibility = directory != null
        view.scrollTo(0, 0)
        redraw()
        directory?.loadPrCreationEligibility(
            page.project,
            page.git,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.prEligibilitySeq != seq || !page.creatingPr || page.project.branch != requestedBranch) return@loadPrCreationEligibility
                page.loadingPrEligibility = false
                page.problem = why
                redraw()
            },
        ) { eligibility ->
            if (destroyed || link.directory !== directory || page.prEligibilitySeq != seq || !page.creatingPr || page.project.branch != requestedBranch) return@loadPrCreationEligibility
            page.loadingPrEligibility = false
            page.prEligibility = eligibility
            if (!eligibility.supportsDraft) page.prDraft = false
            if (eligibility.provider.isBlank() || eligibility.provider == "unsupported") {
                directory.detectHostedReviewProvider(page.project, onError = {}) { detected ->
                    if (destroyed || link.directory !== directory || page.prEligibilitySeq != seq || !page.creatingPr || page.project.branch != requestedBranch) return@detectHostedReviewProvider
                    page.detectedProvider = detected.takeIf { it != "unsupported" }
                    redraw()
                }
            }
            redraw()
        }
    }

    override fun draftPrFields(page: Page.StartCoder) {
        val directory = link.directory
        val eligibility = page.prEligibility ?: return
        val requestedBranch = page.project.branch
        val base = eligibility.defaultBaseRef ?: "main"
        val initialTitle = page.prTitleDraft
        val initialBody = page.prBodyDraft
        val initialDraft = page.prDraft
        stopDraftPr(page, notifyHost = false)
        val seq = page.prDraftSeq
        page.confirmingCreatePr = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.draftingPr = directory != null
        redraw()
        page.prDraftCall = directory?.generatePrFields(
            page.project,
            base,
            eligibility.provider,
            initialTitle.orEmpty(),
            initialBody.orEmpty(),
            initialDraft,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.prDraftSeq != seq || !page.creatingPr || page.project.branch != requestedBranch) return@generatePrFields
                page.prDraftCall = null
                page.draftingPr = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { fields ->
            if (destroyed || link.directory !== directory || page.prDraftSeq != seq || !page.creatingPr || page.project.branch != requestedBranch) return@generatePrFields
            page.prDraftCall = null
            page.draftingPr = false
            var applied = false
            if (page.prTitleDraft.isNullOrBlank() || page.prTitleDraft == initialTitle) {
                page.prTitleDraft = fields.title
                applied = true
            }
            if (page.prBodyDraft.isNullOrBlank() || page.prBodyDraft == initialBody) {
                page.prBodyDraft = fields.body
                applied = true
            }
            if (eligibility.supportsDraft && page.prDraft == initialDraft) {
                if (page.prDraft != fields.draft) applied = true
                page.prDraft = fields.draft
            }
            if (applied && page in pages) cheer()
            redraw()
        }
    }

    override fun cancelDraftPr(page: Page.StartCoder) {
        stopDraftPr(page, notifyHost = true)
        redraw()
    }

    private fun stopDraftPr(page: Page.StartCoder, notifyHost: Boolean) {
        val wasDrafting = page.draftingPr || page.prDraftCall != null
        page.prDraftSeq++
        val call = page.prDraftCall
        page.prDraftCall = null
        page.draftingPr = false
        if (wasDrafting) {
            link.directory?.forgetCall(call)
            if (notifyHost) link.directory?.cancelGeneratePullRequestFields(page.project)
        }
    }

    override fun createPr(page: Page.StartCoder) {
        if (page.creatingPrNow) return
        val directory = link.directory
        val eligibility = page.prEligibility ?: return
        val requestedBranch = page.project.branch
        val title = page.prTitleDraft?.trim().orEmpty()
        if (title.isEmpty()) return
        stopDraftPr(page, notifyHost = true)
        page.confirmingCreatePr = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.creatingPrNow = directory != null
        redraw()
        if (page.stackedPr && eligibility.stackedCreationSupported) {
            val base = eligibility.defaultBaseRef ?: "main"
            val provider = eligibility.provider.takeIf { it.isNotBlank() && it != "unsupported" }
                ?: page.detectedProvider
                ?: "github"
            directory?.createStackedPr(
                page.project,
                base,
                title,
                page.prBodyDraft.orEmpty(),
                page.prDraft && eligibility.supportsDraft,
                provider,
                false,
                onError = { why ->
                    if (destroyed || link.directory !== directory || page.project.branch != requestedBranch) return@createStackedPr
                    page.creatingPrNow = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { created ->
                if (destroyed || link.directory !== directory || page.project.branch != requestedBranch) return@createStackedPr
                page.creatingPrNow = false
                page.creatingPr = false
                page.stackedPr = false
                val number = created.number
                page.prCreateNote = created.stackNumber?.let { "Created stacked PR #$number (stack #$it)" }
                    ?: "Created stacked PR #$number"
                page.pr = dev.orcawatch.orca.PullRequest(
                    number = number,
                    title = title,
                    state = if (page.prDraft && eligibility.supportsDraft) "draft" else "open",
                    checksStatus = null,
                    baseRef = eligibility.defaultBaseRef,
                    branchName = requestedBranch,
                )
                page.prTitleDraft = null
                page.prBodyDraft = null
                page.prDraft = false
                if (page in pages) cheer()
                redraw()
                directory.loadPrForBranch(page.project) { pr ->
                    if (destroyed || link.directory !== directory || page.project.branch != requestedBranch) return@loadPrForBranch
                    if (pr != null) page.pr = pr
                    redraw()
                }
            }
            return
        }
        directory?.createPr(
            page.project,
            eligibility,
            title,
            page.prBodyDraft.orEmpty(),
            page.prDraft,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.project.branch != requestedBranch) return@createPr
                page.creatingPrNow = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { number ->
            if (destroyed || link.directory !== directory || page.project.branch != requestedBranch) return@createPr
            page.creatingPrNow = false
            page.creatingPr = false
            page.prCreateNote = "Created PR #$number"
            page.pr = dev.orcawatch.orca.PullRequest(
                number = number,
                title = title,
                state = if (page.prDraft && eligibility.supportsDraft) "draft" else "open",
                checksStatus = null,
                baseRef = eligibility.defaultBaseRef,
                branchName = requestedBranch,
            )
            page.prTitleDraft = null
            page.prBodyDraft = null
            page.prDraft = false
            if (page in pages) cheer()
            redraw()
            directory.loadPrForBranch(page.project) { pr ->
                if (destroyed || link.directory !== directory || page.project.branch != requestedBranch) return@loadPrForBranch
                if (pr != null) page.pr = pr
                redraw()
            }
        }
    }

    override fun refreshRepoPrs(page: Page.PrsPage) {
        val directory = link.directory
        val wantedQuery = page.query
        page.problem = if (directory == null) "Not connected to Orca" else null
        val noCache = page.prs != null
        page.prs = null
        page.totalCount = null
        redraw()
        directory?.loadRepoPrs(
            page.project,
            query = wantedQuery,
            noCache = noCache,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoPrs
                page.problem = why
                redraw()
            },
        ) { prs ->
            if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoPrs
            page.prs = prs
            redraw()
        }
        val cSeq = ++page.countSeq
        directory?.countGitHubWorkItems(page.project, "pr", wantedQuery, noCache = noCache, onError = {}) { count ->
            if (destroyed || link.directory !== directory || page.query != wantedQuery || cSeq != page.countSeq) return@countGitHubWorkItems
            page.totalCount = count
            redraw()
        }
    }

    override fun searchRepoPrs(page: Page.PrsPage, query: String?) {
        val directory = link.directory
        val wantedQuery = query?.trim()?.ifEmpty { null }
        page.query = wantedQuery
        page.prs = null
        page.totalCount = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        redraw()
        directory?.loadRepoPrs(
            page.project,
            query = wantedQuery,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoPrs
                page.problem = why
                redraw()
            },
        ) { prs ->
            if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoPrs
            page.prs = prs
            redraw()
        }
        val cSeq = ++page.countSeq
        directory?.countGitHubWorkItems(page.project, "pr", wantedQuery, onError = {}) { count ->
            if (destroyed || link.directory !== directory || page.query != wantedQuery || cSeq != page.countSeq) return@countGitHubWorkItems
            page.totalCount = count
            redraw()
        }
    }

    override fun searchRepoIssues(page: Page.IssuesPage, query: String?) {
        val directory = link.directory
        val wantedQuery = query?.trim()?.ifEmpty { null }
        page.query = wantedQuery
        page.issues = null
        page.totalCount = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        redraw()
        directory?.loadRepoIssues(
            page.project,
            query = wantedQuery,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoIssues
                page.problem = why
                redraw()
            },
        ) { issues ->
            if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoIssues
            page.issues = issues
            redraw()
        }
        val cSeq = ++page.countSeq
        directory?.countGitHubWorkItems(page.project, "issue", wantedQuery, onError = {}) { count ->
            if (destroyed || link.directory !== directory || page.query != wantedQuery || cSeq != page.countSeq) return@countGitHubWorkItems
            page.totalCount = count
            redraw()
        }
    }

    private fun updatePr(page: Page.PrPage, updated: dev.orcawatch.orca.PullRequest) {
        page.pr = updated
        pages.forEach { parent ->
            when (parent) {
                is Page.StartCoder -> if (parent.project.host.id == page.project.host.id && parent.project.id == page.project.id && parent.pr?.number == updated.number) {
                    parent.pr = updated
                }
                is Page.PrsPage -> if (parent.project.host.id == page.project.host.id && (parent.project.id == page.project.id || (parent.project.repoId != null && parent.project.repoId == page.project.repoId))) {
                    parent.prs = parent.prs?.map { if (it.number == updated.number) updated else it }
                }
                else -> Unit
            }
        }
    }

    override fun replyToPrReviewThread(page: Page.PrPage, comment: dev.orcawatch.orca.PrComment, body: String) {
        if (page.replyingCommentId != null) return
        val directory = link.directory
        page.commentsError = if (directory == null) "Not connected to Orca" else null
        page.postedNote = null
        page.replyingCommentId = if (directory != null) comment.id else null
        redraw()
        directory?.replyToPrReviewThread(
            page.project,
            page.pr,
            comment,
            body,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@replyToPrReviewThread
                page.replyingCommentId = null
                page.commentsError = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { posted ->
            if (destroyed || link.directory !== directory) return@replyToPrReviewThread
            page.replyingCommentId = null
            page.postedNote = "Reply posted"
            if (posted != null) page.comments = page.comments.orEmpty() + posted
            if (page in pages) cheer()
            redraw()
            directory.loadPrComments(page.project, page.pr, noCache = true, onError = {}) { comments ->
                if (destroyed || link.directory !== directory) return@loadPrComments
                page.comments = comments
                redraw()
            }
        }
    }

    override fun markPrReady(page: Page.PrPage) {
        if (page.markingReady) return
        val directory = link.directory
        page.confirmingReady = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.markingReady = directory != null
        redraw()
        directory?.markPrReady(
            page.project,
            page.pr,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@markPrReady
                page.markingReady = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@markPrReady
            page.markingReady = false
            updatePr(page, page.pr.copy(state = "open"))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun togglePrReviewer(page: Page.PrReviewersPage, login: String, request: Boolean) {
        if (page.updatingLogin != null) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.updatingLogin = if (directory != null) login else null
        redraw()
        directory?.setPrReviewer(
            page.project,
            page.pr,
            login,
            requested = request,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setPrReviewer
                page.updatingLogin = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setPrReviewer
            page.updatingLogin = null
            val next = if (request) {
                (page.pr.requestedReviewers + login).distinctBy { it.lowercase() }
            } else {
                page.pr.requestedReviewers.filterNot { it.equals(login, ignoreCase = true) }
            }
            val updated = page.pr.copy(requestedReviewers = next)
            page.pr = updated
            pages.filterIsInstance<Page.PrPage>()
                .lastOrNull { it.project.host.id == page.project.host.id && it.project.id == page.project.id && it.pr.number == updated.number }
                ?.let { parent -> updatePr(parent, updated) }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun updatePrTitle(page: Page.PrPage, title: String) {
        if (page.renamingTitle) return
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.renamingTitle = directory != null
        redraw()
        directory?.updatePrTitle(
            page.project,
            page.pr,
            cleaned,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@updatePrTitle
                page.renamingTitle = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@updatePrTitle
            page.renamingTitle = false
            updatePr(page, page.pr.copy(title = cleaned))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun markPrDraft(page: Page.PrPage) {
        if (page.markingDraft) return
        val directory = link.directory
        page.confirmingDraft = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.markingDraft = directory != null
        redraw()
        directory?.markPrDraft(
            page.project,
            page.pr,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@markPrDraft
                page.markingDraft = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@markPrDraft
            page.markingDraft = false
            updatePr(page, page.pr.copy(state = "draft", autoMergeEnabled = false))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setPrState(page: Page.PrPage, state: String) {
        if (page.updatingPrState) return
        val directory = link.directory
        page.confirmingPrState = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.updatingPrState = directory != null
        redraw()
        directory?.setPrState(
            page.project,
            page.pr,
            state,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setPrState
                page.updatingPrState = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setPrState
            page.updatingPrState = false
            updatePr(page, page.pr.copy(state = state, autoMergeEnabled = if (state == "closed") false else page.pr.autoMergeEnabled))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun mergePr(page: Page.PrPage) {
        if (page.merging) return
        val directory = link.directory
        page.confirmingMerge = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.merging = directory != null
        redraw()
        directory?.mergePr(
            page.project,
            page.pr,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@mergePr
                page.merging = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@mergePr
            page.merging = false
            updatePr(page, page.pr.copy(state = "merged"))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setPrAutoMerge(page: Page.PrPage, enabled: Boolean) {
        if (page.togglingAutoMerge) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.togglingAutoMerge = directory != null
        redraw()
        directory?.setPrAutoMerge(
            page.project,
            page.pr,
            enabled,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setPrAutoMerge
                page.togglingAutoMerge = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setPrAutoMerge
            page.togglingAutoMerge = false
            updatePr(page, page.pr.copy(autoMergeEnabled = enabled))
            if (page in pages) cheer()
            redraw()
        }
    }

    private fun refreshGitUpstream(page: Page.StartCoder, directory: BotDirectory) {
        if (destroyed || link.directory !== directory) return
        if (page.project.createInRepo || page.project.id.startsWith("folder:")) {
            page.upstreamSeq++
            page.upstreamLoaded = true
            page.upstreamInfo = null
            return
        }
        val expectedBranch = page.project.branch
        val seq = ++page.upstreamSeq
        page.upstreamLoaded = false
        directory.loadGitUpstreamStatus(
            page.project,
            onError = {
                if (destroyed || link.directory !== directory || page.project.branch != expectedBranch || seq != page.upstreamSeq) return@loadGitUpstreamStatus
                page.upstreamLoaded = false
                page.upstreamInfo = null
                redraw()
            },
        ) { info ->
            if (destroyed || link.directory !== directory || page.project.branch != expectedBranch || seq != page.upstreamSeq) return@loadGitUpstreamStatus
            page.upstreamLoaded = true
            page.upstreamInfo = info
            redraw()
        }
    }

    override fun syncGit(page: Page.StartCoder, push: Boolean) {
        if (page.syncingGit) return
        val directory = link.directory
        page.confirmingGit = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.syncingGit = directory != null
        redraw()
        val onError: (String) -> Unit = { why ->
            if (!destroyed && link.directory === directory) {
                page.syncingGit = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            }
        }
        val onDone = {
            if (!destroyed && link.directory === directory) {
                page.syncingGit = false
                page.gitNote = if (push) "Pushed to remote" else "Pulled latest changes"
                if (page in pages) cheer()
                redraw()
                directory?.loadGitStatus(page.project) { summary ->
                    if (destroyed || link.directory !== directory) return@loadGitStatus
                    page.git = summary
                    redraw()
                }
                if (directory != null) refreshGitUpstream(page, directory)
            }
            Unit
        }
        if (push) directory?.gitPush(page.project, onError, onDone) else directory?.gitPull(page.project, onError, onDone)
    }

    override fun publishBranch(page: Page.StartCoder) {
        if (page.syncingGit) return
        val directory = link.directory
        page.confirmingPublish = false
        page.confirmingGit = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.syncingGit = directory != null
        redraw()
        directory?.gitPush(
            page.project,
            publish = true,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@gitPush
                page.syncingGit = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@gitPush
            page.gitNote = "Published branch"
            if (page in pages) cheer()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.syncingGit = false
                page.gitLoaded = true
                if (summary != null) page.git = summary
                refreshGitUpstream(page, directory)
                if (page.creatingPr) {
                    if (summary != null) {
                        openCreatePr(page)
                    } else {
                        page.problem = "Branch pushed; tap Refresh to re-check PR status"
                        redraw()
                    }
                } else {
                    redraw()
                }
            }
        }
    }

    override fun gitFetch(page: Page.StartCoder) {
        if (page.fetching) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.fetching = directory != null
        redraw()
        directory?.gitFetch(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@gitFetch
                page.fetching = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@gitFetch
            page.fetching = false
            page.gitNote = "Fetched remote"
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
            refreshGitUpstream(page, directory)
        }
    }

    override fun fastForwardGit(page: Page.StartCoder) {
        if (page.syncingGit) return
        val directory = link.directory
        page.confirmingGit = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.syncingGit = directory != null
        redraw()
        directory?.gitFastForward(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@gitFastForward
                page.syncingGit = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { stashConflict ->
            if (destroyed || link.directory !== directory) return@gitFastForward
            page.syncingGit = false
            if (stashConflict) page.problem = "Updated, but stash conflicted — check Orca"
            else page.gitNote = "Fast-forwarded"
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
            refreshGitUpstream(page, directory)
        }
    }

    override fun rebaseFromBase(page: Page.StartCoder, baseRef: String) {
        if (page.rebasing) return
        val directory = link.directory
        page.confirmingRebase = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.rebasing = directory != null
        redraw()
        directory?.gitRebaseFromBase(
            page.project,
            baseRef,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@gitRebaseFromBase
                page.rebasing = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { stashConflict ->
            if (destroyed || link.directory !== directory) return@gitRebaseFromBase
            page.rebasing = false
            val label = baseRef.removePrefix("origin/")
            if (stashConflict) page.problem = "Rebased onto $label, but stash conflicted — check Orca"
            else page.gitNote = "Rebased onto $label"
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
            refreshGitUpstream(page, directory)
        }
    }

    override fun completeMerge(page: Page.StartCoder) {
        if (page.completingMerge) return
        val directory = link.directory
        page.confirmingMergeComplete = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.completingMerge = directory != null
        redraw()
        directory?.completeGitMerge(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@completeGitMerge
                page.completingMerge = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@completeGitMerge
            page.completingMerge = false
            page.gitNote = "Merge completed"
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
            refreshGitUpstream(page, directory)
        }
    }

    override fun resolveGitConflict(page: Page.StartCoder, filePath: String, resolution: String) {
        if (page.resolvingPath != null) return
        val directory = link.directory
        page.confirmingResolve = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.resolvingPath = if (directory != null) filePath else null
        redraw()
        directory?.resolveGitConflict(
            page.project,
            filePath,
            resolution,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@resolveGitConflict
                page.resolvingPath = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
                directory.loadGitStatus(page.project) { summary ->
                    if (destroyed || link.directory !== directory) return@loadGitStatus
                    page.git = summary
                    redraw()
                }
            },
        ) {
            if (destroyed || link.directory !== directory) return@resolveGitConflict
            page.resolvingPath = null
            page.gitNote = if (resolution == "keep_file") "Kept file" else "Kept deletion"
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
            refreshGitUpstream(page, directory)
        }
    }

    override fun abortConflict(page: Page.StartCoder, operation: String) {
        if (page.abortingConflict) return
        val directory = link.directory
        page.confirmingAbort = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.abortingConflict = directory != null
        redraw()
        directory?.abortConflictOperation(
            page.project,
            operation,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@abortConflictOperation
                page.abortingConflict = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@abortConflictOperation
            page.abortingConflict = false
            page.gitNote = if (operation == "merge") "Merge aborted" else "Rebase aborted"
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
            refreshGitUpstream(page, directory)
        }
    }

    override fun searchFiles(page: Page.SearchFilesPage, query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val directory = link.directory
        page.query = trimmed
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.searching = directory != null
        page.matches = null
        page.truncated = false
        redraw()
        directory?.searchFiles(
            page.project,
            trimmed,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || page.query != trimmed) return@searchFiles
                page.searching = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) { matches, truncated ->
            if (destroyed || link.directory !== directory || page !in pages || page.query != trimmed) return@searchFiles
            page.searching = false
            page.matches = matches
            page.truncated = truncated
            redraw()
        }
    }

    override fun searchCode(page: Page.SearchCodePage, query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val directory = link.directory
        page.query = trimmed
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.searching = directory != null
        page.matches = null
        page.truncated = false
        redraw()
        directory?.searchCode(
            page.project,
            trimmed,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || page.query != trimmed) return@searchCode
                page.searching = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) { matches, truncated ->
            if (destroyed || link.directory !== directory || page !in pages || page.query != trimmed) return@searchCode
            page.searching = false
            page.matches = matches
            page.truncated = truncated
            redraw()
        }
    }

    override fun discardFile(page: Page.DiffPage) {
        if (page.discarding) return
        val directory = link.directory
        page.confirmingDiscard = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.discarding = directory != null
        redraw()
        directory?.discardFile(
            page.project,
            page.file.path,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@discardFile
                page.discarding = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@discardFile
            page.discarding = false
            if (page in pages) cheer()
            pages.filterIsInstance<Page.StartCoder>()
                .lastOrNull { it.project.host.id == page.project.host.id && it.project.id == page.project.id }
                ?.let { parent ->
                    directory.loadGitStatus(parent.project) { summary ->
                        if (destroyed || link.directory !== directory) return@loadGitStatus
                        parent.git = summary
                        redraw()
                    }
                }
            if (this.page === page) back() else redraw()
        }
    }

    override fun setFileStaged(page: Page.DiffPage, staged: Boolean) {
        if (page.staging) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.stagedNote = null
        page.staging = directory != null
        redraw()
        directory?.setFileStaged(
            page.project,
            page.file.path,
            staged,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setFileStaged
                page.staging = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setFileStaged
            page.staging = false
            page.file = page.file.copy(staged = staged)
            page.stagedNote = if (staged) "Staged" else "Unstaged"
            if (page in pages) cheer()
            redraw()
            pages.filterIsInstance<Page.StartCoder>()
                .lastOrNull { it.project.host.id == page.project.host.id && it.project.id == page.project.id }
                ?.let { parent ->
                    directory.loadGitStatus(parent.project) { summary ->
                        if (destroyed || link.directory !== directory) return@loadGitStatus
                        parent.git = summary
                        redraw()
                    }
                }
        }
    }

    override fun stageAllFiles(page: Page.StartCoder) {
        if (page.stagingAll) return
        val directory = link.directory
        val paths = page.git?.files?.filterNot { it.staged }?.map { it.path }.orEmpty()
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.commitNote = null
        page.stagingAll = directory != null
        redraw()
        directory?.stageAllFiles(
            page.project,
            paths,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@stageAllFiles
                page.stagingAll = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@stageAllFiles
            page.stagingAll = false
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
        }
    }

    override fun unstageAllFiles(page: Page.StartCoder) {
        if (page.unstagingAll) return
        val directory = link.directory
        val paths = page.git?.files?.filter { it.staged }?.map { it.path }.orEmpty()
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.commitNote = null
        page.unstagingAll = directory != null
        redraw()
        directory?.unstageAllFiles(
            page.project,
            paths,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@unstageAllFiles
                page.unstagingAll = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@unstageAllFiles
            page.unstagingAll = false
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
        }
    }

    override fun checkoutBranch(page: Page.BranchesPage, branch: String) {
        if (page.switchingTo != null) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.switchingTo = if (directory != null) branch else null
        redraw()
        directory?.checkoutBranch(
            page.project,
            branch,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@checkoutBranch
                page.switchingTo = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@checkoutBranch
            page.switchingTo = null
            pages.filterIsInstance<Page.StartCoder>().filter { it.project.host.id == page.project.host.id && it.project.id == page.project.id }.forEach { parent ->
                parent.project = parent.project.copy(branch = branch)
                parent.gitLoaded = false
                parent.upstreamLoaded = false
                parent.upstreamInfo = null
                parent.prLoaded = false
                parent.pr = null
                parent.hostedReview = null
                parent.hostedReviewLoaded = false
                parent.prEligibility = null
                parent.loadingPrEligibility = false
                parent.prTitleDraft = null
                parent.prBodyDraft = null
                parent.prDraft = false
                stopDraftCommit(parent, notifyHost = true)
                stopDraftPr(parent, notifyHost = true)
                parent.confirmingCreatePr = false
                parent.creatingPrNow = false
                parent.prCreateNote = null
                parent.atRiskFiles = null
                parent.checkingAtRisk = false
                parent.confirmingGit = null
                parent.confirmingRebase = false
                parent.confirmingMergeComplete = false
                parent.confirmingAbort = false
                parent.confirmingResolve = null
                parent.gitNote = null
                parent.confirmingSleep = false
                parent.confirmingArchive = false
            }
            if (page in pages) cheer()
            if (this.page === page) back() else redraw()
        }
    }

    override fun draftCommitMessage(page: Page.StartCoder) {
        if (page.draftingCommit) return
        val directory = link.directory
        val initialDraft = page.commitDraft
        stopDraftCommit(page, notifyHost = false)
        val seq = page.commitDraftSeq
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.commitNote = null
        page.draftingCommit = directory != null
        redraw()
        page.commitDraftCall = directory?.generateCommitMessage(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.commitDraftSeq != seq || !page.showingChanges) return@generateCommitMessage
                page.commitDraftCall = null
                page.draftingCommit = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { message ->
            if (destroyed || link.directory !== directory || page.commitDraftSeq != seq || !page.showingChanges) return@generateCommitMessage
            page.commitDraftCall = null
            page.draftingCommit = false
            if (page.commitDraft.isNullOrBlank() || page.commitDraft == initialDraft) {
                page.commitDraft = message
                if (page in pages) cheer()
            }
            redraw()
        }
    }

    override fun cancelDraftCommit(page: Page.StartCoder) {
        stopDraftCommit(page, notifyHost = true)
        redraw()
    }

    private fun stopDraftCommit(page: Page.StartCoder, notifyHost: Boolean) {
        val wasDrafting = page.draftingCommit || page.commitDraftCall != null
        page.commitDraftSeq++
        val call = page.commitDraftCall
        page.commitDraftCall = null
        page.draftingCommit = false
        if (wasDrafting) {
            link.directory?.forgetCall(call)
            if (notifyHost) link.directory?.cancelGenerateCommitMessage(page.project)
        }
    }

    override fun gitCommit(page: Page.StartCoder, message: String) {
        if (page.committing) return
        val directory = link.directory
        stopDraftCommit(page, notifyHost = true)
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.commitNote = null
        page.committing = directory != null
        redraw()
        directory?.gitCommit(
            page.project,
            message,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@gitCommit
                page.committing = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@gitCommit
            page.committing = false
            page.commitDraft = null
            page.commitNote = "Committed"
            if (page in pages) cheer()
            redraw()
            directory.loadGitStatus(page.project) { summary ->
                if (destroyed || link.directory !== directory) return@loadGitStatus
                page.git = summary
                redraw()
            }
            refreshGitUpstream(page, directory)
        }
    }

    override fun sleepWorkspace(page: Page.StartCoder) {
        if (page.sleeping) return
        val directory = link.directory
        page.confirmingSleep = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.gitNote = null
        page.sleeping = directory != null
        redraw()
        directory?.sleepWorkspace(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@sleepWorkspace
                page.sleeping = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@sleepWorkspace
            page.sleeping = false
            page.gitNote = "Workspace sleeping"
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun checkAtRiskBeforeArchive(page: Page.StartCoder) {
        if (page.checkingAtRisk) return
        val directory = link.directory
        page.confirmingSleep = false
        page.problem = null
        page.atRiskFiles = null
        if (directory == null) {
            page.confirmingArchive = true
            redraw()
            return
        }
        val projectId = page.project.id
        page.checkingAtRisk = true
        redraw()
        directory.loadAtRiskLocalFiles(page.project) { risk ->
            if (destroyed || link.directory !== directory || !page.checkingAtRisk || page.project.id != projectId) return@loadAtRiskLocalFiles
            page.checkingAtRisk = false
            page.atRiskFiles = risk
            page.confirmingArchive = true
            redraw()
        }
    }

    override fun archiveWorkspace(page: Page.StartCoder) {
        if (page.archiving) return
        val directory = link.directory
        page.confirmingArchive = false
        page.atRiskFiles = null
        page.checkingAtRisk = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.archiving = directory != null
        redraw()
        directory?.archiveWorkspace(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@archiveWorkspace
                page.archiving = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@archiveWorkspace
            page.archiving = false
            if (page in pages) cheer()
            if (this.page === page) back() else redraw()
        }
    }

    override fun setWorkspaceMuted(page: Page.StartCoder, muted: Boolean) {
        if (page.savingMute) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savingMute = directory != null
        redraw()
        directory?.setWorkspaceMuted(
            page.project.id,
            muted,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setWorkspaceMuted
                page.savingMute = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { map ->
            if (destroyed || link.directory !== directory) return@setWorkspaceMuted
            page.savingMute = false
            page.muteSupported = map != null
            page.muted = map?.get(page.project.id) == true
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setWorkspacePinned(page: Page.StartCoder, pinned: Boolean) {
        if (page.pinning) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.pinning = directory != null
        redraw()
        directory?.setWorkspacePinned(
            page.project,
            pinned,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setWorkspacePinned
                page.pinning = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setWorkspacePinned
            page.pinning = false
            page.project = page.project.copy(pinned = pinned)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setWorkspaceNote(page: Page.StartCoder, note: String) {
        if (page.savingNote) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.savingNote = directory != null
        redraw()
        directory?.setWorkspaceNote(
            page.project,
            note,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setWorkspaceNote
                page.savingNote = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setWorkspaceNote
            page.savingNote = false
            page.project = page.project.copy(note = note.trim().ifEmpty { null })
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun commentOnIssue(page: Page.IssuePage, text: String) {
        if (page.posting) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.postedNote = null
        page.posting = directory != null
        redraw()
        directory?.commentOnIssue(
            page.project,
            page.number,
            text,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@commentOnIssue
                page.posting = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { posted ->
            if (destroyed || link.directory !== directory) return@commentOnIssue
            page.posting = false
            page.draft = null
            page.postedNote = "Comment posted"
            if (posted != null) {
                page.issue = page.issue?.let { it.copy(comments = it.comments + posted) }
            }
            if (page in pages) cheer()
            redraw()
            directory.loadIssue(page.project, page.number, onError = {}) { refreshed ->
                if (destroyed || link.directory !== directory) return@loadIssue
                page.issue = refreshed
                redraw()
            }
        }
    }

    private fun syncIssue(page: Page.IssuePage, updated: dev.orcawatch.orca.GitHubIssue) {
        page.issue = updated
        pages.filterIsInstance<Page.IssuesPage>().forEach { parent ->
            if (parent.project.host.id != page.project.host.id || parent.project.repoId != page.project.repoId) return@forEach
            parent.issues = if (updated.state == "closed" && parent.query == null) {
                parent.issues?.filterNot { it.number == updated.number }
            } else {
                parent.issues?.map { if (it.number == updated.number) updated else it }
            }
            parent.totalCount = null
            parent.countSeq++
        }
    }

    override fun setIssueState(page: Page.IssuePage, state: String) {
        if (page.updatingState) return
        val directory = link.directory
        page.confirmingState = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.updatingState = directory != null
        redraw()
        directory?.setIssueState(
            page.project,
            page.number,
            state,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setIssueState
                page.updatingState = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setIssueState
            page.updatingState = false
            page.issue?.copy(state = state)?.let { syncIssue(page, it) }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun updateIssueTitle(page: Page.IssuePage, title: String) {
        if (page.renamingTitle) return
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.renamingTitle = directory != null
        redraw()
        directory?.updateIssueTitle(
            page.project,
            page.number,
            cleaned,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@updateIssueTitle
                page.renamingTitle = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@updateIssueTitle
            page.renamingTitle = false
            page.issue?.copy(title = cleaned)?.let { syncIssue(page, it) }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun toggleIssueLabel(page: Page.IssueLabelsPage, label: String, add: Boolean) {
        if (page.updatingLabel != null) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.updatingLabel = if (directory != null) label else null
        redraw()
        directory?.setIssueLabel(
            page.project,
            page.issue.number,
            label,
            add,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setIssueLabel
                page.updatingLabel = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setIssueLabel
            page.updatingLabel = null
            val next = if (add) {
                (page.issue.labels + label).distinctBy { it.lowercase() }
            } else {
                page.issue.labels.filterNot { it.equals(label, ignoreCase = true) }
            }
            val updated = page.issue.copy(labels = next)
            page.issue = updated
            pages.filterIsInstance<Page.IssuePage>()
                .lastOrNull { it.project.host.id == page.project.host.id && it.project.id == page.project.id && it.number == updated.number }
                ?.let { parent -> syncIssue(parent, updated) }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun toggleIssueAssignee(page: Page.IssueAssigneesPage, login: String, add: Boolean) {
        if (page.updatingLogin != null) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.updatingLogin = if (directory != null) login else null
        redraw()
        directory?.setIssueAssignee(
            page.project,
            page.issue.number,
            login,
            add,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setIssueAssignee
                page.updatingLogin = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setIssueAssignee
            page.updatingLogin = null
            val next = if (add) {
                (page.issue.assignees + login).distinctBy { it.lowercase() }
            } else {
                page.issue.assignees.filterNot { it.equals(login, ignoreCase = true) }
            }
            val updated = page.issue.copy(assignees = next)
            page.issue = updated
            pages.filterIsInstance<Page.IssuePage>()
                .lastOrNull { it.project.host.id == page.project.host.id && it.project.id == page.project.id && it.number == updated.number }
                ?.let { parent -> syncIssue(parent, updated) }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun workOnIssue(page: Page.IssuePage) {
        val issue = page.issue ?: return
        prefillAgentPrompt(page.project, "Work on issue #${issue.number}: ${issue.title.plain()}")
    }

    override fun workOnLinearIssue(page: Page.LinearIssuePage) {
        val issue = page.issue ?: return
        val project = page.project ?: return
        prefillAgentPrompt(project, "Work on ${issue.identifier}: ${issue.title.plain()}")
    }

    private fun loadLinearIssues(page: Page.LinearIssuesPage, directory: BotDirectory) {
        val seq = ++page.loadSeq
        val wantedQuery = page.query
        val wantedFilter = page.filter
        page.loading = true
        page.problem = null
        page.agentSearchPartial = false
        page.agentSearchErrors = emptyList()
        redraw()
        val onErr: (String) -> Unit = onErr@{ why ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq || page.query != wantedQuery || page.filter != wantedFilter) return@onErr
            page.loading = false
            page.problem = why
            redraw()
        }
        val onDone: (List<dev.orcawatch.orca.LinearIssue>) -> Unit = onDone@{ list ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq || page.query != wantedQuery || page.filter != wantedFilter) return@onDone
            page.loading = false
            page.issues = list
            redraw()
        }
        if (wantedQuery != null) {
            val wsId = page.status?.selectedWorkspaceId?.trim()?.ifEmpty { null }
            val crossWorkspace = wsId == null || wsId.equals("all", ignoreCase = true)
            if (crossWorkspace) {
                val primaryHost = directory.host(null) ?: Host(null, "")
                directory.agentSearchLinearIssues(
                    host = primaryHost,
                    query = wantedQuery,
                    workspaceId = wsId,
                    onError = {
                        if (destroyed || link.directory !== directory || page.loadSeq != seq || page.query != wantedQuery || page.filter != wantedFilter) return@agentSearchLinearIssues
                        directory.searchLinearIssues(wantedQuery, onErr, onDone)
                    },
                ) { res ->
                    if (destroyed || link.directory !== directory || page.loadSeq != seq || page.query != wantedQuery || page.filter != wantedFilter) return@agentSearchLinearIssues
                    page.loading = false
                    page.issues = res.items
                    page.agentSearchPartial = res.partial
                    page.agentSearchErrors = res.workspaceErrors
                    redraw()
                }
            } else {
                directory.searchLinearIssues(wantedQuery, onErr, onDone)
            }
        } else {
            directory.loadLinearIssues(wantedFilter, onErr, onDone)
        }
    }

    override fun setLinearFilter(page: Page.LinearIssuesPage, filter: String) {
        if (page.switchingWorkspace) return
        val directory = link.directory
        page.filter = filter
        page.query = null
        page.issues = null
        page.mcpPriority = null
        page.mcpNextCursor = null
        page.loadingMoreMcp = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        if (directory == null) {
            page.loadSeq++
            page.loading = false
        }
        redraw()
        directory?.let { loadLinearIssues(page, it) }
    }

    override fun searchLinearIssues(page: Page.LinearIssuesPage, query: String?) {
        if (page.switchingWorkspace) return
        val directory = link.directory
        val trimmed = query?.trim()?.ifEmpty { null }
        page.query = trimmed
        page.issues = null
        page.mcpNextCursor = null
        page.problem = if (directory == null) "Not connected to Orca" else null
        redraw()
        directory?.let { loadLinearIssues(page, it) }
    }

    override fun setLinearMcpFilter(page: Page.LinearIssuesPage, priority: Int?, orderBy: String, loadMore: Boolean) {
        if (page.switchingWorkspace) return
        if (loadMore && (page.loading || page.loadingMoreMcp || page.mcpNextCursor == null)) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val cleanOrderBy = if (orderBy == "createdAt" || orderBy == "updatedAt") orderBy else "updatedAt"
        if (!loadMore && priority == null && cleanOrderBy == "updatedAt") {
            page.mcpPriority = null
            page.mcpOrderBy = "updatedAt"
            page.mcpNextCursor = null
            page.loadingMoreMcp = false
            page.issues = null
            return loadLinearIssues(page, directory)
        }
        val seq = ++page.loadSeq
        val wantedQuery = page.query
        val wantedCursor = if (loadMore) page.mcpNextCursor else null
        val wsId = page.status?.selectedWorkspaceId?.trim()?.ifEmpty { null }
        page.mcpPriority = priority
        page.mcpOrderBy = cleanOrderBy
        page.problem = null
        if (loadMore) {
            page.loadingMoreMcp = true
        } else {
            page.loading = true
            page.loadingMoreMcp = false
            page.mcpNextCursor = null
            page.agentSearchPartial = false
            page.agentSearchErrors = emptyList()
        }
        redraw()
        directory.mcpListLinearIssues(
            query = wantedQuery,
            priority = priority,
            orderBy = cleanOrderBy,
            cursor = wantedCursor,
            workspaceId = wsId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.loadSeq != seq || page.query != wantedQuery || page.mcpPriority != priority || page.mcpOrderBy != cleanOrderBy) return@mcpListLinearIssues
                page.loading = false
                page.loadingMoreMcp = false
                page.problem = why
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq || page.query != wantedQuery || page.mcpPriority != priority || page.mcpOrderBy != cleanOrderBy) return@mcpListLinearIssues
            page.loading = false
            page.loadingMoreMcp = false
            page.issues = if (loadMore) {
                (page.issues.orEmpty() + res.issues).distinctBy { it.id }
            } else {
                res.issues
            }
            page.mcpNextCursor = res.nextCursor
            page.agentSearchPartial = res.partial
            page.agentSearchErrors = res.workspaceErrors
            redraw()
        }
    }

    override fun selectLinearWorkspace(page: Page.LinearIssuesPage, workspaceId: String) {
        if (page.switchingWorkspace) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val wSeq = ++page.workspaceSeq
        page.loadSeq++
        page.loading = false
        page.switchingWorkspace = true
        page.problem = null
        redraw()
        directory.selectLinearWorkspace(
            workspaceId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.workspaceSeq != wSeq) return@selectLinearWorkspace
                page.switchingWorkspace = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory || page.workspaceSeq != wSeq) return@selectLinearWorkspace
            page.switchingWorkspace = false
            page.status = status
            page.statusLoaded = true
            page.issues = null
            page.mcpNextCursor = null
            page.teams = null
            if (page in pages) cheer()
            loadLinearIssues(page, directory)
            val tSeq = ++page.teamsSeq
            directory.loadLinearTeams(onError = {}) { teams ->
                if (!destroyed && link.directory === directory && page.teamsSeq == tSeq) {
                    page.teams = teams
                    redraw()
                }
            }
        }
    }

    override fun createLinearIssue(page: Page.LinearIssuesPage, team: dev.orcawatch.orca.LinearTeam, title: String) {
        if (page.creating || page.switchingWorkspace) return
        val directory = link.directory
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.createdNote = null
        page.creating = directory != null
        redraw()
        directory?.createLinearIssue(
            team,
            title,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createLinearIssue
                page.creating = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { identifier ->
            if (destroyed || link.directory !== directory) return@createLinearIssue
            page.creating = false
            page.draft = null
            page.query = null
            page.filter = "all"
            page.createdNote = "Created $identifier"
            if (page in pages) cheer()
            redraw()
            if (page in pages) loadLinearIssues(page, directory)
        }
    }

    private fun syncLinearIssue(page: Page.LinearIssuePage, updated: dev.orcawatch.orca.LinearIssue) {
        page.issue = updated
        pages.filterIsInstance<Page.LinearIssuesPage>().forEach { listPage ->
            listPage.issues = listPage.issues?.mapNotNull { existing ->
                if (existing.id != updated.id) existing
                else if (listPage.filter == "assigned" && listPage.query == null && updated.assigneeId == null) null
                else updated
            }
        }
        pages.filterIsInstance<Page.LinearProjectIssuesPage>().forEach { listPage ->
            listPage.issues = listPage.issues?.map { if (it.id == updated.id) updated else it }
        }
    }

    override fun refreshLinearProjects(page: Page.LinearProjectsPage, force: Boolean) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.loading = true
        page.problem = null
        page.hasMore = false
        page.partialErrors = emptyList()
        redraw()
        directory.loadLinearProjects(
            workspaceId = page.workspaceId,
            force = force,
            onMeta = { meta ->
                if (!destroyed && link.directory === directory && page.loadSeq == seq) {
                    page.hasMore = meta.hasMore
                    page.partialErrors = meta.errors
                }
            },
            onError = { why ->
                if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadLinearProjects
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { list ->
            if (destroyed || link.directory !== directory || page.loadSeq != seq) return@loadLinearProjects
            page.loading = false
            page.projects = list
            redraw()
        }
    }

    override fun selectLinearProjectsWorkspace(page: Page.LinearProjectsPage, workspaceId: String) {
        if (page.creatingProject || page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.loading = true
        page.problem = null
        redraw()
        directory.selectLinearWorkspace(
            workspaceId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@selectLinearWorkspace
                page.loading = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory) return@selectLinearWorkspace
            page.loading = false
            val nextWs = status.selectedWorkspaceId?.trim()?.takeIf(::isConcreteLinearWorkspaceId)
                ?: workspaceId.trim().takeIf(::isConcreteLinearWorkspaceId)
            if (page in pages) cheer()
            if (pages.lastOrNull() === page) {
                pages[pages.lastIndex] = Page.LinearProjectsPage(nextWs)
                enter(this.page)
            } else if (page in pages) {
                refreshLinearProjects(page, force = true)
            }
        }
    }

    override fun startCreateLinearProject(page: Page.LinearProjectsPage) {
        if (page.creatingProject) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.problem = null
        page.createdProjectNote = null
        write(
            initial = page.pendingProjectName.orEmpty(),
            showPresets = false,
            hintText = "Project name",
        ) { name ->
            if (destroyed || page !in pages) return@write
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return@write
            page.pendingProjectName = trimmed
            page.confirmingCreateProject = true
            if (page.pendingProjectTeamId == null) {
                val directory = link.directory ?: run {
                    page.problem = "Not connected to Orca"
                    if (page in pages) buzzError()
                    return@write redraw()
                }
                directory.loadLinearTeams(
                    onError = { why ->
                        if (destroyed || link.directory !== directory || !page.confirmingCreateProject) return@loadLinearTeams
                        page.problem = why
                        redraw()
                    },
                ) { teams ->
                    if (destroyed || link.directory !== directory || !page.confirmingCreateProject) return@loadLinearTeams
                    val targetWs = page.workspaceId?.trim()?.takeIf(::isConcreteLinearWorkspaceId)
                    val chosen = if (targetWs != null) {
                        teams.firstOrNull { it.workspaceId == targetWs }
                    } else {
                        teams.firstOrNull()
                    }
                    page.pendingProjectTeamId = chosen?.id
                    page.pendingProjectWorkspaceId = chosen?.workspaceId
                    if (chosen == null) {
                        page.problem = if (targetWs != null) {
                            "No Linear team in this workspace"
                        } else {
                            "No Linear team available"
                        }
                    }
                    redraw()
                }
            }
            redraw()
        }
    }

    override fun confirmCreateLinearProject(page: Page.LinearProjectsPage) {
        if (page.creatingProject) return
        val name = page.pendingProjectName?.trim()?.ifEmpty { null } ?: return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        fun submit(teamId: String, wsId: String?) {
            page.confirmingCreateProject = false
            page.creatingProject = true
            page.problem = null
            page.createdProjectNote = null
            redraw()
            directory.createLinearProject(
                name = name,
                teamIds = listOf(teamId),
                workspaceId = wsId,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@createLinearProject
                    page.creatingProject = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory) return@createLinearProject
                page.creatingProject = false
                if (!res.ok) {
                    page.problem = res.error ?: "Couldn't create project"
                    if (page in pages) buzzError()
                    return@createLinearProject redraw()
                }
                page.pendingProjectName = null
                page.pendingProjectTeamId = null
                page.pendingProjectWorkspaceId = null
                page.createdProjectNote = "Created ${res.project?.name ?: name}"
                if (page in pages) cheer()
                refreshLinearProjects(page, force = true)
            }
        }
        val existingTeamId = page.pendingProjectTeamId?.trim()?.ifEmpty { null }
        if (existingTeamId != null) {
            val targetWs = page.workspaceId?.trim()?.takeIf(::isConcreteLinearWorkspaceId)
            submit(existingTeamId, targetWs ?: page.pendingProjectWorkspaceId)
        } else {
            page.creatingProject = true
            page.problem = null
            redraw()
            directory.loadLinearTeams(
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@loadLinearTeams
                    page.creatingProject = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { teams ->
                if (destroyed || link.directory !== directory) return@loadLinearTeams
                val targetWs = page.workspaceId?.trim()?.takeIf(::isConcreteLinearWorkspaceId)
                val chosen = if (targetWs != null) {
                    teams.firstOrNull { it.workspaceId == targetWs }
                } else {
                    teams.firstOrNull()
                }
                if (chosen == null) {
                    page.creatingProject = false
                    page.problem = if (targetWs != null) {
                        "No Linear team in this workspace"
                    } else {
                        "No Linear team available"
                    }
                    if (page in pages) buzzError()
                    return@loadLinearTeams redraw()
                }
                page.pendingProjectTeamId = chosen.id
                page.pendingProjectWorkspaceId = chosen.workspaceId
                submit(chosen.id, targetWs ?: chosen.workspaceId)
            }
        }
    }

    override fun refreshLinearProjectIssues(page: Page.LinearProjectIssuesPage, force: Boolean) {
        if (page.loading) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val wsId = page.project.workspaceId ?: run {
            page.problem = "Linear workspace unavailable"
            return redraw()
        }
        page.loading = true
        page.problem = null
        page.hasMore = false
        page.partialErrors = emptyList()
        redraw()
        directory.loadLinearProject(page.project.id, wsId, force = force, onError = {}) { detail ->
            if (destroyed || link.directory !== directory || detail == null) return@loadLinearProject
            page.detail = detail
            redraw()
        }
        directory.loadLinearProjectIssues(
            page.project.id,
            wsId,
            force = force,
            onMeta = { meta ->
                if (!destroyed && link.directory === directory) {
                    page.hasMore = meta.hasMore
                    page.partialErrors = meta.errors
                }
            },
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadLinearProjectIssues
                page.loading = false
                page.problem = why
                redraw()
            },
        ) { list ->
            if (destroyed || link.directory !== directory) return@loadLinearProjectIssues
            page.loading = false
            page.issues = list
            redraw()
        }
    }

    override fun setLinearIssuePriority(page: Page.LinearIssuePage, priority: Int) {
        if (page.updatingPriority) return
        val issue = page.issue ?: return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.pickingPriority = false
        page.updatingPriority = true
        page.mutationSeq++
        page.problem = null
        redraw()
        directory.setLinearIssuePriority(
            issue,
            priority,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setLinearIssuePriority
                page.updatingPriority = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setLinearIssuePriority
            page.updatingPriority = false
            val base = page.issue?.takeIf { it.id == issue.id } ?: issue
            syncLinearIssue(page, base.copy(priority = priority))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun openLinearLabels(page: Page.LinearIssuePage) {
        val issue = page.issue ?: return
        val teamId = issue.teamId ?: return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.pickingLabels = true
        page.pickingAssignee = false
        page.pickingPriority = false
        if (page.labels != null || page.labelsLoading) return redraw()
        page.labelsLoading = true
        page.labelsError = null
        redraw()
        directory.loadLinearTeamLabels(
            teamId,
            issue.workspaceId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadLinearTeamLabels
                page.labelsLoading = false
                page.labelsError = why
                redraw()
            },
        ) { list ->
            if (destroyed || link.directory !== directory) return@loadLinearTeamLabels
            page.labelsLoading = false
            page.labels = list
            redraw()
        }
    }

    override fun toggleLinearIssueLabel(page: Page.LinearIssuePage, label: dev.orcawatch.orca.LinearLabel, add: Boolean) {
        if (page.updatingLabels) return
        val issue = page.issue ?: return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val current = page.issue?.takeIf { it.id == issue.id } ?: issue
        val nextIds = if (add) (current.labelIds + label.id).distinct() else current.labelIds.filterNot { it == label.id }
        val knownNames = page.labels.orEmpty().associate { it.id to it.name }
        val positionalSafe = current.labels.size == current.labelIds.size
        val hasUnknownId = nextIds.any { it !in knownNames }
        val nextNames = nextIds.mapNotNull { id ->
            knownNames[id] ?: if (positionalSafe) current.labels.getOrNull(current.labelIds.indexOf(id)) else null
        }
        val seq = ++page.mutationSeq
        page.updatingLabels = true
        page.problem = null
        redraw()
        directory.setLinearIssueLabels(
            current,
            nextIds,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setLinearIssueLabels
                page.updatingLabels = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setLinearIssueLabels
            page.updatingLabels = false
            val base = page.issue?.takeIf { it.id == issue.id } ?: current
            syncLinearIssue(page, base.copy(labelIds = nextIds, labels = nextNames))
            if (page in pages) cheer()
            redraw()
            if (hasUnknownId && page.mutationSeq == seq) {
                directory.loadLinearIssue(current.id, workspaceId = current.workspaceId, onError = {}) { refreshed ->
                    if (!destroyed && link.directory === directory && page.mutationSeq == seq) {
                        syncLinearIssue(page, refreshed)
                        redraw()
                    }
                }
            }
        }
    }

    override fun openLinearAssignee(page: Page.LinearIssuePage) {
        val issue = page.issue ?: return
        val teamId = issue.teamId ?: return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.pickingAssignee = true
        page.pickingLabels = false
        page.pickingPriority = false
        if (page.members != null || page.membersLoading) return redraw()
        page.membersLoading = true
        page.membersError = null
        redraw()
        directory.loadLinearTeamMembers(
            teamId,
            issue.workspaceId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadLinearTeamMembers
                page.membersLoading = false
                page.membersError = why
                redraw()
            },
        ) { list ->
            if (destroyed || link.directory !== directory) return@loadLinearTeamMembers
            page.membersLoading = false
            page.members = list
            redraw()
        }
    }

    override fun setLinearIssueAssignee(page: Page.LinearIssuePage, member: dev.orcawatch.orca.LinearMember?) {
        if (page.updatingAssignee) return
        val issue = page.issue ?: return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.pickingAssignee = false
        page.updatingAssignee = true
        page.mutationSeq++
        page.problem = null
        redraw()
        directory.setLinearIssueAssignee(
            issue,
            member?.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setLinearIssueAssignee
                page.updatingAssignee = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setLinearIssueAssignee
            page.updatingAssignee = false
            val base = page.issue?.takeIf { it.id == issue.id } ?: issue
            syncLinearIssue(page, base.copy(assigneeId = member?.id, assignee = member?.displayName))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setLinearIssueState(page: Page.LinearIssuePage, state: dev.orcawatch.orca.LinearWorkflowState) {
        if (page.updatingState) return
        val directory = link.directory
        val issue = page.issue ?: return
        page.pickingState = false
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.updatingState = directory != null
        if (directory != null) page.mutationSeq++
        redraw()
        directory?.setLinearIssueState(
            issue,
            state,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setLinearIssueState
                page.updatingState = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@setLinearIssueState
            page.updatingState = false
            val base = page.issue?.takeIf { it.id == issue.id } ?: issue
            syncLinearIssue(page, base.copy(stateName = state.name, stateType = state.type))
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun commentOnLinearIssue(page: Page.LinearIssuePage, text: String) {
        if (page.posting) return
        val directory = link.directory
        val issue = page.issue ?: return
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.postedNote = null
        page.posting = directory != null
        redraw()
        directory?.commentOnLinearIssue(
            issue,
            text,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@commentOnLinearIssue
                page.posting = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@commentOnLinearIssue
            page.posting = false
            page.draft = null
            page.postedNote = "Comment posted"
            if (page in pages) cheer()
            redraw()
            directory.loadLinearComments(issue, onError = {}) { comments ->
                if (destroyed || link.directory !== directory) return@loadLinearComments
                page.comments = comments
                page.commentsError = null
                redraw()
            }
        }
    }

    private fun prefillAgentPrompt(project: dev.orcawatch.orca.Project, prompt: String) {
        val start = pages.lastOrNull { it is Page.StartCoder } as? Page.StartCoder
        if (start != null) {
            start.draft = prompt
            start.showingChanges = false
            start.scroll = 0
            leave()
            val poppedPages = ArrayList<Page>()
            while (pages.size > 1 && pages.last() !== start) {
                val removed = pages.removeLast()
                unsubscribePageStreams(removed, cancelTerminalWait = true)
                poppedPages += removed
            }
            enter(start)
            poppedPages.forEach(::releaseBitmaps)
        } else {
            open(Page.StartCoder(project).apply { draft = prompt })
        }
    }

    override fun createIssue(page: Page.IssuesPage, title: String) {
        val cleaned = title.trim()
        if (page.creating || cleaned.isEmpty()) return
        val directory = link.directory
        val wantedQuery = page.query
        page.problem = if (directory == null) "Not connected to Orca" else null
        page.createdNote = null
        page.creating = directory != null
        redraw()
        directory?.createRepoIssue(
            page.project,
            cleaned,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createRepoIssue
                page.creating = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { number ->
            if (destroyed || link.directory !== directory) return@createRepoIssue
            page.creating = false
            page.draft = null
            page.createdNote = "Created issue #$number"
            page.totalCount = null
            if (page in pages) cheer()
            redraw()
            if (page !in pages) return@createRepoIssue
            directory.loadRepoIssues(page.project, query = wantedQuery, noCache = true, onError = {}) { issues ->
                if (destroyed || link.directory !== directory || page.query != wantedQuery) return@loadRepoIssues
                page.issues = issues
                redraw()
            }
            val cSeq = ++page.countSeq
            directory.countGitHubWorkItems(page.project, "issue", wantedQuery, noCache = true, onError = {}) { count ->
                if (destroyed || link.directory !== directory || page.query != wantedQuery || cSeq != page.countSeq) return@countGitHubWorkItems
                page.totalCount = count
                redraw()
            }
        }
    }

    override fun startCoder(page: Page.StartCoder, agent: String, prompt: String) {
        if (page.starting) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val key = agent to prompt
        val operationId = page.request?.takeIf { it.first == key }?.second ?: Mutations.newOperationId()
        page.request = key to operationId
        page.starting = true
        page.started = null
        page.warning = null
        page.problem = null
        askToAlert()
        redraw()
        directory.launchCoder(
            page.project,
            agent,
            prompt,
            operationId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@launchCoder
                page.starting = false
                page.problem = "Not started. $why"
                if (page in pages) buzzError()
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory) return@launchCoder
            page.starting = false
            page.request = null
            directory.loadCoders()
            if (result.sessionId != null) {
                val bot = Coder.asBot(page.project.host, result.sessionId, agent)
                val title = prompt.plain().shorten(MAX_TITLE).ifEmpty { page.project.name }
                val chatPage = Page.ChatPage(bot, title, result.sessionId, trackMessage = result.messageId).apply {
                    tell = true
                    if (!result.promptSent) {
                        draft = prompt
                        problem = "Started, but your message wasn't sent. Tap Send."
                    } else if (result.warning != null) {
                        problem = result.warning
                    }
                }
                if (page in pages) cheer()
                if (this.page === page) {
                    leave()
                    val poppedPages = ArrayList<Page>()
                    while (pages.size > 1 && (pages.last() is Page.StartCoder || pages.last() is Page.Projects)) {
                        val removed = pages.removeLast()
                        unsubscribePageStreams(removed, cancelTerminalWait = true)
                        poppedPages += removed
                    }
                    pages += chatPage
                    enter(chatPage)
                    poppedPages.forEach(::releaseBitmaps)
                } else {
                    redraw()
                }
            } else {
                if (result.promptSent) page.draft = null
                page.started = if (result.promptSent) "Started in a terminal in Orca" else "Started in a terminal, but the prompt wasn't sent."
                page.warning = listOfNotNull(result.warning, result.terminalDetail).distinct().joinToString(" ").ifEmpty { null }
                if (page in pages) cheer()
                if (started && page in pages) say("Started")
                redraw()
            }
        }
    }

    // Chats

    /** A lost connection is already on screen, with a button to try again. */
    private val connected: Boolean get() = link.directory != null

    private fun maybeLoadWorkerAutoClose(page: Page.ChatPage) {
        val directory = link.directory ?: return
        if (!Coder.isCoder(page.bot.id) ||
            !hasHostCap(directory, page.bot.host, dev.orcawatch.orca.WORKER_KEEP_OPEN) ||
            page.workerAutoClose != null ||
            page.loadingKeepOpen
        ) return
        val sid = page.chat?.sessionId ?: page.sessionId
        if (page.paneKey == null && sid == null) return
        page.loadingKeepOpen = true
        directory.getWorkerAutoClose(
            page.bot.host,
            paneKey = page.paneKey,
            sessionId = sid,
            onError = {
                if (destroyed || link.directory !== directory) return@getWorkerAutoClose
                page.loadingKeepOpen = false
            },
        ) { st ->
            if (destroyed || link.directory !== directory) return@getWorkerAutoClose
            page.loadingKeepOpen = false
            if (st != null) {
                page.workerAutoClose = st
                scheduleAutoCloseTick(page)
                redraw()
            }
        }
    }

    override fun toggleWorkerKeepOpen(page: Page.ChatPage, keep: Boolean) {
        if (page.updatingKeepOpen) return
        val directory = link.directory ?: return
        if (!hasHostCap(directory, page.bot.host, dev.orcawatch.orca.WORKER_KEEP_OPEN)) {
            page.problem = "Auto-close controls unavailable"
            buzzError()
            return redraw()
        }
        val sid = page.chat?.sessionId ?: page.sessionId
        val pk = page.paneKey
        if (pk == null && sid == null) return
        page.updatingKeepOpen = true
        redraw()
        directory.setWorkerKeepOpen(
            page.bot.host,
            keep,
            paneKey = pk,
            sessionId = sid,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setWorkerKeepOpen
                page.updatingKeepOpen = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) { st ->
            if (destroyed || link.directory !== directory) return@setWorkerKeepOpen
            page.updatingKeepOpen = false
            if (st != null) {
                page.workerAutoClose = st
                cheer()
            } else {
                page.workerAutoClose = null
                page.problem = "Auto-close no longer active"
                buzzError()
            }
            scheduleAutoCloseTick(page)
            redraw()
        }
    }

    override fun inspectTerminalProcess(page: Page.TerminalPage) {
        if (page.loadingProcess) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.loadingProcess = true
        page.problem = null
        redraw()
        directory.inspectTerminalProcess(
            page.coder.host,
            page.handle,
            includeForegroundCommandLines = true,
            expectedIncarnationId = page.incarnationId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@inspectTerminalProcess
                page.loadingProcess = false
                page.problem = why
                redraw()
            },
        ) { info ->
            if (destroyed || link.directory !== directory) return@inspectTerminalProcess
            page.loadingProcess = false
            page.processInfo = info
            if (info == null) page.problem = "No process info available"
            redraw()
        }
    }

    override fun retryBotKickoff(page: Page.More, bot: Bot) {
        if (page.retryingKickoff) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.retryingKickoff = true
        page.problem = null
        redraw()
        directory.retryBotKickoff(
            bot,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@retryBotKickoff
                page.retryingKickoff = false
                page.problem = why
                buzzError()
                redraw()
            },
        ) { retried ->
            if (destroyed || link.directory !== directory) return@retryBotKickoff
            page.retryingKickoff = false
            if (retried) {
                page.checked = true
                cheer()
            } else {
                page.problem = "No kickoff waiting to retry"
                buzzError()
            }
            redraw()
        }
    }

    private fun openChat(page: Page.ChatPage) {
        if (link.directory == null) return
        val home = link.bots.find { it.bot.key == page.bot.key }?.home?.sessionId
        page.chat?.let { if (page.sessionId == null && it.sessionId == null) hub.leaveChat(it) }
        val track = page.trackMessage.also { page.trackMessage = null }
        val opened = (if (page.fresh && page.sessionId == null) hub.newChat(page.bot, page.title) else hub.openChat(page.bot, page.title, page.sessionId, home, track)) ?: return
        page.chat = opened
        if (started && this.page === page) {
            opened.setLiveTextShown(true)
        }
        if (Coder.isCoder(page.bot.id) && (page.paneKey != null || opened.sessionId != null)) {
            opened.touchWorkerChat(page.paneKey)
        }
        if (!page.isHome && !Coder.isCoder(page.bot.id) && opened.sessionId != null) {
            opened.loadSlackMirrorStatus()
        }
        if (opened.sessionId != null) {
            opened.loadHandoffStatus()
        }
        maybeLoadWorkerAutoClose(page)
    }

    override fun sendChat(page: Page.ChatPage, text: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        if (chat.rewinding || chat.awaitingRewindReset) {
            page.problem = "Finishing rewind — try again in a moment"
            buzzError()
            return redraw()
        }
        main.removeCallbacks(sendHeard)
        if (!Coder.isCoder(page.bot.id)) link.lastBot = page.bot.key
        page.draft = null
        page.problem = null
        page.commandNote = null
        page.spoken = null
        page.tell = false
        page.scroll = 0
        view.scrollTo(0, 0)
        askToAlert()
        chat.send(text)
        redraw()
    }

    override fun continueChat(page: Page.ChatPage) {
        if (!connected) return
        val chat = page.chat ?: return
        chat.continueInterrupted(
            onError = {
                if (destroyed || page.chat !== chat || page !in pages) return@continueInterrupted
                buzzError()
                redraw()
            },
            onDone = {
                if (destroyed || page.chat !== chat || page !in pages) return@continueInterrupted
                cheer()
                redraw()
            },
        )
    }

    override fun halt(page: Page.ChatPage) {
        if (connected) page.chat?.halt()
    }

    override fun approve(page: Page.ChatPage, prompt: Prompt.Approve, allow: Boolean) {
        if (!connected) return
        page.answered = prompt
        page.chat?.answer(prompt.approval, allow)
        redraw()
    }

    override fun approveWorker(page: Page.ChatPage, prompt: Prompt.WorkerApprove, allow: Boolean) {
        if (!connected) return
        page.answered = prompt
        page.chat?.answerWorker(prompt.approval, allow)
        redraw()
    }

    override fun answerChat(page: Page.ChatPage, prompt: Prompt.Question, answers: Map<Int, Answer>) {
        if (!connected) return
        page.answered = prompt
        page.chat?.answer(prompt, answers)
        redraw()
    }

    override fun setChatOption(page: Page.ChatPage, key: String, value: String) {
        if (page.savingOption) return
        val chat = page.chat?.takeIf { connected } ?: return
        page.savingOption = true
        page.problem = null
        redraw()
        chat.setOption(
            key,
            value,
            onError = { why ->
                if (destroyed || page.chat !== chat) return@setOption
                page.savingOption = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@setOption
            page.savingOption = false
            page.pickingOptions = false
            val modelId = if (key == "model") value else chat.currentModel
            if (!modelId.isNullOrBlank()) {
                val pick = when (key) {
                    "model", "effort", "serviceTier" -> NativeChatOptionPick(
                        optionId = key,
                        modelId = modelId,
                        stringValue = value,
                    )
                    "fastMode", "thinking" -> value.lowercase(Locale.ROOT).toBooleanStrictOrNull()?.let { boolVal ->
                        NativeChatOptionPick(
                            optionId = key,
                            modelId = modelId,
                            boolValue = boolVal,
                        )
                    }
                    else -> null
                }
                if (pick != null) {
                    val sid = chat.sessionId ?: page.sessionId
                    val coderAgent = if (Coder.isCoder(page.bot.id) && sid != null) {
                        link.directory?.coders?.firstOrNull { it.sessionId == sid }?.agent
                    } else {
                        null
                    }
                    val agent = coderAgent?.trim()?.ifEmpty { null }
                        ?: page.bot.agent?.trim()?.ifEmpty { null }
                        ?: ""
                    if (agent.isNotBlank() && agent != "agent") {
                        chat.rememberOptionPicks(agent, listOf(pick))
                    }
                }
            }
            if (this.page === page) view.scrollTo(0, 0)
            if (page in pages) cheer()
            redraw()
        }
    }

    private fun releaseOrphanedChatPage(chatPage: Page.ChatPage, leaveChat: Boolean) {
        if (chatPage.editingQueueEditId != null) {
            cancelQueueEdit(chatPage, redrawNow = false)
        }
        if (leaveChat) {
            chatPage.chat?.let { c ->
                val willRetain = c.unsent != null || c.progress == Progress.Working || c.hasActiveEditHold
                if (willRetain) c.setLiveTextShown(false)
                hub.leaveChat(c)
            }
            chatPage.chat = null
        }
    }

    private fun cancelQueueEdit(page: Page.ChatPage, redrawNow: Boolean = true) {
        main.removeCallbacks(renewQueueEditHold)
        val msgId = page.editingQueueMessageId
        val editId = page.editingQueueEditId
        val chat = page.chat
        page.clearQueueEdit()
        if (msgId != null && editId != null && chat != null) {
            chat.releaseQueuedEditHold(msgId, editId)
        }
        if (redrawNow) redraw()
    }

    private fun handleQueueEditInterrupted(page: Page.ChatPage, status: String) {
        main.removeCallbacks(renewQueueEditHold)
        val preserved = page.editingQueueDraft
        val hadOpenedWrite = page.editHoldOpenedWrite
        page.clearQueueEdit()
        if (hadOpenedWrite && !preserved.isNullOrBlank()) {
            page.draft = mergeDraftText(page.draft, preserved)
        }
        page.queueNotice = when (status) {
            "expired" -> if (hadOpenedWrite) "Edit hold expired — edit moved to chat box" else "Edit hold expired"
            "changed" -> if (hadOpenedWrite) "Message changed — edit moved to chat box" else "Message changed"
            "gone" -> if (hadOpenedWrite) "Message already sent — edit moved to chat box" else "Message already sent"
            else -> if (hadOpenedWrite) "Message can't be edited — edit moved to chat box" else "Message can't be edited"
        }
        buzzError()
        if (this.page is Page.Write && pages.getOrNull(pages.size - 2) === page) back() else redraw()
    }

    override fun beginEditQueuedMessage(page: Page.ChatPage, msg: dev.orcawatch.orca.QueuedMessage) {
        if (page.editingQueueEditId != null || page.savingQueueEdit) return
        val chat = page.chat?.takeIf { connected } ?: return
        val initialText = msg.editableText ?: return
        val fp = chat.queuedBodyFingerprint(msg) ?: return
        val editId = Mutations.newOperationId()
        page.queueNotice = null
        page.problem = null
        page.editingQueueMessageId = msg.messageId
        page.editingQueueExpectedFingerprint = fp
        page.editingQueueEditId = editId
        page.editingQueueDraft = initialText
        page.editingQueueHasImages = msg.imageCount > 0
        page.editHoldOpenedWrite = false
        page.savingQueueEdit = false
        redraw()
        chat.acquireQueuedEditHold(msg.messageId, editId, fp) { outcome, err ->
            if (destroyed || page.chat !== chat || page.editingQueueEditId != editId) return@acquireQueuedEditHold
            when (outcome) {
                is dev.orcawatch.orca.QueuedEditHoldOutcome.Held -> {
                    if (!started) {
                        chat.releaseQueuedEditHold(msg.messageId, editId)
                        page.clearQueueEdit()
                        return@acquireQueuedEditHold
                    }
                    main.removeCallbacks(renewQueueEditHold)
                    main.postDelayed(renewQueueEditHold, 30_000L)
                    page.editHoldOpenedWrite = true
                    write(
                        initial = initialText,
                        showPresets = false,
                        trim = false,
                        allowEmpty = msg.imageCount > 0,
                        onTextChanged = { page.editingQueueDraft = it },
                    ) { updatedText ->
                        if (destroyed || page !in pages) return@write
                        saveQueuedMessageEdit(page, editId, initialText, updatedText)
                    }
                }
                is dev.orcawatch.orca.QueuedEditHoldOutcome.Ended -> handleQueueEditInterrupted(page, outcome.status)
                null -> {
                    page.clearQueueEdit()
                    page.queueNotice = err ?: "Couldn't edit message"
                    if (page in pages) buzzError()
                    redraw()
                }
            }
        }
    }

    private fun saveQueuedMessageEdit(page: Page.ChatPage, editId: String, initialText: String, updatedText: String) {
        if (page.savingQueueEdit) return
        val chat = page.chat
        val msgId = page.editingQueueMessageId
        val fp = page.editingQueueExpectedFingerprint
        if (chat == null || msgId == null || fp == null || page.editingQueueEditId != editId) {
            if (updatedText.isNotBlank() && updatedText != initialText) {
                page.draft = mergeDraftText(page.draft, updatedText)
                page.queueNotice = "Connection lost — edit moved to chat box"
                page.problem = "Connection lost — edit moved to chat box"
                buzzError()
            }
            return
        }
        page.editingQueueDraft = updatedText
        if (updatedText == initialText) {
            cancelQueueEdit(page)
            return
        }
        if (updatedText.isBlank() && !page.editingQueueHasImages) {
            page.queueNotice = "Message can't be empty"
            cancelQueueEdit(page)
            return
        }
        main.removeCallbacks(renewQueueEditHold)
        page.savingQueueEdit = true
        redraw()
        chat.updateQueuedMessage(msgId, fp, updatedText) { outcome, err ->
            if (destroyed || page.chat !== chat || page.editingQueueEditId != editId) return@updateQueuedMessage
            page.savingQueueEdit = false
            when (outcome) {
                is dev.orcawatch.orca.QueuedUpdateOutcome.Saved -> {
                    page.clearQueueEdit()
                    page.queueNotice = null
                    cheer()
                    redraw()
                }
                is dev.orcawatch.orca.QueuedUpdateOutcome.Rejected -> {
                    handleQueueEditInterrupted(page, outcome.status)
                }
                null -> {
                    chat.releaseQueuedEditHold(msgId, editId)
                    page.clearQueueEdit()
                    page.draft = mergeDraftText(page.draft, updatedText)
                    page.queueNotice = err ?: "Couldn't save edit — moved to chat box"
                    buzzError()
                    redraw()
                }
            }
        }
    }

    override fun sendQueuedMessage(page: Page.ChatPage, messageId: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.queueNotice = null
        redraw()
        chat.sendQueuedMessage(
            messageId,
            onError = {
                if (destroyed || page.chat !== chat) return@sendQueuedMessage
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@sendQueuedMessage
            page.queueNotice = null
            if (chat.queuedMessages.isEmpty()) {
                page.showingQueue = false
                if (this.page === page) view.scrollTo(0, 0)
            }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun moveQueuedMessageBefore(page: Page.ChatPage, messageId: String, beforeMessageId: String?) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.queueNotice = null
        redraw()
        chat.moveQueuedMessageBefore(
            messageId,
            beforeMessageId,
            onError = { why ->
                if (destroyed || page.chat !== chat) return@moveQueuedMessageBefore
                page.queueNotice = why
                buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@moveQueuedMessageBefore
            page.queueNotice = null
            cheer()
            redraw()
        }
    }

    override fun moveQueuedMessageAfter(page: Page.ChatPage, messageId: String, afterMessageId: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.queueNotice = null
        redraw()
        chat.moveQueuedMessageAfter(
            messageId,
            afterMessageId,
            onError = { why ->
                if (destroyed || page.chat !== chat) return@moveQueuedMessageAfter
                page.queueNotice = why
                buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@moveQueuedMessageAfter
            page.queueNotice = null
            cheer()
            redraw()
        }
    }

    override fun deleteQueuedMessage(page: Page.ChatPage, messageId: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.queueNotice = null
        redraw()
        chat.deleteQueuedMessage(
            messageId,
            onError = {
                if (destroyed || page.chat !== chat) return@deleteQueuedMessage
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@deleteQueuedMessage
            page.queueNotice = null
            if (chat.queuedMessages.isEmpty()) {
                page.showingQueue = false
                if (this.page === page) view.scrollTo(0, 0)
            }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun resumeQueuedMessages(page: Page.ChatPage) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.queueNotice = null
        redraw()
        chat.resumeQueuedMessages(
            onError = {
                if (destroyed || page.chat !== chat) return@resumeQueuedMessages
                buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@resumeQueuedMessages
            page.queueNotice = null
            cheer()
            redraw()
        }
    }

    override fun sendAllQueuedMessages(page: Page.ChatPage) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.queueNotice = null
        redraw()
        chat.sendAllQueued(
            onError = {
                if (destroyed || page.chat !== chat) return@sendAllQueued
                buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@sendAllQueued
            page.queueNotice = null
            cheer()
            redraw()
        }
    }

    override fun loadFullLine(page: Page.ChatPage, itemId: String) {
        val directory = link.directory ?: return
        val chat = page.chat?.takeIf { connected } ?: return
        if (page.loadingItemId != null) return
        page.problem = null
        page.loadingItemId = itemId
        redraw()
        chat.loadItemDetail(
            itemId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.chat !== chat) return@loadItemDetail
                if (page.loadingItemId == itemId) page.loadingItemId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { full ->
            if (destroyed || link.directory !== directory || page.chat !== chat) return@loadItemDetail
            if (page.loadingItemId == itemId) page.loadingItemId = null
            page.expandedItems[itemId] = full
            redraw()
        }
    }

    override fun skipAsyncQuestion(page: Page.ChatPage, itemId: String) {
        val directory = link.directory ?: return
        val chat = page.chat?.takeIf { connected } ?: return
        val key = "aq:$itemId"
        if (page.statusActionKey != null) return
        page.problem = null
        page.statusActionKey = key
        redraw()
        chat.skipAsyncQuestions(
            itemId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.chat !== chat) return@skipAsyncQuestions
                if (page.statusActionKey == key) page.statusActionKey = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory || page.chat !== chat) return@skipAsyncQuestions
            if (page.statusActionKey == key) page.statusActionKey = null
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setUsageLimitContinue(page: Page.ChatPage, turnItemId: String, resetsAt: Long, resume: Boolean) {
        val directory = link.directory ?: return
        val chat = page.chat?.takeIf { connected } ?: return
        val key = "ul:$turnItemId"
        if (page.statusActionKey != null) return
        page.problem = null
        page.statusActionKey = key
        redraw()
        val onErr: (String) -> Unit = { why ->
            if (!destroyed && link.directory === directory && page.chat === chat) {
                if (page.statusActionKey == key) page.statusActionKey = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            }
        }
        val onDone: () -> Unit = {
            if (!destroyed && link.directory === directory && page.chat === chat) {
                if (page.statusActionKey == key) page.statusActionKey = null
                if (page in pages) cheer()
                redraw()
            }
        }
        if (resume) chat.resumeUsageLimitContinue(turnItemId, resetsAt, onErr, onDone)
        else chat.cancelUsageLimitContinue(turnItemId, resetsAt, onErr, onDone)
    }

    override fun setThreadGoal(page: Page.ChatPage, objective: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.commandNote = null
        redraw()
        chat.setThreadGoal(
            objective,
            onError = {
                if (destroyed || page.chat !== chat) return@setThreadGoal
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@setThreadGoal
            page.goalDraft = null
            page.confirmingClearGoal = false
            page.showingGoal = false
            page.pickingOptions = false
            page.commandNote = "Goal set"
            if (this.page === page) view.scrollTo(0, 0)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun setThreadGoalStatus(page: Page.ChatPage, status: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        page.commandNote = null
        redraw()
        chat.setThreadGoalStatus(
            status,
            onError = {
                if (destroyed || page.chat !== chat) return@setThreadGoalStatus
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@setThreadGoalStatus
            page.commandNote = if (status == "paused") "Goal paused" else "Goal resumed"
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun clearThreadGoal(page: Page.ChatPage) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.confirmingClearGoal = false
        page.problem = null
        page.commandNote = null
        redraw()
        chat.clearThreadGoal(
            onError = {
                if (destroyed || page.chat !== chat) return@clearThreadGoal
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || page.chat !== chat) return@clearThreadGoal
            page.goalDraft = null
            page.showingGoal = false
            page.commandNote = "Goal cleared"
            if (this.page === page) view.scrollTo(0, 0)
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun renameChat(page: Page.ChatPage, sessionId: String, name: String) {
        if (page.renamingChat) return
        val directory = link.directory
        if (directory == null) {
            page.problem = "Not connected to Orca"
            buzzError()
            return redraw()
        }
        page.problem = null
        page.commandNote = null
        page.renamingChat = true
        redraw()
        directory.renameChat(
            page.bot.host,
            sessionId,
            name,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@renameChat
                page.renamingChat = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { savedName, applied ->
            if (destroyed || link.directory !== directory) return@renameChat
            page.renamingChat = false
            if (applied && savedName != null) {
                page.title = savedName
                hub.updateChatTitle(sessionId, savedName)
                page.commandNote = "Chat renamed"
                if (Coder.isCoder(page.bot.id)) directory.loadCoders() else directory.refresh()
                if (page in pages) cheer()
            } else {
                page.problem = "Could not rename chat"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun runConversationCommand(page: Page.ChatPage, command: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        val key = "cmd:$command"
        if (page.statusActionKey != null) return
        page.confirmingCommand = null
        page.problem = null
        page.commandNote = null
        page.statusActionKey = key
        redraw()
        chat.runConversationCommand(
            command,
            reopenLocally = !Coder.isCoder(page.bot.id),
            onError = { why ->
                if (destroyed || page.chat !== chat) return@runConversationCommand
                if (page.statusActionKey == key) page.statusActionKey = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { replacement ->
            if (destroyed || page.chat !== chat) return@runConversationCommand
            if (page.statusActionKey == key) page.statusActionKey = null
            if (command == "clear") {
                if (replacement != null) {
                    if (Coder.isCoder(page.bot.id)) {
                        page.bot = page.bot.copy(id = "${Coder.PREFIX}$replacement")
                        page.chat = hub.reopenClearedChat(chat, page.bot, page.title, replacement)
                    }
                    if (!page.isHome) page.sessionId = replacement
                }
                page.answered = null
                page.spoken = null
                page.shownLines = 6
                page.pickingOptions = false
                page.clearRewindConfirm()
                page.pendingRewindNote = null
                page.lastSeenSessionId = null
                page.showingWorkers = false
                page.showingQueue = false
                page.queueNotice = null
                page.showingGoal = false
                page.goalDraft = null
                page.confirmingClearGoal = false
                page.openingWorkerId = null
                page.showingMcp = false
                page.expandedMcpServer = null
                page.showingCommands = false
                page.expandedItems.clear()
                page.loadingItemId = null
                page.statusActionKey = null
                page.activeAttachmentPath = null
                page.loadingAttachmentPath = null
                page.attachmentBytes = ByteArray(0)
                page.attachmentOffset = 0
                page.attachmentSnapshot = null
                page.attachmentEof = false
                page.extraAttachmentText = null
                page.commandNote = "Started fresh chat"
                if (this.page === page) view.scrollTo(0, 0)
                if (Coder.isCoder(page.bot.id)) link.directory?.loadCoders() else link.directory?.refresh()
            } else if (command == "compact") {
                page.pickingOptions = false
                page.commandNote = "Context compacted"
                if (this.page === page) view.scrollTo(0, 0)
            }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun refreshWorkers(page: Page.ChatPage) {
        if (!connected) return
        page.problem = null
        page.chat?.refreshWorkers()
        redraw()
    }

    override fun loadOlderHistory(page: Page.ChatPage) {
        val chat = page.chat?.takeIf { connected } ?: return
        val directory = link.directory ?: return
        page.problem = null
        chat.loadOlderHistory(
            onError = {
                if (destroyed || link.directory !== directory || page.chat !== chat) return@loadOlderHistory
                buzzError()
                redraw()
            },
        ) { added ->
            if (destroyed || link.directory !== directory || page.chat !== chat) return@loadOlderHistory
            if (added > 0) page.shownLines += minOf(added, 10)
            redraw()
        }
        redraw()
    }

    override fun checkRewindCheckpoint(page: Page.ChatPage, itemId: String, expectedEpoch: String, expectedSeq: Long?) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.rewindCheckpointLoading = true
        page.rewindCheckpointResult = null
        page.rewindCheckpointError = null
        redraw()
        chat.checkRewindCheckpoint(
            itemId,
            expectedEpoch = expectedEpoch,
            expectedSequence = expectedSeq,
        ) { res, err ->
            if (destroyed || page.chat !== chat || !chat.canRewindFiles || page.confirmingRewindItemId != itemId || page.confirmingRewindEpoch != expectedEpoch || page.confirmingRewindSeq != expectedSeq) {
                return@checkRewindCheckpoint
            }
            page.rewindCheckpointLoading = false
            page.rewindCheckpointResult = res
            page.rewindCheckpointError = err
            redraw()
        }
    }

    override fun rewindChat(page: Page.ChatPage, itemId: String, expectedEpoch: String, restoreFiles: Boolean) {
        val chat = page.chat?.takeIf { connected } ?: return
        main.removeCallbacks(sendHeard)
        val sid = chat.sessionId ?: page.sessionId
        if (sid != null && link.directory?.sessionStatus(page.bot.host.id, sid)?.rewindBlockedReason != null) {
            page.clearRewindConfirm()
            page.problem = "Finish checking the previous rewind in Orca first"
            buzzError()
            return redraw()
        }
        val expectedSeq = page.confirmingRewindSeq
        val capturedText = page.confirmingRewindText
        page.clearRewindConfirm()
        page.pendingRewindNote = null
        page.problem = null
        page.commandNote = null
        if (chat.stateEpoch != expectedEpoch || chat.stateSequence != expectedSeq) {
            page.problem = "Chat changed; try again"
            buzzError()
            return redraw()
        }
        chat.rewindTo(
            itemId,
            expectedEpoch,
            expectedSequence = expectedSeq,
            checkSequence = true,
            restoreFiles = restoreFiles,
            onError = { why ->
                if (destroyed || page.chat !== chat) return@rewindTo
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
            onDone = { returnDraft, unknownOutcome ->
                if (destroyed || page.chat !== chat) return@rewindTo
                page.expandedItems.clear()
                page.loadingItemId = null
                page.statusActionKey = null
                page.answered = null
                page.spoken = null
                page.confirmingCommand = null
                if (returnDraft && !unknownOutcome && !capturedText.isNullOrBlank()) {
                    page.draft = if (page.draft.isNullOrBlank()) capturedText else "${page.draft}\n$capturedText"
                }
                val partialNote = chat.takeLastRewindNote()
                if (unknownOutcome) {
                    page.pendingRewindNote = null
                    page.problem = "Rewind unconfirmed — check Orca before resending"
                    if (page in pages) buzzError()
                } else if (partialNote != null) {
                    page.pendingRewindNote = null
                    page.commandNote = null
                    page.problem = partialNote
                    if (page in pages) buzzError()
                    if (this.page === page) view.scrollTo(0, 0)
                } else {
                    val finalNote = if (returnDraft && capturedText.isNullOrBlank()) "Rewound — full message is in Orca" else "Rewound — message restored"
                    if (chat.awaitingRewindReset) {
                        page.pendingRewindNote = finalNote
                        page.commandNote = "Finishing rewind…"
                    } else {
                        page.pendingRewindNote = null
                        page.commandNote = finalNote
                        if (page in pages) cheer()
                        if (this.page === page) view.scrollTo(0, 0)
                    }
                }
                redraw()
            },
        )
        redraw()
    }

    override fun loadSessionCommands(page: Page.ChatPage) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        chat.loadSessionCommands { why ->
            if (!destroyed && page.chat === chat) {
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            }
        }
        redraw()
    }

    override fun loadSessionMcp(page: Page.ChatPage) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        chat.loadSessionMcp { why ->
            if (!destroyed && page.chat === chat) {
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            }
        }
        redraw()
    }

    override fun reconnectSessionMcp(page: Page.ChatPage, server: String) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        chat.reconnectSessionMcp(
            server,
            onError = { why ->
                if (!destroyed && page.chat === chat) {
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                }
            },
            onPending = {
                if (!destroyed && page.chat === chat) redraw()
            },
        ) {
            if (!destroyed && page.chat === chat) {
                if (page in pages) cheer()
                redraw()
            }
        }
        redraw()
    }

    override fun toggleSessionMcp(page: Page.ChatPage, server: String, enabled: Boolean) {
        val chat = page.chat?.takeIf { connected } ?: return
        page.problem = null
        chat.toggleSessionMcp(
            server,
            enabled,
            onError = { why ->
                if (!destroyed && page.chat === chat) {
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                }
            },
        ) {
            if (!destroyed && page.chat === chat) {
                if (page in pages) cheer()
                redraw()
            }
        }
        redraw()
    }

    override fun openWorker(page: Page.ChatPage, entry: WorkerDockEntry) {
        if (page.openingWorkerId != null) return
        val directory = link.directory ?: return
        val chat = page.chat?.takeIf { connected } ?: return
        page.openingWorkerId = entry.id
        page.problem = null
        redraw()
        chat.openWorker(
            entry,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@openWorker
                if (page.openingWorkerId == entry.id) page.openingWorkerId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { loc ->
            if (destroyed || link.directory !== directory) return@openWorker
            if (page.openingWorkerId == entry.id) page.openingWorkerId = null
            if (page !in pages) return@openWorker
            when (loc) {
                is PartyLocation.Chat -> {
                    val workerBot = Coder.asBot(page.bot.host, loc.sessionId, entry.agent ?: "agent")
                    open(Page.ChatPage(workerBot, entry.displayTitle.shorten(60), loc.sessionId))
                }
                is PartyLocation.Terminal -> {
                    if (loc.remote) {
                        page.problem = "Runs on another computer"
                        buzzError()
                        redraw()
                    } else {
                        val termCoder = Coder(
                            host = page.bot.host,
                            sessionId = loc.handle,
                            workspace = entry.name.ifBlank { page.title },
                            agent = entry.agent ?: "agent",
                            status = Coder.Status.WORKING,
                            title = entry.displayTitle,
                            updatedAt = entry.changedAt,
                            terminalHandle = loc.handle,
                        )
                        val primaryHostId = link.directory?.host(null)?.id
                        val incarnationId = if (page.bot.host.id == primaryHostId) {
                            pages.filterIsInstance<Page.Coders>().firstOrNull()?.liveTerminals?.terminals
                                ?.find { it.handle == loc.handle }?.incarnationId
                        } else {
                            null
                        }
                        open(Page.TerminalPage(termCoder, loc.handle, incarnationId = incarnationId))
                    }
                }
                is PartyLocation.Remote -> {
                    page.problem = "Runs on another computer"
                    buzzError()
                    redraw()
                }
                is PartyLocation.Missing -> {
                    page.problem = "Worker is no longer open"
                    buzzError()
                    redraw()
                }
            }
        }
    }

    override fun shows(chat: BotChat): Boolean = (page as? Page.ChatPage)?.chat === chat

    override fun chatChanged(chat: BotChat) {
        val page = page as? Page.ChatPage
        if (page?.chat !== chat) return scheduleRedraw(250L)
        if (chat.prompt != null && voice.afterSaying != null) voice.afterSaying = null
        val prevSid = page.lastSeenSessionId
        val nextSid = chat.sessionId
        if (prevSid != null && nextSid != null && prevSid != nextSid) {
            page.expandedMcpServer = null
            page.clearRewindConfirm()
            page.pendingRewindNote = null
            if (page.commandNote == "Finishing rewind…") page.commandNote = null
            page.loadingVisualImageSrc = null
            page.loadingAttachmentPath = null
            page.loadingItemId = null
            page.statusActionKey = null
            page.loadingVisual = false
            page.togglingSlackMirror = false
            page.actingSlackPostId = null
            page.settingTargetAgent = false
            page.savingOption = false
            page.renamingChat = false
        }
        if (nextSid != null) page.lastSeenSessionId = nextSid
        if (!page.isHome && !Coder.isCoder(page.bot.id) && chat.sessionId != null) {
            chat.loadSlackMirrorStatus()
        }
        if (chat.sessionId != null) {
            chat.loadHandoffStatus()
        }
        if (page.commandNote == "Finishing rewind…") {
            if (chat.problem != null) {
                page.commandNote = null
                page.pendingRewindNote = null
            } else if (!chat.awaitingRewindReset && !chat.rewinding) {
                val pending = page.pendingRewindNote
                page.pendingRewindNote = null
                if (pending == BotChat.REWIND_FILES_PARTIAL_NOTE || pending == BotChat.REWIND_FILES_FAILED_NOTE) {
                    page.commandNote = null
                    page.problem = pending
                    buzzError()
                } else {
                    page.commandNote = pending ?: if (page.draft.isNullOrBlank()) "Rewound" else "Rewound — message restored"
                    cheer()
                }
                view.scrollTo(0, 0)
            }
        }
        if (!chat.canRewindFiles && (page.rewindCheckpointResult != null || page.rewindCheckpointLoading || page.rewindCheckpointError != null)) {
            chat.cancelRewindCheckpointCall()
            page.rewindCheckpointLoading = false
            page.rewindCheckpointResult = null
            page.rewindCheckpointError = null
        }
        if (chat.working) {
            if (page.confirmingCommand != null) page.confirmingCommand = null
            page.clearRewindConfirm()
        }
        page.confirmingRewindItemId?.let { pendingId ->
            val sid = chat.sessionId ?: page.sessionId
            val blocked = sid != null && link.directory?.sessionStatus(page.bot.host.id, sid)?.rewindBlockedReason != null
            if (chat.stateEpoch != page.confirmingRewindEpoch ||
                chat.stateSequence != page.confirmingRewindSeq ||
                !chat.canRewind ||
                pendingId !in chat.rewindTargetIds ||
                blocked
            ) {
                page.clearRewindConfirm()
            }
        }
        if (page.fresh) page.sessionId = chat.sessionId ?: page.sessionId
        maybeLoadWorkerAutoClose(page)
        // An answer Orca did not take leaves the question open, so offer it again.
        if (chat.problem != null) {
            page.answered = null
            if (page.draft.isNullOrBlank()) page.draft = chat.takeStoppedUnsent()?.takeIf { it.isNotBlank() }
        }
        val done = (chat.progress as? Progress.Done)?.reply
        // Only what was asked for here is read out, not every bot that is swiped past.
        val mine = page.tell || chat.messageId != null
        val words = words(chat.prompt.takeIf { it != page.answered })?.takeIf { mine }
            ?: done
            ?: chat.lines.lastOrNull { it.who == page.bot.name }?.text?.takeIf { page.tell && !chat.working }
        var redrew = false
        if (words != null && words != page.spoken) {
            page.spoken = words
            if (done != null) {
                cheer()
                redrew = true
                link.directory?.refresh()
            } else if (chat.prompt is Prompt.Approve || chat.prompt is Prompt.WorkerApprove) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            val spoke = say(words)
            // Only a plain reply carries the talk on: a question has choices on screen to look at first.
            if (spoke && link.speakReplies && !voice.listening && done != null && chat.prompt == null && !chat.awaitingCurrentRequests && link.handsFree) {
                voice.afterSaying = {
                    if (this.page === page && !chat.awaitingCurrentRequests && chat.prompt == null && link.handsFree) talk(page)
                }
            }
        }
        if (!redrew) scheduleRedraw()
    }

    // Voice

    override fun talk(page: Page.ChatPage) {
        main.removeCallbacks(sendHeard)
        dictate {
            page.draft = it
            if (link.handsFree && !destroyed && started && this.page === page) main.postDelayed(sendHeard, SEND_MS)
        }
    }

    override fun handsFree(on: Boolean) {
        link.handsFree = on
        redraw()
    }

    override fun speakReplies(on: Boolean) {
        link.speakReplies = on
        if (!on) voice.hush()
        redraw()
    }

    override fun reconnect() {
        link.reconnect()
        redraw()
    }

    override fun instant(on: Boolean) {
        if (on) askToAlert()
        hub.instant(on)
        redraw()
    }

    override fun away(page: Page.Away, on: Boolean) {
        page.problem = null
        if (on) {
            if (page.sending) return
            val seq = ++awaySeq
            page.sending = true
            fun ended(why: String?) {
                if (destroyed || seq != awaySeq) return
                page.sending = false
                page.problem = why
                redraw()
            }
            link.allowAway(onError = ::ended) { ended(null) }
        } else {
            awaySeq++
            page.sending = false
            link.forbidAway()
        }
        redraw()
    }

    override fun write(
        presets: List<String>,
        initial: String,
        showPresets: Boolean,
        trim: Boolean,
        allowEmpty: Boolean,
        onTextChanged: ((String) -> Unit)?,
        hintText: String?,
        onWords: (String) -> Unit,
    ) {
        openWrite(
            presets = presets,
            initial = initial,
            showPresets = showPresets,
            trim = trim,
            allowEmpty = allowEmpty,
            onTextChanged = onTextChanged,
            hintText = hintText,
            codeMode = false,
            onWords = onWords,
        )
    }

    private fun openWrite(
        presets: List<String> = emptyList(),
        initial: String = "",
        showPresets: Boolean = true,
        trim: Boolean = true,
        allowEmpty: Boolean = false,
        onTextChanged: ((String) -> Unit)? = null,
        hintText: String? = null,
        codeMode: Boolean = false,
        onWords: (String) -> Unit,
    ): Page.Write {
        main.removeCallbacks(sendHeard)
        return Page.Write(onWords, presets, initial, showPresets, trim, allowEmpty, onTextChanged, hintText, codeMode = codeMode).also(::open)
    }

    private fun rejectWrite(editor: Page.Write, message: String, buzz: Boolean = true) {
        if (this.page !== editor) return
        editor.rejectSubmit = true
        editor.submitted = false
        editor.errorNote = message
        if (buzz) buzzError()
    }

    override fun written(page: Page.Write, words: String) {
        if (page.submitted) return
        page.submitted = true
        page.rejectSubmit = false
        try {
            page.onWords(words)
        } finally {
            if (this.page === page && !page.rejectSubmit) {
                back()
            } else {
                page.submitted = false
                redraw()
            }
        }
    }

    override fun stopListening() {
        voice.stopListening()
        redraw()
    }

    /** Listens once, then hands over what was heard. */
    override fun dictate(onHeard: (String) -> Unit) {
        externalSpeechPending = false
        voice.hush()
        this.onHeard = onHeard
        when {
            !voice.canListen -> dictateElsewhere()
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> {
                externalSpeechPending = true
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
            }
            else -> listenHere()
        }
    }

    private fun listenHere() = voice.listen(onHeard = { heard(it) }, onBroken = ::dictateElsewhere)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC) return
        externalSpeechPending = false
        if (grantResults.isEmpty()) {
            onHeard = null
            return
        }
        // Without the microphone, Google's own speech screen still works.
        if (grantResults[0] == PackageManager.PERMISSION_GRANTED) listenHere() else dictateElsewhere()
    }

    /** Asked on the first message, when it is plain what the alerts are for. */
    private fun askToAlert() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_ALERTS)
        }
    }

    /** Listens on the speech app's own screen. */
    private fun dictateElsewhere() {
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        // Galaxy watches also offer Samsung's keyboard for speech, and an open request shows a
        // chooser instead of listening. Ask for Google's first, then whatever else is there.
        for (speechApp in listOf(GOOGLE_SPEECH, null)) {
            try {
                externalSpeechPending = true
                startActivityForResult(request.setPackage(speechApp), REQUEST_SPEECH)
                return
            } catch (_: ActivityNotFoundException) {
                externalSpeechPending = false
                Log.w(TAG, "speech input unavailable: ${speechApp ?: "any app"}")
            } catch (_: SecurityException) {
                externalSpeechPending = false
                Log.w(TAG, "speech input denied: ${speechApp ?: "any app"}")
            }
        }
        externalSpeechPending = false
        onHeard = null
        say("No speech input app found on this watch")
    }

    @Deprecated("Platform callback; avoids adding a library for one result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_SPEECH) return
        externalSpeechPending = false
        val heard = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        // Log the outcome only, never what was said.
        Log.i(TAG, "speech resultCode=$resultCode heard=${heard != null}")
        heard(heard?.takeIf { resultCode == RESULT_OK && it.isNotBlank() })
    }

    private fun heard(words: String?) {
        val then = onHeard
        onHeard = null
        if (words != null) then?.invoke(words) else if (then != null) {
            buzzError()
            feel(Mood.CONFUSED, 3_000)
        }
        redraw()
    }

    override fun readAloud(text: String) {
        say(text, limit = MAX_READ_ALOUD)
    }

    private fun say(text: String): Boolean =
        if (link.speakReplies) say(text, MAX_SPOKEN) else false

    private fun say(text: String, limit: Int): Boolean {
        val plain = text.plain()
        val short = if (plain.length > limit) plain.shorten(limit) + " The rest is on screen." else plain
        return voice.say(short)
    }

    private fun isAssistant() = getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true

    @SuppressLint("WearRecents")
    override fun assistantSettings() {
        val screens = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)
        for (screen in screens) {
            try {
                startActivity(Intent(screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) // or reopening the app shows settings
                return
            } catch (_: ActivityNotFoundException) {
                // This watch lacks that screen; try the next, broader one.
            } catch (_: SecurityException) {
                // Present but not open to apps; try the next one.
            }
        }
    }

    private fun mergePrDetails(prev: PullRequest, full: PullRequest): PullRequest = full.copy(
        title = full.title ?: prev.title,
        checksStatus = full.checksStatus ?: prev.checksStatus,
        checksPassed = if (full.checksTotal > 0) full.checksPassed else prev.checksPassed,
        checksFailed = if (full.checksTotal > 0) full.checksFailed else prev.checksFailed,
        checksPending = if (full.checksTotal > 0) full.checksPending else prev.checksPending,
        checksTotal = if (full.checksTotal > 0) full.checksTotal else prev.checksTotal,
        reviewDecision = full.reviewDecision ?: prev.reviewDecision,
        headSha = full.headSha ?: prev.headSha,
        failingChecks = full.failingChecks.ifEmpty { prev.failingChecks },
        autoMergeAllowed = full.autoMergeAllowed || prev.autoMergeAllowed,
        autoMergeEnabled = if (full.autoMergeAllowed) full.autoMergeEnabled else prev.autoMergeEnabled,
        baseRef = full.baseRef ?: prev.baseRef,
        author = full.author ?: prev.author,
        branchName = full.branchName ?: prev.branchName,
        requestedReviewers = full.requestedReviewers.ifEmpty { prev.requestedReviewers },
        baseSha = full.baseSha ?: prev.baseSha,
        pullRequestId = full.pullRequestId ?: prev.pullRequestId,
        isCrossRepository = full.isCrossRepository || prev.isCrossRepository,
        prRepoOwner = full.prRepoOwner ?: prev.prRepoOwner,
        prRepoName = full.prRepoName ?: prev.prRepoName,
        prRepoHost = full.prRepoHost ?: prev.prRepoHost,
        files = full.files.ifEmpty { prev.files },
    )

    private fun refreshGitHubProjectTableOnly(page: Page.GitHubProjectPage, directory: BotDirectory) {
        val seq = ++page.loadSeq
        page.loading = false
        val viewId = page.selectedViewId
        val viewNumber = viewId?.let { id -> page.views?.firstOrNull { it.id == id }?.number }
            ?: if (viewId == null) page.initialViewNumber else null
        directory.loadGitHubProjectViewTable(
            page.project.owner,
            page.project.ownerType,
            page.project.number,
            hostName = page.project.host,
            viewId = viewId,
            viewNumber = viewNumber,
            onError = {},
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadGitHubProjectViewTable
            page.table = res
            redraw()
        }
    }

    private fun toRasterDataUrl(raw: String, defaultMimeType: String? = "image/png"): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("data:", ignoreCase = true)) return trimmed
        val mime = defaultMimeType?.trim()?.lowercase(Locale.US)?.takeIf { it.startsWith("image/") } ?: "image/png"
        return "data:$mime;base64,$trimmed"
    }

    private fun projectForChatPage(page: Page.ChatPage, directory: BotDirectory): Project? {
        val wsId = page.bot.folderWorkspaceId?.trim()?.ifEmpty { null }
        if (wsId != null) {
            val bare = wsId.removePrefix("folder:")
            directory.projects?.firstOrNull {
                it.host.id == page.bot.host.id && (it.id == wsId || it.id == bare || it.id == "folder:$bare")
            }?.let { return it }
            return Project(
                host = page.bot.host,
                id = if (wsId.startsWith("folder:")) wsId else "folder:$wsId",
                name = page.bot.name,
                repo = "",
                branch = "",
                lastActivityAt = 0L,
            )
        }
        return directory.projects?.firstOrNull { it.host.id == page.bot.host.id }
    }

    private fun openRasterDataUrl(
        ownerPage: Page,
        title: String,
        dataUrl: String,
        isStillValid: () -> Boolean,
        onClearLoading: () -> Unit,
        decodeFailMessage: String = "Couldn't decode image",
    ) {
        val screenWidth = resources.displayMetrics.widthPixels
        try {
            photoLoader.execute {
                val bitmap = decodeBoundedRasterDataUrl(dataUrl, maxEdge = screenWidth)
                main.post {
                    if (destroyed || !isStillValid() || ownerPage !in pages) {
                        if (isStillValid()) onClearLoading()
                        if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                        return@post
                    }
                    onClearLoading()
                    if (bitmap == null) {
                        ownerPage.problem = decodeFailMessage
                        if (this.page === ownerPage) buzzError()
                        return@post redraw()
                    }
                    if (this.page === ownerPage) {
                        open(Page.PicturePage(title.ifBlank { "Image" }, bitmap))
                    } else {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        redraw()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            main.post {
                if (isStillValid()) onClearLoading()
                if (!destroyed && ownerPage in pages) redraw()
            }
        }
    }

    private fun openRasterBytes(
        ownerPage: Page,
        title: String,
        bytes: ByteArray,
        isStillValid: () -> Boolean,
        onClearLoading: () -> Unit,
        decodeFailMessage: String = "Couldn't decode image",
    ) {
        val screenWidth = resources.displayMetrics.widthPixels
        try {
            photoLoader.execute {
                val bitmap = try {
                    Photo.decode(bytes, screenWidth)
                } catch (_: OutOfMemoryError) {
                    null
                }
                main.post {
                    if (destroyed || !isStillValid() || ownerPage !in pages) {
                        if (isStillValid()) onClearLoading()
                        if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                        return@post
                    }
                    onClearLoading()
                    if (bitmap == null) {
                        ownerPage.problem = decodeFailMessage
                        if (this.page === ownerPage) buzzError()
                        return@post redraw()
                    }
                    if (this.page === ownerPage) {
                        open(Page.PicturePage(title.ifBlank { "Image" }, bitmap))
                    } else {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        redraw()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            main.post {
                if (isStillValid()) onClearLoading()
                if (!destroyed && ownerPage in pages) redraw()
            }
        }
    }

    // Round 98 controllers

    override fun viewBotAvatar(page: Page.More) {
        if (page.loadingAvatar) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val bot = link.bots.find { it.bot.key == page.key }?.bot ?: run {
            page.problem = "Bot unavailable"
            return redraw()
        }
        page.loadingAvatar = true
        page.problem = null
        redraw()
        directory.readBotAvatar(
            bot.host,
            bot.id,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@readBotAvatar
                page.loadingAvatar = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@readBotAvatar
            val png = res.pngBase64?.takeIf { res.hasAvatar && it.isNotBlank() }
            if (png == null) {
                page.loadingAvatar = false
                page.problem = "No avatar"
                if (page in pages) buzzError()
                return@readBotAvatar redraw()
            }
            openRasterDataUrl(
                ownerPage = page,
                title = bot.name,
                dataUrl = toRasterDataUrl(png, "image/png"),
                isStillValid = { link.directory === directory },
                onClearLoading = { page.loadingAvatar = false },
                decodeFailMessage = "Couldn't decode avatar",
            )
        }
    }

    override fun checkBotRequestOutcome(page: Page.ChatPage, messageId: String) {
        val cleanId = messageId.trim()
        if (cleanId.isEmpty() || page.checkingRequestId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.checkingRequestId = cleanId
        page.problem = null
        redraw()
        directory.loadBotRequestOutcome(
            page.bot.host,
            cleanId,
            onClient = page.chat?.requestCards?.firstOrNull { it.messageId == cleanId }?.onClient == true,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.checkingRequestId != cleanId) return@loadBotRequestOutcome
                page.checkingRequestId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.checkingRequestId != cleanId) return@loadBotRequestOutcome
            page.checkingRequestId = null
            page.requestOutcomes[cleanId] = res
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun sendBotRunAgain(page: Page.ChatPage, runId: String) {
        val cleanRunId = runId.trim()
        if (cleanRunId.isEmpty() || page.sendingRunId != null) return
        val sessionId = (page.chat?.sessionId ?: page.sessionId)?.trim()?.ifEmpty { null } ?: run {
            page.problem = "No active session"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.sendingRunId = cleanRunId
        page.problem = null
        page.commandNote = null
        redraw()
        directory.sendBotRunAgain(
            page.bot.host,
            page.bot.id,
            sessionId,
            cleanRunId,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.sendingRunId != cleanRunId) return@sendBotRunAgain
                page.sendingRunId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.sendingRunId != cleanRunId) return@sendBotRunAgain
            page.sendingRunId = null
            if (res != null) {
                page.commandNote = "Run sent again"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't re-send run"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun answerBotOffer(page: Page.ChatPage, text: String) {
        val cleanText = text.trim()
        if (cleanText.isEmpty() || page.answeringOffer) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val sessionId = (page.chat?.sessionId ?: page.sessionId)?.trim()?.ifEmpty { null }
        page.answeringOffer = true
        page.problem = null
        redraw()
        directory.answerBotOffer(
            page.bot.host,
            page.bot.id,
            cleanText,
            sessionId = sessionId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@answerBotOffer
                page.answeringOffer = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@answerBotOffer
            page.answeringOffer = false
            if (res.sent) {
                if (page in pages) cheer()
            } else {
                page.problem = "Offer wasn't sent"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun setChatTargetAgent(page: Page.ChatPage, agent: String?) {
        if (page.settingTargetAgent) return
        val chat = page.chat?.takeIf { connected } ?: run {
            page.problem = "No active chat"
            return redraw()
        }
        page.settingTargetAgent = true
        page.problem = null
        redraw()
        chat.setTargetSelection(
            agent,
            onError = { why ->
                if (destroyed || page.chat !== chat) return@setTargetSelection
                page.settingTargetAgent = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || page.chat !== chat) return@setTargetSelection
            page.settingTargetAgent = false
            if (res.ok) {
                page.stagedTargetAgent = res.stagedAgent
                if (page in pages) cheer()
            } else {
                page.problem = res.refusal ?: "Couldn't switch agent"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun openChatVisualImage(page: Page.ChatPage, src: String) {
        val cleanSrc = src.trim()
        if (cleanSrc.isEmpty() || page.loadingVisualImageSrc != null) return
        if (isSvgDataUrl(cleanSrc)) {
            page.problem = "SVG not supported on watch"
            if (page in pages) buzzError()
            return redraw()
        }
        val chat = page.chat?.takeIf { connected } ?: run {
            page.problem = "No active chat"
            return redraw()
        }
        page.loadingVisualImageSrc = cleanSrc
        page.problem = null
        redraw()
        chat.readVisualImageBytes(
            cleanSrc,
            onError = { why ->
                if (destroyed || page.chat !== chat || page.loadingVisualImageSrc != cleanSrc) return@readVisualImageBytes
                page.loadingVisualImageSrc = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res, bytes ->
            if (destroyed || page.chat !== chat || page.loadingVisualImageSrc != cleanSrc) return@readVisualImageBytes
            if (res.mimeType?.lowercase(Locale.ROOT)?.contains("svg") == true) {
                page.loadingVisualImageSrc = null
                page.problem = "SVG not supported on watch"
                if (page in pages) buzzError()
                return@readVisualImageBytes redraw()
            }
            if (!isAllowedVisualImageMime(res.mimeType)) {
                page.loadingVisualImageSrc = null
                page.problem = "Unsupported image"
                if (page in pages) buzzError()
                return@readVisualImageBytes redraw()
            }
            if (bytes == null || !res.ok || bytes.isEmpty()) {
                page.loadingVisualImageSrc = null
                page.problem = res.error ?: "Image unavailable"
                if (page in pages) buzzError()
                return@readVisualImageBytes redraw()
            }
            openRasterBytes(
                ownerPage = page,
                title = cleanSrc.substringAfterLast('/').ifBlank { "Image" },
                bytes = bytes,
                isStillValid = { page.chat === chat && page.loadingVisualImageSrc == cleanSrc },
                onClearLoading = { if (page.loadingVisualImageSrc == cleanSrc) page.loadingVisualImageSrc = null },
            )
        }
    }

    override fun loadMoreTextAttachment(page: Page.ChatPage, path: String) {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty() || page.loadingAttachmentPath != null) return
        val chat = page.chat?.takeIf { connected } ?: run {
            page.problem = "No active chat"
            return redraw()
        }
        if (cleanPath != page.activeAttachmentPath) {
            page.activeAttachmentPath = cleanPath
            page.attachmentOffset = 0
            page.attachmentSnapshot = null
            page.attachmentEof = false
            page.attachmentBytes = ByteArray(0)
            page.extraAttachmentText = ""
        } else if (page.attachmentEof) {
            return
        }
        if (page.attachmentBytes.size >= MAX_ACCUMULATED_BYTES) {
            page.attachmentEof = true
            page.problem = "Attachment preview capped at 256 KB"
            return redraw()
        }
        val offset = page.attachmentOffset
        val requestedSnapshot = page.attachmentSnapshot
        page.loadingAttachmentPath = cleanPath
        page.problem = null
        redraw()
        chat.readTextAttachmentChunk(
            path = cleanPath,
            offset = offset,
            expectedSnapshot = requestedSnapshot,
            onError = { why ->
                if (destroyed || page.chat !== chat || page.loadingAttachmentPath != cleanPath) return@readTextAttachmentChunk
                page.loadingAttachmentPath = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || page.chat !== chat || page.loadingAttachmentPath != cleanPath) return@readTextAttachmentChunk
            page.loadingAttachmentPath = null
            val rawBytes = try {
                java.util.Base64.getDecoder().decode(res.contentBase64)
            } catch (_: IllegalArgumentException) {
                page.problem = "Couldn't decode attachment"
                if (page in pages) buzzError()
                return@readTextAttachmentChunk redraw()
            }
            if (requestedSnapshot != null && res.snapshot != requestedSnapshot) {
                page.attachmentSnapshot = null
                page.attachmentOffset = 0
                page.attachmentBytes = ByteArray(0)
                page.extraAttachmentText = null
                page.attachmentEof = false
                page.problem = "Attachment changed — reload to read again"
                if (page in pages) buzzError()
                return@readTextAttachmentChunk redraw()
            }
            if ((res.bytesRead <= 0 && !res.eof) || res.bytesRead != rawBytes.size) {
                page.attachmentEof = true
                page.problem = "Stopped reading attachment (incomplete chunk)"
                if (page in pages) buzzError()
                return@readTextAttachmentChunk redraw()
            }
            val remainingCap = MAX_ACCUMULATED_BYTES - page.attachmentBytes.size
            if (remainingCap <= 0) {
                page.attachmentEof = true
                page.problem = "Attachment preview capped at 256 KB"
                return@readTextAttachmentChunk redraw()
            }
            val cappedLen = rawBytes.size.coerceAtMost(remainingCap)
            val prev = page.attachmentBytes
            val combined = prev.copyOf(prev.size + cappedLen)
            System.arraycopy(rawBytes, 0, combined, prev.size, cappedLen)
            val hitCap = rawBytes.size > remainingCap || combined.size >= MAX_ACCUMULATED_BYTES
            val safeBytes = if (hitCap && !res.eof) trimTrailingIncompleteUtf8(combined) else combined
            page.attachmentSnapshot = res.snapshot
            page.attachmentOffset = offset + res.bytesRead
            page.attachmentEof = res.eof || hitCap
            page.attachmentBytes = safeBytes
            page.extraAttachmentText = String(safeBytes, Charsets.UTF_8)
            if (hitCap && !res.eof) {
                page.problem = "Attachment preview capped at 256 KB"
            }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun openChatImage(page: Page.ChatPage, path: String) {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty() || page.loadingChatImagePath != null) return
        if (isSvgDataUrl(cleanPath)) {
            page.problem = "SVG not supported on watch"
            if (page in pages) buzzError()
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val project = projectForChatPage(page, directory) ?: run {
            page.problem = "Workspace unavailable"
            if (page in pages) buzzError()
            return redraw()
        }
        page.loadingChatImagePath = cleanPath
        page.problem = null
        redraw()
        directory.readChatImage(
            project,
            cleanPath,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.loadingChatImagePath != cleanPath) return@readChatImage
                page.loadingChatImagePath = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.loadingChatImagePath != cleanPath) return@readChatImage
            if (res == null || res.base64.isBlank()) {
                page.loadingChatImagePath = null
                page.problem = "Image unavailable"
                if (page in pages) buzzError()
                return@readChatImage redraw()
            }
            val dataUrl = toRasterDataUrl(res.base64, res.mimeType)
            if (isSvgDataUrl(dataUrl) || res.mimeType?.contains("svg", ignoreCase = true) == true) {
                page.loadingChatImagePath = null
                page.problem = "SVG not supported on watch"
                if (page in pages) buzzError()
                return@readChatImage redraw()
            }
            openRasterDataUrl(
                ownerPage = page,
                title = cleanPath.substringAfterLast('/').ifBlank { "Image" },
                dataUrl = dataUrl,
                isStillValid = { link.directory === directory && page.loadingChatImagePath == cleanPath },
                onClearLoading = { if (page.loadingChatImagePath == cleanPath) page.loadingChatImagePath = null },
            )
        }
    }

    override fun reopenWorkerInOrca(page: Page.ChatPage, address: String, paneKey: String) {
        val cleanAddress = address.trim()
        if (cleanAddress.isEmpty() || page.reopeningWorkerPaneKey != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val key = paneKey.trim().ifEmpty { cleanAddress }
        page.reopeningWorkerPaneKey = key
        page.problem = null
        redraw()
        directory.openOrchestrationParty(
            page.bot.host,
            cleanAddress,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.reopeningWorkerPaneKey != key) return@openOrchestrationParty
                page.reopeningWorkerPaneKey = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.reopeningWorkerPaneKey != key) return@openOrchestrationParty
            page.reopeningWorkerPaneKey = null
            if (res.opened) {
                page.commandNote = "Opened in Orca"
                if (page in pages) cheer()
            } else {
                page.problem = res.reason ?: "Couldn't reopen worker"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun loadGitHubProjectIssueTypes(page: Page.GitHubProjectPage) {
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val owner = itemRow.owner?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item owner unavailable"
            return redraw()
        }
        val repo = itemRow.repo?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item repository unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = page.detailSeq
        page.pickingIssueType = true
        page.pickingFieldId = null
        page.pickingLabels = false
        page.pickingAssignees = false
        page.problem = null
        redraw()
        directory.listGitHubIssueTypes(
            owner = owner,
            repo = repo,
            hostName = itemRow.host ?: page.project.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@listGitHubIssueTypes
                page.problem = why
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@listGitHubIssueTypes
            if (res.ok) page.slugIssueTypes = res.types else page.problem = res.error ?: "Couldn't load issue types"
            redraw()
        }
    }

    override fun updateGitHubProjectIssueType(page: Page.GitHubProjectPage, issueTypeId: String?) {
        if (page.mutatingItem) return
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val owner = itemRow.owner?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item owner unavailable"
            return redraw()
        }
        val repo = itemRow.repo?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item repository unavailable"
            return redraw()
        }
        val number = itemRow.number?.takeIf { it > 0 } ?: run {
            page.problem = "Item number unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val dSeq = page.detailSeq
        page.mutatingItem = true
        page.pickingIssueType = false
        page.problem = null
        page.mutationNote = null
        redraw()
        directory.updateGitHubIssueType(
            owner = owner,
            repo = repo,
            number = number,
            issueTypeId = issueTypeId,
            hostName = itemRow.host ?: page.project.host,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubIssueType
                page.mutatingItem = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubIssueType
            page.mutatingItem = false
            if (res.ok) {
                page.mutationNote = "Issue type updated"
                if (page in pages) cheer()
                openGitHubProjectItemDetail(page, itemRow)
                refreshGitHubProjectTableOnly(page, directory)
            } else {
                page.problem = res.error ?: "Couldn't update issue type"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun editGitHubProjectComment(page: Page.GitHubProjectPage, commentId: Long, currentBody: String) {
        if (page.mutatingItem) return
        val itemRow = page.selectedItemRow ?: run {
            page.problem = "No item selected"
            return redraw()
        }
        val owner = itemRow.owner?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item owner unavailable"
            return redraw()
        }
        val repo = itemRow.repo?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Item repository unavailable"
            return redraw()
        }
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            initial = currentBody,
            hintText = "Edit comment",
        ) { raw ->
            if (destroyed || page !in pages) return@write
            val body = raw.trim()
            if (body.isEmpty()) return@write
            if (page.mutatingItem || page.selectedItemRow?.id != itemRow.id) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            val dSeq = page.detailSeq
            page.mutatingItem = true
            page.problem = null
            page.mutationNote = null
            redraw()
            directory.updateGitHubProjectComment(
                owner = owner,
                repo = repo,
                commentId = commentId,
                body = body,
                hostName = itemRow.host ?: page.project.host,
                onError = { why ->
                    if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectComment
                    page.mutatingItem = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || page.detailSeq != dSeq) return@updateGitHubProjectComment
                page.mutatingItem = false
                if (res.ok) {
                    page.mutationNote = "Comment updated"
                    if (page in pages) cheer()
                    openGitHubProjectItemDetail(page, itemRow)
                } else {
                    page.problem = res.error ?: "Couldn't update comment"
                    if (page in pages) buzzError()
                    redraw()
                }
            }
        }
    }

    override fun editGitHubPrDetails(page: Page.PrPage) {
        if (page.updatingPrBody) return
        val repoId = page.project.repoId ?: run {
            page.problem = "Repository unavailable"
            return redraw()
        }
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            allowEmpty = true,
            hintText = "PR description",
        ) { raw ->
            if (destroyed || page !in pages || page.updatingPrBody) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            page.updatingPrBody = true
            page.problem = null
            redraw()
            directory.updateGitHubPr(
                host = page.project.host,
                repoId = repoId,
                prNumber = page.pr.number,
                body = raw,
                prRepo = prOwnerRepoOf(page.pr),
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@updateGitHubPr
                    page.updatingPrBody = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory) return@updateGitHubPr
                page.updatingPrBody = false
                if (res.ok) {
                    page.postedNote = "Description updated"
                    if (page in pages) cheer()
                } else {
                    page.problem = res.error ?: "Couldn't update PR"
                    if (page in pages) buzzError()
                }
                redraw()
            }
        }
    }

    override fun commentOnPrDiffLine(page: Page.PrFileDiffPage, line: Int) {
        if (page.commentingLine || line <= 0) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            hintText = "Comment line $line",
        ) { raw ->
            if (destroyed || page !in pages) return@write
            val body = raw.trim()
            if (body.isEmpty() || page.commentingLine) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            page.commentingLine = true
            page.problem = null
            page.commentNote = null
            redraw()
            directory.addGitHubPrReviewComment(
                host = page.host,
                repoId = page.repoId,
                prNumber = page.prNumber,
                commitId = page.headSha,
                path = page.file.path,
                line = line,
                body = body,
                prRepo = page.prRepo,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@addGitHubPrReviewComment
                    page.commentingLine = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory) return@addGitHubPrReviewComment
                page.commentingLine = false
                if (res.ok) {
                    page.commentNote = "Commented line $line"
                    if (page in pages) cheer()
                } else {
                    page.problem = res.error ?: "Couldn't post comment"
                    if (page in pages) buzzError()
                }
                redraw()
            }
        }
    }

    override fun toggleFlatFilesMode(page: Page.FilesPage) {
        page.flatMode = !page.flatMode
        if (!page.flatMode || page.flatFiles != null || page.loadingFlat) return redraw()
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.loadingFlat = true
        page.problem = null
        redraw()
        directory.listWorkspaceFiles(
            page.project,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@listWorkspaceFiles
                page.loadingFlat = false
                page.problem = why
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@listWorkspaceFiles
            page.loadingFlat = false
            page.flatFiles = res
            redraw()
        }
    }

    override fun loadNextFileChunk(page: Page.FilePreviewPage) {
        if (!page.chunkingAllowed || page.loadingChunk || page.chunkEof) return
        if (page.chunkBytes.size >= MAX_ACCUMULATED_BYTES) {
            page.chunkEof = true
            page.problem = "File preview capped at 256 KB"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val offset = page.chunkOffset
        val seq = page.loadSeq
        page.loadingChunk = true
        page.problem = null
        redraw()
        directory.readWorkspaceFileChunk(
            page.project,
            page.relativePath,
            offset = offset,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@readWorkspaceFileChunk
                page.loadingChunk = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@readWorkspaceFileChunk
            page.loadingChunk = false
            if (res == null) {
                page.problem = "Couldn't read chunk"
                if (page in pages) buzzError()
                return@readWorkspaceFileChunk redraw()
            }
            val rawBytes = try {
                java.util.Base64.getDecoder().decode(res.contentBase64)
            } catch (_: IllegalArgumentException) {
                page.problem = "Couldn't decode chunk"
                if (page in pages) buzzError()
                return@readWorkspaceFileChunk redraw()
            }
            if ((res.bytesRead <= 0 && !res.eof) || res.bytesRead != rawBytes.size) {
                page.chunkEof = true
                page.problem = "Stopped reading file (incomplete chunk)"
                if (page in pages) buzzError()
                return@readWorkspaceFileChunk redraw()
            }
            val remainingCap = MAX_ACCUMULATED_BYTES - page.chunkBytes.size
            if (remainingCap <= 0) {
                page.chunkEof = true
                page.problem = "File preview capped at 256 KB"
                return@readWorkspaceFileChunk redraw()
            }
            val cappedLen = rawBytes.size.coerceAtMost(remainingCap)
            val prev = page.chunkBytes
            val combined = prev.copyOf(prev.size + cappedLen)
            System.arraycopy(rawBytes, 0, combined, prev.size, cappedLen)
            val hitCap = rawBytes.size > remainingCap || combined.size >= MAX_ACCUMULATED_BYTES
            val safeBytes = if (hitCap && !res.eof) trimTrailingIncompleteUtf8(combined) else combined
            page.chunkBytes = safeBytes
            page.extraChunkText = String(safeBytes, Charsets.UTF_8)
            page.chunkOffset = offset + res.bytesRead
            page.chunkEof = res.eof || hitCap
            if (hitCap && !res.eof) {
                page.problem = "File preview capped at 256 KB"
            }
            redraw()
        }
    }

    override fun openFileDocLink(page: Page.FilePreviewPage, targetRelativePath: String) {
        val cleanTarget = targetRelativePath.trim()
        if (cleanTarget.isEmpty() || page.loadingDocLink) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.docLinkSeq
        page.loadingDocLink = true
        page.problem = null
        redraw()
        directory.readDocPreviewFile(
            page.project,
            cleanTarget,
            page.relativePath,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.docLinkSeq) return@readDocPreviewFile
                page.loadingDocLink = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.docLinkSeq) return@readDocPreviewFile
            page.loadingDocLink = false
            if (res == null) {
                page.problem = "Couldn't open link"
                if (page in pages) buzzError()
                return@readDocPreviewFile redraw()
            }
            if (res.isBinary) {
                val mime = res.mimeType?.trim()?.lowercase(Locale.US)
                val dataUrl = toRasterDataUrl(res.content, mime)
                if (isSvgDataUrl(dataUrl)) {
                    page.problem = "SVG not supported on watch"
                    if (page in pages) buzzError()
                    redraw()
                } else if (mime?.startsWith("image/") == true && isRasterDataUrl(dataUrl)) {
                    openRasterDataUrl(
                        ownerPage = page,
                        title = cleanTarget.substringAfterLast('/').ifBlank { "Image" },
                        dataUrl = dataUrl,
                        isStillValid = { link.directory === directory && seq == page.docLinkSeq },
                        onClearLoading = {},
                    )
                } else {
                    page.problem = "Binary file can't be previewed"
                    if (page in pages) buzzError()
                    redraw()
                }
            } else if (this.page === page && seq == page.docLinkSeq) {
                open(Page.FilePreviewPage(page.project, cleanTarget))
            } else {
                redraw()
            }
        }
    }

    override fun openFileOnHost(page: Page.FilePreviewPage) {
        if (page.openingOnHost) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.openingOnHost = true
        page.problem = null
        page.hostOpenNote = null
        redraw()
        directory.openWorkspaceFileOnHost(
            page.project,
            page.relativePath,
            line = page.focusLine,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@openWorkspaceFileOnHost
                page.openingOnHost = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@openWorkspaceFileOnHost
            page.openingOnHost = false
            if (res?.opened == true) {
                page.hostOpenNote = "Opened on host"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't open on host"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun openFileInSessionTab(page: Page.FilePreviewPage) {
        if (page.openingOnHost) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.openingOnHost = true
        page.problem = null
        page.hostOpenNote = null
        redraw()
        directory.openSessionFileTab(
            page.project,
            page.relativePath,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@openSessionFileTab
                page.openingOnHost = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) {
            if (destroyed || link.directory !== directory) return@openSessionFileTab
            page.openingOnHost = false
            page.hostOpenNote = "Opened tab"
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun openDiffOnHost(page: Page.StartCoder, relativePath: String, staged: Boolean) {
        val cleanPath = relativePath.trim()
        if (cleanPath.isEmpty() || page.openingDiffPath != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.openingDiffPath = cleanPath
        page.problem = null
        page.gitNote = null
        redraw()
        directory.openWorkspaceDiffOnHost(
            page.project,
            cleanPath,
            staged = staged,
            onError = { why ->
                if (destroyed || link.directory !== directory || page.openingDiffPath != cleanPath) return@openWorkspaceDiffOnHost
                page.openingDiffPath = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page.openingDiffPath != cleanPath) return@openWorkspaceDiffOnHost
            page.openingDiffPath = null
            if (res?.opened == true) {
                page.gitNote = "Diff opened on host"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't open diff on host"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun moveSessionTab(page: Page.SessionTabsPage, tabId: String, delta: Int) {
        if (page.movingTabId != null || delta == 0) return
        val group = page.snapshot?.tabGroups?.find { tabId in it.tabOrder } ?: return
        val currentIndex = group.tabOrder.indexOf(tabId)
        if (currentIndex < 0) return
        val targetIndex = (currentIndex + delta).coerceIn(0, group.tabOrder.lastIndex)
        if (targetIndex == currentIndex) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val reordered = group.tabOrder.toMutableList()
        reordered.removeAt(currentIndex)
        reordered.add(targetIndex, tabId)
        page.movingTabId = tabId
        page.problem = null
        redraw()
        directory.reorderSessionTabs(
            host = page.project.host,
            worktreeId = page.project.id,
            tabId = tabId,
            targetGroupId = group.id,
            tabOrder = reordered,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@reorderSessionTabs
                page.movingTabId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { movedOk ->
            if (destroyed || link.directory !== directory) return@reorderSessionTabs
            page.movingTabId = null
            if (movedOk) {
                if (page in pages) {
                    cheer()
                    reloadSessionTabSnapshot(page, directory)
                }
            } else {
                page.problem = "Couldn't move tab"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun prepareVaultResume(page: Page.VaultSessionPage, fork: Boolean) {
        if (page.preparingResume) return
        val filePath = page.session.filePath?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Session file unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.preparingResume = true
        page.problem = null
        page.resumeResult = null
        redraw()
        directory.prepareVaultSessionResume(
            host = page.session.host,
            agent = page.session.agent,
            filePath = filePath,
            codexHome = null,
            sessionId = page.session.structuredSessionId ?: page.session.id,
            executionHostId = page.session.host.id,
            fork = fork,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@prepareVaultSessionResume
                page.preparingResume = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@prepareVaultSessionResume
            page.preparingResume = false
            page.resumeResult = res
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun searchRepoRefs(page: Page.BranchesPage) {
        if (page.searchingRefs) return
        val repoId = page.project.repoId ?: page.project.id.takeIf { it.isNotBlank() && !it.startsWith("folder:") } ?: run {
            page.problem = "Repository unavailable"
            return redraw()
        }
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            hintText = "Search branches or tags",
        ) { raw ->
            if (destroyed || page !in pages) return@write
            val query = raw.trim()
            if (query.isEmpty() || page.searchingRefs) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            page.searchingRefs = true
            page.problem = null
            redraw()
            directory.searchRepoRefs(
                host = page.project.host,
                repoId = repoId,
                query = query,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@searchRepoRefs
                    page.searchingRefs = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory) return@searchRepoRefs
                page.searchingRefs = false
                page.refSearchResults = res
                redraw()
            }
        }
    }

    override fun renameTerminal(page: Page.TerminalPage) {
        if (page.renamingTerminal) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            initial = page.coder.title,
            allowEmpty = true,
            hintText = "Terminal title",
        ) { raw ->
            if (destroyed || page !in pages) return@write
            val title = raw.trim().ifEmpty { null }
            if (page.renamingTerminal) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            page.renamingTerminal = true
            page.problem = null
            redraw()
            directory.renameTerminal(
                host = page.coder.host,
                terminalHandle = page.handle,
                title = title,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@renameTerminal
                    page.renamingTerminal = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory) return@renameTerminal
                page.renamingTerminal = false
                if (res != null) {
                    if (page in pages) cheer()
                } else {
                    page.problem = "Couldn't rename terminal"
                    if (page in pages) buzzError()
                }
                redraw()
            }
        }
    }

    // Round 99 stream cleanup, helpers, and controllers

    private fun cancelTrackedAccounts(page: Page.AccountsPage, directory: BotDirectory?) {
        val tracked = accountsSubs.remove(page)
        val fallbackId = page.accountsStreamId
        page.accountsStreamId = null
        if (tracked != null) {
            tracked.cancelled = true
            if (directory != null) {
                val serverId = tracked.serverSubId
                if (serverId != null) {
                    directory.unsubscribeAccounts(serverId, rpcId = tracked.rpcId)
                } else if (tracked.rpcId.isNotEmpty()) {
                    directory.cancelPendingSubscription(tracked.rpcId) { frame ->
                        val subId = (frame.opt("subscriptionId") as? String)?.trim()?.ifEmpty { null }
                            ?: return@cancelPendingSubscription
                        directory.unsubscribeAccounts(subId)
                    }
                }
            }
        } else if (fallbackId != null && directory != null) {
            directory.unsubscribeAccounts(fallbackId)
        }
    }

    private fun cancelTrackedOrcaAccount(page: Page.AccountsPage, directory: BotDirectory?) {
        val tracked = orcaAccountSubs.remove(page)
        val fallbackId = page.orcaAccountStreamId
        page.orcaAccountStreamId = null
        if (tracked != null) {
            tracked.cancelled = true
            if (directory != null) {
                val hostId = directory.host(null)?.id.orEmpty()
                val serverId = tracked.serverSubId
                if (serverId != null) {
                    directory.unsubscribeOrcaAccount(hostId, serverId, rpcId = tracked.rpcId)
                } else if (tracked.rpcId.isNotEmpty()) {
                    directory.cancelPendingSubscription(tracked.rpcId) { frame ->
                        val subId = (frame.opt("subscriptionId") as? String)?.trim()?.ifEmpty { null }
                            ?: return@cancelPendingSubscription
                        directory.unsubscribeOrcaAccount(hostId, subId)
                    }
                }
            }
        } else if (fallbackId != null && directory != null) {
            directory.unsubscribeOrcaAccount(directory.host(null)?.id.orEmpty(), fallbackId)
        }
    }

    private fun cancelTerminalWait(target: Page.TerminalPage, directory: BotDirectory? = link.directory) {
        target.waitSeq++
        val callId = target.waitCallId
        target.waitCallId = null
        target.waitingTerminal = false
        if (callId != null) directory?.cancelCall(callId)
    }

    private fun unsubscribePageStreams(target: Page, cancelTerminalWait: Boolean = false) {
        val directory = link.directory
        when (target) {
            is Page.SessionTabsPage -> {
                val id = target.tabsStreamId
                target.tabsStreamId = null
                if (id != null && directory != null) {
                    directory.unsubscribeSessionTabs(target.project.host.id.orEmpty(), target.project.id, id)
                }
            }
            is Page.Projects -> {
                val id = target.allTabsStreamId
                target.allTabsStreamId = null
                if (id != null && directory != null) {
                    val primaryHost = directory.host(null) ?: Host(null, "")
                    directory.unsubscribeAllSessionTabs(primaryHost.id.orEmpty(), id)
                }
            }
            is Page.AccountsPage -> {
                cancelTrackedAccounts(target, directory)
                cancelTrackedOrcaAccount(target, directory)
            }
            is Page.TerminalPage -> {
                target.transcriptSeq++
                val sub = nativeChatSubs.remove(target)
                val id = target.transcriptStreamId
                target.transcriptStreamId = null
                if (directory != null) {
                    if (sub != null) {
                        directory.unsubscribeNativeChat(target.coder.host.id.orEmpty(), sub.subscriptionId, rpcId = sub.rpcId)
                    } else if (id != null) {
                        directory.unsubscribeNativeChat(target.coder.host.id.orEmpty(), id)
                    }
                }
                if (cancelTerminalWait) cancelTerminalWait(target, directory)
            }
            else -> Unit
        }
    }

    private fun loadWorktreeRepoHooks(page: Page.WorktreeInfoPage, directory: BotDirectory, repoId: String) {
        if (repoId.isBlank() || page.loadingRepoHooks) return
        val seq = page.loadSeq
        page.loadingRepoHooks = true
        directory.loadRepoHooks(
            host = page.project.host.id.orEmpty(),
            repoId = repoId,
            onError = {
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRepoHooks
                page.loadingRepoHooks = false
                redraw()
            },
        ) { info ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@loadRepoHooks
            page.loadingRepoHooks = false
            page.repoHooks = info
            redraw()
        }
    }

    private fun worktreeIdForTerminal(page: Page.TerminalPage, directory: BotDirectory): String? {
        val matchedWorkspace = directory.coders?.firstOrNull {
            it.terminalHandle == page.handle || it.sessionId == page.coder.sessionId
        }?.workspace ?: page.coder.workspace
        val byName = directory.projects?.firstOrNull {
            it.host.id == page.coder.host.id && (it.name == matchedWorkspace || it.name == page.coder.workspace)
        }?.id?.takeIf { it.isNotBlank() }
        if (byName != null) return byName
        return matchedWorkspace.trim().takeIf {
            it.startsWith("id:") || it.startsWith("folder:") || it.startsWith("path:")
        }
    }

    private fun mergeTranscriptMessages(
        existing: List<NativeChatTranscriptMessage>,
        incoming: List<NativeChatTranscriptMessage>,
        prepend: Boolean,
    ): List<NativeChatTranscriptMessage> {
        val merged = LinkedHashMap<String, NativeChatTranscriptMessage>()
        val first = if (prepend) incoming else existing
        val second = if (prepend) existing else incoming
        for (msg in first) merged[msg.id] = msg
        for (msg in second) merged[msg.id] = msg
        return merged.values.toList()
    }

    private fun startTerminalTranscriptStream(page: Page.TerminalPage, directory: BotDirectory) {
        val hostStr = page.coder.host.id.orEmpty()
        val agent = page.coder.agent.trim().ifEmpty { "claude" }
        val sessionId = page.coder.sessionId.trim().ifEmpty { page.handle }
        val seq = ++page.transcriptSeq
        page.loadingTranscript = true
        page.problem = null
        redraw()
        var streamEnded = false
        val sub = directory.subscribeNativeChatTracked(
            host = hostStr,
            agent = agent,
            sessionId = sessionId,
            limit = 40,
            onError = {
                streamEnded = true
                if (destroyed || link.directory !== directory || seq != page.transcriptSeq || !page.liveTranscriptOpen) return@subscribeNativeChatTracked
                nativeChatSubs.remove(page)
                page.transcriptStreamId = null
                directory.readNativeChatSession(
                    host = hostStr,
                    agent = agent,
                    sessionId = sessionId,
                    limit = 40,
                    beforeOffset = null,
                    onError = { readErr ->
                        if (destroyed || link.directory !== directory || seq != page.transcriptSeq) return@readNativeChatSession
                        page.loadingTranscript = false
                        page.problem = readErr
                        if (page in pages) buzzError()
                        redraw()
                    },
                ) { res ->
                    if (destroyed || link.directory !== directory || seq != page.transcriptSeq) return@readNativeChatSession
                    page.loadingTranscript = false
                    page.transcriptMessages = res.messages
                    page.transcriptHasMore = res.hasMore
                    page.transcriptBeforeOffset = res.beforeOffset
                    redraw()
                }
            },
        ) { event ->
            if (destroyed || link.directory !== directory || seq != page.transcriptSeq || page !in pages) return@subscribeNativeChatTracked
            when (event) {
                is NativeChatTranscriptEvent.Snapshot -> {
                    page.loadingTranscript = false
                    if (page.transcriptMessages.isNotEmpty()) {
                        page.transcriptMessages = mergeTranscriptMessages(page.transcriptMessages, event.page.messages, prepend = false)
                    } else {
                        page.transcriptMessages = event.page.messages
                        page.transcriptHasMore = event.page.hasMore
                        page.transcriptBeforeOffset = event.page.beforeOffset
                    }
                    if (event.error != null && page.transcriptMessages.isEmpty()) page.problem = event.error
                    scheduleRedraw()
                }
                is NativeChatTranscriptEvent.Replacement -> {
                    page.loadingTranscript = false
                    page.transcriptMessages = event.page.messages
                    page.transcriptHasMore = event.page.hasMore
                    page.transcriptBeforeOffset = event.page.beforeOffset
                    scheduleRedraw()
                }
                is NativeChatTranscriptEvent.Appended -> {
                    page.transcriptMessages = mergeTranscriptMessages(page.transcriptMessages, event.messages, prepend = false)
                    scheduleRedraw()
                }
                NativeChatTranscriptEvent.End -> {
                    streamEnded = true
                    nativeChatSubs.remove(page)
                    page.transcriptStreamId = null
                    page.loadingTranscript = false
                    scheduleRedraw()
                }
            }
        }
        if (!streamEnded && sub.subscriptionId.isNotEmpty() && seq == page.transcriptSeq) {
            nativeChatSubs[page] = sub
            page.transcriptStreamId = sub.subscriptionId
        } else if (!streamEnded && (sub.subscriptionId.isNotEmpty() || sub.rpcId.isNotEmpty())) {
            directory.unsubscribeNativeChat(hostStr, sub.subscriptionId, rpcId = sub.rpcId)
        }
    }

    override fun saveMarkdownTabAppend(page: Page.MarkdownTabPage) {
        if (page.saving) return
        val doc = page.doc ?: run {
            page.saveError = "Document not loaded"
            return redraw()
        }
        val version = doc.version?.trim()?.ifEmpty { null } ?: run {
            page.saveError = "Document version unavailable"
            return redraw()
        }
        link.directory ?: run {
            page.saveError = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            hintText = "Append to ${page.title}",
        ) { raw ->
            if (destroyed || page !in pages) return@write
            val addition = raw.trim()
            if (addition.isEmpty() || page.saving) return@write
            val directory = link.directory ?: run {
                page.saveError = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            val currentDoc = page.doc ?: doc
            val currentVersion = currentDoc.version?.trim()?.ifEmpty { null } ?: version
            val updated = if (currentDoc.content.isEmpty()) addition else "${currentDoc.content}\n$addition"
            page.saving = true
            page.saveError = null
            redraw()
            directory.saveMarkdownTab(
                host = page.project.host.id.orEmpty(),
                worktree = page.project.id,
                tabId = page.tabId,
                baseVersion = currentVersion,
                content = updated,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@saveMarkdownTab
                    page.saving = false
                    page.saveError = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { saved ->
                if (destroyed || link.directory !== directory) return@saveMarkdownTab
                page.saving = false
                page.doc = currentDoc.copy(
                    content = saved.content,
                    version = saved.version,
                    isDirty = saved.isDirty,
                )
                page.saveError = null
                if (page in pages) cheer()
                redraw()
            }
        }
    }

    override fun toggleTerminalTranscript(page: Page.TerminalPage) {
        if (page.liveTranscriptOpen) {
            page.liveTranscriptOpen = false
            unsubscribePageStreams(page)
            page.loadingTranscript = false
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.liveTranscriptOpen = true
        unsubscribePageStreams(page)
        startTerminalTranscriptStream(page, directory)
    }

    override fun loadOlderTerminalTranscript(page: Page.TerminalPage) {
        if (page.transcriptMessages.size > page.transcriptShownCount) {
            page.transcriptShownCount = (page.transcriptShownCount + 12).coerceAtMost(page.transcriptMessages.size)
            return redraw()
        }
        if (page.loadingTranscript || !page.transcriptHasMore) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val hostStr = page.coder.host.id.orEmpty()
        val agent = page.coder.agent.trim().ifEmpty { "claude" }
        val sessionId = page.coder.sessionId.trim().ifEmpty { page.handle }
        val seq = page.transcriptSeq
        val prevOffset = page.transcriptBeforeOffset
        page.loadingTranscript = true
        page.problem = null
        redraw()
        directory.readNativeChatSession(
            host = hostStr,
            agent = agent,
            sessionId = sessionId,
            limit = 40,
            beforeOffset = prevOffset,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.transcriptSeq) return@readNativeChatSession
                page.loadingTranscript = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.transcriptSeq) return@readNativeChatSession
            page.loadingTranscript = false
            page.transcriptMessages = mergeTranscriptMessages(page.transcriptMessages, res.messages, prepend = true)
            page.transcriptShownCount = if (page.transcriptMessages.isEmpty()) 6 else (page.transcriptShownCount + res.messages.size.coerceAtLeast(12)).coerceAtMost(page.transcriptMessages.size)
            val stalled = res.messages.isEmpty() || (res.hasMore && res.beforeOffset == prevOffset)
            page.transcriptHasMore = if (stalled) false else res.hasMore
            page.transcriptBeforeOffset = res.beforeOffset
            redraw()
        }
    }

    override fun loadTerminalScrollback(page: Page.TerminalPage, ref: String) {
        if (page.loadingScrollback) return
        val cleanRef = ref.trim()
        if (cleanRef.isEmpty()) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val worktree = page.worktreeId?.trim()?.ifEmpty { null } ?: worktreeIdForTerminal(page, directory) ?: run {
            page.problem = "Workspace unavailable"
            if (page in pages) buzzError()
            return redraw()
        }
        page.loadingScrollback = true
        page.problem = null
        redraw()
        directory.readTerminalScrollback(
            host = page.coder.host.id.orEmpty(),
            worktree = worktree,
            ref = cleanRef,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@readTerminalScrollback
                page.loadingScrollback = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@readTerminalScrollback
            page.loadingScrollback = false
            page.scrollbackText = res.buffer
            redraw()
        }
    }

    override fun addTerminalQuickCommand(page: Page.TerminalPage) {
        if (page.savingQuickCmd) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(
            showPresets = false,
            hintText = "Command label",
        ) { rawLabel ->
            if (destroyed || page !in pages) return@write
            val label = rawLabel.trim()
            if (label.isEmpty()) return@write
            main.post {
                if (destroyed || this.page !== page || !started || page.savingQuickCmd) return@post
                write(
                    showPresets = false,
                    hintText = "Shell command",
                ) { rawCmd ->
                    if (destroyed || page !in pages) return@write
                    val cmd = rawCmd.trim()
                    if (cmd.isEmpty() || page.savingQuickCmd) return@write
                    val directory = link.directory ?: run {
                        page.problem = "Not connected to Orca"
                        if (page in pages) buzzError()
                        return@write redraw()
                    }
                    page.savingQuickCmd = true
                    page.problem = null
                    redraw()
                    directory.upsertTerminalQuickCommand(
                        id = "qc-${System.currentTimeMillis()}",
                        label = label,
                        command = cmd,
                        appendEnter = true,
                        onError = { why ->
                            if (destroyed || link.directory !== directory) return@upsertTerminalQuickCommand
                            page.savingQuickCmd = false
                            page.problem = why
                            if (page in pages) buzzError()
                            redraw()
                        },
                    ) { _ ->
                        if (destroyed || link.directory !== directory) return@upsertTerminalQuickCommand
                        page.savingQuickCmd = false
                        directory.recordFeatureInteraction(FEATURE_INTERACTION_QUICK_COMMANDS)
                        directory.loadTerminalQuickCommands(onError = {}) { commands ->
                            if (destroyed || link.directory !== directory || page !in pages) return@loadTerminalQuickCommands
                            page.quickCommands = commands
                            redraw()
                        }
                        if (page in pages) cheer()
                        redraw()
                    }
                }
            }
        }
    }

    override fun loadVaultTranscript(page: Page.VaultSessionPage, older: Boolean) {
        if (page.loadingTranscript || (older && !page.transcriptHasMore)) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val sessionId = page.session.structuredSessionId?.trim()?.ifEmpty { null } ?: page.session.id
        val agent = page.session.agent.trim().ifEmpty { "claude" }
        val beforeOffset = if (older) page.transcriptBeforeOffset else null
        page.loadingTranscript = true
        page.problem = null
        redraw()
        directory.readNativeChatSession(
            host = page.session.host.id.orEmpty(),
            agent = agent,
            sessionId = sessionId,
            limit = 40,
            transcriptPath = page.session.filePath,
            beforeOffset = beforeOffset,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@readNativeChatSession
                page.loadingTranscript = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@readNativeChatSession
            page.loadingTranscript = false
            page.transcriptMessages = if (older) {
                mergeTranscriptMessages(page.transcriptMessages, res.messages, prepend = true)
            } else {
                res.messages
            }
            page.transcriptHasMore = res.hasMore
            page.transcriptBeforeOffset = res.beforeOffset
            redraw()
        }
    }

    private fun applyGlobalSettingsPatch(page: Page.HostHealthPage, key: String, patch: SettingsUpdatePatch) {
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        val allowHostNotifications = HOST_NOTIFICATION_SETTINGS_CAP in primaryHost.capabilities
        page.updatingSetting = key
        page.problem = null
        redraw()
        directory.updateSettings(
            patch = patch,
            allowHostNotifications = allowHostNotifications,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@updateSettings
                page.updatingSetting = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@updateSettings
            page.updatingSetting = null
            directory.loadGlobalSettings(onError = {}) { settings ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadGlobalSettings
                page.globalSettings = settings
                redraw()
            }
            if (key == "botsEnabled" && res.botsBlockedByTeam) {
                page.problem = "Bots are blocked by team policy"
                if (page in pages) buzzError()
            } else if (page in pages) {
                cheer()
            }
            redraw()
        }
    }

    override fun toggleGlobalSetting(page: Page.HostHealthPage, key: String, nextValue: Boolean) {
        if (page.updatingSetting != null) return
        val patch = when (key) {
            "botsEnabled" -> SettingsUpdatePatch(botsEnabled = nextValue)
            "compactWorktreeCards" -> SettingsUpdatePatch(compactWorktreeCards = nextValue)
            "nativeChatResumeWorkOnRestart" -> SettingsUpdatePatch(nativeChatResumeWorkOnRestart = nextValue)
            else -> return
        }
        applyGlobalSettingsPatch(page, key, patch)
    }

    override fun toggleUiFilter(page: Page.Projects, key: String, nextValue: Boolean) {
        if (page.updatingUiFilter) return
        val patch = when (key) {
            "showActiveOnly" -> UiFilterPatch(showActiveOnly = nextValue)
            "hideSleepingWorkspaces" -> UiFilterPatch(hideSleepingWorkspaces = nextValue)
            "hideWorkspacesFromOtherDevices" -> UiFilterPatch(hideWorkspacesFromOtherDevices = nextValue)
            else -> return
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.updatingUiFilter = true
        page.problem = null
        redraw()
        directory.updateUiFilters(
            patch = patch,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@updateUiFilters
                page.updatingUiFilter = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { result ->
            if (destroyed || link.directory !== directory) return@updateUiFilters
            page.updatingUiFilter = false
            val filters = PairedUiFilters.parse(result)
            page.showActiveOnly = filters.showActiveOnly
            page.hideSleepingWorkspaces = filters.hideSleepingWorkspaces
            page.hideWorkspacesFromOtherDevices = filters.hideWorkspacesFromOtherDevices
            page.otherDevicesFilterSupported = filters.otherDevicesSupported
            page.uiFiltersLoaded = true
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun createDraftAgentChat(page: Page.StartCoder) {
        if (page.creatingDraftChat) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val agent = page.agent?.trim()?.ifEmpty { null }
            ?: page.agents?.firstOrNull()?.trim()?.ifEmpty { null }
            ?: "claude"
        val sessionId = UUID.randomUUID().toString()
        page.creatingDraftChat = true
        page.problem = null
        redraw()
        directory.createAgentSessionDraft(
            host = page.project.host.id.orEmpty(),
            sessionId = sessionId,
            worktree = page.project.id,
            agent = agent,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createAgentSessionDraft
                page.creatingDraftChat = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { ack ->
            if (destroyed || link.directory !== directory) return@createAgentSessionDraft
            page.creatingDraftChat = false
            if (ack.ok) {
                val finalSessionId = ack.sessionId?.trim()?.ifEmpty { null } ?: sessionId
                val bot = Coder.asBot(page.project.host, finalSessionId, agent)
                val title = page.project.name.shorten(MAX_TITLE).ifEmpty { Coder.agentName(agent) }
                val chatPage = Page.ChatPage(bot, title, finalSessionId)
                directory.loadCoders()
                if (page in pages) cheer()
                if (this.page === page) {
                    open(chatPage)
                } else {
                    redraw()
                }
            } else {
                page.problem = ack.refusalMessage ?: ack.refusalCode ?: "Couldn't create draft chat"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun revokeRepoHookTrust(page: Page.WorktreeInfoPage) {
        if (page.revokingHookTrust) return
        val repoId = page.detail?.worktree?.repoId?.trim()?.ifEmpty { null }
            ?: page.project.repoId?.trim()?.ifEmpty { null }
            ?: run {
                page.problem = "Repository unavailable"
                return redraw()
            }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.confirmRevokeHookTrust = false
        page.revokingHookTrust = true
        page.problem = null
        redraw()
        directory.clearOrcaHookTrust(
            repoId = repoId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@clearOrcaHookTrust
                page.revokingHookTrust = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { _ ->
            if (destroyed || link.directory !== directory) return@clearOrcaHookTrust
            page.revokingHookTrust = false
            if (page in pages) {
                loadWorktreeRepoHooks(page, directory, repoId)
                cheer()
            }
            redraw()
        }
    }

    override fun createSessionTerminalTab(page: Page.SessionTabsPage, shell: String?) {
        if (page.creatingTerminal) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.creatingTerminal = true
        page.problem = null
        redraw()
        directory.createTerminalTab(
            host = page.project.host.id.orEmpty(),
            worktree = page.project.id,
            shell = shell,
            activate = true,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createTerminalTab
                page.creatingTerminal = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { _ ->
            if (destroyed || link.directory !== directory) return@createTerminalTab
            page.creatingTerminal = false
            if (page in pages) {
                cheer()
                reloadSessionTabSnapshot(page, directory)
            } else {
                redraw()
            }
        }
    }

    override fun closeSessionTab(page: Page.SessionTabsPage, tabId: String, force: Boolean, terminal: String?) {
        if (page.closingTabId != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.confirmCloseTabId = null
        page.closingTabId = tabId
        page.problem = null
        redraw()
        directory.closeSessionTab(
            host = page.project.host.id.orEmpty(),
            worktree = page.project.id,
            tabId = tabId,
            force = force,
            terminal = terminal,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@closeSessionTab
                page.closingTabId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@closeSessionTab
            page.closingTabId = null
            if (res.closed || res.retirementConfirmed) {
                if (page in pages) {
                    cheer()
                    reloadSessionTabSnapshot(page, directory)
                } else {
                    redraw()
                }
            } else {
                page.problem = res.refusalReason ?: "Couldn't close tab"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun cleanupExitedSessionTab(page: Page.SessionTabsPage, tabId: String, terminal: String) {
        if (page.closingTabId != null) return
        val epoch = page.snapshot?.publicationEpoch?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Tab snapshot unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.confirmCloseTabId = null
        page.closingTabId = tabId
        page.problem = null
        redraw()
        directory.closeLifecycleTab(
            host = page.project.host.id.orEmpty(),
            worktree = page.project.id,
            tabId = tabId,
            reason = "cleanup",
            publicationEpoch = epoch,
            terminal = terminal,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@closeLifecycleTab
                page.closingTabId = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@closeLifecycleTab
            page.closingTabId = null
            if (res.closed || res.retirementConfirmed) {
                if (page in pages) {
                    cheer()
                    reloadSessionTabSnapshot(page, directory)
                } else {
                    redraw()
                }
            } else {
                page.problem = res.refusalReason ?: "Couldn't clean up tab"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun closeAgentSession(page: Page.ChatPage) {
        if (page.closingSession) return
        val chat = page.chat?.takeIf { connected } ?: run {
            page.problem = "No active chat"
            return redraw()
        }
        page.confirmCloseSession = false
        page.closingSession = true
        page.problem = null
        redraw()
        chat.closeSession(
            onError = { why ->
                if (destroyed || page.chat !== chat) return@closeSession
                page.closingSession = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { ack ->
            if (destroyed || page.chat !== chat) return@closeSession
            page.closingSession = false
            if (ack.ok) {
                if (page in pages) cheer()
                if (this.page === page) back() else redraw()
            } else {
                page.problem = ack.refusalMessage ?: ack.refusalCode ?: "Couldn't close session"
                if (page in pages) buzzError()
                redraw()
            }
        }
    }

    override fun selectOrcaOrg(page: Page.AccountsPage, orgId: String) {
        if (page.selectingOrg) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        page.confirmSelectOrgId = null
        page.selectingOrg = true
        page.problem = null
        redraw()
        directory.selectOrcaOrg(
            host = primaryHost.id.orEmpty(),
            orgId = orgId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@selectOrcaOrg
                page.selectingOrg = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory) return@selectOrcaOrg
            page.selectingOrg = false
            page.orcaAccount = status
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun refreshGoogleStatus(page: Page.AccountsPage, check: Boolean) {
        if (page.loadingGoogle) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        page.loadingGoogle = true
        page.problem = null
        redraw()
        directory.loadGoogleStatus(
            host = primaryHost.id.orEmpty(),
            check = check,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@loadGoogleStatus
                page.loadingGoogle = false
                page.problem = why
                redraw()
            },
        ) { status ->
            if (destroyed || link.directory !== directory) return@loadGoogleStatus
            page.loadingGoogle = false
            page.googleStatus = status
            redraw()
        }
    }

    override fun setDefaultGoogleAccount(page: Page.AccountsPage, email: String) {
        if (page.updatingGoogleDefault) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        page.confirmGoogleDefault = null
        page.updatingGoogleDefault = true
        page.problem = null
        redraw()
        directory.setDefaultGoogleAccount(
            host = primaryHost.id.orEmpty(),
            account = email,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setDefaultGoogleAccount
                page.updatingGoogleDefault = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { updated ->
            if (destroyed || link.directory !== directory) return@setDefaultGoogleAccount
            page.updatingGoogleDefault = false
            page.googleStatus = page.googleStatus?.copy(defaultAccount = updated)
            if (page in pages) {
                cheer()
                refreshGoogleStatus(page, check = false)
            }
            redraw()
        }
    }

    override fun toggleBotGoogleAccess(page: Page.ToolsPage, on: Boolean) {
        if (page.updatingGoogleBot) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val botEntry = page.googleStatus?.bots?.firstOrNull { it.id == page.bot.id }
        page.updatingGoogleBot = true
        page.problem = null
        redraw()
        directory.setBotGoogleAccess(
            host = page.bot.host.id.orEmpty(),
            botId = page.bot.id,
            on = on,
            basedOnOn = botEntry != null,
            basedOnAccounts = botEntry?.accounts,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@setBotGoogleAccess
                page.updatingGoogleBot = false
                page.problem = why
                val lower = why.lowercase(Locale.ROOT)
                if ("google accounts changed" in lower || "googleaccountschanged" in lower) {
                    directory.loadGoogleStatus(
                        host = page.bot.host.id.orEmpty(),
                        check = false,
                        onError = {},
                    ) { status ->
                        if (destroyed || link.directory !== directory || page !in pages) return@loadGoogleStatus
                        page.googleStatus = status
                        redraw()
                    }
                }
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@setBotGoogleAccess
            page.updatingGoogleBot = false
            page.googleStatus?.let { current ->
                val nextBots = if (res.on) {
                    current.bots.filterNot { it.id == res.botId } +
                        GoogleBotEntry(id = res.botId, name = res.botName, accounts = res.accounts)
                } else {
                    current.bots.filterNot { it.id == res.botId }
                }
                page.googleStatus = current.copy(bots = nextBots)
            }
            directory.loadGoogleStatus(
                host = page.bot.host.id.orEmpty(),
                check = false,
                onError = {},
            ) { status ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadGoogleStatus
                page.googleStatus = status
                redraw()
            }
            if (res.warning != null) page.problem = res.warning
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun refreshDirectEndpoints(page: Page.Connection) {
        if (page.loadingDirectEndpoints) return
        val directory = link.directory ?: return
        page.loadingDirectEndpoints = true
        redraw()
        directory.loadDirectEndpoints(
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadDirectEndpoints
                page.loadingDirectEndpoints = false
                val lower = why.lowercase(Locale.ROOT)
                if (
                    "method_not_found" in lower ||
                    "method not found" in lower ||
                    "update orca on this computer" in lower ||
                    "pairing_context_unavailable" in lower ||
                    "pairing context unavailable" in lower ||
                    "direct endpoints aren't available here" in lower ||
                    "forbidden" in lower ||
                    "this action isn't allowed from the watch" in lower
                ) {
                    page.directEndpoints = emptyList()
                }
                page.directEndpointsChecked = true
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || page !in pages) return@loadDirectEndpoints
            page.loadingDirectEndpoints = false
            page.directEndpoints = res.endpoints
            page.directEndpointsChecked = true
            redraw()
        }
    }

    // Round 100 actions

    override fun cycleGlobalSetting(page: Page.HostHealthPage, key: String, nextValue: String) {
        if (page.updatingSetting != null) return
        val patch = when (key) {
            "botFollowUps" -> if (nextValue in BOT_FOLLOW_UPS_VALUES) SettingsUpdatePatch(botFollowUps = nextValue) else return
            "prAutoRefresh" -> if (nextValue in PR_AUTO_REFRESH_VALUES) SettingsUpdatePatch(prAutoRefresh = nextValue) else return
            else -> return
        }
        applyGlobalSettingsPatch(page, key, patch)
    }

    override fun toggleHostNotification(page: Page.HostHealthPage, key: String, nextValue: Boolean) {
        if (page.updatingSetting != null) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        if (HOST_NOTIFICATION_SETTINGS_CAP !in primaryHost.capabilities) {
            page.problem = "Host notifications aren't supported on this host"
            if (page in pages) buzzError()
            return redraw()
        }
        val notifPatch = when (key) {
            "enabled" -> HostNotificationSettingsPatch(enabled = nextValue)
            "agentTaskComplete" -> HostNotificationSettingsPatch(agentTaskComplete = nextValue)
            "agentNeedsInput" -> HostNotificationSettingsPatch(agentNeedsInput = nextValue)
            "terminalBell" -> HostNotificationSettingsPatch(terminalBell = nextValue)
            else -> return
        }
        applyGlobalSettingsPatch(page, "hostNotifications.$key", SettingsUpdatePatch(hostNotifications = notifPatch))
    }

    override fun openTerminalTab(page: Page.SessionTabsPage, tab: SessionTabSummary) {
        val handle = tab.terminal?.trim()?.ifEmpty { null }
            ?: tab.id.trim().ifEmpty { null }
            ?: return
        val termCoder = Coder(
            host = page.project.host,
            sessionId = handle,
            workspace = page.project.name,
            agent = tab.type.ifBlank { "terminal" },
            status = if (tab.exited) Coder.Status.QUIET else Coder.Status.WORKING,
            title = tab.title.ifBlank { handle },
            updatedAt = 0L,
            terminalHandle = handle,
        )
        val primaryHostId = link.directory?.host(null)?.id
        val incarnationId = if (page.project.host.id == primaryHostId) {
            pages.filterIsInstance<Page.Coders>().firstOrNull()?.liveTerminals?.terminals
                ?.find { it.handle == handle }?.incarnationId
        } else {
            null
        }
        open(Page.TerminalPage(termCoder, handle, scrollbackRef = tab.scrollbackRef, worktreeId = page.project.id, incarnationId = incarnationId))
    }

    override fun loadBotIntegrations(page: Page.ToolsPage) {
        if (page.loadingIntegrations) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val hostStr = page.bot.host.id.orEmpty()
        val seq = ++page.integrationsSeq
        page.integrationErrors = emptyMap()
        page.loadingIntegrations = true
        page.problem = null
        redraw()
        var remaining = 8
        fun finishOne() {
            if (remaining > 0) remaining--
            if (remaining <= 0) page.loadingIntegrations = false
            redraw()
        }
        fun recordError(key: String, why: String) {
            val msg = why.trim().ifEmpty { "Unavailable" }.take(120)
            page.integrationErrors = page.integrationErrors + (key to msg)
            finishOne()
        }
        directory.loadBotGitHubState(
            host = hostStr,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotGitHubState
                recordError("github", why)
            },
        ) { state ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotGitHubState
            page.githubState = state
            finishOne()
        }
        directory.loadBotLinearState(
            host = hostStr,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotLinearState
                recordError("linear", why)
            },
        ) { state ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotLinearState
            page.linearState = state
            finishOne()
        }
        directory.loadBotSlackState(
            host = hostStr,
            botId = page.bot.id,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotSlackState
                recordError("slack", why)
            },
        ) { state ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotSlackState
            page.slackState = state
            finishOne()
        }
        directory.loadBotComposioStatus(
            host = hostStr,
            botId = page.bot.id,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioStatus
                recordError("composio", why)
            },
        ) { status ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioStatus
            page.composioStatus = status
            finishOne()
        }
        directory.loadBotComposioApps(
            host = hostStr,
            botId = page.bot.id,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioApps
                recordError("composioApps", why)
            },
        ) { apps ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioApps
            page.composioApps = apps.apps
            finishOne()
        }
        directory.loadBotComposioConnections(
            host = hostStr,
            botId = page.bot.id,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioConnections
                recordError("composioConnections", why)
            },
        ) { conns ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioConnections
            page.composioConnections = conns.connections
            finishOne()
        }
        directory.loadBotComposioKeyInfo(
            host = hostStr,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioKeyInfo
                recordError("composioKey", why)
            },
        ) { info ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotComposioKeyInfo
            page.composioKeyInfo = info
            finishOne()
        }
        directory.loadBotGoogleSetup(
            host = hostStr,
            botId = page.bot.id,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotGoogleSetup
                recordError("google", why)
            },
        ) { setup ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotGoogleSetup
            page.googleSetup = setup
            finishOne()
        }
    }

    override fun setBotGitHubDefault(page: Page.ToolsPage, botId: String?, userId: String?) {
        if (page.updatingIntegration) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val hostStr = page.bot.host.id.orEmpty()
        val seq = ++page.integrationsSeq
        page.loadingIntegrations = false
        page.updatingIntegration = true
        page.problem = null
        redraw()
        directory.setBotGitHubDefault(
            host = hostStr,
            botId = botId,
            userId = userId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.integrationsSeq) return@setBotGitHubDefault
                page.updatingIntegration = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.integrationsSeq) return@setBotGitHubDefault
            page.updatingIntegration = false
            if (res.ok) {
                directory.loadBotGitHubState(hostStr, onError = {}) { state ->
                    if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotGitHubState
                    page.githubState = state
                    page.integrationErrors = page.integrationErrors - "github"
                    redraw()
                }
                if (page in pages) cheer()
            } else {
                page.problem = res.error ?: res.detail ?: "Couldn't update GitHub default bot"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun setBotLinearDefault(page: Page.ToolsPage, workspaceId: String, botId: String?) {
        if (page.updatingIntegration) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val hostStr = page.bot.host.id.orEmpty()
        val seq = ++page.integrationsSeq
        page.loadingIntegrations = false
        page.updatingIntegration = true
        page.problem = null
        redraw()
        directory.setBotLinearDefault(
            host = hostStr,
            workspaceId = workspaceId,
            botId = botId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.integrationsSeq) return@setBotLinearDefault
                page.updatingIntegration = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.integrationsSeq) return@setBotLinearDefault
            page.updatingIntegration = false
            if (res.ok) {
                directory.loadBotLinearState(hostStr, onError = {}) { state ->
                    if (destroyed || link.directory !== directory || page !in pages || seq != page.integrationsSeq) return@loadBotLinearState
                    page.linearState = state
                    page.integrationErrors = page.integrationErrors - "linear"
                    redraw()
                }
                if (page in pages) cheer()
            } else {
                page.problem = res.error ?: res.detail ?: "Couldn't update Linear default bot"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun checkBotComposioLimit(page: Page.ToolsPage) {
        if (page.updatingIntegration) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.updatingIntegration = true
        page.problem = null
        redraw()
        directory.checkBotComposioLimit(
            host = page.bot.host.id.orEmpty(),
            onError = { why ->
                if (destroyed || link.directory !== directory) return@checkBotComposioLimit
                page.updatingIntegration = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@checkBotComposioLimit
            page.updatingIntegration = false
            page.composioLimitNote = if (res.limited) "Rate limited — try again later" else "OK (not rate limited)"
            if (page in pages) {
                if (res.limited) buzzError() else cheer()
            }
            redraw()
        }
    }

    override fun reviewSharedBotLink(page: Page.SharedBotsPage, shareId: String) {
        if (page.loadingShareReview) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        fun runReview(rawId: String) {
            val cleanId = rawId.trim()
            if (cleanId.isEmpty() || page.loadingShareReview) return
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                return redraw()
            }
            val primaryHost = directory.host(null) ?: Host(null, "")
            page.loadingShareReview = true
            page.problem = null
            redraw()
            directory.reviewBotShare(
                host = primaryHost.id.orEmpty(),
                shareId = cleanId,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@reviewBotShare
                    page.loadingShareReview = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { review ->
                if (destroyed || link.directory !== directory) return@reviewBotShare
                page.loadingShareReview = false
                page.shareReview = review
                if (review == null) {
                    page.problem = "Share review unavailable"
                    if (page in pages) buzzError()
                } else if (page in pages) {
                    cheer()
                }
                redraw()
            }
        }
        if (shareId.isBlank()) {
            write(showPresets = false, hintText = "Share ID") { raw ->
                if (destroyed || page !in pages) return@write
                runReview(raw)
            }
        } else {
            runReview(shareId)
        }
    }

    override fun viewSharedBotPart(page: Page.SharedBotsPage, botId: String, candidateId: String, part: String) {
        if (page.loadingShareReview) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        page.loadingShareReview = true
        page.problem = null
        redraw()
        directory.viewBotSharePart(
            host = primaryHost.id.orEmpty(),
            botId = botId,
            candidateId = candidateId,
            part = part,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@viewBotSharePart
                page.loadingShareReview = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { files ->
            if (destroyed || link.directory !== directory) return@viewBotSharePart
            page.loadingShareReview = false
            page.sharePartFiles = files
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun previewMcpPasteConfig(page: Page.McpServersPage) {
        if (page.previewingPaste) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(showPresets = false, hintText = "Paste MCP JSON") { raw ->
            if (destroyed || page !in pages) return@write
            val source = raw.trim()
            if (source.isEmpty() || page.previewingPaste) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                if (page in pages) buzzError()
                return@write redraw()
            }
            page.previewingPaste = true
            page.problem = null
            redraw()
            directory.previewMcpPaste(
                host = page.host.id.orEmpty(),
                source = source,
                onError = { why ->
                    if (destroyed || link.directory !== directory) return@previewMcpPaste
                    page.previewingPaste = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { servers ->
                if (destroyed || link.directory !== directory) return@previewMcpPaste
                page.previewingPaste = false
                page.pastePreview = servers
                if (servers.isEmpty()) {
                    page.problem = "No MCP servers found"
                } else if (page in pages) {
                    cheer()
                }
                redraw()
            }
        }
    }

    override fun copyDiscoveredMcpServer(page: Page.McpServersPage, key: String) {
        if (page.copyingMcpKey != null) return
        val cleanKey = key.trim().ifEmpty { return }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        page.copyingMcpKey = cleanKey
        page.problem = null
        redraw()
        directory.copyMcpServer(
            host = page.host.id.orEmpty(),
            key = cleanKey,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@copyMcpServer
                page.copyingMcpKey = null
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { _ ->
            if (destroyed || link.directory !== directory) return@copyMcpServer
            page.copyingMcpKey = null
            if (page in pages) {
                cheer()
                refreshMcpServers(page)
            }
            redraw()
        }
    }

    override fun saveRepoSparsePresetAction(page: Page.WorktreeInfoPage) {
        if (page.savingSparsePreset) return
        val repoId = page.detail?.worktree?.repoId?.trim()?.ifEmpty { null }
            ?: page.project.repoId?.trim()?.ifEmpty { null }
            ?: run {
                page.problem = "Repository unavailable"
                return redraw()
            }
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        write(showPresets = false, hintText = "Preset name") { rawName ->
            if (destroyed || page !in pages) return@write
            val name = rawName.trim()
            if (name.isEmpty()) return@write
            main.post {
                if (destroyed || this.page !== page || !started || page.savingSparsePreset) return@post
                lateinit var dirsEditor: Page.Write
                dirsEditor = openWrite(showPresets = false, hintText = "Dirs (comma-separated)") { rawDirs ->
                    if (destroyed || page !in pages) return@openWrite
                    val dirs = rawDirs.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                    if (page.savingSparsePreset) return@openWrite
                    if (dirs.isEmpty()) {
                        return@openWrite rejectWrite(dirsEditor, "Enter at least one directory")
                    }
                    val directory = link.directory ?: run {
                        return@openWrite rejectWrite(dirsEditor, "Not connected to Orca")
                    }
                    page.savingSparsePreset = true
                    page.problem = null
                    redraw()
                    directory.saveRepoSparsePreset(
                        host = page.project.host.id.orEmpty(),
                        repoId = repoId,
                        name = name,
                        directories = dirs,
                        onError = { why ->
                            if (destroyed || link.directory !== directory) return@saveRepoSparsePreset
                            page.savingSparsePreset = false
                            page.problem = why
                            if (page in pages) buzzError()
                            redraw()
                        },
                    ) { saved ->
                        if (destroyed || link.directory !== directory) return@saveRepoSparsePreset
                        page.savingSparsePreset = false
                        if (saved != null) {
                            directory.loadRepoSparsePresets(page.project.host, repoId, onError = {}) { presets ->
                                if (destroyed || link.directory !== directory || page !in pages) return@loadRepoSparsePresets
                                page.sparsePresets = presets
                                redraw()
                            }
                            if (page in pages) cheer()
                        } else {
                            page.problem = "Couldn't save preset"
                            if (page in pages) buzzError()
                        }
                        redraw()
                    }
                }
            }
        }
    }

    override fun updateRepoSafePref(
        page: Page.WorktreeInfoPage,
        displayName: String?,
        forkSyncMode: String?,
        issueSourcePreference: String?,
    ) {
        if (page.updatingRepoPrefs) return
        val repoId = page.detail?.worktree?.repoId?.trim()?.ifEmpty { null }
            ?: page.project.repoId?.trim()?.ifEmpty { null }
            ?: run {
                page.problem = "Repository unavailable"
                return redraw()
            }
        if (displayName.isNullOrBlank() && forkSyncMode.isNullOrBlank() && issueSourcePreference.isNullOrBlank()) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val updates = RepoSafeUpdates(
            displayName = displayName,
            forkSyncMode = forkSyncMode,
            issueSourcePreference = issueSourcePreference,
        )
        page.updatingRepoPrefs = true
        page.problem = null
        redraw()
        directory.updateRepoSafePrefs(
            host = page.project.host.id.orEmpty(),
            repoId = repoId,
            updates = updates,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@updateRepoSafePrefs
                page.updatingRepoPrefs = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { _ ->
            if (destroyed || link.directory !== directory) return@updateRepoSafePrefs
            page.updatingRepoPrefs = false
            if (!forkSyncMode.isNullOrBlank()) page.forkSyncMode = forkSyncMode
            if (!issueSourcePreference.isNullOrBlank()) page.issueSourcePreference = issueSourcePreference
            if (page in pages) {
                cheer()
                refreshWorktreeInfo(page)
            }
            redraw()
        }
    }

    override fun createFolderWorkspaceAction(page: Page.Projects, projectGroupId: String) {
        if (page.creatingFolderWorkspace) return
        val cleanGroupId = projectGroupId.trim().ifEmpty { return }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val primaryHost = directory.host(null) ?: Host(null, "")
        if (MOBILE_PROJECT_ADMISSION_CAP !in primaryHost.capabilities) {
            page.problem = "Update Orca on this computer to create folder workspaces"
            if (page in pages) buzzError()
            return redraw()
        }
        page.creatingFolderWorkspace = true
        page.problem = null
        redraw()
        directory.createFolderWorkspace(
            host = primaryHost.id.orEmpty(),
            projectGroupId = cleanGroupId,
            onError = { why ->
                if (destroyed || link.directory !== directory) return@createFolderWorkspace
                page.creatingFolderWorkspace = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory) return@createFolderWorkspace
            page.creatingFolderWorkspace = false
            if (res.warning != null) page.problem = res.warning
            directory.loadFolderWorkspaces(primaryHost, onError = {}) { workspaces ->
                if (destroyed || link.directory !== directory || page !in pages) return@loadFolderWorkspaces
                page.folderWorkspaces = workspaces
                redraw()
            }
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun browseServerDirectory(page: Page.FilesPage, path: String) {
        if (page.loadingServerDir) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.serverDirSeq
        page.loadingServerDir = true
        page.problem = null
        redraw()
        directory.browseServerDir(
            host = page.project.host.id.orEmpty(),
            path = path,
            markGitRepos = true,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.serverDirSeq) return@browseServerDir
                page.loadingServerDir = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { listing ->
            if (destroyed || link.directory !== directory || seq != page.serverDirSeq) return@browseServerDir
            page.loadingServerDir = false
            page.serverDirListing = listing
            if (listing == null) {
                page.problem = "Couldn't read server directory"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun createWorkspaceEntry(page: Page.FilesPage, isDir: Boolean) {
        if (page.mutatingFile) return
        val initialDir = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        if (isDir && !hasHostCap(initialDir, page.project.host, FILES_EXPLORER_MUTATIONS_CAP)) {
            page.problem = "Update Orca on this computer to create folders"
            if (page in pages) buzzError()
            return redraw()
        }
        write(showPresets = false, hintText = if (isDir) "New folder name" else "New file name") { raw ->
            if (destroyed || page !in pages) return@write
            val name = raw.trim().trim('/')
            if (name.isEmpty() || page.mutatingFile) return@write
            val prefix = page.relativePath.trim('/')
            val targetPath = if (prefix.isEmpty()) name else "$prefix/$name"
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                return@write redraw()
            }
            if (isDir && !hasHostCap(directory, page.project.host, FILES_EXPLORER_MUTATIONS_CAP)) {
                page.problem = "Update Orca on this computer to create folders"
                if (page in pages) buzzError()
                return@write redraw()
            }
            val seq = ++page.mutateSeq
            page.mutatingFile = true
            page.problem = null
            redraw()
            val onErr: (String) -> Unit = { why ->
                if (!destroyed && link.directory === directory && seq == page.mutateSeq) {
                    page.mutatingFile = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                }
            }
            val onDone: () -> Unit = {
                if (!destroyed && link.directory === directory && seq == page.mutateSeq) {
                    page.mutatingFile = false
                    if (page in pages) {
                        cheer()
                        page.entries = null
                        if (this.page === page) enter(page) else redraw()
                    } else {
                        redraw()
                    }
                }
            }
            if (isDir) {
                directory.createWorkspaceDir(page.project.host.id.orEmpty(), page.project.id, targetPath, onErr, onDone)
            } else {
                directory.createWorkspaceFile(page.project.host.id.orEmpty(), page.project.id, targetPath, onErr, onDone)
            }
        }
    }

    override fun renameWorkspaceEntry(page: Page.FilesPage, oldRelativePath: String) {
        if (page.mutatingFile) return
        val cleanOld = oldRelativePath.trim().trim('/')
        if (cleanOld.isEmpty()) return
        val initialDir = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        if (!hasHostCap(initialDir, page.project.host, FILES_EXPLORER_MUTATIONS_CAP)) {
            page.problem = "Update Orca on this computer to rename files"
            if (page in pages) buzzError()
            return redraw()
        }
        val parent = cleanOld.substringBeforeLast('/', "")
        val oldName = cleanOld.substringAfterLast('/')
        write(showPresets = false, initial = oldName, hintText = "New name") { raw ->
            if (destroyed || page !in pages) return@write
            val newName = raw.trim().trim('/')
            if (newName.isEmpty() || page.mutatingFile) return@write
            val newRelPath = if ('/' in newName || parent.isEmpty()) newName else "$parent/$newName"
            if (newRelPath == cleanOld) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                return@write redraw()
            }
            if (!hasHostCap(directory, page.project.host, FILES_EXPLORER_MUTATIONS_CAP)) {
                page.problem = "Update Orca on this computer to rename files"
                if (page in pages) buzzError()
                return@write redraw()
            }
            val seq = ++page.mutateSeq
            page.mutatingFile = true
            page.problem = null
            redraw()
            directory.renameWorkspaceFile(
                host = page.project.host.id.orEmpty(),
                worktree = page.project.id,
                oldRelativePath = cleanOld,
                newRelativePath = newRelPath,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.mutateSeq) return@renameWorkspaceFile
                    page.mutatingFile = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) {
                if (destroyed || link.directory !== directory || seq != page.mutateSeq) return@renameWorkspaceFile
                page.mutatingFile = false
                page.selectedActionPath = null
                if (page in pages) {
                    cheer()
                    page.entries = null
                    if (this.page === page) enter(page) else redraw()
                } else {
                    redraw()
                }
            }
        }
    }

    override fun copyWorkspaceEntry(page: Page.FilesPage, sourceRelativePath: String) {
        if (page.mutatingFile) return
        val cleanSrc = sourceRelativePath.trim().trim('/')
        if (cleanSrc.isEmpty()) return
        val initialDir = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        if (!hasHostCap(initialDir, page.project.host, FILES_EXPLORER_MUTATIONS_CAP)) {
            page.problem = "Update Orca on this computer to copy files"
            if (page in pages) buzzError()
            return redraw()
        }
        val parent = cleanSrc.substringBeforeLast('/', "")
        val srcName = cleanSrc.substringAfterLast('/')
        write(showPresets = false, initial = "$srcName.copy", hintText = "Copy name") { raw ->
            if (destroyed || page !in pages) return@write
            val destName = raw.trim().trim('/')
            if (destName.isEmpty() || page.mutatingFile) return@write
            val destRelPath = if ('/' in destName || parent.isEmpty()) destName else "$parent/$destName"
            if (destRelPath == cleanSrc) return@write
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                return@write redraw()
            }
            if (!hasHostCap(directory, page.project.host, FILES_EXPLORER_MUTATIONS_CAP)) {
                page.problem = "Update Orca on this computer to copy files"
                if (page in pages) buzzError()
                return@write redraw()
            }
            val seq = ++page.mutateSeq
            page.mutatingFile = true
            page.problem = null
            redraw()
            directory.copyWorkspaceFile(
                host = page.project.host.id.orEmpty(),
                worktree = page.project.id,
                sourceRelativePath = cleanSrc,
                destinationRelativePath = destRelPath,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.mutateSeq) return@copyWorkspaceFile
                    page.mutatingFile = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) {
                if (destroyed || link.directory !== directory || seq != page.mutateSeq) return@copyWorkspaceFile
                page.mutatingFile = false
                page.selectedActionPath = null
                if (page in pages) {
                    cheer()
                    page.entries = null
                    if (this.page === page) enter(page) else redraw()
                } else {
                    redraw()
                }
            }
        }
    }

    override fun resolveAndPreviewTerminalPath(page: Page.TerminalPage, pathText: String) {
        if (page.resolvingPath) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        fun resolveNow(rawPath: String) {
            val cleanPath = rawPath.trim()
            if (cleanPath.isEmpty() || page.resolvingPath) return
            val directory = link.directory ?: run {
                page.problem = "Not connected to Orca"
                return redraw()
            }
            val worktree = page.worktreeId?.trim()?.ifEmpty { null } ?: worktreeIdForTerminal(page, directory) ?: run {
                page.problem = "Workspace unavailable"
                if (page in pages) buzzError()
                return redraw()
            }
            val seq = ++page.resolvePathSeq
            page.resolvingPath = true
            page.problem = null
            redraw()
            directory.resolveTerminalPath(
                host = page.coder.host.id.orEmpty(),
                worktree = worktree,
                pathText = cleanPath,
                terminal = page.handle,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.resolvePathSeq) return@resolveTerminalPath
                    page.resolvingPath = false
                    page.problem = why
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || seq != page.resolvePathSeq) return@resolveTerminalPath
                page.resolvingPath = false
                page.resolvedTerminalPath = res
                val rel = res.relativePath?.trim()?.ifEmpty { null }
                if (res.exists && rel != null && this.page === page) {
                    val targetWorktreeId = res.worktree?.trim()?.ifEmpty { null } ?: worktree
                    val project = directory.projects?.firstOrNull {
                        it.host.id == page.coder.host.id && it.id == targetWorktreeId
                    } ?: Project(
                        host = page.coder.host,
                        id = targetWorktreeId,
                        name = page.coder.workspace,
                        repo = page.coder.workspace,
                        branch = "",
                        lastActivityAt = 0L,
                    )
                    if (res.isDirectory) {
                        open(Page.FilesPage(project, rel))
                    } else {
                        open(Page.FilePreviewPage(project, rel))
                    }
                } else {
                    if (!res.exists) {
                        page.problem = "Path not found"
                        if (page in pages) buzzError()
                    }
                    redraw()
                }
            }
        }
        if (pathText.isBlank()) {
            write(showPresets = false, hintText = "File or folder path") { raw ->
                if (destroyed || page !in pages) return@write
                resolveNow(raw)
            }
        } else {
            resolveNow(pathText)
        }
    }

    override fun focusTerminalPane(page: Page.TerminalPage) {
        if (page.updatingTerminalView) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.terminalViewSeq
        page.updatingTerminalView = true
        page.problem = null
        page.terminalNotice = null
        page.terminalNoticeIsError = false
        redraw()
        directory.focusTerminal(
            host = page.coder.host.id.orEmpty(),
            terminal = page.handle,
            navigation = "caller",
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.terminalViewSeq) return@focusTerminal
                page.updatingTerminalView = false
                page.terminalNotice = null
                page.terminalNoticeIsError = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.terminalViewSeq) return@focusTerminal
            page.updatingTerminalView = false
            page.problem = null
            page.terminalNotice = if (res.navigated) "Focused" else "Ready on desktop"
            page.terminalNoticeIsError = false
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun toggleTerminalDisplayMode(page: Page.TerminalPage, mode: String) {
        if (page.updatingTerminalView) return
        val cleanMode = mode.trim()
        if (cleanMode !in TERMINAL_DISPLAY_MODES) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.terminalViewSeq
        page.updatingTerminalView = true
        page.problem = null
        page.terminalNotice = null
        page.terminalNoticeIsError = false
        redraw()
        directory.setTerminalDisplayMode(
            host = page.coder.host.id.orEmpty(),
            terminal = page.handle,
            mode = cleanMode,
            clientId = terminalClientId,
            cols = if (cleanMode == "auto") WATCH_TERMINAL_COLS else null,
            rows = if (cleanMode == "auto") WATCH_TERMINAL_ROWS else null,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.terminalViewSeq) return@setTerminalDisplayMode
                page.updatingTerminalView = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.terminalViewSeq) return@setTerminalDisplayMode
            page.updatingTerminalView = false
            if (res != null) {
                page.displayMode = res.mode
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't change display mode"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun syncTerminalViewport(page: Page.TerminalPage) {
        if (page.updatingTerminalView) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.terminalViewSeq
        page.updatingTerminalView = true
        page.problem = null
        page.terminalNotice = null
        page.terminalNoticeIsError = false
        redraw()
        directory.updateTerminalViewport(
            host = page.coder.host.id.orEmpty(),
            terminal = page.handle,
            clientId = terminalClientId,
            cols = WATCH_TERMINAL_COLS,
            rows = WATCH_TERMINAL_ROWS,
            claim = false,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.terminalViewSeq) return@updateTerminalViewport
                page.updatingTerminalView = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.terminalViewSeq) return@updateTerminalViewport
            page.updatingTerminalView = false
            if (res.updated || res.applied) {
                page.terminalNotice = "Viewport synced"
                page.terminalNoticeIsError = false
                if (page in pages) cheer()
            } else {
                page.problem = "Viewport not applied"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun loadTerminalArtifact(page: Page.FilePreviewPage) {
        if (page.loadingArtifact) return
        val grantId = page.artifactGrantId?.trim()?.ifEmpty { null } ?: run {
            page.problem = "Artifact grant unavailable"
            return redraw()
        }
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val hostStr = page.project.host.id.orEmpty()
        val worktree = page.project.id
        val absPath = page.relativePath
        val seq = ++page.artifactSeq
        page.loadingArtifact = true
        page.problem = null
        redraw()
        directory.statTerminalArtifact(
            host = hostStr,
            worktree = worktree,
            grantId = grantId,
            absolutePath = absPath,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.artifactSeq) return@statTerminalArtifact
                if (page.preview == null && page.problem == null) page.problem = why
                redraw()
            },
        ) { stat ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.artifactSeq || stat == null) return@statTerminalArtifact
            page.artifactStat = stat
            redraw()
        }
        directory.readTerminalArtifactPreview(
            host = hostStr,
            worktree = worktree,
            grantId = grantId,
            absolutePath = absPath,
            onError = { why ->
                if (destroyed || link.directory !== directory || page !in pages || seq != page.artifactSeq) return@readTerminalArtifactPreview
                page.loadingArtifact = false
                page.problem = why
                if (page in pages) buzzError()
                redraw()
            },
        ) { preview ->
            if (destroyed || link.directory !== directory || page !in pages || seq != page.artifactSeq) return@readTerminalArtifactPreview
            if (preview.isBinary) {
                page.loadingArtifact = false
                page.chunkingAllowed = false
                page.preview = FilePreview(text = null, imageBase64 = null, isBinary = true, truncated = false)
                page.problem = "Binary artifact can't be previewed"
                if (page in pages) buzzError()
                redraw()
            } else if (preview.text != null) {
                page.loadingArtifact = false
                page.chunkingAllowed = false
                page.preview = FilePreview(text = preview.text, imageBase64 = null, isBinary = false, truncated = preview.truncated)
                page.rawRead = WorkspaceFileReadResult(
                    worktree = worktree,
                    relativePath = absPath,
                    content = preview.text,
                    truncated = preview.truncated,
                    byteLength = preview.byteLength ?: preview.text.toByteArray(Charsets.UTF_8).size,
                )
                if (page in pages) cheer()
                redraw()
            } else {
                directory.readTerminalArtifact(
                    host = hostStr,
                    worktree = worktree,
                    grantId = grantId,
                    absolutePath = absPath,
                    onError = { why ->
                        if (destroyed || link.directory !== directory || page !in pages || seq != page.artifactSeq) return@readTerminalArtifact
                        page.loadingArtifact = false
                        page.problem = why
                        if (page in pages) buzzError()
                        redraw()
                    },
                ) { full ->
                    if (destroyed || link.directory !== directory || page !in pages || seq != page.artifactSeq) return@readTerminalArtifact
                    page.loadingArtifact = false
                    page.chunkingAllowed = false
                    if (full != null) {
                        page.preview = FilePreview(text = full.content, imageBase64 = null, isBinary = false, truncated = full.truncated)
                        page.rawRead = WorkspaceFileReadResult(
                            worktree = worktree,
                            relativePath = full.relativePath ?: absPath,
                            content = full.content,
                            truncated = full.truncated,
                            byteLength = full.byteLength ?: full.content.toByteArray(Charsets.UTF_8).size,
                        )
                        if (page in pages) cheer()
                    } else {
                        page.problem = "Couldn't read artifact"
                        if (page in pages) buzzError()
                    }
                    redraw()
                }
            }
        }
    }

    // Round 101 helpers and Actions overrides

    private fun hasHostCap(directory: BotDirectory, host: Host, cap: String): Boolean =
        cap in (directory.host(host.id)?.capabilities ?: host.capabilities)

    private fun friendlyRpcError(why: String): String {
        val lower = why.lowercase(Locale.ROOT)
        return if ("method_not_found" in lower || "method not found" in lower || "unknown method" in lower) {
            "Update Orca on this computer to use this"
        } else {
            why
        }
    }

    private fun trimTrailingIncompleteUtf8(bytes: ByteArray): ByteArray {
        val len = bytes.size
        if (len == 0) return bytes
        var leadIdx = len - 1
        var continuations = 0
        while (leadIdx >= 0 && continuations < 3 && (bytes[leadIdx].toInt() and 0xC0) == 0x80) {
            leadIdx--
            continuations++
        }
        if (leadIdx < 0) return bytes
        val lead = bytes[leadIdx].toInt() and 0xFF
        val expectedLen = when {
            (lead and 0x80) == 0x00 -> 1
            (lead and 0xE0) == 0xC0 -> 2
            (lead and 0xF0) == 0xE0 -> 3
            (lead and 0xF8) == 0xF0 -> 4
            else -> return bytes
        }
        return if (len - leadIdx < expectedLen) bytes.copyOf(leadIdx) else bytes
    }

    private fun browserExpectUrl(directory: BotDirectory, page: Page.BrowserPage): String? {
        if (!hasHostCap(directory, page.host, BROWSER_EXPECT_URL_CAP)) return null
        return page.currentUrl?.let { normalizeSafeBrowserUrl(it, allowAboutBlank = true) }
    }

    override fun browserBackAction(page: Page.BrowserPage) {
        if (page.busy) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.busy = true
        page.problem = null
        page.lastNotice = null
        redraw()
        directory.browserBack(
            host = page.host.id.orEmpty(),
            worktree = page.worktreeId,
            page = page.browserPageId,
            expectUrl = browserExpectUrl(directory, page),
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserBack
                page.busy = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserBack
            page.busy = false
            if (res != null) {
                page.currentUrl = res.url
                page.currentTitle = res.title
                page.lastNotice = "Went back"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't navigate back"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun browserForwardAction(page: Page.BrowserPage) {
        if (page.busy) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.busy = true
        page.problem = null
        page.lastNotice = null
        redraw()
        directory.browserForward(
            host = page.host.id.orEmpty(),
            worktree = page.worktreeId,
            page = page.browserPageId,
            expectUrl = browserExpectUrl(directory, page),
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserForward
                page.busy = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserForward
            page.busy = false
            if (res != null) {
                page.currentUrl = res.url
                page.currentTitle = res.title
                page.lastNotice = "Went forward"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't navigate forward"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun browserReloadAction(page: Page.BrowserPage, ignoreCache: Boolean) {
        if (page.busy) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        if (ignoreCache && !hasHostCap(directory, page.host, BROWSER_STOP_HARD_RELOAD_CAP)) {
            page.problem = "Update Orca on this computer to use this"
            if (page in pages) buzzError()
            return redraw()
        }
        val seq = ++page.loadSeq
        page.busy = true
        page.problem = null
        page.lastNotice = null
        redraw()
        directory.browserReload(
            host = page.host.id.orEmpty(),
            worktree = page.worktreeId,
            page = page.browserPageId,
            expectUrl = browserExpectUrl(directory, page),
            ignoreCache = ignoreCache,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserReload
                page.busy = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserReload
            page.busy = false
            if (res != null) {
                page.currentUrl = res.url
                page.currentTitle = res.title
                page.lastNotice = if (ignoreCache) "Hard reloaded" else "Reloaded"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't reload"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun browserStopAction(page: Page.BrowserPage) {
        if (page.busy) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        if (!hasHostCap(directory, page.host, BROWSER_MOBILE_STOP_CAP)) {
            page.problem = "Update Orca on this computer to use this"
            if (page in pages) buzzError()
            return redraw()
        }
        val seq = ++page.loadSeq
        page.busy = true
        page.problem = null
        page.lastNotice = null
        redraw()
        directory.browserStop(
            host = page.host.id.orEmpty(),
            worktree = page.worktreeId,
            page = page.browserPageId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserStop
                page.busy = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserStop
            page.busy = false
            if (res != null) {
                page.currentUrl = res.url
                page.currentTitle = res.title
                page.lastNotice = "Stopped"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't stop page"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun browserGotoAction(page: Page.BrowserPage) {
        if (page.busy) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        lateinit var editor: Page.Write
        editor = openWrite(showPresets = false, initial = page.currentUrl.orEmpty(), hintText = "https://...") { raw ->
            if (destroyed || page !in pages) return@openWrite
            if (page.busy) return@openWrite
            val safeUrl = normalizeSafeBrowserUrl(raw, allowAboutBlank = false) ?: run {
                return@openWrite rejectWrite(editor, "Only http/https URLs allowed")
            }
            val directory = link.directory ?: run {
                return@openWrite rejectWrite(editor, "Not connected to Orca")
            }
            val seq = ++page.loadSeq
            page.busy = true
            page.problem = null
            page.lastNotice = null
            redraw()
            directory.browserGoto(
                host = page.host.id.orEmpty(),
                url = safeUrl,
                worktree = page.worktreeId,
                page = page.browserPageId,
                expectUrl = browserExpectUrl(directory, page),
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserGoto
                    page.busy = false
                    page.problem = friendlyRpcError(why)
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserGoto
                page.busy = false
                if (res != null) {
                    page.currentUrl = res.url
                    page.currentTitle = res.title
                    page.lastNotice = "Opened"
                    if (page in pages) cheer()
                } else {
                    page.problem = "Couldn't open URL"
                    if (page in pages) buzzError()
                }
                redraw()
            }
        }
    }

    override fun browserCreateTabAction(page: Page.BrowserPage) {
        if (page.busy) return
        link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        lateinit var editor: Page.Write
        editor = openWrite(showPresets = false, allowEmpty = true, hintText = "URL (blank = about:blank)") { raw ->
            if (destroyed || page !in pages) return@openWrite
            if (page.busy) return@openWrite
            val trimmed = raw.trim()
            val targetUrl = if (trimmed.isEmpty()) {
                "about:blank"
            } else {
                normalizeSafeBrowserUrl(trimmed, allowAboutBlank = true) ?: run {
                    return@openWrite rejectWrite(editor, "Only http/https URLs allowed")
                }
            }
            val directory = link.directory ?: run {
                return@openWrite rejectWrite(editor, "Not connected to Orca")
            }
            val seq = ++page.loadSeq
            page.busy = true
            page.problem = null
            page.lastNotice = null
            redraw()
            directory.browserCreateTab(
                host = page.host.id.orEmpty(),
                url = targetUrl,
                worktree = page.worktreeId,
                profileId = page.profileId,
                activate = true,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserCreateTab
                    page.busy = false
                    page.problem = friendlyRpcError(why)
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserCreateTab
                page.busy = false
                if (res != null) {
                    page.browserPageId = res.browserPageId
                    page.currentUrl = targetUrl
                    page.currentTitle = null
                    page.lastNotice = "New tab opened"
                    if (page in pages) cheer()
                } else {
                    page.problem = "Couldn't create tab"
                    if (page in pages) buzzError()
                }
                redraw()
            }
        }
    }

    override fun browserDismissDialogAction(page: Page.BrowserPage) {
        if (page.busy) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.busy = true
        page.problem = null
        page.lastNotice = null
        redraw()
        directory.browserDismissDialog(
            host = page.host.id.orEmpty(),
            worktree = page.worktreeId,
            page = page.browserPageId,
            expectUrl = browserExpectUrl(directory, page),
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserDismissDialog
                page.busy = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserDismissDialog
            page.busy = false
            if (res != null) {
                res.browserPageId?.let { page.browserPageId = it }
                res.checkedUrl?.let { page.currentUrl = it }
                page.lastNotice = if (res.accepted) "Dialog dismissed" else "No active dialog"
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't dismiss dialog"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun browserSetViewportAction(
        page: Page.BrowserPage,
        width: Int?,
        height: Int?,
        mobile: Boolean?,
        reset: Boolean,
    ) {
        if (page.busy) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.loadSeq
        page.busy = true
        page.problem = null
        page.lastNotice = null
        redraw()
        directory.browserSetViewport(
            host = page.host.id.orEmpty(),
            worktree = page.worktreeId,
            page = page.browserPageId,
            width = width,
            height = height,
            mobile = mobile,
            reset = reset,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserSetViewport
                page.busy = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.loadSeq) return@browserSetViewport
            page.busy = false
            if (res != null) {
                if (res.reset) {
                    page.viewportLabel = null
                    page.lastNotice = "Viewport reset"
                } else {
                    val modeTag = if (res.mobile == true) " mobile" else ""
                    page.viewportLabel = "${res.width}x${res.height}$modeTag"
                    page.lastNotice = "Viewport set"
                }
                if (page in pages) cheer()
            } else {
                page.problem = "Couldn't update viewport"
                if (page in pages) buzzError()
            }
            redraw()
        }
    }

    override fun checkRepoCloneTargetAction(page: Page.HostHealthPage) {
        if (page.repoAdmissionBusy) return
        val initialDir = link.directory ?: run {
            page.repoAdmissionNote = null
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val initialHost = initialDir.host(null) ?: Host(null, "")
        if (MOBILE_PROJECT_ADMISSION_CAP !in initialHost.capabilities) {
            page.repoAdmissionNote = null
            page.problem = "Update Orca on this computer to check clone targets"
            if (page in pages) buzzError()
            return redraw()
        }
        write(showPresets = false, hintText = "Git repo URL") { rawUrl ->
            if (destroyed || page !in pages) return@write
            val cleanUrl = rawUrl.trim()
            if (cleanUrl.isEmpty() || page.repoAdmissionBusy) return@write
            main.post {
                if (destroyed || this.page !== page || !started || page.repoAdmissionBusy) return@post
                write(
                    showPresets = false,
                    initial = page.defaultCreateParent.orEmpty(),
                    hintText = "Destination folder",
                ) { rawDest ->
                    if (destroyed || page !in pages) return@write
                    val cleanDest = rawDest.trim()
                    if (cleanDest.isEmpty() || page.repoAdmissionBusy) return@write
                    val directory = link.directory ?: run {
                        page.repoAdmissionNote = null
                        page.problem = "Not connected to Orca"
                        return@write redraw()
                    }
                    val primaryHost = directory.host(null) ?: Host(null, "")
                    if (MOBILE_PROJECT_ADMISSION_CAP !in primaryHost.capabilities) {
                        page.repoAdmissionNote = null
                        page.problem = "Update Orca on this computer to check clone targets"
                        if (page in pages) buzzError()
                        return@write redraw()
                    }
                    val seq = ++page.repoAdmissionSeq
                    page.repoAdmissionBusy = true
                    page.problem = null
                    page.repoAdmissionNote = null
                    page.cloneCheckResult = null
                    redraw()
                    directory.checkRepoCloneTarget(
                        host = primaryHost.id.orEmpty(),
                        url = cleanUrl,
                        destination = cleanDest,
                        onError = { why ->
                            if (destroyed || link.directory !== directory || seq != page.repoAdmissionSeq || !page.repoAdmissionBusy) return@checkRepoCloneTarget
                            page.repoAdmissionBusy = false
                            page.repoAdmissionNote = null
                            page.problem = friendlyRpcError(why)
                            if (page in pages) buzzError()
                            redraw()
                        },
                    ) { res ->
                        if (destroyed || link.directory !== directory || seq != page.repoAdmissionSeq || !page.repoAdmissionBusy) return@checkRepoCloneTarget
                        page.repoAdmissionBusy = false
                        page.cloneCheckResult = res
                        if (res != null) {
                            val msg = when {
                                res.reason != null -> res.reason
                                res.suggestedFolderName != null -> "${res.status}: ${res.folderName} (try ${res.suggestedFolderName})"
                                else -> "${res.status}: ${res.folderName}"
                            }
                            if (res.status == "free") {
                                page.problem = null
                                page.repoAdmissionNote = msg
                                if (page in pages) cheer()
                            } else {
                                page.repoAdmissionNote = null
                                page.problem = msg
                                if (page in pages) buzzError()
                            }
                        } else {
                            page.repoAdmissionNote = null
                            page.problem = "Couldn't check clone target"
                            if (page in pages) buzzError()
                        }
                        redraw()
                    }
                }
            }
        }
    }

    override fun addExistingRepoAction(page: Page.HostHealthPage) {
        if (page.repoAdmissionBusy) return
        val initialDir = link.directory ?: run {
            page.repoAdmissionNote = null
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val initialHost = initialDir.host(null) ?: Host(null, "")
        if (MOBILE_PROJECT_ADMISSION_CAP !in initialHost.capabilities) {
            page.repoAdmissionNote = null
            page.problem = "Update Orca on this computer to add repositories"
            if (page in pages) buzzError()
            return redraw()
        }
        write(
            showPresets = false,
            initial = page.defaultCreateParent.orEmpty(),
            hintText = "Existing repo path",
        ) { rawPath ->
            if (destroyed || page !in pages) return@write
            val cleanPath = rawPath.trim()
            if (cleanPath.isEmpty() || page.repoAdmissionBusy) return@write
            val directory = link.directory ?: run {
                page.repoAdmissionNote = null
                page.problem = "Not connected to Orca"
                return@write redraw()
            }
            val primaryHost = directory.host(null) ?: Host(null, "")
            if (MOBILE_PROJECT_ADMISSION_CAP !in primaryHost.capabilities) {
                page.repoAdmissionNote = null
                page.problem = "Update Orca on this computer to add repositories"
                if (page in pages) buzzError()
                return@write redraw()
            }
            val seq = ++page.repoAdmissionSeq
            page.repoAdmissionBusy = true
            page.problem = null
            page.repoAdmissionNote = null
            redraw()
            directory.addExistingRepo(
                host = primaryHost.id.orEmpty(),
                path = cleanPath,
                onError = { why ->
                    if (destroyed || link.directory !== directory || seq != page.repoAdmissionSeq || !page.repoAdmissionBusy) return@addExistingRepo
                    page.repoAdmissionBusy = false
                    page.repoAdmissionNote = null
                    page.problem = friendlyRpcError(why)
                    if (page in pages) buzzError()
                    redraw()
                },
            ) { res ->
                if (destroyed || link.directory !== directory || seq != page.repoAdmissionSeq || !page.repoAdmissionBusy) return@addExistingRepo
                page.repoAdmissionBusy = false
                if (res != null && res.ok) {
                    page.problem = null
                    page.repoAdmissionNote = "Added ${res.displayName ?: res.path ?: cleanPath}"
                    if (page in pages) cheer()
                } else {
                    page.repoAdmissionNote = null
                    page.problem = res?.error ?: "Couldn't add repository"
                    if (page in pages) buzzError()
                }
                redraw()
            }
        }
    }

    override fun createNewRepoAction(page: Page.HostHealthPage) {
        if (page.repoAdmissionBusy) return
        val initialDir = link.directory ?: run {
            page.repoAdmissionNote = null
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val initialHost = initialDir.host(null) ?: Host(null, "")
        if (MOBILE_PROJECT_ADMISSION_CAP !in initialHost.capabilities) {
            page.repoAdmissionNote = null
            page.problem = "Update Orca on this computer to create repositories"
            if (page in pages) buzzError()
            return redraw()
        }
        write(
            showPresets = false,
            initial = page.defaultCreateParent.orEmpty(),
            hintText = "Parent folder",
        ) { rawParent ->
            if (destroyed || page !in pages) return@write
            val cleanParent = rawParent.trim()
            if (cleanParent.isEmpty() || page.repoAdmissionBusy) return@write
            main.post {
                if (destroyed || this.page !== page || !started || page.repoAdmissionBusy) return@post
                write(showPresets = false, hintText = "New repo name") { rawName ->
                    if (destroyed || page !in pages) return@write
                    val cleanName = rawName.trim()
                    if (cleanName.isEmpty() || page.repoAdmissionBusy) return@write
                    val directory = link.directory ?: run {
                        page.repoAdmissionNote = null
                        page.problem = "Not connected to Orca"
                        return@write redraw()
                    }
                    val primaryHost = directory.host(null) ?: Host(null, "")
                    if (MOBILE_PROJECT_ADMISSION_CAP !in primaryHost.capabilities) {
                        page.repoAdmissionNote = null
                        page.problem = "Update Orca on this computer to create repositories"
                        if (page in pages) buzzError()
                        return@write redraw()
                    }
                    val seq = ++page.repoAdmissionSeq
                    page.repoAdmissionBusy = true
                    page.problem = null
                    page.repoAdmissionNote = null
                    redraw()
                    directory.createNewRepo(
                        host = primaryHost.id.orEmpty(),
                        parentPath = cleanParent,
                        name = cleanName,
                        onError = { why ->
                            if (destroyed || link.directory !== directory || seq != page.repoAdmissionSeq || !page.repoAdmissionBusy) return@createNewRepo
                            page.repoAdmissionBusy = false
                            page.repoAdmissionNote = null
                            page.problem = friendlyRpcError(why)
                            if (page in pages) buzzError()
                            redraw()
                        },
                    ) { res ->
                        if (destroyed || link.directory !== directory || seq != page.repoAdmissionSeq || !page.repoAdmissionBusy) return@createNewRepo
                        page.repoAdmissionBusy = false
                        if (res != null && res.ok) {
                            page.problem = null
                            page.repoAdmissionNote = "Created ${res.displayName ?: res.path ?: cleanName}"
                            if (page in pages) cheer()
                        } else {
                            page.repoAdmissionNote = null
                            page.problem = res?.error ?: "Couldn't create repository"
                            if (page in pages) buzzError()
                        }
                        redraw()
                    }
                }
            }
        }
    }

    override fun updateSpeechDictationAction(
        page: Page.HostHealthPage,
        enabled: Boolean?,
        modelId: String?,
        dictationMode: String?,
    ) {
        if (page.updatingSpeechSetup) return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.speechSetupSeq
        page.updatingSpeechSetup = true
        page.problem = null
        redraw()
        directory.updateSpeechDictationSetup(
            enabled = enabled,
            modelId = modelId,
            dictationMode = dictationMode,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.speechSetupSeq || !page.updatingSpeechSetup) return@updateSpeechDictationSetup
                page.updatingSpeechSetup = false
                page.problem = friendlyRpcError(why)
                if (page in pages) buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.speechSetupSeq || !page.updatingSpeechSetup) return@updateSpeechDictationSetup
            page.updatingSpeechSetup = false
            page.speechModels = res
            if (page in pages) cheer()
            redraw()
        }
    }

    override fun editFileIfUnchangedAction(page: Page.FilePreviewPage) {
        if (page.savingEdit || page.loadingArtifact || page.loadingChunk) return
        val initialDir = link.directory ?: run {
            page.writeNotice = null
            page.problem = "Not connected to Orca"
            return redraw()
        }
        if (page.artifactGrantId != null) {
            page.writeNotice = null
            page.problem = "Artifacts are read-only"
            if (page in pages) buzzError()
            return redraw()
        }
        val initialHasCap = hasHostCap(initialDir, page.project.host, FILES_WRITE_IF_UNCHANGED_CAP)
        if (!initialHasCap) {
            page.writeNotice = null
            page.problem = "Update Orca on this computer to edit files"
            if (page in pages) buzzError()
            return redraw()
        }
        val initialIsBinary = page.preview?.isBinary == true
        if (initialIsBinary) {
            page.writeNotice = null
            page.problem = "Not UTF-8 text"
            if (page in pages) buzzError()
            return redraw()
        }
        val initialIsTruncated = page.rawRead?.truncated == true || page.preview?.truncated == true
        if (initialIsTruncated) {
            page.writeNotice = null
            page.problem = "File too large to edit on watch"
            if (page in pages) buzzError()
            return redraw()
        }
        val currentContent = page.rawRead?.content ?: page.preview?.text ?: run {
            page.writeNotice = null
            page.problem = "No text loaded to edit"
            if (page in pages) buzzError()
            return redraw()
        }
        val initialByteLength = editableByteLength(page.rawRead?.byteLength, page.stat?.size)
        if (!canEditFileInWatch(
                hasCap = initialHasCap,
                isBinary = initialIsBinary,
                truncated = initialIsTruncated,
                artifactGrantId = page.artifactGrantId,
                byteLength = initialByteLength,
                content = currentContent,
            )
        ) {
            page.writeNotice = null
            page.problem = "File too large to edit on watch"
            if (page in pages) buzzError()
            return redraw()
        }
        fun openEditor(initialText: String, hint: String) {
            lateinit var editor: Page.Write
            editor = Page.Write(
                onWords = { updatedContent ->
                    if (destroyed || page !in pages) return@Write
                    fun preserveDraft(message: String, buzz: Boolean = true) {
                        val writePage = this.page as? Page.Write
                        if (writePage === editor) {
                            writePage.rejectSubmit = true
                            writePage.submitted = false
                            writePage.errorNote = message
                            if (buzz) buzzError()
                            return
                        }
                        if (this.page === page && page in pages) {
                            page.writeNotice = null
                            page.problem = message
                            if (buzz) buzzError()
                            redraw()
                            main.post {
                                if (!destroyed && this.page === page && page in pages) {
                                    openEditor(updatedContent, message)
                                }
                            }
                        }
                    }
                    if (page.savingEdit || page.loadingArtifact || page.loadingChunk) {
                        return@Write preserveDraft("Busy — try saving again", buzz = false)
                    }
                    if (page.artifactGrantId != null) {
                        return@Write preserveDraft("Artifacts are read-only")
                    }
                    val directory = link.directory
                        ?: return@Write preserveDraft("Not connected to Orca", buzz = false)
                    val hasCap = hasHostCap(directory, page.project.host, FILES_WRITE_IF_UNCHANGED_CAP)
                    if (!hasCap) {
                        return@Write preserveDraft("Update Orca on this computer to edit files")
                    }
                    val isBinary = page.preview?.isBinary == true
                    if (isBinary) {
                        return@Write preserveDraft("Not UTF-8 text")
                    }
                    val isTruncated = page.rawRead?.truncated == true || page.preview?.truncated == true
                    if (isTruncated) {
                        return@Write preserveDraft("File too large to edit on watch")
                    }
                    val latestContent = page.rawRead?.content ?: page.preview?.text
                    if (latestContent != currentContent) {
                        return@Write preserveDraft("File changed — refresh and try again")
                    }
                    if (!canEditFileInWatch(
                            hasCap = hasCap,
                            isBinary = isBinary,
                            truncated = isTruncated,
                            artifactGrantId = page.artifactGrantId,
                            byteLength = editableByteLength(page.rawRead?.byteLength, page.stat?.size),
                            content = latestContent,
                        ) || updatedContent.toByteArray(Charsets.UTF_8).size > MAX_WATCH_EDIT_UTF8_BYTES
                    ) {
                        return@Write preserveDraft("File too large to edit on watch")
                    }
                    val expectedSignature = diskBaselineSignature(currentContent)
                    val seq = ++page.editSeq
                    page.savingEdit = true
                    page.problem = null
                    page.writeNotice = null
                    redraw()
                    directory.writeFileIfUnchanged(
                        host = page.project.host.id.orEmpty(),
                        worktree = page.project.id,
                        relativePath = page.relativePath,
                        content = updatedContent,
                        expectedSignature = expectedSignature,
                        onError = { why ->
                            if (destroyed || link.directory !== directory || seq != page.editSeq || !page.savingEdit) return@writeFileIfUnchanged
                            page.savingEdit = false
                            page.writeNotice = null
                            page.problem = friendlyRpcError(why)
                            if (page in pages) buzzError()
                            redraw()
                        },
                    ) { res ->
                        if (destroyed || link.directory !== directory || seq != page.editSeq || !page.savingEdit) return@writeFileIfUnchanged
                        page.savingEdit = false
                        if (res.ok) {
                            page.problem = null
                            if (res.unchanged) {
                                page.writeNotice = "No changes"
                            } else {
                                page.writeNotice = "Saved"
                                page.stat = null
                                page.loadSeq++
                                page.rawRead = WorkspaceFileReadResult(
                                    worktree = page.project.id,
                                    relativePath = page.relativePath,
                                    content = updatedContent,
                                    truncated = false,
                                    byteLength = updatedContent.toByteArray(Charsets.UTF_8).size,
                                )
                                page.preview = FilePreview(
                                    text = updatedContent,
                                    imageBase64 = null,
                                    isBinary = false,
                                    truncated = false,
                                )
                                page.extraChunkText = ""
                                page.chunkBytes = ByteArray(0)
                                page.chunkOffset = 0
                                page.chunkEof = true
                            }
                            if (page in pages) cheer()
                        } else {
                            val msg = when (res.diskConflict) {
                                "missing" -> "File missing"
                                "not-utf8" -> "Not UTF-8 text"
                                else -> "File changed on computer"
                            }
                            page.writeNotice = null
                            page.problem = msg
                            if (page in pages) buzzError()
                        }
                        redraw()
                    }
                },
                presets = emptyList(),
                initial = initialText,
                showPresets = false,
                trim = false,
                allowEmpty = true,
                hintText = hint,
                codeMode = true,
            )
            main.removeCallbacks(sendHeard)
            open(editor)
        }
        openEditor(currentContent, "Edit file contents")
    }

    override fun waitTerminalAction(page: Page.TerminalPage, condition: String) {
        if (page.waitingTerminal) return
        val cleanCondition = condition.trim()
        if (cleanCondition != "exit" && cleanCondition != "tui-idle") return
        val directory = link.directory ?: run {
            page.problem = "Not connected to Orca"
            return redraw()
        }
        val seq = ++page.waitSeq
        page.waitingTerminal = true
        page.waitCallId = null
        page.problem = null
        page.terminalNotice = null
        page.terminalNoticeIsError = false
        page.waitResult = null
        redraw()
        val callId = directory.waitForTerminal(
            host = page.coder.host.id.orEmpty(),
            terminal = page.handle,
            condition = cleanCondition,
            timeoutMs = 45_000L,
            expectedIncarnationId = page.incarnationId,
            onError = { why ->
                if (destroyed || link.directory !== directory || seq != page.waitSeq || !page.waitingTerminal || page !in pages) return@waitForTerminal
                page.waitingTerminal = false
                page.waitCallId = null
                page.terminalNotice = null
                page.terminalNoticeIsError = true
                page.problem = friendlyRpcError(why)
                buzzError()
                redraw()
            },
        ) { res ->
            if (destroyed || link.directory !== directory || seq != page.waitSeq || !page.waitingTerminal || page !in pages) return@waitForTerminal
            page.waitingTerminal = false
            page.waitCallId = null
            page.waitResult = res
            if (res != null) {
                when {
                    res.blockedReason != null -> {
                        page.terminalNotice = null
                        page.terminalNoticeIsError = true
                        page.problem = "Blocked: ${res.blockedReason}"
                        buzzError()
                    }
                    res.satisfied && (res.exitCode == null || res.exitCode == 0) -> {
                        page.problem = null
                        page.terminalNotice = if (res.exitCode != null) "Done (exit ${res.exitCode})" else "Ready (${res.status})"
                        page.terminalNoticeIsError = false
                        cheer()
                    }
                    res.satisfied && res.exitCode != null && res.exitCode != 0 -> {
                        page.problem = null
                        page.terminalNotice = "Done (exit ${res.exitCode})"
                        page.terminalNoticeIsError = true
                        buzzError()
                    }
                    else -> {
                        page.problem = null
                        page.terminalNotice = "Wait ${res.status}"
                        page.terminalNoticeIsError = true
                        if (res.status == "timeout") buzzError()
                    }
                }
            } else {
                page.terminalNotice = null
                page.terminalNoticeIsError = true
                page.problem = "Couldn't wait for terminal"
                buzzError()
            }
            redraw()
        }
        if (seq == page.waitSeq && page.waitingTerminal && page in pages) {
            page.waitCallId = callId.ifEmpty { null }
        } else if (callId.isNotEmpty() && (seq != page.waitSeq || page !in pages)) {
            directory.cancelCall(callId)
        }
    }

    override fun cancelWaitTerminalAction(page: Page.TerminalPage) {
        if (!page.waitingTerminal && page.waitCallId == null) return
        cancelTerminalWait(page)
        page.terminalNotice = "Wait cancelled"
        page.terminalNoticeIsError = false
        redraw()
    }

    companion object {
        /** Opens the app listening. */
        const val TALK = "talk"

        /** Opens the Coding agents page. */
        const val CODERS = "coders"
        private const val LOOK_MS = 60_000L
        private const val GROUP_POLL_MS = 4_000L
        private const val QUIET_MS = 24 * 3_600_000L
        private const val MAX_GIST = 90
        private const val MAX_TITLE = 60
        private const val MAX_PICTURES = 4
        private const val MAX_RASTER_BASE64_CHARS = 6_000_000
        private const val MAX_REPO_ICON_BASE64_CHARS = 128_000
        private const val MAX_ACCUMULATED_BYTES = 262_144
        private const val WATCH_TERMINAL_COLS = 40
        private const val WATCH_TERMINAL_ROWS = 14
        private val BOT_FOLLOW_UPS_VALUES = setOf("queue", "steer")
        private val PR_AUTO_REFRESH_VALUES = setOf("default", "reduced", "minimal", "off")
        private val TERMINAL_DISPLAY_MODES = setOf("auto", "desktop")
        private const val TAG = "OrcaWatch"
        private const val GOOGLE_SPEECH = "com.google.android.tts"
        private const val REQUEST_SPEECH = 1
        private const val REQUEST_MIC = 2
        private const val REQUEST_ALERTS = 3

        /** Long enough to read what was heard and stop it. */
        private const val SEND_MS = 3_000L
        private const val SLOW_MS = 5_000L
        private const val MAX_SPOKEN = 400
        private const val MAX_READ_ALOUD = 3000
        private val FULL_OID = Regex("^(?:[0-9a-fA-F]{40}|[0-9a-fA-F]{64})$")
    }
}

private val ALLOWED_VISUAL_IMAGE_MIMES = setOf(
    "image/png",
    "image/jpeg",
    "image/jpg",
    "image/webp",
    "image/gif",
    "image/bmp",
)

internal fun isAllowedVisualImageMime(mimeType: String?): Boolean {
    val clean = mimeType?.trim()?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    return clean.isNullOrEmpty() || clean in ALLOWED_VISUAL_IMAGE_MIMES
}

internal fun mergeDraftText(existing: String?, rescued: String): String =
    if (existing.isNullOrBlank()) rescued else "$existing\n$rescued"

internal fun shouldCancelSurvivingQueueEdit(
    editingQueueEditId: String?,
    savingQueueEdit: Boolean,
    poppedWrite: Boolean,
): Boolean = editingQueueEditId != null && !savingQueueEdit && poppedWrite
