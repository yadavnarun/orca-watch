package dev.orcawatch.orca

import dev.orcawatch.shouldRetryHomeOrScan
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.jvm.functions.Function0
import kotlin.jvm.functions.Function1
import kotlin.jvm.functions.Function2
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Runs against tools/fake-orca-host.ts, which uses Orca's own encryption, request checks and answer matching. */
class OrcaInteropTest {
    private val link = System.getenv("ORCA_FAKE_HOST_LINK").orEmpty()
    private val events = LinkedBlockingQueue<Any>()

    /** Stands in for the watch's main thread. */
    private val main = Executors.newSingleThreadExecutor()
    private val clients = ArrayList<OrcaClient>()

    @Before
    fun needsTheFakeHost() = assumeTrue(link.isNotEmpty())

    @After
    fun closeAll() {
        clients.forEach { it.close() }
        main.shutdown()
    }

    private fun next(): Any? = events.poll(10, TimeUnit.SECONDS)

    private fun nextNonLoaded(label: String): Any {
        while (true) {
            val ev = next() ?: throw AssertionError("Timed out waiting for $label")
            if (ev != "loaded") return ev
        }
    }

    private fun awaitEvent(expected: Any, failOnError: Boolean = true): Any =
        awaitEventMatching("event '$expected'", failOnError) { it == expected }

    private fun awaitEventMatching(label: String, failOnError: Boolean = true, match: (Any) -> Boolean): Any {
        while (true) {
            val ev = next() ?: error("timed out waiting for $label")
            if (match(ev)) return ev
            if (failOnError && ev is String && (ev.startsWith("error:") || ev.startsWith("err:"))) {
                error("failed waiting for $label: $ev")
            }
        }
    }

    private fun <T> onMain(work: () -> T): T = main.submit(work).get(10, TimeUnit.SECONDS)

    private fun connect(
        offer: PairingOffer = PairingOffer.parse(link),
        pass: RelayPass? = null,
        callTimeoutMs: Long = 30_000L,
    ): OrcaClient {
        val client = OrcaClient(
            offer,
            post = { if (!main.isShutdown) main.execute(it) },
            onFailure = { events.add("failed: $it") },
            pass = pass,
            callTimeoutMs = callTimeoutMs,
        )
        clients += client
        client.connect { events.add("connected") }
        return client
    }

    private fun directory(): BotDirectory {
        val client = connect()
        assertEquals("connected", next())
        lateinit var directory: BotDirectory
        directory = BotDirectory(client) { if (!directory.loading) events.add("loaded") }
        onMain { directory.refresh() }
        assertEquals("loaded", next())
        return directory
    }

    private fun BotDirectory.bot(name: String): BotState = onMain { bots.single { it.bot.name == name } }

    private fun BotDirectory.item(bot: Bot, uid: String): ItemDetail {
        onMain { loadItem(bot, uid, onError = { events.add("error: $it") }) { events.add(it) } }
        return next() as ItemDetail
    }

    private fun BotDirectory.answer(bot: Bot, uid: String, text: String, question: ItemQuestion?, requestId: String = BotDirectory.newRequestId()): Any? {
        onMain { comment(bot, uid, text, question, requestId, onError = { events.add("error: $it") }) { events.add("sent") } }
        return next()
    }

    @Test
    fun listsEveryBotOnEveryComputerWithWhatWaits() {
        val directory = directory()
        assertEquals(listOf("Watch", "Slow bot", "Busy bot", "Far bot"), onMain { directory.bots.map { it.bot.name } })
        assertEquals(listOf("sleepy-mac can't be reached now"), onMain { directory.problems })
        val busy = directory.bot("Busy bot")
        assertTrue("a snoozed item must not ask", busy.needsYou.none { it.uid == "i-snoozed" })
        assertEquals(listOf("question-chat"), busy.waitingChats.map { it.sessionId })
        assertEquals(listOf("Build Box"), busy.pairedAsks.map { it.serverName })
        assertEquals(listOf("Fix login"), busy.waitingWorkers)
        assertEquals("other-mac", directory.bot("Far bot").bot.host.name)
        onMain { directory.loadItems(busy.bot) }
        assertEquals("loaded", next())
        assertTrue(directory.bot("Busy bot").items!!.any { it.uid == "i-done" })
    }

    @Test
    fun answersItemQuestionsSoOrcaMatchesEachLine() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val one = directory.item(busy, "i-one").question!!
        assertEquals(listOf(false, true), one.asks.single().options.map { it.recommended })
        val today = one.answerText(mapOf(0 to Answer(listOf(one.asks[0].options[0]))))!!
        val request = BotDirectory.newRequestId()
        assertEquals("sent", directory.answer(busy, "i-one", today, one, request))
        assertEquals("a retry must not fail or post again", "sent", directory.answer(busy, "i-one", today, one, request))
        assertEquals(listOf(Line("You", "Today"), Line("Busy bot", """Orca read [["Today"]]""")), directory.item(busy, "i-one").comments.takeLast(2))
        assertEquals("error: The question changed", directory.answer(busy, "i-one", "Monday", one))

        val many = directory.item(busy, "i-many").question!!
        val (columns, rows) = many.asks
        val both = many.answerText(mapOf(0 to Answer(listOf(columns.options[0], columns.options[2])), 1 to Answer(listOf(rows.options[1]))))!!
        assertEquals("sent", directory.answer(busy, "i-many", both, many))
        assertEquals("""Orca read [["Name","Phone"],["No"]]""", directory.item(busy, "i-many").comments.last().text)
    }

    @Test
    fun answersABotOnAnotherComputerInWords() {
        val directory = directory()
        val far = directory.bot("Far bot").bot
        val question = directory.item(far, "i-plain").question!!
        assertEquals("Which vendor should I use?", question.context)
        assertEquals("sent", directory.answer(far, "i-plain", "Acme", question))
        assertNull(directory.item(far, "i-plain").question)
    }

    @Test
    fun saysWhenTheQuestionIsTooFarBackToShow() {
        val directory = directory()
        val detail = directory.item(directory.bot("Busy bot").bot, "i-old")
        assertTrue(detail.questionInOrca && detail.question == null)
    }

    private fun chat(bot: Bot, open: BotChat.() -> Unit): BotChat {
        val client = connect()
        assertEquals("connected", next())
        lateinit var chat: BotChat
        chat = BotChat(client, bot, onChange = { events.add(chat.problem ?: chat.prompt ?: chat.progress ?: "idle") })
        onMain { chat.open() }
        return chat
    }

    private inline fun <reified T> until(): T {
        while (true) (next() ?: error("nothing arrived")).let { if (it is T) return it }
    }

    @Test
    fun asksApprovesAndGetsTheReply() {
        for (allow in listOf(true, false)) {
            val chat = chat(Bot(Host(null, ""), "watch-bot", "Watch", paused = false, asksBeforeActing = true)) {
                lookHome(null)
                send("Say \"hi\" / é 😀\nplease ") // before the chat has loaded
            }
            val approval = until<Prompt.Approve>().approval
            onMain { chat.answer(approval, allow) }
            assertEquals(Progress.Done(if (allow) "Allowed: Say \"hi\" / é 😀\nplease" else "Denied"), until<Progress.Done>())
            assertEquals(true, onMain { chat.asksBeforeActing })
            onMain { chat.close() }
        }
    }

    @Test
    fun looksAtAHomeChatAndOnlyThenTalksInIt() {
        val state = directory().bot("Slow bot")
        val session = state.home!!.sessionId
        val chat = chat(state.bot) { lookHome(session) }
        while (onMain { !chat.loaded }) next() ?: error("never loaded")
        assertEquals(null, onMain { chat.progress })
        onMain { chat.send("Hello") }
        assertEquals(Progress.Done("Finished: Hello"), until<Progress.Done>())
        assertEquals(session, onMain { chat.sessionId })
    }

    @Test
    fun movesAndSnoozesItems() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        fun change(what: ((String) -> Unit, () -> Unit) -> Unit): Any? {
            onMain { what({ events.add("error: $it") }, { events.add("changed") }) }
            return next()
        }
        for (status in listOf("canceled", "working", "done")) {
            assertEquals("changed", change { onError, onDone -> directory.setStatus(busy, "i-move", status, onError, onDone) })
            assertEquals(status, directory.item(busy, "i-move").item.status)
        }
        val item = directory.item(busy, "i-snoozed").item
        assertEquals("changed", change { onError, onDone -> directory.snooze(busy, item, null, onError, onDone) })
        assertTrue(directory.item(busy, "i-snoozed").item.needsYou(System.currentTimeMillis()))
        val later = System.currentTimeMillis() + 3_600_000
        assertEquals("changed", change { onError, onDone -> directory.snooze(busy, item, later, onError, onDone) })
        assertEquals(later, directory.item(busy, "i-snoozed").item.snoozedUntil)
        assertEquals("error: Item changed — refresh and try again", change { onError, onDone -> directory.snooze(busy, item.copy(othersLast = "e1"), later, onError, onDone) })
    }

    @Test
    fun startsAChatOfItsOwnWithTheFirstMessage() {
        val chat = chat(Bot(Host(null, ""), "watch-bot", "Watch", paused = false, asksBeforeActing = true)) { startNew() }
        assertNull(onMain { chat.sessionId })
        onMain { chat.send("Something separate") }
        until<Prompt.Approve>()
        assertTrue(onMain { chat.sessionId } != directory().bot("Watch").home!!.sessionId)
    }

    @Test
    fun stopsABotAtWork() {
        val chat = chat(Bot(Host(null, ""), "watch-bot", "Watch", paused = false, asksBeforeActing = true)) {
            lookHome(null)
            send("A long job")
        }
        until<Prompt.Approve>()
        assertTrue(onMain { chat.canStop })
        onMain { chat.halt() }
        assertEquals(Progress.Failed("The agent stopped before replying"), until<Progress.Failed>())
        assertTrue(onMain { !chat.canStop && chat.prompt == null })
    }

    @Test
    fun timesOutHungRpcWithoutDroppingConnectionAndFailsCallsAfterClose() {
        val client = connect(callTimeoutMs = 200L)
        assertEquals("connected", next())
        onMain { client.call("standin.hang", onError = { events.add("err: $it") }) { events.add("ok") } }
        assertEquals("err: Orca took too long to answer", next())
        // Connection stays healthy for subsequent calls.
        onMain { client.call("bots.list", onError = { events.add("err: $it") }) { events.add("listed") } }
        assertEquals("listed", next())
        // Calls after close fail immediately instead of hanging.
        onMain { client.close() }
        onMain { client.call("bots.list", onError = { events.add("closed: $it") }) { events.add("ok") } }
        assertEquals("closed: Lost the connection to Orca", next())
    }

    @Test
    fun runsAndPausesAutomations() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        fun read(): Automation {
            onMain { directory.loadAutomations(busy) }
            assertEquals("loaded", next())
            return directory.bot("Busy bot").automations.single()
        }
        assertEquals("Morning report" to true, read().let { it.name to it.enabled })
        onMain { directory.loadAutomationRuns(busy, "auto", onError = { events.add("error: $it") }) { events.add(it) } }
        val beforeRuns = (next() as List<*>).filterIsInstance<AutomationRun>()
        assertEquals(listOf("Failed", "Completed"), beforeRuns.map { it.statusLabel })
        assertEquals("Upstream metrics API timed out", beforeRuns.first().error)
        assertEquals("question-chat", beforeRuns[1].chatSessionId)
        onMain { directory.runAutomation(busy, "auto", onError = { events.add("error: $it") }) { events.add("done") } }
        assertEquals("done", next())
        assertEquals("completed", read().lastStatus)
        onMain { directory.loadAutomationRuns(busy, "auto", onError = { events.add("error: $it") }) { events.add(it) } }
        val afterRuns = (next() as List<*>).filterIsInstance<AutomationRun>()
        assertEquals("manual", afterRuns.first().trigger)
        for (on in listOf(false, true)) {
            onMain { directory.enableAutomation(busy, "auto", on, onError = { events.add("error: $it") }) { events.add("done") } }
            assertEquals("done", next())
            assertEquals(on, read().enabled)
        }
    }

    @Test
    fun listsAgentsInProjectsButNotTheBotsOwn() {
        val directory = directory()
        onMain { directory.loadCoders() }
        assertEquals("loaded", next())
        val coders = onMain { directory.coders!! }
        assertEquals(listOf("question-chat" to "Pick the button colour", "term_1" to "In a terminal", "quiet-chat" to "Tidy the tests", "older-chat" to "Old work"), coders.map { it.sessionId to it.title })
        assertEquals(setOf("Checkout page"), coders.map { it.workspace }.toSet())
        val projects = onMain { directory.projects!! }
        assertEquals(listOf("w1" to "Checkout page"), projects.map { it.id to it.name })
        assertEquals("shop · main", projects.single().detail)
    }

    @Test
    fun startsACodingAgentInAProjectAndReplaysSafely() {
        val directory = directory()
        val project = onMain { directory.projects!!.single() }
        assertTrue(directory.canLaunchCoder(project.host))
        onMain { directory.loadAgents(project, onError = { events.add("error: $it") }) { events.add(it) } }
        // Default (claude) first, then chat-capable (codex), then terminal-only (aider); disabled (gemini) left out.
        assertEquals(listOf("claude", "codex", "aider"), next())

        val op = Mutations.newOperationId()
        onMain { directory.launchCoder(project, "claude", "Add dark mode", op, onError = { events.add("error: $it") }) { events.add(it) } }
        val first = next() as LaunchResult
        assertTrue(first.sessionId != null && first.promptSent && first.messageId != null)
        // Replaying with the same operation id hands back the same session instead of starting a second agent.
        onMain { directory.launchCoder(project, "claude", "Add dark mode", op, onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(first, next())

        // Follow the launched chat to its reply.
        val bot = Coder.asBot(project.host, first.sessionId!!, "claude")
        val chat = chat(bot) { resume(first.sessionId, first.messageId!!, fromEarlier = false) }
        assertEquals(Progress.Done("Started claude: Add dark mode"), until<Progress.Done>())
        onMain { chat.close() }

        // A terminal-only agent starts in a terminal in Orca and says why.
        onMain { directory.launchCoder(project, "aider", "Tidy tests", Mutations.newOperationId(), onError = { events.add("error: $it") }) { events.add(it) } }
        val terminal = next() as LaunchResult
        assertNull(terminal.sessionId)
        assertTrue(terminal.promptSent)
        assertTrue(terminal.terminalDetail!!.contains("terminal"))
    }

    @Test
    fun startsACodingAgentInANewWorktree() {
        val directory = directory()
        onMain { directory.loadRepos() }
        assertEquals("loaded", next())
        // Only Git repos appear (folder-only repos are skipped).
        val repo = onMain { directory.repos!!.single() }
        assertEquals("r-shop", repo.id)
        assertEquals("shop", repo.name)
        assertEquals("New workspace", repo.detail)
        assertTrue(repo.createInRepo)

        onMain { directory.loadAgents(repo, onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(listOf("claude", "codex", "aider"), next())

        val op = Mutations.newOperationId()
        onMain { directory.launchCoder(repo, "claude", "Build settings page", op, onError = { events.add("error: $it") }) { events.add(it) } }
        val launched = next() as LaunchResult
        assertTrue(launched.sessionId != null && launched.promptSent && launched.messageId != null)
        // Replaying with the same operation id must not create a second worktree.
        onMain { directory.launchCoder(repo, "claude", "Build settings page", op, onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(launched, next())
    }

    @Test
    fun approvesAndDeniesABotsWorkerPrompt() {
        val directory = directory()
        val busy = directory.bot("Busy bot")
        val home = busy.home!!.sessionId
        try {
            for (allow in listOf(true, false)) {
                events.clear()
                val chat = chat(busy.bot) { open(home) }
                val prompt = until<Prompt.WorkerApprove>()
                assertEquals("Fix login", prompt.approval.workerName)
                assertEquals("Run git push", prompt.approval.title)
                assertEquals("git push origin fix-login", prompt.approval.detail)
                onMain { chat.answerWorker(prompt.approval, allow) }
                while (onMain { chat.prompt } != null) next() ?: error("worker approval stayed open")
                onMain { chat.close() }
                events.clear()
                val reset = connect()
                assertEquals("connected", next())
                onMain { reset.call("standin.resetWorker") { events.add("reset") } }
                assertEquals("reset", next())
            }
        } finally {
            events.clear()
            val reset = connect()
            next()
            onMain { reset.call("standin.resetWorker") { events.add("reset") } }
            next()
        }
        // Direct worker approval via directory (used by watch notification actions).
        try {
            events.clear()
            onMain { directory.answerWorker(busy.bot, "d-fix", "wa-1", allow = true, onError = { events.add("error: $it") }) { events.add("direct") } }
            assertEquals("direct", next())
            assertTrue(onMain { directory.covers("${busy.bot.key}/chat/worker/$home/Fix login") })
        } finally {
            events.clear()
            val reset = connect()
            next()
            onMain { reset.call("standin.resetWorker") { events.add("reset") } }
            next()
        }
    }

    @Test
    fun pausesAndWakesABot() {
        val directory = directory()
        val watch = directory.bot("Watch").bot
        assertEquals(false, watch.paused)
        for (paused in listOf(true, false)) {
            events.clear()
            onMain { directory.setPaused(watch, paused, onError = { events.add("error: $it") }) { events.add("done") } }
            awaitEvent("done")
            assertEquals(paused, directory.bot("Watch").bot.paused)
        }
    }

    @Test
    fun resetsABotsHomeChat() {
        val directory = directory()
        val watch = directory.bot("Watch").bot
        events.clear()
        onMain { directory.resetHomeChat(watch, onError = { events.add("error: $it") }) { events.add("reset") } }
        awaitEvent("reset")
    }

    @Test
    fun changesChatModelAndEffort() {
        val busy = directory().bot("Busy bot").bot
        val chat = chat(busy) { open("question-chat") }
        while (onMain { !chat.loaded || chat.models.isEmpty() || chat.accountUsage == null || chat.workers.isEmpty() }) next() ?: error("options never loaded")
        assertEquals("Sonnet 4.6", onMain { chat.modelLabel })
        assertEquals("medium", onMain { chat.currentEffort })
        assertEquals(24, onMain { chat.contextPercent })
        assertEquals("5h 42% · 7d 18%", onMain { chat.accountUsage?.summary })
        assertEquals("Work · resets 4:00 PM", onMain { chat.accountUsage?.detail })
        val workers = onMain { chat.workers }
        assertEquals(listOf("Fix login tests", "Watch build"), workers.map { it.displayTitle })
        events.clear()
        onMain { chat.openWorker(workers[0], onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(PartyLocation.Chat("quiet-chat", "w1"), next())
        events.clear()
        onMain { chat.openWorker(workers[1], onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(PartyLocation.Terminal("term_1", remote = false), next())
        events.clear()
        onMain { chat.setOption("model", "claude-opus", onError = { events.add("error: $it") }) { events.add("model-set") } }
        awaitEvent("model-set")
        assertEquals("Opus 4.6", onMain { chat.modelLabel })
        events.clear()
        onMain { chat.setOption("effort", "high", onError = { events.add("error: $it") }) { events.add("effort-set") } }
        awaitEvent("effort-set")
        assertEquals("high", onMain { chat.currentEffort })
        events.clear()
        onMain { chat.runConversationCommand("compact", onError = { events.add("error: $it") }) { events.add("compacted") } }
        awaitEvent("compacted")

        // Queue two drafts while active on question-chat (working turn), reorder them, resume, and delete both.
        assertTrue(onMain { chat.working && chat.canQueue })
        events.clear()
        onMain { chat.send("Queue this follow-up") }
        while (onMain { chat.queuedMessages.isEmpty() }) next() ?: error("queued draft never arrived")
        val firstQueued = onMain { chat.queuedMessages.single() }
        assertEquals("Queue this follow-up", firstQueued.text)
        assertTrue(onMain { chat.messageId == null })
        events.clear()
        onMain { chat.send("Queue second follow-up") }
        while (onMain { chat.queuedMessages.size < 2 }) next() ?: error("second queued draft never arrived")
        val secondQueued = onMain { chat.queuedMessages[1] }
        assertTrue(onMain { chat.canReorderQueued })
        events.clear()
        onMain { chat.moveQueuedMessageBefore(secondQueued.messageId, firstQueued.messageId, onError = { events.add("error: $it") }) { events.add("movedBefore") } }
        awaitEvent("movedBefore")
        while (onMain { chat.queuedMessages.map { it.messageId } } != listOf(secondQueued.messageId, firstQueued.messageId)) next() ?: error("moveBefore order never arrived")
        events.clear()
        onMain { chat.moveQueuedMessageAfter(secondQueued.messageId, firstQueued.messageId, onError = { events.add("error: $it") }) { events.add("movedAfter") } }
        awaitEvent("movedAfter")
        while (onMain { chat.queuedMessages.map { it.messageId } } != listOf(firstQueued.messageId, secondQueued.messageId)) next() ?: error("moveAfter order never arrived")
        events.clear()
        onMain { chat.resumeQueuedMessages(onError = { events.add("error: $it") }) { events.add("resumed") } }
        awaitEvent("resumed")
        events.clear()
        onMain { chat.deleteQueuedMessage(firstQueued.messageId, onError = { events.add("error: $it") }) { events.add("deleted1") } }
        awaitEvent("deleted1")
        events.clear()
        onMain { chat.deleteQueuedMessage(secondQueued.messageId, onError = { events.add("error: $it") }) { events.add("deleted2") } }
        awaitEvent("deleted2")
        while (onMain { chat.queuedMessages.isNotEmpty() }) next() ?: error("queued draft never cleared")
        onMain { chat.close() }

        // Exercise Thread Goal & Rename against Orca's real schemas on quiet-chat.
        val goalChat = chat(busy) { open("quiet-chat") }
        while (onMain { !goalChat.loaded || !goalChat.optionsLoaded || goalChat.openThreadGoal == null }) next() ?: error("goal never loaded")
        assertEquals("Keep all checkout tests green", onMain { goalChat.openThreadGoal?.objective })
        assertTrue(onMain { goalChat.canChangeThreadGoal && goalChat.canRename })
        events.clear()
        onMain { goalChat.setThreadGoalStatus("paused", onError = { events.add("error: $it") }) { events.add("paused") } }
        awaitEvent("paused")
        assertEquals("paused", onMain { goalChat.openThreadGoal?.status })
        events.clear()
        onMain { goalChat.setThreadGoal("Finish checkout polish", onError = { events.add("error: $it") }) { events.add("goal-set") } }
        awaitEvent("goal-set")
        assertEquals("Finish checkout polish", onMain { goalChat.openThreadGoal?.objective })
        events.clear()
        onMain { goalChat.clearThreadGoal(onError = { events.add("error: $it") }) { events.add("goal-cleared") } }
        awaitEvent("goal-cleared")
        assertNull(onMain { goalChat.openThreadGoal })
        onMain { goalChat.close() }

        events.clear()
        val dir = directory()
        events.clear()
        onMain { dir.renameChat(busy.host, "quiet-chat", "Release prep", onError = { events.add("error: $it") }) { name, applied -> events.add("$applied:$name") } }
        assertEquals("true:Release prep", next())

        // Validate continueInterrupted RPC against Orca's real ContinueInterruptedParams schema.
        events.clear()
        val client = connect()
        assertEquals("connected", next())
        onMain {
            client.call(
                "agentSession.continueInterrupted",
                JSONObject().put("sessionId", "question-chat").put("turnItemId", "turn-cut-1"),
                onError = { events.add("error: $it") },
            ) { events.add(it.optString("outcome")) }
        }
        assertEquals("pending", next())
    }

    @Test
    fun readsWorkspaceGitStatusAndTriggersLookNow() {
        val directory = directory()
        val project = onMain { directory.projects!!.single() }
        events.clear()
        onMain { directory.loadGitStatus(project) { events.add(it ?: "none") } }
        val git = next() as GitSummary
        assertEquals(2, git.count)
        assertEquals(60, git.added)
        assertEquals(4, git.removed)
        assertEquals(1, git.ahead)
        assertEquals(2, git.behind)
        assertEquals("+60 −4 ↑1 ↓2", git.lineStats)
        assertEquals(listOf("Checkout.tsx" to "M", "Checkout.test.tsx" to "A"), git.files.map { it.name to it.tag })

        val watch = directory.bot("Watch").bot
        events.clear()
        onMain { directory.lookNow(watch, onError = { events.add("error: $it") }) { events.add("started") } }
        assertEquals("started", next())

        val slow = directory.bot("Slow bot").bot
        events.clear()
        onMain { directory.lookNow(slow, onError = { events.add("error: $it") }) { events.add("started") } }
        assertEquals("error: Look around is off in Orca", next())

        // Diff preview for a changed file in the workspace.
        val file = git.files.first()
        events.clear()
        onMain { directory.loadFileDiff(project, file, onError = { events.add("error: $it") }) { lines, note -> events.add(lines to note) } }
        val diff = next() as Pair<*, *>
        val diffLines = (diff.first as List<*>).filterIsInstance<DiffLine>()
        assertNull(diff.second)
        assertTrue(diffLines.any { it.kind == '-' && "Buy" in it.text })
        assertTrue(diffLines.any { it.kind == '+' && "Checkout" in it.text })
        assertTrue(diffLines.any { it.kind == '+' && "tax = 2" in it.text })

        // Active workers come alongside automations in bots.activity.
        val busy = directory.bot("Busy bot").bot
        events.clear()
        onMain { directory.loadAutomations(busy) }
        assertEquals("loaded", next())
        val worker = directory.bot("Busy bot").workers.single()
        assertEquals("Fix login", worker.title)
        assertEquals("question-chat", worker.sessionId)
        assertTrue(worker.working)

        // Recent commits on HEAD in the workspace, plus commit compare & commit file diff.
        events.clear()
        onMain { directory.loadCommits(project, onError = { events.add("error: $it") }) { events.add(it) } }
        val commits = (next() as List<*>).filterIsInstance<GitCommit>()
        assertEquals(listOf("a1b2c3d" to "Add tax calculation to checkout", "9f8e7d6" to "Initial checkout layout"), commits.map { it.shortId to it.subject })
        val headCommit = commits.first()
        assertEquals("a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2", headCommit.oid)
        assertEquals("Rounds subtotal to 2 decimals before applying regional tax.", headCommit.body)
        onMain { directory.loadCommitCompare(project, headCommit.oid!!, onError = { events.add("error: $it") }) { events.add(it) } }
        val compare = next() as CommitCompare
        assertEquals(listOf("M" to "Checkout.tsx", "A" to "tax.ts"), compare.files.map { it.tag to it.name })
        assertEquals("9f8e7d6c5b4a9f8e7d6c5b4a9f8e7d6c5b4a9f8e", compare.parentOid)
        onMain {
            directory.loadCommitDiff(
                project,
                compare.commitOid,
                compare.parentOid,
                compare.files[1].path,
                compare.files[1].oldPath,
                onError = { events.add("error: $it") },
            ) { lines, note -> events.add(lines to note) }
        }
        val (commitDiffLines, commitDiffNote) = next() as Pair<*, *>
        assertNull(commitDiffNote)
        assertTrue((commitDiffLines as List<*>).filterIsInstance<DiffLine>().any { it.kind == '+' && "calcTax" in it.text })

        assertTrue(project.pinned)
        assertEquals("ENG-142", project.issueTag)
        onMain { directory.loadLinearIssue("ENG-142", onError = { events.add("error: $it") }) { events.add(it) } }
        val linear = next() as LinearIssue
        assertEquals("Polish checkout flow for Q4 launch", linear.title)
        assertEquals("High", linear.priorityLabel)
        onMain { directory.loadLinearComments(linear, onError = { events.add("error: $it") }) { events.add(it) } }
        val linCommentsBefore = (next() as List<*>).filterIsInstance<LinearComment>()
        assertEquals(listOf("Alice"), linCommentsBefore.map { it.author })
        onMain { directory.commentOnLinearIssue(linear, "Checked on watch", onError = { events.add("error: $it") }) { events.add(it) } }
        assertTrue((next() as String).startsWith("lc-"))
        onMain { directory.loadLinearComments(linear, onError = { events.add("error: $it") }) { events.add(it) } }
        val linCommentsAfter = (next() as List<*>).filterIsInstance<LinearComment>()
        assertTrue(linCommentsAfter.any { it.body == "Checked on watch" })
        onMain { directory.loadLinearTeamStates(linear, onError = { events.add("error: $it") }) { events.add(it) } }
        val linStates = (next() as List<*>).filterIsInstance<LinearWorkflowState>()
        assertEquals(listOf("Todo", "In Progress", "In Review", "Done", "Canceled"), linStates.map { it.name })
        val inReview = linStates.first { it.name == "In Review" }
        onMain { directory.setLinearIssueState(linear, inReview, onError = { events.add("error: $it") }) { events.add("stateUpdated") } }
        assertEquals("stateUpdated", next())
        onMain { directory.loadLinearIssue("ENG-142", onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals("In Review", (next() as LinearIssue).stateName)
        onMain { directory.loadLinearIssues("assigned", onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(listOf("ENG-142"), (next() as List<*>).filterIsInstance<LinearIssue>().map { it.identifier })
        onMain { directory.loadLinearIssues("all", onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(listOf("ENG-142", "ENG-150"), (next() as List<*>).filterIsInstance<LinearIssue>().map { it.identifier })
        onMain { directory.searchLinearIssues("mobile", onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(listOf("ENG-150"), (next() as List<*>).filterIsInstance<LinearIssue>().map { it.identifier })
        onMain { directory.loadLinearTeams(onError = { events.add("error: $it") }) { events.add(it) } }
        val teams = (next() as List<*>).filterIsInstance<LinearTeam>()
        assertEquals(listOf("ENG", "OPS"), teams.map { it.key })
        onMain { directory.createLinearIssue(teams.first(), "Follow up on PR review", onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals("ENG-151", next())
        assertEquals(42, project.linkedPr?.number)
        onMain { directory.loadPrForBranch(project) { events.add(it) } }
        val pr = next() as PullRequest
        assertEquals(42, pr.number)
        assertEquals("main", pr.baseRef)
        assertEquals("Approved", pr.reviewLabel)
        assertEquals("1 failing", pr.checksLabel)
        onMain { directory.loadBranchCompare(project, pr.baseRef!!, onError = { events.add("error: $it") }) { events.add(it) } }
        val branchCmp = next() as BranchCompare
        assertEquals(2, branchCmp.commitsAhead)
        assertEquals(listOf("Checkout.tsx", "tax.ts"), branchCmp.files.map { it.name })
        onMain {
            directory.loadBranchDiff(
                project,
                branchCmp,
                branchCmp.files.first().path,
                branchCmp.files.first().oldPath,
                onError = { events.add("error: $it") },
            ) { lines, note -> events.add(lines to note) }
        }
        val (branchDiffLines, branchDiffNote) = next() as Pair<*, *>
        assertNull(branchDiffNote)
        assertTrue((branchDiffLines as List<*>).filterIsInstance<DiffLine>().any { it.kind == '+' && "calcTax" in it.text })

        // Browse workspace files and preview file content.
        onMain { directory.loadDir(project, "", onError = { events.add("error: $it") }) { entries, more -> events.add(entries to more) } }
        val (rootFiles, rootMore) = next() as Pair<*, *>
        assertEquals(listOf("src" to true, "package.json" to false, "README.md" to false), (rootFiles as List<*>).filterIsInstance<DirItem>().map { it.name to it.isDirectory })
        assertEquals(false, rootMore)
        onMain { directory.loadFilePreview(project, "src/tax.ts", onError = { events.add("error: $it") }) { events.add(it) } }
        val filePrev = next() as FilePreview
        assertTrue(!filePrev.isBinary && filePrev.text != null && "calcTax" in filePrev.text)
        onMain { directory.searchFiles(project, "tax", onError = { events.add("error: $it") }) { matches, truncated -> events.add(matches to truncated) } }
        val (foundFiles, foundTruncated) = next() as Pair<*, *>
        assertEquals(listOf("src/tax.ts"), (foundFiles as List<*>).filterIsInstance<FileMatch>().map { it.relativePath })
        assertEquals(false, foundTruncated)
        onMain { directory.searchCode(project, "calcTax", onError = { events.add("error: $it") }) { hits, trunc -> events.add(hits to trunc) } }
        val (codeHits, codeTrunc) = next() as Pair<*, *>
        assertEquals(listOf("src/tax.ts" to 1), (codeHits as List<*>).filterIsInstance<CodeMatch>().map { it.relativePath to it.line })
        assertEquals(false, codeTrunc)
        onMain { directory.abortConflictOperation(project, "merge", onError = { events.add("error: $it") }) { events.add("abortedMerge") } }
        assertEquals("abortedMerge", next())
        onMain { directory.abortConflictOperation(project, "rebase", onError = { events.add("error: $it") }) { events.add("abortedRebase") } }
        assertEquals("abortedRebase", next())

        onMain { directory.loadPrChecks(project, pr, onError = { events.add("error: $it") }) { events.add(it) } }
        val checks = (next() as List<*>).filterIsInstance<PrCheck>()
        assertEquals(listOf("unit-tests", "deploy-preview", "lint"), checks.map { it.name })
        assertEquals(listOf("Failed", "Running", "Passed"), checks.map { it.statusLabel })
        assertEquals(103L, checks[0].checkRunId)

        onMain { directory.loadPrCheckDetails(project, checks[0], onError = { events.add("error: $it") }) { events.add(it) } }
        val checkDetails = next() as PrCheckDetails
        assertEquals(listOf("Run vitest"), checkDetails.failingSteps)
        assertEquals(listOf("Checkout.test.tsx:28 — Expected 12.00, got 10.00"), checkDetails.annotations)
        assertTrue(checkDetails.logTail!!.contains("FAIL src/Checkout.test.tsx"))

        onMain { directory.rerunFailedPrChecks(project, pr, onError = { events.add("error: $it") }) { events.add("rerun:$it") } }
        assertEquals("rerun:1", next())

        try {
            onMain { directory.loadPrComments(project, pr, onError = { events.add("error: $it") }) { events.add(it) } }
            val comments = (next() as List<*>).filterIsInstance<PrComment>()
            assertEquals(listOf("alice · Checkout.tsx:18", "bob · Checkout.tsx:9 · Resolved"), comments.map { it.header })
            assertEquals("PRRT_701", comments[0].threadId)

            onMain { directory.setReviewThreadResolved(project, "PRRT_701", true, onError = { events.add("error: $it") }) { events.add("resolved") } }
            assertEquals("resolved", next())

            onMain {
                directory.replyToPrReviewThread(
                    project,
                    pr,
                    comments[0],
                    "Fixed, thanks!",
                    onError = { events.add("error: $it") },
                ) { events.add(it ?: "none") }
            }
            val threadReply = next() as PrComment
            assertEquals("you", threadReply.author)
            assertEquals("Fixed, thanks!", threadReply.body)
            assertEquals("Checkout.tsx:18", threadReply.location)
            assertEquals("PRRT_701", threadReply.threadId)

            onMain { directory.markPrDraft(project, pr, onError = { events.add("error: $it") }) { events.add("draft") } }
            assertEquals("draft", next())
            onMain { directory.loadPrForBranch(project) { events.add(it ?: "none") } }
            assertEquals("draft", (next() as PullRequest).state)

            onMain { directory.markPrReady(project, pr, onError = { events.add("error: $it") }) { events.add("ready") } }
            assertEquals("ready", next())

            onMain { directory.updatePrTitle(project, pr, "Fix checkout tax rounding", onError = { events.add("error: $it") }) { events.add("renamed") } }
            assertEquals("renamed", next())
            onMain { directory.loadPrForBranch(project) { events.add(it ?: "none") } }
            assertEquals("Fix checkout tax rounding", (next() as PullRequest).title)

            onMain { directory.loadAssignableUsers(project, onError = { events.add("error: $it") }) { events.add(it) } }
            val users = (next() as List<*>).filterIsInstance<GitHubUser>()
            assertEquals(listOf("narun", "alice", "bob"), users.map { it.login })
            onMain { directory.setPrReviewer(project, pr, "bob", requested = true, onError = { events.add("error: $it") }) { events.add("reqBob") } }
            assertEquals("reqBob", next())
            onMain { directory.setPrReviewer(project, pr, "alice", requested = false, onError = { events.add("error: $it") }) { events.add("rmAlice") } }
            assertEquals("rmAlice", next())
            onMain { directory.loadPrDetails(project, 42, onError = { events.add("error: $it") }) { events.add(it) } }
            assertEquals(listOf("bob"), (next() as PullRequest).requestedReviewers)

            onMain { directory.setPrState(project, pr, "closed", onError = { events.add("error: $it") }) { events.add("closed") } }
            assertEquals("closed", next())
            onMain { directory.loadPrForBranch(project) { events.add(it ?: "none") } }
            assertEquals("closed", (next() as PullRequest).state)

            onMain { directory.setPrState(project, pr, "open", onError = { events.add("error: $it") }) { events.add("reopened") } }
            assertEquals("reopened", next())
            onMain { directory.loadPrForBranch(project) { events.add(it ?: "none") } }
            assertEquals("open", (next() as PullRequest).state)

            onMain { directory.mergePr(project, pr, onError = { events.add("error: $it") }) { events.add("merged") } }
            assertEquals("merged", next())

            onMain { directory.setPrAutoMerge(project, pr, true, onError = { events.add("error: $it") }) { events.add("autoMergeOn") } }
            assertEquals("autoMergeOn", next())

            onMain { directory.gitPush(project, onError = { events.add("error: $it") }) { events.add("pushed") } }
            assertEquals("pushed", next())

            onMain { directory.gitPush(project, publish = true, onError = { events.add("error: $it") }) { events.add("published") } }
            assertEquals("published", next())

            onMain { directory.gitPull(project, onError = { events.add("error: $it") }) { events.add("pulled") } }
            assertEquals("pulled", next())

            onMain { directory.gitFetch(project, onError = { events.add("error: $it") }) { events.add("fetched") } }
            assertEquals("fetched", next())

            onMain { directory.gitFastForward(project, onError = { events.add("error: $it") }) { events.add("ff:$it") } }
            assertEquals("ff:false", next())

            onMain { directory.gitRebaseFromBase(project, "origin/main", onError = { events.add("error: $it") }) { events.add("rebased:$it") } }
            assertEquals("rebased:false", next())

            onMain { directory.completeGitMerge(project, onError = { events.add("error: $it") }) { events.add("mergeCompleted") } }
            assertEquals("mergeCompleted", next())

            // Terminal-backed coding agent is parsed and readable via terminal.read with ANSI stripped.
            val termCoder = onMain { directory.coders!!.single { it.isTerminal } }
            assertEquals("term_1", termCoder.terminalHandle)
            assertEquals("In a terminal", termCoder.title)
            onMain { directory.loadTerminalRead(termCoder.host, termCoder.terminalHandle!!, onError = { events.add("error: $it") }) { events.add(it) } }
            val termOut = next() as TerminalOutput
            assertTrue(termOut.isRunning)
            assertEquals(listOf("PASS src/Checkout.test.tsx", "Building bundle…", "Watching for file changes."), termOut.lines)

            // PR creation eligibility -> AI field draft -> hostedReview.create.
            val cleanGit = GitSummary(count = 0, added = 0, removed = 0, ahead = 1, behind = 0, files = emptyList(), hasUpstream = true)
            onMain { directory.loadPrCreationEligibility(project, cleanGit, onError = { events.add("error: $it") }) { events.add(it) } }
            val elig = next() as PrCreationEligibility
            assertEquals("github", elig.provider)
            assertTrue(elig.canCreate)
            assertEquals("main", elig.defaultBaseRef)

            onMain { directory.generatePrFields(project, "main", "github", "", "", false, onError = { events.add("error: $it") }) { events.add(it) } }
            val drafted = next() as GeneratedPrFields
            assertEquals("Add checkout tax calculation", drafted.title)
            assertTrue("regional tax" in drafted.body)

            onMain { directory.createPr(project, elig, drafted.title, drafted.body, draft = true, onError = { events.add("error: $it") }) { events.add("prCreated:$it") } }
            assertEquals("prCreated:46", next())

            onMain { directory.discardFile(project, "src/Checkout.tsx", onError = { events.add("error: $it") }) { events.add("discarded") } }
            assertEquals("discarded", next())

            onMain { directory.setFileStaged(project, "src/Checkout.tsx", true, onError = { events.add("error: $it") }) { events.add("staged") } }
            assertEquals("staged", next())

            onMain { directory.stageAllFiles(project, listOf("src/Checkout.test.tsx"), onError = { events.add("error: $it") }) { events.add("stagedAll") } }
            assertEquals("stagedAll", next())

            onMain { directory.generateCommitMessage(project, onError = { events.add("error: $it") }) { events.add("draft:$it") } }
            assertEquals("draft:Add checkout tax calculation and tests", next())

            onMain { directory.gitCommit(project, "Fix checkout tax", onError = { events.add("error: $it") }) { events.add("committed") } }
            assertEquals("committed", next())

            onMain { directory.setFileStaged(project, "src/Checkout.tsx", false, onError = { events.add("error: $it") }) { events.add("unstaged") } }
            assertEquals("unstaged", next())

            onMain { directory.unstageAllFiles(project, listOf("src/Checkout.tsx"), onError = { events.add("error: $it") }) { events.add("unstagedAll") } }
            assertEquals("unstagedAll", next())

            onMain { directory.loadBranches(project, onError = { events.add("error: $it") }) { events.add(it) } }
            val branches = next() as LocalBranches
            assertEquals(listOf("main", "fix-tax-rounding", "release-v2"), branches.branches)
            assertEquals(setOf("release-v2"), branches.busyElsewhere)

            onMain { directory.checkoutBranch(project, "fix-tax-rounding", onError = { events.add("error: $it") }) { events.add("checkedOut") } }
            awaitEvent("checkedOut")
            assertEquals("fix-tax-rounding", onMain { directory.projects!!.single().branch })

            onMain { directory.loadIssue(project, 18, onError = { events.add("error: $it") }) { events.add(it) } }
            val issue = next() as GitHubIssue
            assertEquals("Tax rounding off by 1 cent on discounts", issue.title)
            assertEquals(listOf("bug", "checkout"), issue.labels)
            assertEquals(listOf("narun"), issue.assignees)
            assertEquals(listOf("alice", "alice"), issue.comments.map { it.author })
            assertTrue(issue.description!!.contains("15% promo code"))

            onMain { directory.loadRepoIssues(project, onError = { events.add("error: $it") }) { events.add(it) } }
            val repoIssues = (next() as List<*>).filterIsInstance<GitHubIssue>()
            assertEquals(listOf(18, 21), repoIssues.map { it.number })
            assertEquals("Q4 checkout polish", project.note)

            onMain { directory.loadRepoIssues(project, query = "Apple", onError = { events.add("error: $it") }) { events.add(it) } }
            assertEquals(listOf(21), (next() as List<*>).filterIsInstance<GitHubIssue>().map { it.number })

            onMain { directory.loadRepoPrs(project, onError = { events.add("error: $it") }) { events.add(it) } }
            val repoPrs = (next() as List<*>).filterIsInstance<PullRequest>()
            assertEquals(listOf(42, 45), repoPrs.map { it.number })
            assertEquals("draft", repoPrs[1].state)
            assertEquals("alice", repoPrs[1].author)

            onMain { directory.loadRepoPrs(project, query = "shipping", onError = { events.add("error: $it") }) { events.add(it) } }
            assertEquals(listOf(45), (next() as List<*>).filterIsInstance<PullRequest>().map { it.number })

            onMain { directory.loadPrDetails(project, 45, onError = { events.add("error: $it") }) { events.add(it) } }
            val pr45 = next() as PullRequest
            assertEquals(45, pr45.number)
            assertEquals("Refactor shipping rate table", pr45.title)
            assertEquals("REVIEW_REQUIRED", pr45.reviewDecision)
            assertEquals("feat/shipping-table", pr45.branchName)

            onMain { directory.createRepoIssue(project, "Investigate flaky tax test", onError = { events.add("error: $it") }) { events.add("created:$it") } }
            assertEquals("created:22", next())

            onMain { directory.commentOnIssue(project, 18, "Fixed in PR #42", onError = { events.add("error: $it") }) { events.add(it ?: "none") } }
            val issuePosted = next() as PrComment
            assertEquals("Fixed in PR #42", issuePosted.body)
            onMain { directory.loadIssue(project, 18, onError = { events.add("error: $it") }) { events.add(it) } }
            assertEquals(listOf("alice", "alice", "you"), (next() as GitHubIssue).comments.map { it.author })

            onMain { directory.loadRepoLabels(project, onError = { events.add("error: $it") }) { events.add(it) } }
            assertEquals(listOf("bug", "checkout", "enhancement", "high-priority"), (next() as List<*>).filterIsInstance<String>())
            onMain { directory.setIssueLabel(project, 18, "high-priority", add = true, onError = { events.add("error: $it") }) { events.add("labelAdded") } }
            assertEquals("labelAdded", next())
            onMain { directory.setIssueLabel(project, 18, "bug", add = false, onError = { events.add("error: $it") }) { events.add("labelRemoved") } }
            assertEquals("labelRemoved", next())
            onMain { directory.setIssueAssignee(project, 18, "alice", add = true, onError = { events.add("error: $it") }) { events.add("assigneeAdded") } }
            assertEquals("assigneeAdded", next())
            onMain { directory.updateIssueTitle(project, 18, "Tax rounding off on discounted carts", onError = { events.add("error: $it") }) { events.add("issueRenamed") } }
            assertEquals("issueRenamed", next())
            onMain { directory.loadIssue(project, 18, onError = { events.add("error: $it") }) { events.add(it) } }
            val updatedIssue = next() as GitHubIssue
            assertEquals("Tax rounding off on discounted carts", updatedIssue.title)
            assertEquals(listOf("checkout", "high-priority"), updatedIssue.labels)
            assertEquals(listOf("narun", "alice"), updatedIssue.assignees)

            onMain { directory.setIssueState(project, 18, "closed", onError = { events.add("error: $it") }) { events.add("issueClosed") } }
            assertEquals("issueClosed", next())

            onMain { directory.setWorkspacePinned(project, false, onError = { events.add("error: $it") }) { events.add("unpinned") } }
            awaitEvent("unpinned")
            assertEquals(false, onMain { directory.projects!!.single().pinned })

            onMain { directory.setWorkspaceNote(project, "Ready for review", onError = { events.add("error: $it") }) { events.add("noteSaved") } }
            awaitEvent("noteSaved")
            assertEquals("Ready for review", onMain { directory.projects!!.single().note })

            onMain { directory.commentOnPr(project, pr, "Fixing rounding now", onError = { events.add("error: $it") }) { events.add(it) } }
            val posted = next() as PrComment
            assertEquals("Fixing rounding now", posted.body)

            onMain { directory.sleepWorkspace(project, onError = { events.add("error: $it") }) { events.add("slept") } }
            assertEquals("slept", next())

            onMain { directory.loadAtRiskLocalFiles(project) { events.add(it ?: "null") } }
            val riskEvent = nextNonLoaded("atRiskLocalFiles")
            val risk = riskEvent as AtRiskLocalFiles
            assertEquals(1, risk.count)
            assertEquals(listOf(".env.local"), risk.samplePaths)
            assertTrue(risk.complete)
            assertTrue(risk.hasRisk)
            assertEquals("1 local file at risk (.env.local)", risk.warningLabel)

            onMain { directory.archiveWorkspace(project, onError = { events.add("error: $it") }) { events.add("archived") } }
            awaitEvent("archived")
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetPrComments") { events.add("reset") } }
            awaitEvent("reset")
        }
    }

    @Test
    fun startsAndDismissesBotSuggestions() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        try {
            events.clear()
            onMain { directory.loadAutomations(busy) }
            assertEquals("loaded", next())
            val items = directory.bot("Busy bot").suggestions
            assertEquals(listOf("s-1", "s-2"), items.map { it.id })
            assertEquals("GitHub", items[0].sourceLabel)
            assertTrue(items[0].isNew)
            assertEquals(listOf("Follow up on deploy"), directory.bot("Busy bot").waits.map { it.name })

            onMain { directory.markUpNextSeen(busy) }
            assertEquals(listOf(false, false), directory.bot("Busy bot").suggestions.map { it.isNew })

            events.clear()
            onMain { directory.startSuggestion(busy, "s-1", onError = { events.add("error: $it") }) { events.add("ask:$it") } }
            val ask = (awaitEventMatching("ask:") { it is String && it.startsWith("ask:") } as String).removePrefix("ask:")
            assertTrue(ask.contains("PR #42"))
            assertEquals(listOf("s-2"), directory.bot("Busy bot").suggestions.map { it.id })

            events.clear()
            onMain { directory.dismissSuggestion(busy, "s-2", onError = { events.add("error: $it") }) { events.add("dismissed") } }
            awaitEvent("dismissed")
            assertTrue(directory.bot("Busy bot").suggestions.isEmpty())
        } finally {
            events.clear()
            val reset = connect()
            next()
            onMain { reset.call("standin.resetSuggestions") { events.add("reset") } }
            next()
        }
        val lastEvent = directory.item(busy, "i-move").item.lastEventId
        assertTrue(lastEvent != null && lastEvent.startsWith("e"))
        onMain { directory.markItemsOpened(busy, lastEvent) }
        onMain { directory.markChatSeen(busy, "question-chat") }
        onMain { directory.searchChats(busy, "Closed", onError = { events.add("error: $it") }) { found, more -> events.add(found to more) } }
        val (matchedChats, moreMatches) = next() as Pair<*, *>
        assertEquals(listOf("Closed one"), (matchedChats as List<*>).filterIsInstance<Chat>().map { it.title })
        assertEquals(0, moreMatches)
        onMain { directory.loadMemoryHistory(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val memBefore = (next() as List<*>).filterIsInstance<MemoryChange>()
        assertEquals(listOf("Prefer blue for primary buttons"), memBefore.map { it.summary })
        onMain { directory.rememberFact(busy, "Never deploy on Fridays", onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(false, next())
        onMain { directory.loadMemoryHistory(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val memAfterAdd = (next() as List<*>).filterIsInstance<MemoryChange>()
        assertEquals("Never deploy on Fridays", memAfterAdd.first().summary)
        onMain { directory.undoMemoryChange(busy, memAfterAdd.first().id, onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(true, next())
        onMain { directory.loadTidyUp(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val tidyBefore = next() as TidyUpStatus
        assertEquals("Nightly at 03:00", tidyBefore.scheduleLabel)
        assertEquals("1 learned · 1 merged", tidyBefore.lastSummary)
        onMain { directory.tidyUpNow(busy, onError = { events.add("error: $it") }) { events.add("tidied") } }
        assertEquals("tidied", next())
        onMain { directory.undoTidyUp(busy, tidyBefore.lastRowId!!, onError = { events.add("error: $it") }) { undone, updated -> events.add(undone to updated) } }
        val (tidyUndone, tidyAfter) = next() as Pair<*, *>
        assertEquals(true, tidyUndone)
        assertEquals(true, (tidyAfter as TidyUpStatus).lastUndone)
        onMain { directory.loadBotTools(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val tools = next() as BotToolsView
        assertEquals(listOf("github", "stripe"), tools.own.map { it.name })
        assertEquals(true, tools.hostMcpServers)
        onMain { directory.loadBotToolProblems(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val probs = next() as Map<*, *>
        assertEquals("Saved sign-in or key is missing", (probs["stripe"] as BotToolProblem).message)
        onMain { directory.setBotHostMcpServers(busy, false, onError = { events.add("error: $it") }) { events.add("mcpOff") } }
        assertEquals("mcpOff", next())
        onMain { directory.setBotHostMcpServers(busy, true, onError = { events.add("error: $it") }) { events.add("mcpOn") } }
        assertEquals("mcpOn", next())
        onMain { directory.loadGroups(busy.host, onError = { events.add("error: $it") }) { events.add(it) } }
        val groups = (next() as List<*>).filterIsInstance<BotGroup>()
        assertEquals(listOf("Launch squad"), groups.map { it.name })
        val squad = groups.single()
        assertEquals(listOf("Release checklist"), squad.threads.map { it.title })
        onMain { directory.readGroup(busy.host, squad.id, onError = { events.add("error: $it") }) { events.add(it) } }
        val trBefore = next() as GroupTranscript
        assertTrue(trBefore.lines.any { it.author == "Busy bot" && "PR #42" in it.text })
        onMain { directory.readGroup(busy.host, squad.id, "th-release", onError = { events.add("error: $it") }) { events.add(it) } }
        val trRelease = next() as GroupTranscript
        assertTrue(trRelease.lines.any { it.author == "Watch" && "Changelog updated" in it.text })
        onMain { directory.newGroupThread(busy.host, squad.id, onError = { events.add("error: $it") }) { updated, tid -> events.add(updated to tid) } }
        val newThreadPair = next() as Pair<*, *>
        val newTid = newThreadPair.second as String
        assertTrue(newTid.isNotEmpty())
        onMain { directory.sendGroup(busy.host, squad.id, squad.revision, "Ship it", newTid, onError = { events.add("error: $it") }) { events.add("groupSent") } }
        assertEquals("groupSent", next())
        onMain { directory.readGroup(busy.host, squad.id, newTid, onError = { events.add("error: $it") }) { events.add(it) } }
        val trAfter = next() as GroupTranscript
        assertTrue(trAfter.lines.any { it.author == "Watch" && "On it: Ship it" in it.text })
        onMain { directory.stopGroup(busy.host, squad.id, newTid, onError = { events.add("error: $it") }) { events.add("groupStopped") } }
        assertEquals("groupStopped", next())
        onMain { directory.renameGroupThread(busy.host, squad.id, newTid, "Q4 go-live", onError = { events.add("error: $it") }) { events.add(it ?: "null") } }
        val renamedGroup = next() as BotGroup
        assertEquals("Q4 go-live", renamedGroup.threads.find { it.id == newTid }?.title)
        val watchBot = directory.bot("Watch").bot
        onMain { directory.createGroup(busy.host, "Bug triage", listOf(watchBot.id, busy.id), onError = { events.add("error: $it") }) { events.add(it) } }
        val createdGroup = next() as BotGroup
        assertEquals("Bug triage", createdGroup.name)
        assertEquals(2, createdGroup.memberCount)
        onMain { directory.readGroup(busy.host, createdGroup.id, onError = { events.add("error: $it") }) { events.add(it) } }
        val createdTr = next() as GroupTranscript
        assertTrue(createdTr.lines.isEmpty())
        onMain { directory.setGroupReplyMode(busy.host, createdGroup.id, createdGroup.revision, mentionsOnly = true, onError = { events.add("error: $it") }) { events.add(it ?: "null") } }
        val updatedGroup = next() as BotGroup
        assertEquals("mentions", updatedGroup.replyMode)
        assertEquals(createdGroup.revision + 1, updatedGroup.revision)
        onMain { directory.deleteGroup(busy.host, createdGroup.id, onError = { events.add("error: $it") }) { events.add("groupDeleted") } }
        assertEquals("groupDeleted", next())
        onMain { directory.loadVaultSessions(onError = { events.add("error: $it") }) { events.add(it) } }
        val vaultSessions = (next() as List<*>).filterIsInstance<VaultSession>()
        assertEquals(listOf("Fix tax rounding in checkout", "Add deploy health check"), vaultSessions.map { it.title })
        assertEquals("coder-session-1", vaultSessions.first().structuredSessionId)
        onMain { directory.searchVaultSessions("tax", onError = { events.add("error: $it") }) { events.add(it) } }
        val vaultSearch = next() as VaultSearchResult
        assertNull(vaultSearch.unavailable)
        assertEquals(listOf("Fix tax rounding in checkout"), vaultSearch.sessions.map { it.title })
        assertTrue(vaultSearch.sessions.single().snippet?.contains("calcTax") == true)
        onMain { directory.loadWebhooks(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val hooks = (next() as List<*>).filterIsInstance<BotWebhook>()
        assertEquals(listOf("Stripe billing events", "GitHub deploy hook"), hooks.map { it.automationName })
        val stripeHook = hooks.first()
        onMain { directory.loadWebhookCalls(busy, stripeHook.hookId, onError = { events.add("error: $it") }) { events.add(it) } }
        val hookCalls = (next() as List<*>).filterIsInstance<WebhookCall>()
        assertEquals(listOf("Completed #14", "Failed #13", "2 refused"), hookCalls.map { it.headline })
        onMain { directory.setWebhookPaused(busy, stripeHook.hookId, true, onError = { events.add("error: $it") }) { events.add("hookPaused") } }
        assertEquals("hookPaused", next())
        onMain { directory.loadWebhooks(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val hooksAfterPause = (next() as List<*>).filterIsInstance<BotWebhook>()
        assertTrue(hooksAfterPause.first().isPaused)
        onMain { directory.setWebhookPaused(busy, stripeHook.hookId, false, onError = { events.add("error: $it") }) { events.add("hookResumed") } }
        assertEquals("hookResumed", next())
        onMain { directory.loadAccessRequests(busy.host, onError = { events.add("error: $it") }) { events.add(it) } }
        val accessReqs = (next() as List<*>).filterIsInstance<AccessRequest>()
        assertEquals(listOf("Maya Patel", "Sam Chen"), accessReqs.map { it.requesterName })
        onMain { directory.decideAccessRequest(busy.host, "ar-sam", allow = false, onError = { events.add("error: $it") }) { events.add("declined") } }
        assertEquals("declined", next())
        onMain { directory.decideAccessRequest(busy.host, "ar-maya", allow = true, onError = { events.add("error: $it") }) { events.add("granted") } }
        assertEquals("granted", next())
        onMain { directory.decideAccessRequest(busy.host, "ar-maya", allow = true, onError = { events.add("err:$it") }) { events.add("unexpected") } }
        assertEquals("err:Request already answered or expired", next())
        onMain { directory.loadAccessRequests(busy.host, onError = { events.add("error: $it") }) { events.add(it) } }
        assertTrue((next() as List<*>).isEmpty())
        try {
            onMain { directory.loadPairedServerAsks(busy.host, onError = { events.add("error: $it") }) { events.add(it) } }
            val pairedAsks = (nextNonLoaded("loadPairedServerAsks") as List<*>).filterIsInstance<PairedServerAsk>()
            assertEquals(listOf("Build Box"), pairedAsks.map { it.serverName })
            assertTrue(pairedAsks.single().isServerAccess)
            assertEquals(2, pairedAsks.single().waitingCount)
            onMain { directory.decidePairedServerAsk(busy.host, "mail-srv-1", "once", onError = { events.add("error: $it") }) { events.add("decided") } }
            assertEquals("decided", nextNonLoaded("decidePairedServerAsk"))
            onMain { directory.decidePairedServerAsk(busy.host, "mail-srv-1", "once", onError = { events.add("err:$it") }) { events.add("unexpected") } }
            assertEquals("err:Ask was already answered", nextNonLoaded("decidePairedServerAsk duplicate"))
            onMain { directory.loadPairedServerAsks(busy.host, onError = { events.add("error: $it") }) { events.add(it) } }
            assertTrue((nextNonLoaded("loadPairedServerAsks after decide") as List<*>).isEmpty())
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetPairedAsks") { events.add("reset") } }
            awaitEvent("reset")
        }
        onMain { directory.loadJiraIssues("assigned", onError = { events.add("error: $it") }) { events.add(it) } }
        val jiraAssigned = (next() as List<*>).filterIsInstance<JiraIssue>()
        assertEquals(listOf("OPS-204"), jiraAssigned.map { it.key })
        onMain { directory.loadJiraIssues("all", onError = { events.add("error: $it") }) { events.add(it) } }
        val jiraAll = (next() as List<*>).filterIsInstance<JiraIssue>()
        assertEquals(listOf("OPS-204", "OPS-209"), jiraAll.map { it.key })
        onMain { directory.searchJiraIssues("checkout", onError = { events.add("error: $it") }) { events.add(it) } }
        val jiraHits = (next() as List<*>).filterIsInstance<JiraIssue>()
        assertEquals(listOf("OPS-204"), jiraHits.map { it.key })
        onMain { directory.loadJiraIssue("OPS-204", onError = { events.add("error: $it") }) { events.add(it ?: "null") } }
        val jiraDetail = next() as JiraIssue
        assertEquals("Sprint 42", jiraDetail.sprint)
        onMain { directory.loadJiraIssueComments("OPS-204", onError = { events.add("error: $it") }) { events.add(it) } }
        val jiraComments = (next() as List<*>).filterIsInstance<JiraComment>()
        assertEquals(listOf("Priya"), jiraComments.map { it.author })
        assertTrue(directory.bot("Busy bot").inProgress.any { it.title == "#releases: Q4 rollout check" && it.detail == "Slack" })
        assertTrue(directory.bot("Busy bot").completed.any { it.title == "Morning summary" && it.detail == "Completed" })
        assertTrue(directory.bot("Busy bot").completed.any { it.title == "Nightly sync" && it.detail == "Failed to start" })
        assertEquals(listOf("wait-1"), directory.bot("Busy bot").waits.map { it.id })
        onMain { directory.deleteAutomation(busy, "wait-1", onError = { events.add("error: $it") }) { events.add("waitDeleted") } }
        awaitEvent("waitDeleted")
        assertTrue(directory.bot("Busy bot").waits.isEmpty())
        onMain { directory.setLookAround(busy, on = true, every = "every-2h", weekdaysOnly = false, focus = "Failing CI", onError = { events.add("error: $it") }) { events.add(it) } }
        val updatedLookBot = awaitEventMatching("Bot") { it is Bot } as Bot
        assertEquals("every-2h", updatedLookBot.lookAround.every)
        assertEquals(false, updatedLookBot.lookAround.weekdaysOnly)
        assertEquals("Failing CI", updatedLookBot.lookAround.focus)
        assertEquals("Every 2 hours · Every day", directory.bot("Busy bot").bot.lookAround.summary)
        onMain { directory.loadMemoryFacts(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val memFacts = (next() as List<*>).filterIsInstance<MemoryFact>()
        assertTrue(memFacts.any { it.text == "Deploy freeze on Friday afternoons" && it.source == "Slack" })
        onMain { directory.forgetMemoryFact(busy, "Deploy freeze on Friday afternoons", onError = { events.add("error: $it") }) { events.add("forgotten") } }
        assertEquals("forgotten", next())
        onMain { directory.loadMemoryFacts(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val memFactsAfter = (next() as List<*>).filterIsInstance<MemoryFact>()
        assertTrue(memFactsAfter.none { it.text == "Deploy freeze on Friday afternoons" })
        onMain { directory.rememberFact(busy, "Run tests and lint before PR.", replacing = "Always run unit tests before opening a PR.", onError = { events.add("error: $it") }) { events.add("reworded:$it") } }
        assertEquals("reworded:false", next())
        onMain { directory.loadMemoryFacts(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        val memFactsReworded = (next() as List<*>).filterIsInstance<MemoryFact>()
        assertTrue(memFactsReworded.any { it.text == "Run tests and lint before PR." })
        onMain { directory.loadBotNote(busy, "SOUL.md", onError = { events.add("error: $it") }) { events.add(it ?: "null") } }
        assertTrue((next() as String).contains("triage PRs"))
        onMain { directory.loadMemoryTopics(busy, onError = { events.add("error: $it") }) { events.add(it) } }
        assertEquals(listOf("release-process.md"), next())
        onMain { directory.loadBotNote(busy, "memory/release-process.md", onError = { events.add("error: $it") }) { events.add(it ?: "null") } }
        assertTrue((next() as String).contains("Tag vNext"))
        onMain { directory.setAsksBeforeActing(busy, true, onError = { events.add("error: $it") }) { events.add("askMode") } }
        awaitEvent("askMode")
        assertTrue(directory.bot("Busy bot").bot.asksBeforeActing)
        onMain { directory.setAsksBeforeActing(busy, false, onError = { events.add("error: $it") }) { events.add("fullMode") } }
        awaitEvent("fullMode")
        assertTrue(!directory.bot("Busy bot").bot.asksBeforeActing)
    }

    @Test
    fun asksOnlyForAgentsThatChanged() {
        val client = connect()
        assertEquals("connected", next())
        val kept = HashMap<String?, CoderList>()
        fun read(): BotDirectory {
            lateinit var directory: BotDirectory
            directory = BotDirectory(client, coderLists = kept) { if (!directory.loading) events.add("loaded") }
            onMain { directory.refresh() }
            assertEquals("loaded", next())
            return directory
        }
        val first = read()
        assertEquals(listOf("question-chat"), onMain { first.waitingCoders.map { it.sessionId } })
        assertTrue(onMain { first.covers("null/agent:question-chat/0") && first.covers("null/busy-bot/i-one/e2") && first.covers("null/busy-bot/chat/side/1") && first.covers("null/busy-bot/paired-ask/mail-srv-1") })
        assertTrue("what was not read proves nothing", onMain { !first.covers("runtime:asleep/some-bot/i-one/e2") && !first.covers("runtime:asleep/some-bot/paired-ask/mail-srv-1") })
        fun sent(rename: String? = null): Any? {
            onMain { client.call("standin.agents", rename?.let { JSONObject().put("rename", it) }) { events.add(it.getString("sent")) } }
            return next()
        }
        val second = read()
        assertEquals("unchanged", sent(rename = "Renamed"))
        assertEquals(onMain { first.coders }, onMain { second.coders })
        val third = read()
        assertEquals("object,number", sent(rename = ""))
        assertEquals(listOf("Renamed", "In a terminal", "Tidy the tests", "Old work"), onMain { third.coders!!.map { it.title } })
    }

    @Test
    fun hearsOnceWhenSomethingBeginsOrStopsWaiting() {
        val client = connect()
        assertEquals("connected", next())
        val news = onMain { News(client, { events.add("news") }).also(News::start) }
        // Twice, which also leaves everything as it was for the other tests.
        repeat(2) {
            onMain { client.call("standin.settle") { events.add("settled") } }
            assertEquals(setOf("news", "settled"), setOf(next(), next()))
            assertNull("only what changed the count is news", events.poll(300, TimeUnit.MILLISECONDS))
        }
        onMain { news.stop() }
        // Stopping again is a safe no-op; verify unsubscribe RPCs succeeded against Orca schemas.
        onMain { news.stop() }
    }

    @Test
    fun fetchesAPictureOfAQuestion() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val picture = directory.item(busy, "i-seen").question!!.pictures.single()
        assertEquals("plan.png", picture.name)
        onMain { directory.loadPicture(busy, picture, onError = { events.add("error: $it") }) { events.add(it.take(4)) } }
        assertEquals(listOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), next())
        onMain { directory.loadPicture(busy, Picture("/huge.png", "huge"), onError = { events.add(it) }) { events.add("a picture") } }
        assertEquals("File is too large for the watch", next().toString())
    }

    @Test
    fun saysWhatABotIsDoing() {
        val chat = chat(Bot(Host(null, ""), "slow-bot", "Slow bot", paused = false, asksBeforeActing = true)) {
            lookHome(null)
            send("Look at the page")
        }
        while (onMain { chat.doing } == null) next() ?: error("never said")
        assertEquals("Reading Checkout.tsx", onMain { chat.doing })
        until<Progress.Done>()
        assertNull(onMain { chat.doing })
    }

    @Test
    fun offersQuickAnswersOnlyToOnePlainQuestion() {
        val items = directory().bot("Busy bot").needsYou.associateBy { it.uid }
        items["i-one"]?.let { assertEquals(true to listOf("Today", "Monday"), it.simple to it.choices) }
        items["i-many"]?.let { assertEquals(false to emptyList<String>(), it.simple to it.choices) }
    }

    @Test
    fun readsHowABotIsDressedInOrca() {
        val bot = directory().bot("Busy bot").bot
        assertEquals("#f4c4cf" to "hard-hat", bot.colour to bot.outfit)
        assertEquals(bot, Bot.parse(JSONObject(bot.toJson().toString()), bot.host))
    }

    @Test
    fun picksUpAReplyOverANewConnection() {
        val slow = Bot(Host(null, ""), "slow-bot", "Slow bot", paused = false, asksBeforeActing = true)
        val chat = chat(slow) {
            lookHome(null)
            send("Count to ten")
        }
        while (onMain { chat.progress } != Progress.Working || onMain { !chat.loaded }) next() ?: error("never started")
        val (session, message) = onMain { chat.sessionId!! to chat.messageId!! }
        clients.last().close() // the watch lost its Wi-Fi
        Thread.sleep(1700)
        events.clear()
        chat(slow) { resume(session, message) }
        assertEquals(Progress.Done("Finished: Count to ten"), until<Progress.Done>())
    }

    @Test
    fun answersAQuestionInAChat() {
        val chat = chat(Bot(Host(null, ""), "busy-bot", "Busy bot", paused = false, asksBeforeActing = false)) { open("question-chat") }
        val question = until<Prompt.Question>()
        onMain { chat.answer(question, mapOf(0 to Answer(listOf(question.asks[0].options[1])), 1 to Answer(words = "Zoë"))) }
        while (onMain { chat.prompt } != null) next() ?: error("the question stayed open")
        assertEquals("""[{"questionId":"colour","optionIds":["b"]},{"questionId":"name","optionIds":[],"other":"Zoë"}]""", onMain { chat.lines.last().text })
        assertEquals(false, onMain { chat.asksBeforeActing })
    }

    @Test
    fun reachesOrcaThroughTheRelayWithAPassGotAtHome() {
        var memory = RelayMemory()
        fun setup(client: OrcaClient) = RelaySetup(client, memory, plain = true) { memory = RelayMemory.parse(it.toJson().toString(), plain = true) }
        // Twice: the second pass replaces the first, also when the watch had forgotten it.
        repeat(2) {
            val home = connect()
            assertEquals("connected", next())
            onMain { setup(home).turnOn(onError = { events.add("error: $it") }) { events.add("on") } }
            assertEquals("on", next())
            memory = RelayMemory(memory.pass, lastHash = "x".repeat(43))
        }
        // One relay passes the greeting on by itself, the other does not.
        repeat(2) {
            val before = memory.pass!!.expiresAt
            val away = connect(pass = memory.pass)
            assertEquals("connected", next())
            onMain { away.call("status.get") { events.add(it.has("capabilities")) } }
            assertEquals(true, next())
            onMain { setup(away).renew(direct = false, now = 0) { events.add("renewed") } }
            assertEquals("renewed", next())
            assertTrue(memory.pass!!.expiresAt >= before)
        }
        val pass = memory.pass!!
        connect(pass = RelayPass(pass.route, "wrong", pass.expiresAt))
        assertEquals("failed: The watch's away access has ended. Open the app at home to renew it.", next())
        // A director that can't be reached leaves the last known server; the key check holds there too.
        val offline = pass.route.copy(directorUrl = "http://127.0.0.1:1")
        connect(pass = pass.with(route = offline))
        assertEquals("connected", next())
        val offer = PairingOffer.parse(link)
        connect(PairingOffer(offer.endpoint, offer.deviceToken, ByteArray(32) { 9 }), pass)
        assertEquals("failed: This is not the Orca the watch was paired with", next())
    }

    @Test
    fun refusesAnotherComputersKeyAndABadToken() {
        val offer = PairingOffer.parse(link)
        connect(PairingOffer(offer.endpoint, offer.deviceToken, ByteArray(32) { 9 }))
        assertEquals("failed: This is not the Orca the watch was paired with", next())
        connect(PairingOffer(offer.endpoint, "wrong", offer.hostPublicKey))
        assertEquals("failed: Orca no longer accepts this watch. Pair it again.", next())
    }

    @Test
    fun resumesRestartOffersCancelsDraftsAndReadsTaskFolders() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val project = onMain { directory.projects!!.single() }
        try {
            events.clear()
            onMain { directory.loadRestartResumable { events.add("restartsLoaded") } }
            awaitEvent("restartsLoaded")
            val waiting = onMain { directory.restartResumable }
            assertEquals(listOf("restart-chat-1", "dispatch-term-r1"), waiting.map { it.sessionId })
            assertEquals(listOf(false, true), waiting.map { it.isTerminal })
            assertEquals(busy.host.id, waiting.first().host.id)

            onMain {
                directory.continueRestartOffers(busy.host, listOf("restart-chat-1"), onError = { events.add("err:$it") }) {
                    events.add(it)
                }
            }
            var ev = awaitEventMatching("RestartResumeResult") { it is RestartResumeResult } as RestartResumeResult
            assertEquals(1, ev.resumedCount)
            assertEquals(1, ev.continuedCount)
            assertEquals(listOf("dispatch-term-r1"), onMain { directory.restartResumable.map { it.sessionId } })

            onMain {
                directory.dismissRestartOffers(busy.host, null, onError = { events.add("err:$it") }) {
                    events.add(it)
                }
            }
            ev = awaitEventMatching("RestartResumeResult") { it is RestartResumeResult } as RestartResumeResult
            assertEquals(1, ev.dismissed)
            assertTrue(onMain { directory.restartResumable.isEmpty() })

            // Verify cancel RPCs validate cleanly against Orca's real schemas.
            val cancelClient = clients.last()
            onMain { cancelClient.call("git.cancelGenerateCommitMessage", JSONObject().put("worktree", "id:${project.id}"), busy.host.id) { events.add("cc:${it.optBoolean("cancelled")}") } }
            assertEquals("cc:true", next())
            onMain { cancelClient.call("git.cancelGeneratePullRequestFields", JSONObject().put("worktree", "id:${project.id}"), busy.host.id) { events.add("cp:${it.optBoolean("cancelled")}") } }
            assertEquals("cp:true", next())

            // Verify BotDirectory helpers return call IDs and cancel helpers do not throw.
            val commitCallId = onMain { directory.generateCommitMessage(project, onError = {}) {} }
            assertTrue(commitCallId != null)
            onMain {
                directory.forgetCall(commitCallId)
                directory.cancelGenerateCommitMessage(project)
                directory.cancelGeneratePullRequestFields(project)
            }

            // Non-folder projects return null without hitting git.taskFolderStatus.
            onMain { directory.loadTaskFolderStatus(project) { events.add(it ?: "null") } }
            assertEquals("null", next())

            // Multi-repo task folder status and member diff.
            val folderProject = project.copy(id = "folder:tf1", name = "Checkout task")
            onMain { directory.loadTaskFolderStatus(folderProject) { events.add(it ?: "null") } }
            val tf = next() as TaskFolderStatus
            assertEquals(1, tf.totalChangedFiles)
            assertEquals(listOf("api", "web"), tf.repositories.map { it.displayName })
            val api = tf.repositories.first()
            assertEquals("src/routes.ts", api.changes.single().path)
            assertTrue(api.changes.single().staged)

            onMain {
                directory.loadTaskFolderMemberDiff(
                    folderProject,
                    api.rootPath,
                    api.changes.single().path,
                    onError = { events.add("err:$it") },
                ) { lines, note -> events.add(lines to note) }
            }
            val (diffLines, diffNote) = next() as Pair<*, *>
            val lines = (diffLines as List<*>).filterIsInstance<DiffLine>()
            assertNull(diffNote)
            assertTrue(lines.any { it.kind == '-' && it.text.contains("5000") })
            assertTrue(lines.any { it.kind == '+' && it.text.contains("15000") })

            // Round 71 read-only host health, updater, and paired servers RPCs.
            onMain { directory.loadHostMemory(includeAgents = true, onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val memWithAgents = next() as HostMemorySnapshot
            assertEquals(62.5, memWithAgents.memoryUsagePercent, 0.01)
            assertTrue(memWithAgents.agentMemoryBytes != null && memWithAgents.agentMemoryBytes!! > 0L)
            assertEquals(listOf("checkout-app", "watch-client"), memWithAgents.topWorktrees.map { it.first })

            onMain { directory.loadHostMemory(includeAgents = false, onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val memNoAgents = next() as HostMemorySnapshot
            assertNull(memNoAgents.agentMemoryBytes)

            onMain { directory.loadStatsSummary(onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val stats = next() as HostStatsSummary
            assertEquals(42, stats.totalAgentsSpawned)
            assertEquals(11, stats.totalPRsCreated)

            onMain { directory.loadUpdaterStatus(busy.host, onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val upd = next() as HostUpdateStatus
            assertEquals("0.9.4", upd.appVersion)
            assertEquals("downloaded", upd.state)
            assertEquals("0.9.5", upd.version)
            assertTrue(upd.isDownloaded)
            assertTrue(upd.automatic)
            assertEquals("Automatic", upd.supportLabel)

            onMain { directory.loadUpdaterRestartImpact(busy.host, onError = { events.add("err:$it") }) { events.add(it) } }
            val impact = next() as UpdateRestartImpact
            assertEquals(1, impact.chatCount)
            assertEquals(1, impact.terminalCount)
            assertEquals(listOf("Checkout tests"), impact.chatTitles)

            onMain { directory.loadPairedServers(busy.host, onError = { events.add("err:$it") }) { events.add(it) } }
            val servers = (next() as List<*>).filterIsInstance<PairedServerSummary>()
            assertEquals(listOf("Build Box", "Staging Mac"), servers.map { it.serverName })
            assertEquals(listOf("Allowed", "Ask first"), servers.map { it.accessLabel })

            // Round 72: accounts.list, notifications.getMissedSince, hostedReview.forBranch (GitLab MR & GitHub PR).
            onMain { directory.loadAccountsList(onError = { events.add("err:$it") }) { events.add(it) } }
            val accounts = next() as AccountsOverview
            assertEquals("Work Claude", accounts.activeClaude)
            assertEquals("Main Codex", accounts.activeCodex)
            assertTrue(accounts.accounts.any { it.provider == "claude" && it.quotaSummary != null })

            val missedClient = clients.last()
            onMain {
                missedClient.call(
                    "notifications.getMissedSince",
                    NewsFilter.missedSinceParams("e", 0L)!!,
                    null,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val missedRes = next() as JSONObject
            assertEquals(1, missedRes.optJSONArray("notifications")?.length())
            assertEquals("e", missedRes.optString("epoch"))

            val gitlabProject = project.copy(branch = "feat/gitlab-mr")
            onMain { directory.loadHostedReviewForBranch(gitlabProject) { events.add(it ?: "null") } }
            val mr = next() as HostedReviewSummary
            assertEquals("gitlab", mr.provider)
            assertEquals("MR", mr.providerLabel)
            assertEquals(77, mr.number)
            assertTrue(mr.isOpenOrDraft)
            assertEquals(4, mr.passedChecks)

            // Queue-batch: agentSession.queuedMessagesSendAll validates against Orca's real schema & fingerprint.
            val batchPayload = Mutations.queuedMessagesSendAll(
                sessionId = "quiet-chat",
                operationId = "op-batch-1",
                expectedFence = 7L,
                revision = "rev-1",
                messageIds = listOf("qm-1", "qm-2"),
            )
            onMain {
                missedClient.call("agentSession.queuedMessagesSendAll", batchPayload, busy.host.id, onError = { events.add("err:$it") }) {
                    events.add("batchOk:${it.optBoolean("ok")}")
                }
            }
            assertEquals("batchOk:true", next())

            // Round 84: agentSession.queuedMessageMove validates strict union schema & fingerprint.
            val movePayload = Mutations.queuedMessageMoveBefore(
                sessionId = "quiet-chat",
                fence = 7,
                operationId = "op-move-1",
                messageId = "qm-2",
                beforeMessageId = "qm-1",
            )
            onMain {
                missedClient.call("agentSession.queuedMessageMove", movePayload, busy.host.id, onError = { events.add("err:$it") }) {
                    val status = it.optJSONObject("value")?.optString("status")
                    events.add("move:${it.optBoolean("ok")}:$status")
                }
            }
            val qMoveEv = next().toString()
            assertTrue("expected move:true:(moved|unchanged|gone|stale), got $qMoveEv", qMoveEv.startsWith("move:true:"))

            // Round 106: agentSession.queuedMessageSend returns dispatchState="accepted" without legacy "state".
            val qSendPayload = Mutations.queuedMessageSend(
                sessionId = "quiet-chat",
                fence = 7,
                operationId = "op-qsend-1",
                messageId = "qm-1",
            )
            onMain {
                missedClient.call("agentSession.queuedMessageSend", qSendPayload, busy.host.id, onError = { events.add("err:$it") }) {
                    val submission = it.optJSONObject("value")?.optJSONObject("submission")
                    events.add(
                        "qsend:${it.optBoolean("ok")}:${submission?.optString("dispatchState")}:${submission?.has("state")}",
                    )
                }
            }
            assertEquals("qsend:true:accepted:false", next())

            // Round 73: sendRecorded, agentActivity.setRead, subscribeStatus, skipAsyncQuestions, usage-limit cancel/resume, item.
            onMain {
                missedClient.call("agentSession.sendRecorded", JSONObject().put("sessionId", "quiet-chat").put("clientMessageId", "recorded-1"), busy.host.id) {
                    events.add("rec1:${it.optBoolean("recorded")}")
                }
            }
            assertEquals("rec1:true", next())
            onMain {
                missedClient.call("agentSession.sendRecorded", JSONObject().put("sessionId", "quiet-chat").put("clientMessageId", "missing-1"), busy.host.id) {
                    events.add("rec0:${it.optBoolean("recorded")}")
                }
            }
            assertEquals("rec0:false", next())

            val coderWithPane = onMain { directory.coders!!.first { it.sessionId == "quiet-chat" } }
            assertEquals("tab-1:leaf-q", coderWithPane.paneKey)
            onMain { directory.markCoderRead(coderWithPane.host, coderWithPane.paneKey!!, coderWithPane.sortAt) { events.add("readMarked") } }
            assertEquals("readMarked", next())

            onMain { directory.ensureStatusFeed(busy.host) }
            val deadline = System.currentTimeMillis() + 5_000L
            while (onMain { directory.sessionStatus(busy.host.id, "quiet-chat") } == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            val initialStatus = onMain { directory.sessionStatus(busy.host.id, "quiet-chat") }!!
            assertEquals("aq-1", initialStatus.awaitsQuestion?.itemId)
            assertEquals("scheduled", initialStatus.usageLimitContinue?.state)

            events.clear()
            val quietChat = chat(Coder.asBot(busy.host, "quiet-chat", "codex")) { open("quiet-chat") }
            onMain { quietChat.skipAsyncQuestions("aq-1", onError = { events.add("err:$it") }) { events.add("aqSkipped") } }
            awaitEvent("aqSkipped")
            onMain { quietChat.cancelUsageLimitContinue(initialStatus.usageLimitContinue!!.turnItemId, initialStatus.usageLimitContinue!!.resetsAt, onError = { events.add("err:$it") }) { events.add("ulCancelled") } }
            awaitEvent("ulCancelled")
            onMain { quietChat.resumeUsageLimitContinue(initialStatus.usageLimitContinue!!.turnItemId, initialStatus.usageLimitContinue!!.resetsAt, onError = { events.add("err:$it") }) { events.add("ulResumed") } }
            awaitEvent("ulResumed")
            onMain { quietChat.loadItemDetail("m-short-1", onError = { events.add("err:$it") }) { events.add("item:$it") } }
            val itemRes = awaitEventMatching("item:") { it is String && it.startsWith("item:") } as String
            assertTrue(itemRes.contains("Full expanded message from agentSession.item"))
            onMain { quietChat.loadItemDetail("missing-item", onError = { events.add("miss:$it") }) { events.add("unexpected") } }
            val missRes = awaitEventMatching("miss:", failOnError = false) { it is String && it.startsWith("miss:") } as String
            assertEquals("miss:Full text unavailable", missRes)

            // Round 74: ui.get, ui.setWorkspaceNotificationMuted, agentCliUpdate.check, gitlab.todos.
            onMain { directory.loadUiMuteState(onError = { events.add("err:$it") }) { events.add("mutes:${it?.keys?.sorted()}") } }
            assertEquals("mutes:[]", next())
            onMain { directory.setWorkspaceMuted("w1", true, onError = { events.add("err:$it") }) { events.add("muteOn:${it?.get("w1")}") } }
            assertEquals("muteOn:true", next())
            onMain { directory.setWorkspaceMuted("w1", false, onError = { events.add("err:$it") }) { events.add("muteOff:${it?.keys?.sorted()}") } }
            assertEquals("muteOff:[]", next())

            assertTrue(onMain { directory.canCheckCliUpdates(busy.host) })
            onMain { directory.loadCliUpdates(busy.host, onError = { events.add("err:$it") }) { events.add(it) } }
            val cliUpdates = next() as CliUpdateResult
            assertEquals(1, cliUpdates.updates.size)
            assertEquals("claude", cliUpdates.updates.single().agent)
            assertEquals("2.1.0 → 2.1.4", cliUpdates.updates.single().summaryLabel)
            assertEquals(1, cliUpdates.currentCount)

            onMain { directory.loadGitLabTodos(busy.host, project.repoId!!, onError = { events.add("err:$it") }) { events.add(it) } }
            val todos = (next() as List<*>).filterIsInstance<GitLabTodo>()
            assertEquals(2, todos.size)
            assertEquals("MR !77", todos[0].targetLabel)
            assertEquals("Issue #12", todos[1].targetLabel)

            // Round 75: gitlab.listWorkItems, gitlab.workItemDetails, gitlab.jobTrace, gitlab.retryJob.
            onMain { directory.loadGitLabWorkItems(busy.host, project.repoId!!, onError = { events.add("err:$it") }) { events.add(it) } }
            val workItems = next() as GitLabPagedWorkItems
            assertEquals(2, workItems.items.size)
            assertEquals("MR !77", workItems.items[0].badgeLabel)
            assertEquals("Issue #12", workItems.items[1].badgeLabel)

            onMain {
                directory.loadGitLabWorkItemDetails(
                    busy.host,
                    project.repoId!!,
                    "mr",
                    77,
                    projectRef = workItems.items[0].projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val mrDetails = next() as GitLabWorkItemDetails
            assertEquals(2, mrDetails.pipelineJobs.size)
            assertEquals(901L, mrDetails.pipelineJobs[0].id)
            assertEquals("failed", mrDetails.pipelineJobs[0].status)
            assertEquals(902L, mrDetails.pipelineJobs[1].id)
            assertEquals("success", mrDetails.pipelineJobs[1].status)

            onMain {
                directory.loadGitLabJobTrace(
                    busy.host,
                    project.repoId!!,
                    901L,
                    projectRef = mrDetails.pipelineJobs[0].projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val traceRes = next() as GitLabJobTraceResult
            assertTrue(traceRes.ok)
            assertTrue(traceRes.trace!!.contains("TestRetryBackoff"))

            onMain {
                directory.retryGitLabJob(
                    busy.host,
                    project.repoId!!,
                    901L,
                    projectRef = mrDetails.pipelineJobs[0].projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val retryRes = next() as GitLabRetryJobResult
            assertTrue(retryRes.ok)
            assertEquals("pending", retryRes.job?.status)

            // Round 76: accounts switching (Claude keep + Codex host & WSL), worktree.lineageList, bots.upNext.unseen.
            assertEquals(2, onMain { directory.bots.first { it.bot.id == "busy-bot" }.upNextUnseen })
            assertEquals("Bot task", onMain { directory.parentLabelOf(project) })

            events.clear()
            onMain { directory.selectClaudeAccount("cl-personal", onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val moveEv = nextNonLoaded("selectClaudeAccount")
            val move = moveEv as ClaudeSwitchMove
            assertEquals(0, move.restarting)
            assertEquals(1, move.notMoved)

            onMain { directory.loadAccountsList(onError = { events.add("err:$it") }) { events.add(it) } }
            val afterClaude = next() as AccountsOverview
            assertEquals("Personal Claude", afterClaude.activeClaude)

            onMain { directory.selectCodexAccount(null, runtime = "wsl", wslDistro = "Ubuntu", onError = { events.add("err:$it") }) { events.add("codexWslCleared") } }
            assertEquals("codexWslCleared", next())
            onMain { directory.selectCodexAccount("cx-wsl", runtime = "wsl", wslDistro = "Ubuntu", onError = { events.add("err:$it") }) { events.add("codexWslRestored") } }
            assertEquals("codexWslRestored", next())
            onMain { directory.selectCodexAccount(null, runtime = "host", onError = { events.add("err:$it") }) { events.add("codexHostCleared") } }
            assertEquals("codexHostCleared", next())

            // Round 77: gitlab.resolveMRDiscussion, gitlab.updateMRState, gitlab.mergeMR, bots.items.owner.mark.
            onMain {
                directory.resolveGitLabDiscussion(
                    busy.host,
                    project.repoId!!,
                    77,
                    "disc-1",
                    true,
                    projectRef = mrDetails.item.projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            assertTrue((next() as GitLabActionResult).ok)

            onMain {
                directory.updateGitLabMRState(
                    busy.host,
                    project.repoId!!,
                    77,
                    "closed",
                    projectRef = mrDetails.item.projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            assertTrue((next() as GitLabActionResult).ok)

            onMain {
                directory.mergeGitLabMR(
                    busy.host,
                    project.repoId!!,
                    77,
                    projectRef = mrDetails.item.projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            assertTrue((next() as GitLabActionResult).ok)

            val waitingItem = Item(
                uid = "mark-item-1",
                number = 99,
                title = "Waiting check",
                status = "needs_you",
                gist = null,
                askedIn = null,
                snoozedUntil = 0L,
                lastActivityAt = 0L,
                othersLast = "e41",
            )
            onMain { directory.clearItemAlert(busy, waitingItem, onError = { events.add("err:$it") }) { events.add("itemCleared") } }
            val clearEv = nextNonLoaded("clearItemAlert")
            assertEquals("itemCleared", clearEv)

            // Round 78: agentSession.mcp (status, reconnect, toggle).
            assertTrue(onMain { quietChat.canManageMcp })
            onMain { quietChat.loadSessionMcp { events.add("err:$it") } }
            val mcpDeadline = System.currentTimeMillis() + 5_000L
            while (onMain { quietChat.sessionMcp } == null && System.currentTimeMillis() < mcpDeadline) {
                Thread.sleep(50)
            }
            val initialMcp = onMain { quietChat.sessionMcp }!!
            assertEquals("ok", initialMcp.status)
            assertEquals(4, initialMcp.servers.size)
            assertEquals("failed", initialMcp.servers.first { it.name == "linear" }.status)
            assertEquals("disabled", initialMcp.servers.first { it.name == "sentry" }.status)

            events.clear()
            onMain { quietChat.reconnectSessionMcp("linear", onError = { events.add("err:$it") }) { events.add("mcpReconnected") } }
            val mcpEv = awaitEvent("mcpReconnected")
            assertEquals("mcpReconnected", mcpEv)
            assertEquals("connected", onMain { quietChat.sessionMcp!!.servers.first { it.name == "linear" }.status })

            onMain { quietChat.toggleSessionMcp("sentry", true, onError = { events.add("err:$it") }) { events.add("mcpEnabled") } }
            val togEv = awaitEvent("mcpEnabled")
            assertEquals("mcpEnabled", togEv)
            assertEquals("connected", onMain { quietChat.sessionMcp!!.servers.first { it.name == "sentry" }.status })

            // Round 80: agentSession.commands.
            assertTrue(onMain { quietChat.canLoadCommands })
            onMain { quietChat.loadSessionCommands { events.add("err:$it") } }
            val cmdDeadline = System.currentTimeMillis() + 5_000L
            while (onMain { quietChat.sessionCommands } == null && System.currentTimeMillis() < cmdDeadline) {
                Thread.sleep(50)
            }
            val cmdsResult = onMain { quietChat.sessionCommands }!!
            assertEquals(false, cmdsResult.commandsPending)
            assertEquals(5, cmdsResult.commands.size)
            val reviewCmd = cmdsResult.commands.first { it.name == "review" }
            assertTrue(reviewCmd.builtin)
            assertEquals("/review", reviewCmd.slashText)
            assertEquals("<issue-or-error>", cmdsResult.commands.first { it.name == "fix" }.argumentHint)
            assertTrue(cmdsResult.commands.first { it.name == "triage" }.isSkill)
            assertTrue(cmdsResult.commands.first { it.name == "linear-sync" }.mcp)
            assertEquals(false, cmdsResult.commands.first { it.name == "notion-search" }.isAvailable)

            // Round 79: gitlab.addMRComment, gitlab.addIssueComment, updater.check, updater.download.
            events.clear()
            onMain {
                directory.addGitLabComment(
                    busy.host,
                    project.repoId!!,
                    "mr",
                    77,
                    "Looks good from the watch",
                    projectRef = mrDetails.item.projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val mrCommentRes = awaitEventMatching("GitLabCommentResult") { it is GitLabCommentResult } as GitLabCommentResult
            assertTrue(mrCommentRes.ok)
            assertEquals("Looks good from the watch", mrCommentRes.comment?.body)

            onMain {
                directory.addGitLabComment(
                    busy.host,
                    project.repoId!!,
                    "issue",
                    12,
                    "Checking retry backoff",
                    projectRef = mrDetails.item.projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val issueCommentRes = next() as GitLabCommentResult
            assertTrue(issueCommentRes.ok)
            assertEquals("Checking retry backoff", issueCommentRes.comment?.body)

            assertTrue(onMain { directory.canControlUpdater(busy.host) })
            onMain { missedClient.call("standin.setUpdaterState", JSONObject().put("state", "available"), null) { events.add("updSetAvail") } }
            awaitEvent("updSetAvail")

            onMain { directory.checkForUpdates(busy.host, onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val checkedUpd = next() as HostUpdateStatus
            assertEquals("available", checkedUpd.state)
            assertTrue(checkedUpd.canDownload)

            onMain { directory.downloadUpdate(busy.host, onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val downloadedUpd = next() as HostUpdateStatus
            assertEquals("downloaded", downloadedUpd.state)
            assertTrue(downloadedUpd.isDownloaded)

            // Round 82: agentSession.history (older transcript pagination + liveCursor/window.nextCursor).
            val histDeadline = System.currentTimeMillis() + 5_000L
            while (!onMain { quietChat.hasOlderHistory } && System.currentTimeMillis() < histDeadline) {
                Thread.sleep(50)
            }
            assertTrue("quietChat.hasOlderHistory should be true", onMain { quietChat.hasOlderHistory })
            assertEquals(6L, onMain { quietChat.stateSequence })
            events.clear()
            onMain {
                quietChat.loadOlderHistory(onError = { events.add("err:$it") }) { added ->
                    events.add("hist:$added")
                }
            }
            val histEv = awaitEventMatching("hist:") { it is String && it.startsWith("hist:") } as String
            assertTrue("expected hist:>=2, got $histEv", histEv.removePrefix("hist:").toInt() >= 2)
            assertEquals(false, onMain { quietChat.hasOlderHistory })
            assertTrue(onMain { quietChat.lines.any { it.itemId == "m-old-user-1" } })
            assertTrue(onMain { quietChat.lines.any { it.itemId == "m-old-reply-1" } })

            // Round 81 + 87: rewind checkpoint check, restoreFiles partial note, epoch advance, and dropped target item.
            val rwDeadline = System.currentTimeMillis() + 5_000L
            while (!onMain { quietChat.canRewind } && System.currentTimeMillis() < rwDeadline) {
                Thread.sleep(50)
            }
            assertTrue("quietChat.canRewind should be true", onMain { quietChat.canRewind })
            assertTrue("quietChat.canRewindFiles should be true", onMain { quietChat.canRewindFiles })
            assertEquals("e1", onMain { quietChat.stateEpoch })
            assertTrue("m-user-1" in onMain { quietChat.rewindTargetIds })
            val rwExpectedSeq = onMain { quietChat.stateSequence }
            events.clear()
            onMain {
                quietChat.checkRewindCheckpoint("m-user-1", expectedEpoch = "e1", expectedSequence = rwExpectedSeq) { res, err ->
                    events.add("cp1:$err:${res?.canRestoreFiles}:${res?.shortReason}")
                }
            }
            val cp1Ev = awaitEventMatching("cp1:") { it is String && it.startsWith("cp1:") }
            assertEquals("cp1:null:true:null", cp1Ev)

            events.clear()
            onMain {
                missedClient.call(
                    "standin.setRewindCheckpoint",
                    JSONObject().put("canRestoreFiles", false).put("reason", "no-checkpoint"),
                    null,
                ) { events.add("cpSetNo") }
            }
            awaitEvent("cpSetNo")
            onMain {
                quietChat.checkRewindCheckpoint("m-user-1", expectedEpoch = "e1", expectedSequence = rwExpectedSeq) { res, err ->
                    events.add("cp2:$err:${res?.canRestoreFiles}:${res?.shortReason}")
                }
            }
            val cp2Ev = awaitEventMatching("cp2:") { it is String && it.startsWith("cp2:") }
            assertEquals("cp2:null:false:No file checkpoint", cp2Ev)

            events.clear()
            onMain {
                missedClient.call(
                    "standin.setRewindCheckpoint",
                    JSONObject().put("canRestoreFiles", true).put("filesRollbackIncomplete", true),
                    null,
                ) { events.add("cpSetPartial") }
            }
            awaitEvent("cpSetPartial")
            onMain {
                quietChat.checkRewindCheckpoint("m-user-1", expectedEpoch = "e1", expectedSequence = rwExpectedSeq) { res, err ->
                    events.add("cp3:$err:${res?.canRestoreFiles}:${res?.shortReason}")
                }
            }
            val cp3Ev = awaitEventMatching("cp3:") { it is String && it.startsWith("cp3:") }
            assertEquals("cp3:null:true:null", cp3Ev)

            events.clear()
            onMain {
                quietChat.rewindTo(
                    "m-user-1",
                    "e1",
                    expectedSequence = rwExpectedSeq,
                    restoreFiles = true,
                    onError = { events.add("err:$it") },
                ) { returnDraft, unknown ->
                    events.add("rewound:$returnDraft:$unknown")
                }
            }
            val rwEv = awaitEventMatching("rewound:") { it is String && it.startsWith("rewound:") }
            assertEquals("rewound:true:false", rwEv)
            assertEquals(BotChat.REWIND_FILES_PARTIAL_NOTE, onMain { quietChat.takeLastRewindNote() })
            assertNull(onMain { quietChat.takeLastRewindNote() })
            val resetDeadline = System.currentTimeMillis() + 5_000L
            while ((onMain { quietChat.stateEpoch } != "e2" || onMain { quietChat.awaitingRewindReset }) && System.currentTimeMillis() < resetDeadline) {
                Thread.sleep(50)
            }
            assertEquals("e2", onMain { quietChat.stateEpoch })
            assertEquals(false, onMain { quietChat.awaitingRewindReset })
            assertTrue(onMain { quietChat.lines.none { it.itemId == "m-user-1" } })

            // Round 83: git.upstreamStatus & ssh.listTargetSummaries.
            events.clear()
            onMain { directory.loadGitUpstreamStatus(project, onError = { events.add("err:$it") }) { events.add(it ?: "null") } }
            val upEv = awaitEventMatching("loadGitUpstreamStatus") { it is GitUpstreamInfo || it == "null" }
            assertTrue("Expected GitUpstreamInfo but got: $upEv", upEv is GitUpstreamInfo)
            val upstream = upEv as GitUpstreamInfo
            assertTrue(upstream.hasUpstream)
            assertEquals("origin/main", upstream.upstreamName)
            assertEquals(1, upstream.ahead)
            assertEquals(2, upstream.behind)
            assertEquals(true, upstream.behindCommitsArePatchEquivalent)
            assertEquals(false, upstream.pullFastForwardOnly)
            assertEquals("Behind commits already applied", upstream.warningLabel)

            events.clear()
            onMain { directory.loadSshTargets(busy.host, onError = { events.add("err:$it") }) { events.add(it) } }
            val sshEv = nextNonLoaded("loadSshTargets")
            @Suppress("UNCHECKED_CAST")
            val sshTargets = sshEv as List<SshTargetSummary>
            assertEquals(2, sshTargets.size)
            assertEquals("Build box", sshTargets[0].label)
            assertTrue(sshTargets[0].connected)
            assertTrue(sshTargets[0].managedServer)
            assertEquals("Home lab", sshTargets[1].label)
            assertEquals(false, sshTargets[1].connected)

            // Round 85: linear.status, jira.status, and lazy cached github.countWorkItems.
            events.clear()
            onMain { directory.loadLinearStatus(onError = { events.add("err:$it") }) { events.add(it) } }
            val linStEv = nextNonLoaded("loadLinearStatus")
            val linStatus = linStEv as LinearStatus
            assertTrue(linStatus.connected)
            assertTrue(linStatus.hasIssue)
            assertEquals("plaintext", linStatus.credentialProtection)
            assertEquals("Linear credentials unsealed on desktop", linStatus.bannerLabel)

            events.clear()
            onMain { directory.loadJiraStatus(onError = { events.add("err:$it") }) { events.add(it) } }
            val jiraStEv = nextNonLoaded("loadJiraStatus")
            val jiraStatus = jiraStEv as JiraStatus
            assertTrue(jiraStatus.connected)
            assertEquals(false, jiraStatus.hasIssue)
            assertEquals("Acme Jira", jiraStatus.activeSiteName)

            events.clear()
            onMain { directory.loadRepoIssues(project, noCache = true, onError = { events.add("err:$it") }) { events.add(it) } }
            val listIssEv = nextNonLoaded("loadRepoIssues")
            @Suppress("UNCHECKED_CAST")
            val liveOpenIssueCount = (listIssEv as List<GitHubIssue>).count { it.state == "open" }

            events.clear()
            onMain { directory.countGitHubWorkItems(project, "issue", null, noCache = true, onError = { events.add("err:$it") }) { events.add(it ?: -1) } }
            val cntIssEv = nextNonLoaded("countGitHubWorkItems (issue)")
            assertEquals(liveOpenIssueCount, cntIssEv)

            events.clear()
            onMain { directory.loadRepoPrs(project, noCache = true, onError = { events.add("err:$it") }) { events.add(it) } }
            val listPrEv = nextNonLoaded("loadRepoPrs")
            @Suppress("UNCHECKED_CAST")
            val liveOpenPrCount = (listPrEv as List<PullRequest>).count { it.state == "open" || it.state == "draft" }

            events.clear()
            onMain { directory.countGitHubWorkItems(project, "pr", null, noCache = true, onError = { events.add("err:$it") }) { events.add(it ?: -1) } }
            val cntPrEv = nextNonLoaded("countGitHubWorkItems (pr)")
            assertEquals(liveOpenPrCount, cntPrEv)

            // Cached hit returns synchronously.
            var syncCached: Int? = null
            onMain { directory.countGitHubWorkItems(project, "issue", null) { syncCached = it } }
            assertEquals(liveOpenIssueCount, syncCached)

            // Round 86: gitlab.createIssue, gitlab.updateIssue, and safe git.resolveConflict.
            events.clear()
            onMain {
                directory.createGitLabIssue(
                    busy.host,
                    project.repoId!!,
                    "Add watch issue shortcut",
                    onError = { events.add("err:$it") },
                ) { events.add("glCreated:$it") }
            }
            val glCrEv = nextNonLoaded("gitLabCreateWorkItem")
            assertEquals("glCreated:13", glCrEv)

            events.clear()
            onMain {
                directory.updateGitLabIssueState(
                    busy.host,
                    project.repoId!!,
                    12,
                    "closed",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val glCloseEv = nextNonLoaded("gitLabCloseWorkItem")
            assertTrue((glCloseEv as GitLabActionResult).ok)

            events.clear()
            onMain {
                directory.updateGitLabIssueState(
                    busy.host,
                    project.repoId!!,
                    12,
                    "opened",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val glReopenEv = nextNonLoaded("gitLabReopenWorkItem")
            assertTrue((glReopenEv as GitLabActionResult).ok)

            events.clear()
            onMain { missedClient.call("standin.setGitConflict", null, null) { events.add("conflictSet") } }
            awaitEvent("conflictSet")

            events.clear()
            onMain { directory.loadGitStatus(project) { events.add(it ?: "none") } }
            val conflictGit = next() as GitSummary
            assertEquals(3, conflictGit.conflictedFiles)
            assertEquals(listOf("keep_file", "keep_deletion"), conflictGit.files.first { it.name == "deleted.txt" }.safeConflictResolutions)
            assertEquals(listOf("keep_deletion"), conflictGit.files.first { it.name == "gone.txt" }.safeConflictResolutions)
            assertEquals(emptyList<String>(), conflictGit.files.first { it.name == "both.txt" }.safeConflictResolutions)

            events.clear()
            onMain { directory.resolveGitConflict(project, "deleted.txt", "keep_file", onError = { events.add("err:$it") }) { events.add("resolved") } }
            assertEquals("resolved", next())

            events.clear()
            onMain { directory.loadGitStatus(project) { events.add(it ?: "none") } }
            val afterResolve = next() as GitSummary
            assertEquals(2, afterResolve.conflictedFiles)

            // Client-side guard blocks mark_resolved before hitting RPC.
            var blockedMsg: String? = null
            onMain { directory.resolveGitConflict(project, "both.txt", "mark_resolved", onError = { blockedMsg = it }) { blockedMsg = "ALLOWED" } }
            assertEquals("Resolve this conflict in Orca", blockedMsg)
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetRestartResumable") { events.add("reset1") } }
            awaitEvent("reset1")
            onMain { reset.call("standin.resetSessionStatus") { events.add("reset2") } }
            awaitEvent("reset2")
            onMain { reset.call("standin.resetUiMutes") { events.add("reset3") } }
            awaitEvent("reset3")
            onMain { reset.call("standin.resetGitLabJobs") { events.add("reset4") } }
            awaitEvent("reset4")
            onMain { reset.call("standin.resetAccounts") { events.add("reset5") } }
            awaitEvent("reset5")
            onMain { reset.call("standin.resetGitLabMr") { events.add("reset6") } }
            awaitEvent("reset6")
            onMain { reset.call("standin.resetSessionMcp") { events.add("reset7") } }
            awaitEvent("reset7")
            onMain { reset.call("standin.resetUpdater") { events.add("reset8") } }
            awaitEvent("reset8")
            onMain { reset.call("standin.resetGitConflict") { events.add("reset9") } }
            awaitEvent("reset9")
            onMain { reset.call("standin.resetGitLabIssues") { events.add("reset10") } }
            awaitEvent("reset10")
            onMain { reset.call("standin.resetRewindCheckpoint") { events.add("reset11") } }
            awaitEvent("reset11")
            onMain { reset.call("standin.resetSsh") { events.add("reset12") } }
            awaitEvent("reset12")
        }
    }

    @Test
    fun managesGitLabDraftReadyUsersAndReviewers() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val project = onMain { directory.projects!!.single() }
        val repoId = project.repoId!!
        try {
            fun listAll(): List<GitLabWorkItem> {
                events.clear()
                onMain {
                    directory.loadGitLabWorkItems(
                        busy.host,
                        repoId,
                        state = "all",
                        onError = { events.add("err:$it") },
                    ) { events.add(it) }
                }
                val ev = nextNonLoaded("gitLab listAll")
                return (ev as GitLabPagedWorkItems).items
            }

            val beforeItems = listAll()
            val mr77 = beforeItems.first { it.number == 77 }
            val mr78Before = beforeItems.first { it.number == 78 }
            assertEquals("draft", mr78Before.state)
            assertEquals("Draft: Stream watch diffs", mr78Before.title)

            assertTrue(GITLAB_READY_FOR_REVIEW in busy.host.capabilities)
            val hostWithoutReadyCap = busy.host.copy(capabilities = busy.host.capabilities - GITLAB_READY_FOR_REVIEW)
            var refusedReadyMsg: String? = null
            var refusedReadyCalledDone = false
            onMain {
                directory.markGitLabMRReady(
                    hostWithoutReadyCap,
                    repoId,
                    78,
                    projectRef = mr78Before.projectRef,
                    onError = { refusedReadyMsg = it },
                ) { refusedReadyCalledDone = true }
            }
            assertFalse(refusedReadyCalledDone)
            assertEquals("Marking ready isn't supported on this host", refusedReadyMsg)

            events.clear()
            onMain {
                directory.markGitLabMRReady(
                    busy.host,
                    repoId,
                    78,
                    projectRef = mr78Before.projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add("mr78Ready") }
            }
            val readyEv = nextNonLoaded("mr78Ready")
            assertEquals("mr78Ready", readyEv)

            val mr78After = listAll().first { it.number == 78 }
            assertEquals("opened", mr78After.state)
            assertEquals("Stream watch diffs", mr78After.title)

            events.clear()
            onMain {
                directory.loadGitLabAssignableUsers(
                    busy.host,
                    repoId,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val usersEv = nextNonLoaded("gitLabUsers")
            @Suppress("UNCHECKED_CAST")
            val users = usersEv as List<GitLabUser>
            assertEquals(listOf("maya", "sam", "alex", "oldbot", "noid"), users.map { it.username })
            assertEquals(listOf(11, 12, 13, 14, null), users.map { it.id })
            assertTrue(users.first { it.username == "maya" }.isActive)
            assertFalse(users.first { it.username == "oldbot" }.isActive)

            events.clear()
            onMain {
                directory.loadGitLabWorkItemDetails(
                    busy.host,
                    repoId,
                    "mr",
                    77,
                    projectRef = mr77.projectRef,
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val detailsEv = nextNonLoaded("gitLabWorkItemDetails")
            val mr77Details = detailsEv as GitLabWorkItemDetails
            assertEquals(listOf(11), mr77Details.reviewers.map { it.id })
            assertEquals(listOf("Maya Chen"), mr77Details.reviewerNames)

            events.clear()
            onMain {
                directory.updateGitLabMRReviewers(
                    busy.host,
                    repoId,
                    77,
                    projectRef = mr77.projectRef,
                    toggleUserId = 12,
                    add = true,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val addRevEv = nextNonLoaded("gitLabAddReviewers")
            val addedResult = addRevEv as GitLabReviewersUpdateResult
            assertTrue(addedResult.ok)
            assertEquals(listOf(11, 12), addedResult.reviewers.map { it.id })

            events.clear()
            onMain {
                directory.updateGitLabMRReviewers(
                    busy.host,
                    repoId,
                    77,
                    projectRef = mr77.projectRef,
                    toggleUserId = 12,
                    add = false,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val rmRevEv = nextNonLoaded("gitLabRemoveReviewers")
            val removedResult = rmRevEv as GitLabReviewersUpdateResult
            assertTrue(removedResult.ok)
            assertEquals(listOf(11), removedResult.reviewers.map { it.id })
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetGitLabMr") { events.add("resetMr") } }
            awaitEvent("resetMr")
            onMain { reset.call("standin.resetSsh") { events.add("resetSsh") } }
            awaitEvent("resetSsh")
            onMain { reset.call("standin.resetRewindCheckpoint") { events.add("resetRw") } }
            awaitEvent("resetRw")
            onMain { reset.call("standin.resetGitConflict") { events.add("resetConflict") } }
            awaitEvent("resetConflict")
        }
    }

    @Test
    fun readsAndConnectsSshTargets() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        try {
            events.clear()
            onMain {
                directory.getSshState(busy.host, "ssh-lab", onError = { events.add("err:$it") }) {
                    events.add(it ?: "null")
                }
            }
            val labBeforeEv = nextNonLoaded("sshState (labBefore)")
            val labBefore = labBeforeEv as SshConnectionState
            assertEquals("disconnected", labBefore.status)
            assertFalse(labBefore.isConnected)

            events.clear()
            onMain {
                directory.getSshState(busy.host, "ssh-unknown", onError = { events.add("err:$it") }) {
                    events.add(it ?: "null")
                }
            }
            val unknownEv = nextNonLoaded("sshState (unknown)")
            assertEquals("null", unknownEv)

            events.clear()
            onMain {
                directory.connectSshTarget(busy.host, "ssh-lab", onError = { events.add("err:$it") }) {
                    events.add(it)
                }
            }
            val connectedEv = nextNonLoaded("sshState (connected)")
            val connected = connectedEv as SshConnectionState
            assertEquals("connected", connected.status)
            assertTrue(connected.isConnected)

            events.clear()
            onMain {
                directory.connectSshTarget(busy.host, "ssh-auth", onError = { events.add("err:$it") }) {
                    events.add(it)
                }
            }
            val authEv = nextNonLoaded("sshState (authFailed)")
            val authFailed = authEv as SshConnectionState
            assertEquals("auth-failed", authFailed.status)
            assertTrue(authFailed.isAuthFailed)
            assertTrue(authFailed.isFailed)
            assertNotNull(authFailed.error)
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetSsh") { events.add("resetSsh") } }
            awaitEvent("resetSsh")
            onMain { reset.call("standin.resetGitLabMr") { events.add("resetMr") } }
            awaitEvent("resetMr")
            onMain { reset.call("standin.resetRewindCheckpoint") { events.add("resetRw") } }
            awaitEvent("resetRw")
            onMain { reset.call("standin.resetGitConflict") { events.add("resetConflict") } }
            awaitEvent("resetConflict")
        }
    }

    @Test
    fun countsGitHubWorkItemsWithStateAndMergedFilters() {
        val directory = directory()
        val project = onMain { directory.projects!!.single() }
        try {
            fun count(kind: String, query: String?): Any? {
                events.clear()
                onMain {
                    directory.countGitHubWorkItems(
                        project,
                        kind,
                        query,
                        noCache = true,
                        onError = { events.add("err:$it") },
                    ) { events.add(it ?: "null") }
                }
                val ev = nextNonLoaded("countGitHubWorkItems")
                return ev
            }

            assertEquals(0, count("pr", "state:closed"))
            assertEquals(0, count("pr", "state:merged"))
            assertEquals(1, count("pr", "checkout"))

            events.clear()
            onMain { directory.loadPrDetails(project, 42, onError = { events.add("err:$it") }) { events.add(it) } }
            val prEv = nextNonLoaded("loadPrDetails")
            val pr42 = prEv as PullRequest

            events.clear()
            onMain { directory.setPrState(project, pr42, "closed", onError = { events.add("err:$it") }) { events.add("closed") } }
            val closedEv = nextNonLoaded("setPrState (closed)")
            assertEquals("closed", closedEv)

            assertEquals(1, count("pr", "state:closed"))
            // fake-orca-host's github.mergePR does not mutate prState to "merged"; state:merged still executes cleanly.
            assertEquals(0, count("pr", "state:merged"))
            // Free-text query without state filter must not force is:open.
            assertEquals(1, count("pr", "checkout"))

            events.clear()
            onMain { directory.setIssueState(project, 18, "closed", onError = { events.add("err:$it") }) { events.add("issueClosed") } }
            val issueClosedEv = nextNonLoaded("setIssueState (closed)")
            assertEquals("issueClosed", issueClosedEv)

            assertEquals(1, count("issue", "state:closed"))
            assertEquals(1, count("issue", "promo"))

            // Issue scope rejects is:merged / state:merged cleanly with null and no error.
            assertEquals("null", count("issue", "is:merged"))
            assertEquals("null", count("issue", "state:merged"))
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetPrComments") { events.add("resetPr") } }
            awaitEvent("resetPr")
        }
    }

    @Test
    fun round88UpdaterCliActivityWorktreeAndLinearMetadataInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val control = connect()
        assertEquals("connected", next())
        try {
            // updater.install: matching expectedVersion succeeds, mismatch returns friendly error.
            assertTrue(UPDATER_PINNED_VERSION in busy.host.capabilities)
            events.clear()
            onMain {
                directory.installUpdate(
                    busy.host,
                    expectedVersion = "0.9.5",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val installOkEv = nextNonLoaded("installUpdate (ok)")
            val installOk = installOkEv as UpdateInstallResult
            assertTrue(installOk.accepted)
            assertEquals("0.9.4", installOk.fromVersion)
            assertEquals("0.9.5", installOk.targetVersion)
            assertEquals("fake-runtime", installOk.runtimeId)

            events.clear()
            onMain {
                directory.installUpdate(
                    busy.host,
                    expectedVersion = "0.9.9",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val installErrEv = nextNonLoaded("installUpdate (error)")
            assertEquals("err:That update version changed. Refresh and try again.", installErrEv)

            // agentCliUpdate.run: default ok == true, then stand-in failure payload.
            events.clear()
            onMain {
                directory.runCliUpdate(
                    busy.host,
                    "claude",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val cliOkEv = nextNonLoaded("cliUpdate (ok)")
            assertTrue((cliOkEv as CliUpdateRunResult).ok)

            events.clear()
            onMain {
                control.call(
                    "standin.setCliUpdateResult",
                    JSONObject()
                        .put("ok", false)
                        .put("output", "brew failed")
                        .put("command", "brew upgrade"),
                ) { events.add("cliSet") }
            }
            awaitEvent("cliSet")

            events.clear()
            onMain {
                directory.runCliUpdate(
                    busy.host,
                    "claude",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val cliFailEv = nextNonLoaded("cliUpdate (fail)")
            val cliFail = cliFailEv as CliUpdateRunResult
            assertFalse(cliFail.ok)
            assertEquals("brew failed", cliFail.output)
            assertEquals("brew upgrade", cliFail.command)

            // agentActivity.clear: applies cutoff to requested pane keys.
            val cutoff = System.currentTimeMillis() - 60_000L
            events.clear()
            onMain {
                directory.clearCoderActivity(
                    busy.host,
                    listOf("p1", "p2"),
                    upToTimestamp = cutoff,
                    onError = { events.add("err:$it") },
                ) { events.add("cleared") }
            }
            val clearEv = nextNonLoaded("clearResult")
            assertEquals("cleared", clearEv)

            events.clear()
            onMain { control.call("standin.clearedActivity") { events.add(it) } }
            val clearedJson = (next() as JSONObject).getJSONObject("cleared")
            assertEquals(cutoff, clearedJson.getLong("p1"))
            assertEquals(cutoff, clearedJson.getLong("p2"))

            // worktree.activate: known worktree activates, unknown selector errors cleanly.
            events.clear()
            onMain {
                directory.activateWorktree(
                    busy.host,
                    "w1",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val actOkEv = nextNonLoaded("worktreeActivate (ok)")
            val actOk = actOkEv as WorktreeActivationResult
            assertTrue(actOk.activated)
            assertEquals("r-shop", actOk.repoId)
            assertEquals("w1", actOk.worktreeId)

            events.clear()
            onMain {
                directory.activateWorktree(
                    busy.host,
                    "missing",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val actErrEv = nextNonLoaded("worktreeActivate (error)")
            assertEquals("err:That workspace is no longer open", actErrEv)

            // linear.teamLabels & linear.teamMembers.
            events.clear()
            onMain {
                directory.loadLinearTeamLabels(
                    "t-eng",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val labelsEv = nextNonLoaded("linear.teamLabels")
            @Suppress("UNCHECKED_CAST")
            val labels = labelsEv as List<LinearLabel>
            assertEquals(listOf("Bug", "UX"), labels.map { it.name })

            events.clear()
            onMain {
                directory.loadLinearTeamMembers(
                    "t-eng",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val membersEv = nextNonLoaded("linear.teamMembers")
            @Suppress("UNCHECKED_CAST")
            val members = membersEv as List<LinearMember>
            assertEquals(listOf("Maya Chen", "Sam Patel"), members.map { it.displayName })
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetUpdater") { events.add("resetUpdater") } }
            awaitEvent("resetUpdater")
            onMain { reset.call("standin.resetCliUpdate") { events.add("resetCliUpdate") } }
            awaitEvent("resetCliUpdate")
            onMain { reset.call("standin.resetActivity") { events.add("resetActivity") } }
            awaitEvent("resetActivity")
        }
    }

    @Test
    fun round89QueuedMessageEditHoldAndUpdateInterop() {
        val busy = directory().bot("Busy bot").bot
        val chat = chat(busy) { open("question-chat") }
        val editId = UUID.randomUUID().toString()
        var queuedId: String? = null
        fun awaitOutcome(tag: String): Pair<Any?, String?> {
            while (true) {
                val ev = next() ?: error("timed out waiting for $tag")
                if (ev is Pair<*, *> && ev.first == tag) {
                    val payload = ev.second as Pair<*, *>
                    return payload.first to (payload.second as String?)
                }
            }
        }
        try {
            while (onMain { !chat.loaded || !chat.working }) next() ?: error("question-chat never loaded")
            assertTrue(onMain { chat.canEditQueuedMessages })

            events.clear()
            onMain { chat.send("Queue draft to edit") }
            while (onMain { chat.queuedMessages.isEmpty() }) next() ?: error("queued draft never arrived")
            val queued = onMain { chat.queuedMessages.single() }
            queuedId = queued.messageId
            val origImageCount = queued.imageCount
            assertTrue(onMain { chat.canEditQueued(queued) })
            val origFp = onMain { chat.queuedBodyFingerprint(queued) }!!

            events.clear()
            onMain {
                chat.acquireQueuedEditHold(queued.messageId, editId, origFp) { outcome, err ->
                    events.add("acquire" to (outcome to err))
                }
            }
            val (acqOutcome, acqErr) = awaitOutcome("acquire")
            assertNull(acqErr)
            assertTrue(acqOutcome is QueuedEditHoldOutcome.Held)
            val held = acqOutcome as QueuedEditHoldOutcome.Held
            assertEquals(origFp, held.fingerprint)
            assertTrue(held.leaseDurationMs > 0L)
            assertTrue(held.remainingMs > 0L)

            events.clear()
            onMain {
                chat.renewQueuedEditHold(queued.messageId, editId) { outcome, err ->
                    events.add("renew" to (outcome to err))
                }
            }
            val (renewOutcome, renewErr) = awaitOutcome("renew")
            assertNull(renewErr)
            assertTrue(renewOutcome is QueuedEditHoldOutcome.Held)
            assertEquals(origFp, (renewOutcome as QueuedEditHoldOutcome.Held).fingerprint)

            val opId = Mutations.newOperationId()
            val editedText = "Queue draft edited   "
            events.clear()
            onMain {
                chat.updateQueuedMessage(
                    queued.messageId,
                    origFp,
                    editedText,
                    clientOperationId = opId,
                ) { outcome, err ->
                    events.add("update" to (outcome to err))
                }
            }
            val (updOutcome, updErr) = awaitOutcome("update")
            assertNull(updErr)
            assertTrue(updOutcome is QueuedUpdateOutcome.Saved)
            val saved = updOutcome as QueuedUpdateOutcome.Saved
            assertEquals("updated", saved.status)
            assertEquals(queued.messageId, saved.messageId)
            while (onMain { chat.queuedMessages.singleOrNull()?.editableText } != editedText) {
                next() ?: error("updated queued draft never arrived")
            }
            val updatedMsg = onMain { chat.queuedMessages.single() }
            assertEquals(origImageCount, updatedMsg.imageCount)
            assertEquals(saved.fingerprint, onMain { chat.queuedBodyFingerprint(updatedMsg) })

            // Retry with the same clientOperationId/text returns unchanged.
            events.clear()
            onMain {
                chat.updateQueuedMessage(
                    queued.messageId,
                    origFp,
                    editedText,
                    clientOperationId = opId,
                ) { outcome, err ->
                    events.add("retry" to (outcome to err))
                }
            }
            val (retryOutcome, retryErr) = awaitOutcome("retry")
            assertNull(retryErr)
            assertEquals(
                QueuedUpdateOutcome.Saved("unchanged", queued.messageId, saved.fingerprint),
                retryOutcome,
            )

            // Mismatched fingerprint with different text is rejected without poisoning chat.problem.
            events.clear()
            onMain {
                chat.updateQueuedMessage(
                    queued.messageId,
                    "0".repeat(64),
                    "Conflicting draft",
                ) { outcome, err ->
                    events.add("conflict" to (outcome to err))
                }
            }
            val (conflictOutcome, conflictErr) = awaitOutcome("conflict")
            assertNull(conflictErr)
            assertTrue(conflictOutcome is QueuedUpdateOutcome.Rejected)
            val rejected = conflictOutcome as QueuedUpdateOutcome.Rejected
            assertEquals("changed", rejected.status)
            assertEquals(queued.messageId, rejected.messageId)
            assertNull(onMain { chat.problem })

            events.clear()
            onMain {
                chat.releaseQueuedEditHold(queued.messageId, editId) { outcome, err ->
                    events.add("release" to (outcome to err))
                }
            }
            val (relOutcome, relErr) = awaitOutcome("release")
            assertNull(relErr)
            assertEquals(QueuedEditHoldOutcome.Ended("released"), relOutcome)
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            queuedId?.let { id ->
                onMain {
                    reset.call(
                        "agentSession.queuedMessageEditHold",
                        Mutations.queuedMessageEditHoldRelease("question-chat", id, editId),
                        busy.host.id,
                    ) { events.add("holdCleanup") }
                }
                awaitEvent("holdCleanup")
                onMain {
                    reset.call(
                        "agentSession.queuedMessageDelete",
                        Mutations.queuedMessageDelete("question-chat", 7, Mutations.newOperationId(), id),
                        busy.host.id,
                    ) { events.add("queueCleanup") }
                }
                awaitEvent("queueCleanup")
            }
            onMain { chat.close() }
        }
    }

    @Test
    fun round89GitLabWorkItemByPathAccountRenameAndLinearMutationsInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val project = onMain { directory.projects!!.single() }
        val repoId = project.repoId!!
        try {
            // gitlab.workItemByPath: MR #77, Issue #12, and wrong path -> null.
            events.clear()
            onMain {
                directory.loadGitLabWorkItemByPath(
                    busy.host,
                    repoId,
                    targetHost = "gitlab.example",
                    path = "dev/shop",
                    iid = 77,
                    type = "mr",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val mrEv = nextNonLoaded("gitLabWorkItem (mr)")
            val mr = mrEv as GitLabWorkItem
            assertEquals("mr", mr.type)
            assertEquals(77, mr.number)
            assertEquals("Add timeout retries", mr.title)

            events.clear()
            onMain {
                directory.loadGitLabWorkItemByPath(
                    busy.host,
                    repoId,
                    targetHost = "gitlab.example",
                    path = "dev/shop",
                    iid = 12,
                    type = "issue",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val issueEv = nextNonLoaded("gitLabWorkItem (issue)")
            val issue = issueEv as GitLabWorkItem
            assertEquals("issue", issue.type)
            assertEquals(12, issue.number)
            assertEquals("Fix retry backoff", issue.title)

            events.clear()
            onMain {
                directory.loadGitLabWorkItemByPath(
                    busy.host,
                    repoId,
                    targetHost = "gitlab.example",
                    path = "dev/missing",
                    iid = 77,
                    type = "mr",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val missEv = nextNonLoaded("gitLabWorkItem (miss)")
            assertEquals("null", missEv)

            // accounts.renameClaude & accounts.renameCodex: rename, verify, clear with blank string.
            fun loadAccounts(): AccountsOverview {
                events.clear()
                onMain { directory.loadAccountsList(onError = { events.add("err:$it") }) { events.add(it) } }
                val ev = nextNonLoaded("loadAccountsList")
                return ev as AccountsOverview
            }

            events.clear()
            onMain {
                directory.renameClaudeAccount(
                    "cl-work",
                    "Work Renamed",
                    onError = { events.add("err:$it") },
                ) { events.add("claudeRenamed") }
            }
            assertEquals("claudeRenamed", next())
            val afterClaudeRename = loadAccounts()
            assertEquals("Work Renamed", afterClaudeRename.activeClaude)
            assertEquals(
                "Work Renamed",
                afterClaudeRename.claudeAccounts!!.options.first { it.accountId == "cl-work" }.label,
            )

            events.clear()
            onMain {
                directory.renameClaudeAccount(
                    "cl-work",
                    "   ",
                    onError = { events.add("err:$it") },
                ) { events.add("claudeCleared") }
            }
            assertEquals("claudeCleared", next())
            val afterClaudeClear = loadAccounts()
            assertEquals("work@example.com", afterClaudeClear.activeClaude)
            assertEquals(
                "work@example.com",
                afterClaudeClear.claudeAccounts!!.options.first { it.accountId == "cl-work" }.label,
            )

            events.clear()
            onMain {
                directory.renameCodexAccount(
                    "cx-main",
                    "Main Renamed",
                    onError = { events.add("err:$it") },
                ) { events.add("codexRenamed") }
            }
            assertEquals("codexRenamed", next())
            val afterCodexRename = loadAccounts()
            assertEquals("Main Renamed", afterCodexRename.activeCodex)
            assertEquals(
                "Main Renamed",
                afterCodexRename.codexAccounts!!.options.first { it.accountId == "cx-main" }.label,
            )

            events.clear()
            onMain {
                directory.renameCodexAccount(
                    "cx-main",
                    "",
                    onError = { events.add("err:$it") },
                ) { events.add("codexCleared") }
            }
            assertEquals("codexCleared", next())
            val afterCodexClear = loadAccounts()
            assertEquals("main@example.com", afterCodexClear.activeCodex)
            assertEquals(
                "main@example.com",
                afterCodexClear.codexAccounts!!.options.first { it.accountId == "cx-main" }.label,
            )

            // Linear labels & assignee on lin-142.
            fun loadLin142(): LinearIssue {
                events.clear()
                onMain {
                    directory.loadLinearIssue(
                        "lin-142",
                        onError = { events.add("err:$it") },
                    ) { events.add(it ?: "null") }
                }
                val ev = nextNonLoaded("linearIssue")
                return ev as LinearIssue
            }

            val linBefore = loadLin142()
            assertEquals(listOf("l-1", "l-2"), linBefore.labelIds)
            assertEquals("u-1", linBefore.assigneeId)

            events.clear()
            onMain {
                directory.setLinearIssueLabels(
                    linBefore,
                    listOf("lbl-bug"),
                    onError = { events.add("err:$it") },
                ) { events.add("labelsSet") }
            }
            assertEquals("labelsSet", next())

            events.clear()
            onMain {
                directory.setLinearIssueAssignee(
                    linBefore,
                    "mem-maya",
                    onError = { events.add("err:$it") },
                ) { events.add("assigneeSet") }
            }
            assertEquals("assigneeSet", next())

            val linUpdated = loadLin142()
            assertEquals(listOf("lbl-bug"), linUpdated.labelIds)
            assertEquals(listOf("Bug"), linUpdated.labels)
            assertEquals("mem-maya", linUpdated.assigneeId)
            assertEquals("Maya Chen", linUpdated.assignee)

            events.clear()
            onMain {
                directory.setLinearIssueAssignee(
                    linUpdated,
                    null,
                    onError = { events.add("err:$it") },
                ) { events.add("assigneeCleared") }
            }
            assertEquals("assigneeCleared", next())

            val linUnassigned = loadLin142()
            assertNull(linUnassigned.assigneeId)
            assertNull(linUnassigned.assignee)
        } finally {
            events.clear()
            val reset = connect()
            awaitEvent("connected")
            onMain { reset.call("standin.resetAccounts") { events.add("resetAccounts") } }
            awaitEvent("resetAccounts")
            onMain { reset.call("standin.resetLinear") { events.add("resetLinear") } }
            awaitEvent("resetLinear")
        }
    }

    @Test
    fun round90LinearProjectsManagedServerWorkersTerminalKickoffAndRefreshUsageInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        assertEquals("busy-bot", busy.id)

        fun awaitEvent(): Any = nextNonLoaded("event")

        try {
            // Linear projects, project detail, project issues, invalid "all" workspace, and priority update.
            events.clear()
            onMain {
                directory.loadLinearProjects(onError = { events.add("err:$it") }) { events.add(it) }
            }
            val projects = (awaitEvent() as List<*>).filterIsInstance<LinearProjectSummary>()
            val proj1 = projects.single { it.id == "proj-1" }
            assertEquals("Q4 Checkout", proj1.name)
            assertEquals("lw-1", proj1.workspaceId)

            events.clear()
            onMain {
                directory.loadLinearProject(
                    "proj-1",
                    "lw-1",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val projectDetail = awaitEvent() as LinearProjectDetail
            assertEquals("proj-1", projectDetail.summary.id)
            assertEquals(listOf("Beta", "GA"), projectDetail.milestones)
            assertEquals("Tax rounding tests green", projectDetail.latestUpdate)

            events.clear()
            onMain {
                directory.loadLinearProjectIssues(
                    "proj-1",
                    "lw-1",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val projectIssues = (awaitEvent() as List<*>).filterIsInstance<LinearIssue>()
            val issue142 = projectIssues.single { it.identifier == "ENG-142" }
            assertEquals("lin-142", issue142.id)

            events.clear()
            onMain {
                directory.loadLinearProjectIssues(
                    "proj-1",
                    "all",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            assertEquals("err:Linear workspace unavailable", awaitEvent())

            events.clear()
            onMain {
                directory.setLinearIssuePriority(
                    issue142,
                    1,
                    onError = { events.add("err:$it") },
                ) { events.add("prioritySet") }
            }
            assertEquals("prioritySet", awaitEvent())

            events.clear()
            onMain {
                directory.loadLinearIssue(
                    "lin-142",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val reloaded142 = awaitEvent() as LinearIssue
            assertEquals(1, reloaded142.priority)
            assertEquals("Urgent", reloaded142.priorityLabel)

            // Managed server status (with and without terminal census) and deferred/forced update.
            assertTrue(MANAGED_SERVER_MOBILE in busy.host.capabilities)
            assertTrue(
                ManagedServerHost(
                    environmentId = "env-prod",
                    hostId = "runtime:env-prod",
                    label = "Build box",
                    available = true,
                ) in onMain { directory.managedServerHosts },
            )

            events.clear()
            onMain {
                directory.loadManagedServerStatus(
                    busy.host,
                    "env-prod",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val msStatus = awaitEvent() as ManagedServerStatus
            assertEquals("env-prod", msStatus.environmentId)
            assertEquals("ssh-prod", msStatus.sshTargetId)
            assertEquals("0.9.3", msStatus.activeVersion)
            assertEquals("0.9.2", msStatus.previousVersion)
            assertTrue(msStatus.rollbackAvailable)
            assertEquals(1, msStatus.terminalCount)
            assertEquals("0.9.5", msStatus.availableUpdateVersion)
            assertTrue(msStatus.offersUpdate)

            events.clear()
            onMain {
                directory.loadManagedServerStatus(
                    busy.host,
                    "env-prod",
                    skipTerminalCensus = true,
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val msStatusNoCensus = awaitEvent() as ManagedServerStatus
            assertEquals("env-prod", msStatusNoCensus.environmentId)
            assertNull(msStatusNoCensus.terminalCount)

            events.clear()
            onMain {
                directory.loadManagedServerStatus(
                    busy.host,
                    "ssh-prod",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val badSelectorErr = awaitEvent() as String
            assertTrue(
                "expected Unknown environment error, got: $badSelectorErr",
                badSelectorErr.contains("Unknown environment: ssh-prod"),
            )

            val control = connect()
            this.awaitEvent("connected")
            onMain {
                control.call(
                    "standin.setManagedServerDefer",
                    JSONObject().put("defer", true),
                    onError = { events.add("err:$it") },
                ) { events.add("deferSet") }
            }
            assertEquals("deferSet", awaitEvent())

            events.clear()
            onMain {
                directory.updateManagedServer(
                    busy.host,
                    "env-prod",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val deferred = awaitEvent() as ManagedServerUpdateOutcome.Deferred
            assertTrue(deferred.forceable)
            assertEquals(2, deferred.liveTerminalCount)
            assertEquals(ManagedServerDeferralConfirm.COUNTED, deferred.anywayConfirmation())

            events.clear()
            onMain {
                control.call(
                    "standin.setManagedServerDefer",
                    JSONObject()
                        .put("defer", true)
                        .put("code", "orcad_update_terminal_census_unavailable"),
                    onError = { events.add("err:$it") },
                ) { events.add("deferUncountedSet") }
            }
            assertEquals("deferUncountedSet", awaitEvent())

            events.clear()
            onMain {
                directory.updateManagedServer(
                    busy.host,
                    "env-prod",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val uncountedDeferred = awaitEvent() as ManagedServerUpdateOutcome.Deferred
            assertEquals(ManagedServerDeferralConfirm.UNCOUNTED, uncountedDeferred.anywayConfirmation())
            assertNull(uncountedDeferred.liveTerminalCount)

            events.clear()
            onMain {
                directory.updateManagedServer(
                    busy.host,
                    "env-prod",
                    pastLiveTerminals = true,
                    incumbentVersion = "0.9.3",
                    uncounted = true,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            assertEquals(
                ManagedServerUpdateOutcome.Applied("updated", "0.9.5"),
                awaitEvent(),
            )

            events.clear()
            onMain {
                control.call(
                    "standin.setManagedServerDefer",
                    JSONObject()
                        .put("defer", true)
                        .put("code", "orcad_update_chats_running"),
                    onError = { events.add("err:$it") },
                ) { events.add("deferChatsSet") }
            }
            assertEquals("deferChatsSet", awaitEvent())

            events.clear()
            onMain {
                directory.updateManagedServer(
                    busy.host,
                    "env-prod",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val chatsDeferred = awaitEvent() as ManagedServerUpdateOutcome.Deferred
            assertNull(chatsDeferred.anywayConfirmation())

            // Workers auto-close / keep-open.
            assertTrue(WORKER_KEEP_OPEN in busy.host.capabilities)
            events.clear()
            onMain {
                directory.setWorkerKeepOpen(
                    busy.host,
                    keep = true,
                    sessionId = "question-chat",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val keptState = awaitEvent() as WorkerAutoCloseState
            assertTrue(keptState.keepOpen)

            events.clear()
            onMain {
                directory.getWorkerAutoClose(
                    busy.host,
                    sessionId = "question-chat",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val readKeptState = awaitEvent() as WorkerAutoCloseState
            assertTrue(readKeptState.keepOpen)

            events.clear()
            onMain {
                directory.setWorkerKeepOpen(
                    busy.host,
                    keep = false,
                    sessionId = "question-chat",
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val releasedState = awaitEvent() as WorkerAutoCloseState
            assertFalse(releasedState.keepOpen)

            // Terminal inspectProcess.
            events.clear()
            onMain {
                directory.inspectTerminalProcess(
                    busy.host,
                    "term_1",
                    includeForegroundCommandLines = true,
                    onError = { events.add("err:$it") },
                ) { events.add(it ?: "null") }
            }
            val procInfo = awaitEvent() as TerminalProcessInfo
            assertEquals("npm", procInfo.command)
            assertEquals(listOf("npm run dev", "vite"), procInfo.children)

            // Bot kickoff retry.
            events.clear()
            onMain {
                directory.retryBotKickoff(
                    busy,
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            assertEquals(true, awaitEvent())

            // Accounts explicit refreshUsage with refreshProvider.
            events.clear()
            onMain {
                directory.loadAccountsList(
                    refreshUsage = true,
                    refreshProvider = "claude",
                    onError = { events.add("err:$it") },
                ) { events.add(it) }
            }
            val refreshedAccounts = awaitEvent() as AccountsOverview
            assertNotNull(refreshedAccounts.claudeAccounts)
            assertEquals("Work Claude", refreshedAccounts.activeClaude)
        } finally {
            events.clear()
            val reset = connect()
            this.awaitEvent("connected")
            onMain { reset.call("standin.resetLinear") { events.add("resetLinear") } }
            this.awaitEvent("resetLinear")
            onMain { reset.call("standin.resetManagedServer") { events.add("resetManagedServer") } }
            this.awaitEvent("resetManagedServer")
            onMain { reset.call("standin.resetWorkers") { events.add("resetWorkers") } }
            this.awaitEvent("resetWorkers")
        }
    }

    private fun standinCall(client: OrcaClient, method: String, params: JSONObject? = null): JSONObject {
        val replies = LinkedBlockingQueue<Any>()
        onMain {
            client.call(
                method,
                params,
                onError = { replies.add("err:$it") },
            ) { replies.add(it) }
        }
        return when (val reply = replies.poll(10, TimeUnit.SECONDS)) {
            is JSONObject -> reply
            null -> error("$method timed out")
            else -> error("$method failed: $reply")
        }
    }

    private fun currentRequestsStats(control: OrcaClient, sessionId: String): JSONObject =
        standinCall(control, "standin.getCurrentRequestsStats", JSONObject().put("sessionId", sessionId))

    private fun awaitState(timeoutMs: Long = 10_000L, description: String, check: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (check()) return
            events.poll(50, TimeUnit.MILLISECONDS)
        }
        assertTrue("Timed out waiting for $description", check())
    }

    private fun withCurrentRequestsMode(
        mode: String,
        sessionId: String,
        body: (busy: Bot, control: OrcaClient) -> Unit,
    ) {
        val busy = directory().bot("Busy bot").bot
        val control = connect()
        awaitEvent("connected")
        try {
            standinCall(control, "standin.resetCurrentRequests")
            standinCall(
                control,
                "standin.setCurrentRequestsMode",
                JSONObject().put("mode", mode).put("sessionId", sessionId),
            )
            body(busy, control)
        } finally {
            standinCall(control, "standin.resetCurrentRequests")
        }
    }

    @Test
    fun currentRequestsSubagentApprovalResolvesAndClearsInterop() {
        withCurrentRequestsMode("subagent-approval", "quiet-chat") { busy, control ->
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "subagent approval prompt") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests && chat.prompt is Prompt.Approve }
                }
                val approval = (onMain { chat.prompt } as Prompt.Approve).approval
                assertEquals("p-sub-1", approval.itemId)
                onMain { chat.answer(approval, true) }
                awaitState(description = "subagent approval cleared") {
                    onMain { !chat.awaitingCurrentRequests && chat.prompt == null }
                }
                assertTrue(currentRequestsStats(control, "quiet-chat").getInt("calls") >= 2)
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun currentRequestsChunkedEmojiReassemblesIntactInterop() {
        withCurrentRequestsMode("chunked-emoji", "quiet-chat") { busy, control ->
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "chunked emoji question") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests && chat.prompt is Prompt.Question }
                }
                val question = onMain { chat.prompt } as Prompt.Question
                assertEquals("q-emoji", question.itemId)
                val promptText = question.asks.single().prompt
                assertTrue("rocket emoji should be intact across chunk boundary", promptText.contains("\uD83D\uDE80"))
                assertFalse("chunk boundary must not introduce replacement char", promptText.contains('\uFFFD'))
                assertTrue(currentRequestsStats(control, "quiet-chat").getInt("calls") >= 2)
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun currentRequestsRestartOnceFollowsNewVersionInterop() {
        withCurrentRequestsMode("restart-once", "question-chat") { busy, control ->
            val chat = chat(busy) { open("question-chat") }
            try {
                awaitState(description = "prompt after restart directive") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests && chat.prompt is Prompt.Question }
                }
                val stats = currentRequestsStats(control, "question-chat")
                assertTrue(stats.getInt("calls") >= 2)
                assertTrue(stats.getJSONArray("versions").length() >= 2)
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun currentRequestsEmptyOverrideClearsStaleApprovalInterop() {
        withCurrentRequestsMode("empty-override", "quiet-chat") { busy, control ->
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "authoritative empty currentRequests") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests }
                }
                assertNull(onMain { chat.prompt })
                assertTrue(currentRequestsStats(control, "quiet-chat").getInt("calls") >= 1)
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun currentRequestsPermanentMethodNotFoundDoesNotRetryInterop() {
        withCurrentRequestsMode("permanent-method-not-found", "quiet-chat") { busy, control ->
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "initial method_not_found currentRequests call") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests } &&
                        currentRequestsStats(control, "quiet-chat").getInt("calls") >= 1
                }
                Thread.sleep(1500L)
                assertEquals(1, currentRequestsStats(control, "quiet-chat").getInt("calls"))
                assertNull(onMain { chat.problem })
                assertFalse(onMain { chat.awaitingCurrentRequests })
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun currentRequestsPermanentCorruptDoesNotRetryInterop() {
        withCurrentRequestsMode("permanent-corrupt", "quiet-chat") { busy, control ->
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "initial corrupt currentRequests call") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests } &&
                        currentRequestsStats(control, "quiet-chat").getInt("calls") >= 1
                }
                Thread.sleep(1500L)
                assertEquals(1, currentRequestsStats(control, "quiet-chat").getInt("calls"))
                assertNull(onMain { chat.problem })
                assertFalse(onMain { chat.awaitingCurrentRequests })
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun currentRequestsTransientOnceRetriesAndSucceedsInterop() {
        withCurrentRequestsMode("transient-once", "question-chat") { busy, control ->
            val chat = chat(busy) { open("question-chat") }
            try {
                awaitState(description = "prompt after transient currentRequests retry") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests && chat.prompt is Prompt.Question }
                }
                assertTrue(currentRequestsStats(control, "question-chat").getInt("calls") >= 2)
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun currentRequestsLegacyNoMarkerFallsBackToStatePromptInterop() {
        withCurrentRequestsMode("legacy-no-marker", "question-chat") { busy, control ->
            val chat = chat(busy) { open("question-chat") }
            try {
                awaitState(description = "legacy fallback prompt without marker") {
                    onMain { chat.loaded && !chat.awaitingCurrentRequests && chat.prompt is Prompt.Question }
                }
                assertEquals(0, currentRequestsStats(control, "question-chat").getInt("calls"))
            } finally {
                onMain { chat.close() }
            }
        }
    }

    @Test
    fun round92BotMetadataAutomationsStackedPrSshVaultProjectsAndSkillsInterop() {
        fun awaitResult(
            label: String,
            start: (onError: (String) -> Unit, onDone: (Any) -> Unit) -> Unit,
        ): Any {
            val replies = LinkedBlockingQueue<Any>()
            onMain { start({ replies.add("err:$it") }, { replies.add(it) }) }
            val reply = replies.poll(10, TimeUnit.SECONDS) ?: error("$label timed out")
            if (reply is String && reply.startsWith("err:")) error("$label failed: $reply")
            return reply
        }

        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val watch = directory.bot("Watch").bot
        val slow = directory.bot("Slow bot").bot
        val project = checkNotNull(onMain { directory.projects }).single()

        events.clear()
        val control = connect()
        awaitEvent("connected")

        try {
            // Bot.{agent, firstRun, remoteOfferKickoff} and Bot.toJson() omission/round-trip.
            assertEquals("claude", busy.agent)
            assertTrue(busy.firstRun)
            assertTrue(busy.remoteOfferKickoff)
            val busyJson = busy.toJson()
            assertEquals("claude", busyJson.optString("agent"))
            assertTrue(busyJson.optBoolean("firstRun"))
            assertTrue(busyJson.optBoolean("remoteOfferKickoff"))
            assertEquals(busy, Bot.parse(JSONObject(busyJson.toString()), busy.host))

            assertFalse(watch.firstRun)
            assertFalse(watch.remoteOfferKickoff)
            val watchJson = watch.toJson()
            assertFalse(watchJson.has("firstRun"))
            assertFalse(watchJson.has("remoteOfferKickoff"))
            assertEquals(watch, Bot.parse(JSONObject(watchJson.toString()), watch.host))

            assertFalse(slow.firstRun)
            assertFalse(slow.remoteOfferKickoff)
            val slowJson = slow.toJson()
            assertFalse(slowJson.has("firstRun"))
            assertFalse(slowJson.has("remoteOfferKickoff"))
            assertEquals(slow, Bot.parse(JSONObject(slowJson.toString()), slow.host))

            assertTrue(BotDirectory.SKILLS_DISCOVER_COMPACT in busy.host.capabilities)
            assertTrue(BotDirectory.SKILLS_DISCOVER_WORKSPACE in busy.host.capabilities)

            // automation.list, automation.show, and automation.create.
            val automationsBefore = awaitResult("automation.list (before)") { onError, onDone ->
                directory.loadAutomations(busy.host, onError, onDone)
            } as AutomationListView
            assertEquals(1, automationsBefore.orphanCount)
            assertTrue(
                automationsBefore.items.any {
                    it.id == "auto" && it.name == "Morning report" && it.ownerLabel == "This computer"
                },
            )

            val autoDetail = awaitResult("automation.show (auto)") { onError, onDone ->
                directory.showAutomation(busy.host, "auto", onError, onDone)
            } as AutomationDetail
            assertEquals("auto", autoDetail.id)
            assertEquals("Morning report", autoDetail.name)
            assertEquals("This computer", autoDetail.ownerLabel)

            val created = awaitResult("automation.create") { onError, onDone ->
                directory.createAutomation(
                    host = busy.host,
                    bot = busy,
                    name = "Evening check",
                    prompt = "Summarize open PRs.",
                    rrule = "FREQ=DAILY;BYHOUR=18;BYMINUTE=0",
                    onError = onError,
                    onDone = onDone,
                )
            } as AutomationDetail
            assertEquals("Evening check", created.name)
            assertEquals("Summarize open PRs.", created.prompt)
            assertEquals("claude", created.agentId)
            assertEquals("FREQ=DAILY;BYHOUR=18;BYMINUTE=0", created.rrule)
            assertTrue(created.enabled)

            val automationsAfter = awaitResult("automation.list (after)") { onError, onDone ->
                directory.loadAutomations(busy.host, onError, onDone)
            } as AutomationListView
            assertEquals(1, automationsAfter.orphanCount)
            assertTrue(
                automationsAfter.items.any {
                    it.id == created.id && it.name == "Evening check" && it.ownerLabel == "This computer"
                },
            )

            val createdDetail = awaitResult("automation.show (created)") { onError, onDone ->
                directory.showAutomation(busy.host, created.id, onError, onDone)
            } as AutomationDetail
            assertEquals(created.id, createdDetail.id)
            assertEquals("Evening check", createdDetail.name)
            assertEquals("This computer", createdDetail.ownerLabel)

            // hostedReview.detectProvider, stackedCreationSupported, and hostedReview.createStacked.
            val provider = awaitResult("hostedReview.detectProvider") { onError, onDone ->
                directory.detectHostedReviewProvider(project, onError, onDone)
            } as String
            assertEquals("github", provider)

            val eligibility = awaitResult("hostedReview.getCreationEligibility") { onError, onDone ->
                directory.loadPrCreationEligibility(project, git = null, onError = onError, onResult = onDone)
            } as PrCreationEligibility
            assertEquals("github", eligibility.provider)
            assertTrue(eligibility.stackedCreationSupported)

            val stackedBase = if (project.branch == "main") "feat/stack-base" else "main"
            val stacked = awaitResult("hostedReview.createStacked") { onError, onDone ->
                directory.createStackedPr(
                    project = project,
                    base = stackedBase,
                    title = "Add tax rounding tests",
                    body = "Stacked on #42.",
                    draft = true,
                    provider = provider,
                    onError = onError,
                    onDone = onDone,
                )
            } as StackedPrCreated
            assertEquals(99, stacked.number)
            assertEquals(2, stacked.stackNumber)
            assertEquals(42, stacked.parentReview)
            assertEquals("https://github.com/dev/shop/pull/99", stacked.url)

            val sameBranchError = awaitError("hostedReview.createStacked (same branch)") { onError, onDone ->
                directory.createStackedPr(
                    project = project,
                    base = "main",
                    title = "Add tax rounding tests",
                    body = "Stacked on #42.",
                    draft = true,
                    provider = provider,
                    head = "main",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(
                "expected same-branch error, got: $sameBranchError",
                sameBranchError.contains("same", ignoreCase = true),
            )

            val normalizedStacked = awaitResult("hostedReview.createStacked (normalized refs)") { onError, onDone ->
                directory.createStackedPr(
                    project = project,
                    base = "origin/main",
                    title = "Add tax rounding tests",
                    body = "Stacked on #42.",
                    draft = true,
                    provider = provider,
                    head = "refs/heads/origin/feat",
                    onError = onError,
                    onDone = onDone,
                )
            } as StackedPrCreated
            assertEquals(99, normalizedStacked.number)

            val qualifiedSameBranchError = awaitError("hostedReview.createStacked (qualified same branch)") { onError, onDone ->
                directory.createStackedPr(
                    project = project,
                    base = "main",
                    title = "Add tax rounding tests",
                    body = "Stacked on #42.",
                    draft = true,
                    provider = provider,
                    head = "refs/remotes/origin/main",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(
                "expected same-branch error for qualified ref, got: $qualifiedSameBranchError",
                qualifiedSameBranchError.contains("same", ignoreCase = true),
            )

            // ssh.listRemovedTargetLabels and ssh.listTargets fallback when summaries are missing.
            val removedLabelsRaw = awaitResult("ssh.listRemovedTargetLabels") { onError, onDone ->
                directory.loadRemovedSshTargetLabels(busy.host, onError, onDone)
            } as Map<*, *>
            val removedLabels = removedLabelsRaw.entries.associate { (k, v) -> k.toString() to v.toString() }
            assertEquals(mapOf("ssh-old" to "Retired staging box"), removedLabels)

            standinCall(control, "standin.setSshSummariesMissing", JSONObject().put("missing", true))
            val fallbackTargets = (awaitResult("ssh.listTargets fallback") { onError, onDone ->
                directory.loadSshTargets(busy.host, onError, onDone)
            } as List<*>).filterIsInstance<SshTargetSummary>()
            assertTrue(fallbackTargets.any { it.id == "ssh-prod" && it.label == "Build box" })
            assertTrue(fallbackTargets.any { it.id == "ssh-lab" && it.label == "Home lab" })

            // aiVault.searchStatus.
            val vaultStatus = awaitResult("aiVault.searchStatus") { onError, onDone ->
                directory.loadVaultSearchStatus(busy.host, onError) { onDone(it ?: "null") }
            } as VaultSearchStatus
            assertTrue(vaultStatus.enabled)
            assertEquals("current", vaultStatus.phase)
            assertEquals(42, vaultStatus.filesIndexed)
            assertEquals(318, vaultStatus.messagesIndexed)

            // project.list and projectGroup.list.
            val orcaProjects = (awaitResult("project.list") { onError, onDone ->
                directory.loadOrcaProjects(busy.host, onError, onDone)
            } as List<*>).filterIsInstance<OrcaProjectSummary>()
            val shopProject = orcaProjects.single { it.id == "proj-shop" }
            assertEquals("Shop", shopProject.displayName)
            assertEquals("SHP", shopProject.shortCode)
            assertEquals("git", shopProject.kind)
            assertEquals(listOf("r-shop"), shopProject.sourceRepoIds)

            val projectGroups = (awaitResult("projectGroup.list") { onError, onDone ->
                directory.loadProjectGroups(busy.host, onError, onDone)
            } as List<*>).filterIsInstance<OrcaProjectGroup>()
            val coreGroup = projectGroups.single { it.id == "pg-core" }
            assertEquals("Core apps", coreGroup.name)

            // skills.discover with compact = true and compact = false.
            val compactSkills = (awaitResult("skills.discover compact=true") { onError, onDone ->
                directory.discoverSkills(busy.host, compact = true, onError = onError, onDone = onDone)
            } as List<*>).filterIsInstance<SkillSummary>()
            assertTrue(compactSkills.isNotEmpty())
            assertTrue(compactSkills.any { it.name == "ship-check" && it.root == "/workspace/.orca/skills" })

            val fullSkills = (awaitResult("skills.discover compact=false") { onError, onDone ->
                directory.discoverSkills(busy.host, compact = false, onError = onError, onDone = onDone)
            } as List<*>).filterIsInstance<SkillSummary>()
            assertTrue(fullSkills.isNotEmpty())
            assertTrue(fullSkills.any { it.name == "ship-check" && it.root == "/workspace/.orca/skills" })

            val folderSkills = awaitValue<List<SkillSummary>>("skills.discover folder workspace") { onError, onDone ->
                directory.discoverSkills(
                    host = busy.host,
                    worktreeId = "folder:fw-notes",
                    compact = true,
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(folderSkills.isNotEmpty())
            assertTrue(folderSkills.any { it.name == "ship-check" && it.root == "/workspace/.orca/skills" })
        } finally {
            standinCall(control, "standin.resetAutomations")
            standinCall(control, "standin.setSshSummariesMissing", JSONObject().put("missing", false))
        }
    }

    private fun <T> awaitValue(
        label: String,
        start: (onError: (String) -> Unit, onDone: (T) -> Unit) -> Unit,
    ): T {
        val done = CountDownLatch(1)
        val valueRef = AtomicReference<T>()
        val errorRef = AtomicReference<String?>()
        onMain {
            start(
                { err ->
                    errorRef.set(err)
                    done.countDown()
                },
                { value ->
                    valueRef.set(value)
                    done.countDown()
                },
            )
        }
        if (!done.await(10, TimeUnit.SECONDS)) error("$label timed out")
        errorRef.get()?.let { error("$label failed: $it") }
        return valueRef.get()
    }

    private fun awaitError(
        label: String,
        start: (onError: (String) -> Unit, onDone: (Any?) -> Unit) -> Unit,
    ): String {
        val done = CountDownLatch(1)
        val errorRef = AtomicReference<String?>()
        val unexpectedRef = AtomicReference<Any?>()
        onMain {
            start(
                { err ->
                    errorRef.set(err)
                    done.countDown()
                },
                { value ->
                    unexpectedRef.set(value)
                    done.countDown()
                },
            )
        }
        if (!done.await(10, TimeUnit.SECONDS)) error("$label timed out")
        assertNull("$label unexpectedly succeeded with ${unexpectedRef.get()}", unexpectedRef.get())
        return checkNotNull(errorRef.get()) { "$label did not produce an error" }
    }

    @Test
    fun round93HostPreflightAvailabilityArtifactsSetupsFoldersSlackTitlesAndEarlierOpsInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot

        assertTrue(AGENT_AVAILABILITY_PHONE_CAP in busy.host.capabilities)
        assertTrue(AI_VAULT_TITLES_CAP in busy.host.capabilities)

        try {
            // host.platform, host.gitBash.isAvailable, host.pwsh.isAvailable, host.wsl.isAvailable, host.wsl.listDistros.
            val platform = checkNotNull(
                awaitValue<HostPlatformInfo?>("host.platform") { onError, onDone ->
                    directory.loadHostPlatform(busy.host, onError, onDone)
                },
            )
            assertEquals("darwin", platform.platform)
            assertFalse(platform.isWindows)
            assertEquals("macOS", platform.displayLabel)

            val gitBashAvailable = awaitValue<Boolean>("host.gitBash.isAvailable") { onError, onDone ->
                directory.loadHostGitBashAvailable(busy.host, onError, onDone)
            }
            assertFalse(gitBashAvailable)

            val pwshAvailable = awaitValue<Boolean>("host.pwsh.isAvailable") { onError, onDone ->
                directory.loadHostPwshAvailable(busy.host, onError, onDone)
            }
            assertFalse(pwshAvailable)

            val wslAvailable = awaitValue<Boolean>("host.wsl.isAvailable") { onError, onDone ->
                directory.loadHostWslAvailable(busy.host, onError, onDone)
            }
            assertFalse(wslAvailable)

            val wslDistros = awaitValue<List<String>>("host.wsl.listDistros") { onError, onDone ->
                directory.loadHostWslDistros(busy.host, onError, onDone)
            }
            assertEquals(emptyList<String>(), wslDistros)

            // preflight.check, preflight.detectAgents, preflight.detectRemoteAgents, preflight.refreshAgents.
            val preflight = checkNotNull(
                awaitValue<PreflightCheckStatus?>("preflight.check") { onError, onDone ->
                    directory.loadPreflightCheck(busy.host, force = false, onError = onError, onDone = onDone)
                },
            )
            assertEquals(CliToolStatus(installed = true), preflight.git)
            assertEquals(CliToolStatus(installed = true, authenticated = true), preflight.gh)
            assertEquals(CliToolStatus(installed = true, authenticated = false), preflight.glab)

            val detectedAgents = awaitValue<AgentDetectionResult>("preflight.detectAgents") { onError, onDone ->
                directory.detectAgents(busy.host, onError = onError, onDone = onDone)
            }
            assertEquals(listOf("claude", "codex"), detectedAgents.agents)

            val remoteAgents = awaitValue<AgentDetectionResult>("preflight.detectRemoteAgents") { onError, onDone ->
                directory.detectRemoteAgents(
                    host = busy.host,
                    connectionId = "ssh-prod",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertEquals(listOf("claude"), remoteAgents.agents)

            val refreshedAgents = checkNotNull(
                awaitValue<AgentRefreshResult?>("preflight.refreshAgents") { onError, onDone ->
                    directory.refreshAgents(busy.host, userInitiated = true, onError = onError, onDone = onDone)
                },
            )
            assertTrue(refreshedAgents.shellHydrationOk)
            assertEquals(listOf("claude", "codex"), refreshedAgents.agents)
            assertEquals(listOf("/opt/homebrew/bin"), refreshedAgents.addedPathSegments)
            assertEquals("login-shell", refreshedAgents.pathSource)
            assertEquals("none", refreshedAgents.pathFailureReason)

            // agentSession.agents.
            val registeredAgents = awaitValue<List<RegisteredAgentInfo>>("agentSession.agents") { onError, onDone ->
                directory.loadRegisteredAgents(busy.host, onError, onDone)
            }
            assertEquals(listOf("claude", "codex"), registeredAgents.map { it.agent })
            val claudeInfo = registeredAgents.single { it.agent == "claude" }
            val codexInfo = registeredAgents.single { it.agent == "codex" }
            assertTrue(claudeInfo.capabilities.imagePrompts)
            assertEquals("orca", claudeInfo.capabilities.approvalEnforcement)
            assertFalse(codexInfo.capabilities.imagePrompts)
            assertTrue(codexInfo.capabilities.mcpServers)
            assertEquals("provider", codexInfo.capabilities.approvalEnforcement)

            // agentSession.subscribeAvailability streaming via directory.ensureAvailabilityFeed.
            onMain { directory.ensureAvailabilityFeed(busy.host) }
            awaitState(description = "agent availability feed") {
                onMain {
                    val entries = directory.agentAvailability(busy.host.id)
                    entries.any { it.agent == "claude" && it.state == "available" } &&
                        entries.any { it.agent == "codex" && it.state == "available" }
                }
            }
            val availability = onMain { directory.agentAvailability(busy.host.id) }
            assertTrue(availability.any { it.agent == "claude" && it.state == "available" && it.chatProgram == "available" })
            assertTrue(availability.any { it.agent == "codex" && it.state == "available" && it.chatProgram == "available" })

            // projectHostSetup.list.
            val setups = awaitValue<List<ProjectHostSetupSummary>>("projectHostSetup.list") { onError, onDone ->
                directory.loadProjectHostSetups(busy.host, onError, onDone)
            }
            val shopSetup = setups.single { it.id == "phs-1" }
            assertEquals("ready", shopSetup.setupState)
            assertEquals("proj-shop", shopSetup.projectId)
            assertEquals("r-shop", shopSetup.repoId)

            // folderWorkspace.list.
            val folders = awaitValue<List<FolderWorkspaceSummary>>("folderWorkspace.list") { onError, onDone ->
                directory.loadFolderWorkspaces(busy.host, onError, onDone)
            }
            val notesFolder = folders.single { it.id == "fw-notes" }
            assertEquals("Notes", notesFolder.name)
            assertTrue(notesFolder.isPinned)

            // mobileRelay.projectSections.
            val catalog = checkNotNull(
                awaitValue<MobileProjectSectionsCatalog?>("mobileRelay.projectSections") { onError, onDone ->
                    directory.loadMobileProjectSections(onError, onDone)
                },
            )
            assertEquals("manual", catalog.projectOrderBy)
            assertTrue(catalog.projects.any { it.id == "proj-shop" })
            assertTrue(catalog.projectGroups.any { it.id == "pg-core" })
            assertEquals("ready", catalog.setups.single { it.id == "phs-1" }.setupState)

            // artifacts.mobileAvailability and artifacts.mobileList.
            val artifactsAvailable = awaitValue<Boolean>("artifacts.mobileAvailability") { onError, onDone ->
                directory.loadArtifactsAvailability(onError, onDone)
            }
            assertTrue(artifactsAvailable)

            val artifactPage = awaitValue<ArtifactListPage?>("artifacts.mobileList") { onError, onDone ->
                directory.loadArtifacts(onError = onError, onDone = onDone)
            }
            val okPage = artifactPage as? ArtifactListPage.Ok
                ?: error("Expected ArtifactListPage.Ok, got $artifactPage")
            assertTrue(okPage.artifacts.any { it.displayName == "Checkout Spec" && it.slug == "checkout-spec" })

            // aiVault.resolveSessionTitles.
            val vaultSessions = awaitValue<List<VaultSession>>("aiVault.listSessions") { onError, onDone ->
                directory.loadVaultSessions(onError = onError, onSessions = onDone)
            }
            assertTrue(vaultSessions.isNotEmpty())
            val resolvedTitles = awaitValue<List<VaultResolvedTitle>>("aiVault.resolveSessionTitles") { onError, onDone ->
                directory.resolveVaultSessionTitles(busy.host, vaultSessions, onError, onDone)
            }
            assertTrue(resolvedTitles.isNotEmpty())
            assertTrue(resolvedTitles.any { it.title == "Checkout tax refactor" && it.kind == "named" })

            // connector.slackMirror.status via BotDirectory.
            val dirSlackMirror = checkNotNull(
                awaitValue<SlackMirrorState?>("connector.slackMirror.status (directory)") { onError, onDone ->
                    directory.loadSlackMirrorStatus(busy.host, "quiet-chat", onError, onDone)
                },
            )
            assertEquals("eng-alerts", dirSlackMirror.channelName)
            assertFalse(dirSlackMirror.customize)

            // agentSession.earlierOperations and connector.slackMirror.status via BotChat.
            onMain { directory.stop() }
            events.clear()
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "quiet-chat loaded") {
                    onMain { chat.loaded && chat.sessionId != null }
                }
                val earlierOps = awaitValue<EarlierOperationsResult>("agentSession.earlierOperations") { onError, onDone ->
                    chat.lookupEarlierOperations(
                        operationIds = listOf("op-1"),
                        beforeSequence = 10L,
                        onError = onError,
                        onResult = onDone,
                    )
                }
                assertEquals(
                    EarlierOperationsResult(earliestSequence = 1L, supportsFromSequence = true),
                    earlierOps,
                )

                onMain { chat.loadSlackMirrorStatus() }
                awaitState(description = "BotChat slack mirror status") {
                    onMain { chat.slackMirror?.channelName == "eng-alerts" }
                }
                assertEquals("eng-alerts", onMain { chat.slackMirror?.channelName })
                assertEquals(false, onMain { chat.slackMirror?.customize })
            } finally {
                onMain { chat.close() }
            }
        } finally {
            onMain { directory.stop() }
        }
    }

    @Test
    fun round94RelayedWorktreesModelCatalogCreateSupportHandoffGitIgnoredWorkerDockTabsMarkdownSharedBotsVaultHandoffAndIconsInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val farHostId = checkNotNull(directory.bot("Far bot").bot.host.id)
        val project = checkNotNull(onMain { directory.projects }).single()

        events.clear()
        val control = connect()
        awaitEvent("connected")

        try {
            // mobileRelay.hosts.worktrees and mobileRelay.hosts.unwatchRows.
            assertEquals("runtime:other", farHostId)
            val relayed = awaitValue<RelayedWorktreesResult>("mobileRelay.hosts.worktrees") { onError, onDone ->
                directory.loadRelayedHostWorktrees(farHostId, onError, onDone)
            }
            assertFalse(relayed.tooLarge)
            val farWorktrees = checkNotNull(relayed.worktrees)
            assertTrue(farWorktrees.any { it.worktreeId == "w-far-1" && it.displayName == "Infra deploy" })

            awaitValue<Unit>("mobileRelay.hosts.unwatchRows") { onError, onDone ->
                directory.unwatchRelayedHostRows(onError) { onDone(Unit) }
            }

            // agentSession.modelCatalog.
            val modelCatalog = checkNotNull(
                awaitValue<ModelCatalogResult?>("agentSession.modelCatalog") { onError, onDone ->
                    directory.loadModelCatalog(busy.host, agent = "claude", onError = onError, onDone = onDone)
                },
            )
            assertEquals("probe", modelCatalog.origin)
            assertEquals(listOf("claude-sonnet-4-6", "claude-opus-4-6"), modelCatalog.models.map { it.id })

            // agentSession.createSupport.
            val createSupport = checkNotNull(
                awaitValue<AgentCreateSupport?>("agentSession.createSupport") { onError, onDone ->
                    directory.loadAgentCreateSupport(project, agent = "claude", onError = onError, onDone = onDone)
                },
            )
            assertTrue(createSupport.supported)
            assertNull(createSupport.reason)

            // git.checkIgnored.
            val ignored = awaitValue<Set<String>>("git.checkIgnored") { onError, onDone ->
                directory.checkGitIgnored(project, listOf("dist", "src"), onError, onDone)
            }
            assertEquals(setOf("dist"), ignored)

            // session.tabs.list and markdown.readTab.
            val tabs = awaitValue<List<SessionTabSummary>>("session.tabs.list") { onError, onDone ->
                directory.loadSessionTabs(project, onError, onDone)
            }
            val mdTab = tabs.single { it.id == "tab-md-1" }
            assertEquals("PLAN.md", mdTab.title)
            assertEquals("markdown", mdTab.type)

            val doc = awaitValue<MarkdownTabDocument>("markdown.readTab") { onError, onDone ->
                directory.readMarkdownTab(project, mdTab.id, onError, onDone)
            }
            assertEquals("tab-md-1", doc.tabId)
            assertEquals("content:52:0123456789abcdef", doc.version)
            assertTrue(doc.content.contains("# Q4 Checkout Plan"))

            // sharedBots.phone.list, sharedBots.phone.accept, and sharedBots.phone.decline.
            val sharedInitial = awaitValue<SharedBotsPhoneList>("sharedBots.phone.list (initial)") { onError, onDone ->
                directory.loadSharedBots(onError, onDone)
            }
            assertTrue(sharedInitial.shares.any { it.shareId == "sh-1" && it.botName == "Deploy Helper" })
            assertTrue(sharedInitial.requests.any { it.shareId == "sh-req-1" && it.botName == "Triage Bot" })

            val accepted = awaitValue<Boolean>("sharedBots.phone.accept") { onError, onDone ->
                directory.answerSharedBot("sh-req-1", accept = true, onError = onError, onDone = onDone)
            }
            assertTrue(accepted)

            val sharedAfterAccept = awaitValue<SharedBotsPhoneList>("sharedBots.phone.list (after accept)") { onError, onDone ->
                directory.loadSharedBots(onError, onDone)
            }
            assertTrue(sharedAfterAccept.shares.any { it.shareId == "sh-req-1" && it.botName == "Triage Bot" })
            assertTrue(sharedAfterAccept.requests.none { it.shareId == "sh-req-1" })

            standinCall(control, "standin.resetSharedBots")
            val declined = awaitValue<Boolean>("sharedBots.phone.decline") { onError, onDone ->
                directory.answerSharedBot("sh-req-1", accept = false, onError = onError, onDone = onDone)
            }
            assertTrue(declined)

            val sharedAfterDecline = awaitValue<SharedBotsPhoneList>("sharedBots.phone.list (after decline)") { onError, onDone ->
                directory.loadSharedBots(onError, onDone)
            }
            assertTrue(sharedAfterDecline.shares.none { it.shareId == "sh-req-1" })
            assertTrue(sharedAfterDecline.requests.none { it.shareId == "sh-req-1" })

            // aiVault.prepareSessionHandoffPrompt.
            val vaultSessions = awaitValue<List<VaultSession>>("aiVault.listSessions") { onError, onDone ->
                directory.loadVaultSessions(onError = onError, onSessions = onDone)
            }
            val vaultSession = vaultSessions.first { !it.filePath.isNullOrBlank() }
            val handoffPrompts = awaitValue<AiVaultHandoffPrompts>("aiVault.prepareSessionHandoffPrompt") { onError, onDone ->
                directory.prepareVaultHandoffPrompt(busy.host, vaultSession, onError = onError, onDone = onDone)
            }
            assertEquals("Continue fixing tax rounding in checkout.", handoffPrompts.focused)
            assertTrue(handoffPrompts.full.orEmpty().contains("Continue fixing tax rounding in checkout."))

            // repo.list (icon IDs) and sidebarInputs.repoIcons.
            awaitValue<Unit>("repo.list") { _, onDone ->
                directory.loadRepos { onDone(Unit) }
            }
            assertEquals("icon-shop-1", onMain { directory.repoIconIds["local|r-shop"] })
            val repoIcons = awaitValue<Map<String, String>>("sidebarInputs.repoIcons") { onError, onDone ->
                directory.loadRepoIcons(listOf("icon-shop-1", "missing-icon"), onError, onDone)
            }
            val shopIcon = checkNotNull(repoIcons["icon-shop-1"])
            assertTrue("expected PNG data URL, got: $shopIcon", shopIcon.startsWith("data:image/png;base64,"))
            assertFalse("missing-icon" in repoIcons)

            // orchestration.workerDockSubscribe (streaming) and agentSession.handoffStatus via BotChat.
            onMain { directory.stop() }
            events.clear()
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "quiet-chat loaded with worker dock subscription") {
                    onMain { chat.loaded && chat.sessionId != null && chat.workers.any { it.id == "ctx-codex-1" } }
                }
                assertNull(onMain { chat.problem })
                assertTrue(onMain { chat.workers }.any { it.id == "ctx-codex-1" && it.title == "Fix login tests" })

                onMain { chat.loadHandoffStatus() }
                awaitState(description = "BotChat handoff status") {
                    onMain { chat.handoffStatus != null }
                }
                val handoff = checkNotNull(onMain { chat.handoffStatus })
                assertEquals("native", handoff.owner)
                assertEquals("idle", handoff.phase)
                assertEquals("idle", handoff.stage)
                assertNull(handoff.direction)
                assertNull(handoff.error)
            } finally {
                onMain { chat.close() }
            }
            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        } finally {
            standinCall(control, "standin.resetSharedBots")
            onMain { directory.stop() }
        }
    }

    @Test
    fun round95ReadOnlyRpcParityInterop() {
        val directory = directory()
        val primary = directory.bot("Busy bot").bot.host
        val w1Project = checkNotNull(onMain { directory.projects }).single { it.id == "w1" }
        events.clear()

        try {
            // agent.{list,show,read}.
            val agentList = awaitValue<AgentListResult>("agent.list") { onError, onDone ->
                directory.loadAgentConversations(primary, onError = onError, onDone = onDone)
            }
            assertTrue(agentList.agents.isNotEmpty())
            assertTrue(agentList.agents.any { it.orcaSessionId == "question-chat" })

            val agentShow = checkNotNull(
                awaitValue<AgentShowResult?>("agent.show") { onError, onDone ->
                    directory.showAgentConversation(primary, "question-chat", onError = onError, onDone = onDone)
                },
            )
            assertEquals("question-chat", agentShow.orcaSessionId)
            assertEquals("chat", agentShow.kind)
            assertTrue(agentShow.places.isNotEmpty())

            val agentRead = checkNotNull(
                awaitValue<AgentReadResult?>("agent.read") { onError, onDone ->
                    directory.readAgentConversation(
                        primary,
                        "question-chat",
                        limit = 20,
                        onError = onError,
                        onDone = onDone,
                    )
                },
            )
            assertEquals("chat", agentRead.source)
            assertEquals(4, agentRead.entries.size)

            // worktree.{list,show,listRetiredNames}.
            val worktreeList = awaitValue<WorktreeListResult>("worktree.list") { onError, onDone ->
                directory.listWorktrees(primary, repoId = "r-shop", onError = onError, onDone = onDone)
            }
            assertTrue(worktreeList.worktrees.any { it.id == "w1" })
            assertTrue(worktreeList.worktrees.any { it.id == "w-main" })

            val worktreeDetail = checkNotNull(
                awaitValue<WorktreeDetail?>("worktree.show") { onError, onDone ->
                    directory.showWorktree(w1Project, onError = onError, onDone = onDone)
                },
            )
            assertEquals("w1", worktreeDetail.worktree.id)
            assertEquals("ENG-142", worktreeDetail.worktree.linkedLinearIdentifier)

            val retiredNames = awaitValue<RetiredWorktreeNames>("worktree.listRetiredNames") { onError, onDone ->
                directory.loadRetiredWorktreeNames(primary, "r-shop", onError = onError, onDone = onDone)
            }
            assertTrue(retiredNames.byRepo["r-shop"].orEmpty().contains("old-checkout"))

            // github.{repoSlug,repoIssueSource,workItem,workItemByOwnerRepo}.
            val repoSlug = checkNotNull(
                awaitValue<GitHubOwnerRepo?>("github.repoSlug") { onError, onDone ->
                    directory.loadGitHubRepoSlug(primary, "r-shop", onError = onError, onDone = onDone)
                },
            )
            assertEquals("dev/shop", repoSlug.slugLabel)

            val issueSource = checkNotNull(
                awaitValue<GitHubOwnerRepo?>("github.repoIssueSource") { onError, onDone ->
                    directory.loadGitHubIssueSource(primary, "r-shop", onError = onError, onDone = onDone)
                },
            )
            assertEquals("dev/shop", issueSource.slugLabel)

            val ghIssue = checkNotNull(
                awaitValue<GitHubWorkItemBrief?>("github.workItem") { onError, onDone ->
                    directory.loadGitHubWorkItem(primary, "r-shop", 18, "issue", onError = onError, onDone = onDone)
                },
            )
            assertEquals(18, ghIssue.number)
            assertEquals("issue", ghIssue.type)

            val ghPr = checkNotNull(
                awaitValue<GitHubWorkItemBrief?>("github.workItemByOwnerRepo") { onError, onDone ->
                    directory.loadGitHubWorkItemByOwnerRepo(
                        primary,
                        "r-shop",
                        "dev",
                        "shop",
                        42,
                        "pr",
                        onError = onError,
                        onDone = onDone,
                    )
                },
            )
            assertEquals(42, ghPr.number)
            assertEquals("pr", ghPr.type)

            val pr42Details = awaitValue<PullRequest>("github.workItemDetails (PR #42)") { onError, onDone ->
                directory.loadPrDetails(w1Project, 42, onError = onError, onPr = onDone)
            }
            assertEquals("base0001", pr42Details.baseSha)
            assertEquals("PR_kwDO42", pr42Details.pullRequestId)
            assertTrue(pr42Details.files.isNotEmpty())
            assertTrue(pr42Details.files.any { it.path == "src/tax.ts" })

            // linear.{listCustomViews,getCustomView,listCustomViewIssues,listCustomViewProjects,resolveCurrentIssue,issueContext,agentSearchIssues}.
            val customViews = awaitValue<LinearCustomViewsResult>("linear.listCustomViews") { onError, onDone ->
                directory.listLinearCustomViews(primary, model = "issue", onError = onError, onDone = onDone)
            }
            assertTrue(customViews.items.any { it.id == "view-issues-1" && it.name == "Q4 Triage" })

            val customView = checkNotNull(
                awaitValue<LinearCustomViewSummary?>("linear.getCustomView") { onError, onDone ->
                    directory.getLinearCustomView(
                        primary,
                        "view-issues-1",
                        "issue",
                        "lw-1",
                        onError = onError,
                        onDone = onDone,
                    )
                },
            )
            assertEquals("view-issues-1", customView.id)

            val (viewIssues, _) = awaitValue<Pair<List<LinearIssue>, Boolean>>("linear.listCustomViewIssues") { onError, onDone ->
                directory.listLinearCustomViewIssues(primary, "view-issues-1", "lw-1", onError = onError) { items, hasMore ->
                    onDone(items to hasMore)
                }
            }
            assertTrue(viewIssues.any { it.identifier == "ENG-142" })

            val (viewProjects, _) = awaitValue<Pair<List<LinearProjectSummary>, Boolean>>("linear.listCustomViewProjects") { onError, onDone ->
                directory.listLinearCustomViewProjects(primary, "view-projects-1", "lw-1", onError = onError) { items, hasMore ->
                    onDone(items to hasMore)
                }
            }
            assertTrue(viewProjects.any { it.id == "proj-1" })

            val currentIssue = checkNotNull(
                awaitValue<LinearCurrentIssueLink?>("linear.resolveCurrentIssue") { onError, onDone ->
                    directory.resolveCurrentLinearIssue(
                        primary,
                        cwd = "/Users/dev/shop/.worktrees/checkout",
                        onError = onError,
                        onDone = onDone,
                    )
                },
            )
            assertEquals("ENG-142", currentIssue.identifier)
            assertEquals("lw-1", currentIssue.workspaceId)

            val unlinkedIssue = awaitValue<LinearCurrentIssueLink?>("linear.resolveCurrentIssue (unlinked)") { onError, onDone ->
                directory.resolveCurrentLinearIssue(
                    primary,
                    cwd = "/Users/dev/shop",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertNull(unlinkedIssue)

            val issueContext = checkNotNull(
                awaitValue<LinearIssueContext?>("linear.issueContext") { onError, onDone ->
                    directory.loadLinearIssueContext(
                        primary,
                        "ENG-142",
                        workspaceId = "lw-1",
                        onError = onError,
                        onDone = onDone,
                    )
                },
            )
            assertEquals("ENG-142", issueContext.identifier)
            assertTrue(issueContext.children.isNotEmpty())
            assertTrue(issueContext.relations.isNotEmpty())
            assertTrue(issueContext.attachments.isNotEmpty())

            val agentSearch = awaitValue<LinearAgentSearchResult>("linear.agentSearchIssues") { onError, onDone ->
                directory.agentSearchLinearIssues(
                    primary,
                    "checkout",
                    workspaceId = "lw-1",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(agentSearch.items.isNotEmpty())
            assertFalse(agentSearch.partial)

            // accounts.antigravityList, webhooks.card, orcaAccount.status.
            val antigravity = awaitValue<AntigravityAccountState>("accounts.antigravityList") { onError, onDone ->
                directory.loadAntigravityAccounts(primary, runtime = "host", onError = onError, onDone = onDone)
            }
            assertEquals("ag-1", antigravity.activeAccountId)
            assertEquals(true, antigravity.agyInstalled)
            assertTrue(antigravity.accounts.any { it.email == "alex@example.com" })

            val webhookCard = checkNotNull(
                awaitValue<BotWebhook?>("webhooks.card") { onError, onDone ->
                    directory.loadWebhookCard(primary, "wh_1234567890abcdef", onError = onError, onDone = onDone)
                },
            )
            assertEquals("wh_1234567890abcdef", webhookCard.hookId)

            val orcaAccount = checkNotNull(
                awaitValue<OrcaAccountStatus?>("orcaAccount.status") { onError, onDone ->
                    directory.loadOrcaAccountStatus(primary, onError = onError, onDone = onDone)
                },
            )
            assertEquals("signed-in", orcaAccount.state)
            assertEquals("alex@example.com", orcaAccount.email)
            assertEquals("org-acme", orcaAccount.orgId)
            assertEquals("Acme Corp", orcaAccount.orgName)
            assertEquals(
                listOf(
                    OrcaAccountOrg("org-acme", "Acme Corp", "owner"),
                    OrcaAccountOrg("org-labs", "Orca Labs", "member"),
                ),
                orcaAccount.orgs,
            )
            assertFalse(orcaAccount.needsReconnect)
            assertFalse(orcaAccount.storageWarning)

            // terminal.agentStatus, files.stat.
            val terminalStatus = checkNotNull(
                awaitValue<TerminalAgentStatus?>("terminal.agentStatus") { onError, onDone ->
                    directory.loadTerminalAgentStatus(primary, "term_1", onError = onError, onDone = onDone)
                },
            )
            assertEquals("term_1", terminalStatus.handle)
            assertTrue(terminalStatus.isRunningAgent)
            assertEquals("working", terminalStatus.status)

            val readmeStat = checkNotNull(
                awaitValue<FileStatInfo?>("files.stat") { onError, onDone ->
                    directory.statFile(w1Project, "README.md", onError = onError, onDone = onDone)
                },
            )
            assertFalse(readmeStat.isDirectory)
            assertTrue(readmeStat.size > 0L)

            // settings.{getAgentLaunch,getTerminalQuickCommands}.
            val launchSettings = awaitValue<AgentLaunchSettingsSummary>("settings.getAgentLaunch") { onError, onDone ->
                directory.loadAgentLaunchSettings(primary, onError = onError, onDone = onDone)
            }
            assertEquals("claude", launchSettings.defaultAgent)
            assertEquals("manual", launchSettings.permissionMode)

            val quickCommands = awaitValue<List<TerminalQuickCommandSummary>>("settings.getTerminalQuickCommands") { onError, onDone ->
                directory.loadTerminalQuickCommands(onError = onError, onDone = onDone)
            }
            assertTrue(quickCommands.any { it.id == "qc-test" })
            assertTrue(quickCommands.any { it.id == "qc-review" })

            // ui.{getJiraQuickFilters,getJiraSavedFilters}.
            val jiraQuickFilters = awaitValue<JiraQuickFilters>("ui.getJiraQuickFilters") { onError, onDone ->
                directory.loadJiraQuickFilters(primary, onError = onError, onDone = onDone)
            }
            assertTrue("In Progress" in jiraQuickFilters.statuses)

            val jiraSavedFilters = awaitValue<JiraSavedFiltersResult>("ui.getJiraSavedFilters") { onError, onDone ->
                directory.loadJiraSavedFilters(primary, onError = onError, onDone = onDone)
            }
            assertEquals("jf-open", jiraSavedFilters.activeFilterId)
            assertTrue(jiraSavedFilters.filters.any { it.id == "jf-open" })

            // session.tabs.listAll.
            val allTabs = awaitValue<SessionTabsAllResult>("session.tabs.listAll") { onError, onDone ->
                directory.listAllSessionTabs(primary, onError = onError, onDone = onDone)
            }
            assertEquals(true, allTabs.authoritative)
            assertTrue(allTabs.snapshots.any { it.worktreeId == "w1" && it.tabCount == 2 })

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        } finally {
            onMain { directory.stop() }
        }
    }

    @Test
    fun round96FiftyPercentParityInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val primary = busy.host
        events.clear()
        val control = connect()
        awaitEvent("connected")

        var jiraQuickMutated = false
        var jiraSavedMutated = false
        var prViewedMutated = false
        try {
            try {
                // linkPreview.image.
                val previewImage = awaitValue<LinkPreviewImageResult>("linkPreview.image") { onError, onDone ->
                    directory.loadLinkPreviewImage("https://example.com/a.png", onError = onError, onDone = onDone)
                }
                assertTrue(previewImage.isSafeRaster)

                // linear.{mcpListIssues,selectWorkspace,createProject}.
                val mcpIssues = awaitValue<LinearMcpListResult>("linear.mcpListIssues") { onError, onDone ->
                    directory.mcpListLinearIssues(
                        priority = 2,
                        orderBy = "updatedAt",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(mcpIssues.issues.any { it.identifier == "ENG-142" })
                assertTrue(mcpIssues.issues.first().labels.contains("tax"))
                assertFalse(mcpIssues.partial)

                val selectedLw2 = awaitValue<LinearStatus>("linear.selectWorkspace (lw-2)") { onError, onDone ->
                    directory.selectLinearWorkspace("lw-2", onError = onError, onDone = onDone)
                }
                assertEquals("lw-2", selectedLw2.selectedWorkspaceId)
                assertEquals(2, selectedLw2.workspaces.size)

                val selectedAll = awaitValue<LinearStatus>("linear.selectWorkspace (all)") { onError, onDone ->
                    directory.selectLinearWorkspace("all", onError = onError, onDone = onDone)
                }
                assertEquals("all", selectedAll.selectedWorkspaceId)
                assertEquals("lw-1", selectedAll.activeWorkspaceId)
                assertEquals(2, selectedAll.workspaces.size)

                val selectedLw1 = awaitValue<LinearStatus>("linear.selectWorkspace (lw-1)") { onError, onDone ->
                    directory.selectLinearWorkspace("lw-1", onError = onError, onDone = onDone)
                }
                assertEquals("lw-1", selectedLw1.selectedWorkspaceId)
                assertEquals("lw-1", selectedLw1.activeWorkspaceId)

                val jiraInProgress = awaitValue<List<JiraIssue>>("jira.listIssues (In Progress)") { onError, onDone ->
                    directory.loadJiraIssues(
                        filter = "all",
                        statuses = listOf("In Progress"),
                        onError = onError,
                        onIssues = onDone,
                    )
                }
                assertTrue(jiraInProgress.any { it.key == "OPS-204" })
                assertFalse(jiraInProgress.any { it.key == "OPS-209" })

                val createdProject = awaitValue<LinearCreateProjectResult>("linear.createProject") { onError, onDone ->
                    directory.createLinearProject(
                        name = "Watch Sync",
                        teamIds = listOf("t-eng"),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(createdProject.ok)
                assertNotNull(createdProject.project)

                // settings.get.
                val settings = awaitValue<GlobalSettingsSummary>("settings.get") { onError, onDone ->
                    directory.loadGlobalSettings(onError = onError, onDone = onDone)
                }
                assertEquals("claude", settings.defaultAgent)
                assertEquals(true, settings.botsEnabled)
                assertFalse(settings.compactWorktreeCards)
                assertTrue(settings.nativeChatResumeWorkOnRestart)
                assertEquals("queue", settings.botFollowUps)
                assertEquals("default", settings.prAutoRefresh)
                assertEquals(
                    HostNotificationSettings(
                        enabled = true,
                        agentTaskComplete = true,
                        agentNeedsInput = true,
                        terminalBell = false,
                    ),
                    settings.hostNotifications,
                )

                // ui.{setJiraQuickFilters,mutateJiraSavedFilters}.
                jiraQuickMutated = true
                val updatedQuick = awaitValue<JiraQuickFilters>("ui.setJiraQuickFilters") { onError, onDone ->
                    directory.setJiraQuickFilters(primary, listOf("In Progress"), onError = onError, onDone = onDone)
                }
                assertEquals(listOf("In Progress"), updatedQuick.statuses)
                val restoredQuick = awaitValue<JiraQuickFilters>("ui.setJiraQuickFilters (restore)") { onError, onDone ->
                    directory.setJiraQuickFilters(
                        primary,
                        listOf("In Progress", "To Do"),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals(listOf("In Progress", "To Do"), restoredQuick.statuses)
                jiraQuickMutated = false

                jiraSavedMutated = true
                val clearedSaved = awaitValue<JiraSavedFiltersResult>("ui.mutateJiraSavedFilters (clear)") { onError, onDone ->
                    directory.selectJiraSavedFilter(primary, null, onError = onError, onDone = onDone)
                }
                assertNull(clearedSaved.activeFilterId)
                val reselectedSaved = awaitValue<JiraSavedFiltersResult>("ui.mutateJiraSavedFilters (select)") { onError, onDone ->
                    directory.selectJiraSavedFilter(primary, "jf-open", onError = onError, onDone = onDone)
                }
                assertEquals("jf-open", reselectedSaved.activeFilterId)
                jiraSavedMutated = false

                // webhooks.sample.
                val sample = checkNotNull(
                    awaitValue<WebhookSampleResult?>("webhooks.sample") { onError, onDone ->
                        directory.sendWebhookSample(
                            primary,
                            "wh_abcdef1234567890",
                            "op-r96-1",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("call_sample_1", sample.callId)

                // github.{prFileContents,setPRFileViewed}.
                val fileContents = checkNotNull(
                    awaitValue<PrFileContentsResult?>("github.prFileContents") { onError, onDone ->
                        directory.loadPrFileContents(
                            primary,
                            "r-shop",
                            42,
                            "src/tax.ts",
                            status = "modified",
                            headSha = "head0042",
                            baseSha = "base0001",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertFalse(fileContents.originalIsBinary)
                assertFalse(fileContents.modifiedIsBinary)
                assertTrue(fileContents.original.isNotEmpty())
                assertTrue(fileContents.modified.isNotEmpty())

                prViewedMutated = true
                val markedViewed = awaitValue<Boolean>("github.setPRFileViewed (true)") { onError, onDone ->
                    directory.setPrFileViewed(
                        primary,
                        "r-shop",
                        "PR_kwDO42",
                        "src/tax.ts",
                        true,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(markedViewed)
                val unmarkedViewed = awaitValue<Boolean>("github.setPRFileViewed (false)") { onError, onDone ->
                    directory.setPrFileViewed(
                        primary,
                        "r-shop",
                        "PR_kwDO42",
                        "src/tax.ts",
                        false,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertFalse(unmarkedViewed)
                prViewedMutated = false

                // github.project.{listAccessible,listViews,viewTable,workItemDetailsBySlug}.
                val projects = awaitValue<GitHubProjectsResult>("github.project.listAccessible") { onError, onDone ->
                    directory.listAccessibleGitHubProjects(onError = onError, onDone = onDone)
                }
                assertTrue(projects.ok)
                assertTrue(projects.projects.any { it.title == "Shop Roadmap" && it.owner == "dev" && it.number == 1 })

                val views = awaitValue<GitHubProjectViewsResult>("github.project.listViews") { onError, onDone ->
                    directory.listGitHubProjectViews(
                        owner = "dev",
                        ownerType = "organization",
                        projectNumber = 1,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(views.ok)
                assertTrue(views.views.any { it.name == "All issues" && it.id == "PVTV_1" })

                val table = awaitValue<GitHubProjectTableResult>("github.project.viewTable") { onError, onDone ->
                    directory.loadGitHubProjectViewTable(
                        owner = "dev",
                        ownerType = "organization",
                        projectNumber = 1,
                        viewId = "PVTV_1",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(table.ok)
                assertEquals(1, table.totalCount)
                assertTrue(table.items.any { it.number == 18 })
                assertEquals("In Progress", table.items.first().statusLabel)

                val slugDetails = awaitValue<GitHubProjectWorkItemDetailResult>("github.project.workItemDetailsBySlug") { onError, onDone ->
                    directory.loadGitHubProjectWorkItemDetails(
                        owner = "dev",
                        repo = "shop",
                        number = 42,
                        type = "pr",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(slugDetails.ok)
                assertEquals(42, slugDetails.details?.number)

                // repo.{gitAvailable,defaultCreateParent,baseRefDefault,sparsePresets}.
                val gitAvailable = awaitValue<Boolean>("repo.gitAvailable") { onError, onDone ->
                    directory.loadRepoGitAvailable(primary, onError = onError, onDone = onDone)
                }
                assertTrue(gitAvailable)

                val defaultCreateParent = awaitValue<String?>("repo.defaultCreateParent") { onError, onDone ->
                    directory.loadRepoDefaultCreateParent(primary, onError = onError, onDone = onDone)
                }
                assertEquals("/Users/dev/orca/projects", defaultCreateParent)

                val baseRefDefault = awaitValue<RepoBaseRefDefault>("repo.baseRefDefault") { onError, onDone ->
                    directory.loadRepoBaseRefDefault(primary, "r-shop", onError = onError, onDone = onDone)
                }
                assertEquals("origin/main", baseRefDefault.defaultBaseRef)
                assertEquals(1, baseRefDefault.remoteCount)

                val sparsePresets = awaitValue<List<RepoSparsePreset>>("repo.sparsePresets") { onError, onDone ->
                    directory.loadRepoSparsePresets(primary, "r-shop", onError = onError, onDone = onDone)
                }
                assertTrue(sparsePresets.any { it.name == "Frontend only" })

                // worktree.{resolvePrBase,resolveMrBase,prefetchCreateBase}.
                val prBase = awaitValue<WorktreeResolvedBase>("worktree.resolvePrBase") { onError, onDone ->
                    directory.resolveWorktreePrBase(primary, "r-shop", 42, onError = onError, onDone = onDone)
                }
                assertEquals("head0042", prBase.headSha)
                assertEquals(true, prBase.maintainerCanModify)

                val mrBase = awaitValue<WorktreeResolvedBase>("worktree.resolveMrBase") { onError, onDone ->
                    directory.resolveWorktreeMrBase(primary, "r-shop", 7, onError = onError, onDone = onDone)
                }
                assertNotNull(mrBase.baseBranch)

                awaitValue<Unit>("worktree.prefetchCreateBase") { onError, onDone ->
                    directory.prefetchWorktreeCreateBase(primary, "r-shop", onError = onError) {
                        onDone(Unit)
                    }
                }

                // mcpServers.{list,details,sessions.stale}.
                val mcpServers = awaitValue<McpServersListResult>("mcpServers.list") { onError, onDone ->
                    directory.listMcpServers(primary, onError = onError, onDone = onDone)
                }
                assertTrue(mcpServers.servers.any { it.name == "github" && it.id == "mcp-github-1" })

                val mcpDetails = checkNotNull(
                    awaitValue<McpServerDetails?>("mcpServers.details") { onError, onDone ->
                        directory.loadMcpServerDetails(primary, "mcp-github-1", onError = onError, onDone = onDone)
                    },
                )
                assertEquals("github", mcpDetails.name)
                assertTrue(mcpDetails.headers.any { it.key == "Authorization" && it.configured })

                val staleSessions = awaitValue<McpStaleSessionsSummary>("mcpServers.sessions.stale") { onError, onDone ->
                    directory.loadStaleMcpSessions(primary, onError = onError, onDone = onDone)
                }
                assertEquals(1, staleSessions.count)
                assertEquals(1, staleSessions.restartable)

                // terminal.{list,isRunningAgent}.
                val terminals = awaitValue<TerminalListResult>("terminal.list") { onError, onDone ->
                    directory.listTerminals(primary, onError = onError, onDone = onDone)
                }
                assertTrue(terminals.terminals.any { it.handle == "term_1" && it.isRunningAgent })

                val runningAgent = awaitValue<Boolean>("terminal.isRunningAgent") { onError, onDone ->
                    directory.isTerminalRunningAgent(primary, "term_1", onError = onError, onDone = onDone)
                }
                assertTrue(runningAgent)

                // browser.profileList.
                val browserProfiles = awaitValue<BrowserProfileListResult>("browser.profileList") { onError, onDone ->
                    directory.listBrowserProfiles(primary, onError = onError, onDone = onDone)
                }
                assertEquals("default", browserProfiles.defaultProfileId)
                assertEquals(2, browserProfiles.profiles.size)

                // speech.models.list.
                val speechModels = awaitValue<SpeechModelsListResult>("speech.models.list") { onError, onDone ->
                    directory.listSpeechModels(onError = onError, onDone = onDone)
                }
                assertTrue(speechModels.ready || speechModels.models.any { it.id == "whisper-small-en" })
            } finally {
                if (jiraQuickMutated) {
                    runCatching {
                        awaitValue<JiraQuickFilters>("ui.setJiraQuickFilters (cleanup)") { onError, onDone ->
                            directory.setJiraQuickFilters(
                                primary,
                                listOf("In Progress", "To Do"),
                                onError = onError,
                                onDone = onDone,
                            )
                        }
                    }
                }
                if (jiraSavedMutated) {
                    runCatching {
                        awaitValue<JiraSavedFiltersResult>("ui.mutateJiraSavedFilters (cleanup)") { onError, onDone ->
                            directory.selectJiraSavedFilter(primary, "jf-open", onError = onError, onDone = onDone)
                        }
                    }
                }
                if (prViewedMutated) {
                    runCatching {
                        awaitValue<Boolean>("github.setPRFileViewed (cleanup)") { onError, onDone ->
                            directory.setPrFileViewed(
                                primary,
                                "r-shop",
                                "PR_kwDO42",
                                "src/tax.ts",
                                false,
                                onError = onError,
                                onDone = onDone,
                            )
                        }
                    }
                }
                onMain { directory.stop() }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })

            // connector.slackMirror.{set,post} via BotChat.
            events.clear()
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "quiet-chat loaded") {
                    onMain { chat.loaded && chat.sessionId != null }
                }

                val mirrorSet = awaitValue<Boolean>("connector.slackMirror.set") { onError, onDone ->
                    chat.setSlackMirror(true, onError = onError, onDone = onDone)
                }
                assertTrue(mirrorSet)

                val mirrorUnknown = awaitValue<Boolean>("connector.slackMirror.post (non-orca itemId)") { onError, onDone ->
                    chat.actOnSlackMirrorPost("claude:other", "retry", onError = onError, onDone = onDone)
                }
                assertFalse(mirrorUnknown)

                val mirrorRetry = awaitValue<Boolean>("connector.slackMirror.post (retry)") { onError, onDone ->
                    chat.actOnSlackMirrorPost("orca:msg-fail-1", "retry", onError = onError, onDone = onDone)
                }
                assertTrue(mirrorRetry)

                val deleteError = awaitError("connector.slackMirror.post (delete rejected)") { onError, onDone ->
                    chat.actOnSlackMirrorPost("orca:msg-fail-1", "delete", onError = onError) { ok ->
                        onDone(ok)
                    }
                }
                assertTrue(deleteError.isNotBlank())
            } finally {
                onMain { chat.close() }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        } finally {
            runCatching { standinCall(control, "standin.resetLinear") }
        }
    }

    @Test
    fun round97FiftyEightPercentParityInterop() {
        val directory = directory()
        val primary = directory.bot("Busy bot").bot.host
        val w1Project = checkNotNull(onMain { directory.projects }).single { it.id == "w1" }
        events.clear()

        var groupOrderMutated = false
        var mcpAgentMutated = false
        var mcpSharedMutated = false
        var mcpWorkspacesMutated = false
        var mcpAgentFileMutated = false
        var projectFieldMutated = false
        var sessionTabMutated = false
        var dataAccountMutated = false
        var autoRestoreFitMutated = false
        try {
            // Git (3): remoteCommitUrl, discoverCommitMessageModels, forkSync.
            val commitSha = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"
            val remoteCommitUrl = awaitValue<String?>("git.remoteCommitUrl") { onError, onDone ->
                directory.loadRemoteCommitUrl(w1Project, commitSha, onError = onError, onDone = onDone)
            }
            assertEquals("https://github.com/dev/shop/commit/$commitSha", remoteCommitUrl)

            val commitModels = awaitValue<GitCommitMessageModelsResult>("git.discoverCommitMessageModels") { onError, onDone ->
                directory.discoverCommitMessageModels(w1Project, "claude", onError = onError, onDone = onDone)
            }
            assertTrue(commitModels.success)
            assertEquals("claude-sonnet-4-6", commitModels.defaultModelId)
            assertTrue(commitModels.models.any { it.id == "claude-sonnet-4-6" && it.isDefault })

            val forkSyncResult = awaitValue<GitForkSyncResult>("git.forkSync") { onError, onDone ->
                directory.forkSync(
                    w1Project,
                    GitHubOwnerRepo("upstream", "shop"),
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertEquals("synced", forkSyncResult.status)
            assertEquals("upstream", forkSyncResult.upstreamRemote)
            assertEquals("main", forkSyncResult.branchName)

            // Bots (10): roster, chats, agentChoices, skillProjects.scan, tools.*, groups.*.
            val roster = awaitValue<BotRosterResult>("bots.roster") { onError, onDone ->
                directory.loadBotRoster(primary, allComputers = true, onError = onError, onDone = onDone)
            }
            assertTrue(roster.bots.any { it.id == "busy-bot" })
            assertTrue(roster.bots.any { it.serverName == "Other" })

            val botChats = awaitValue<BotChatsListResult>("bots.chats") { onError, onDone ->
                directory.loadBotChats(primary, "busy-bot", all = true, onError = onError, onDone = onDone)
            }
            assertEquals("Busy bot", botChats.bot)
            assertTrue(botChats.chats.any { it.id == "quiet-chat" && it.home })
            assertTrue(botChats.chats.any { it.id == "old-chat" && it.closed })

            val agentChoices = awaitValue<BotAgentChoicesResult>("bots.agentChoices") { onError, onDone ->
                directory.loadBotAgentChoices(primary, onError = onError, onDone = onDone)
            }
            assertEquals("claude", agentChoices.defaultAgent)
            assertTrue("claude" in agentChoices.agents)
            assertTrue("codex" in agentChoices.agents)

            val skillScan = awaitValue<BotSkillProjectsScanResult>("bots.skillProjects.scan") { onError, onDone ->
                directory.scanBotSkillProjects(primary, listOf("r-shop"), "busy-bot", onError = onError, onDone = onDone)
            }
            assertTrue(skillScan.projects.any { it.repoId == "r-shop" && it.status == "local" && "release" in it.skills })
            assertTrue("triage" in skillScan.ownSkills)

            val toolDetails = checkNotNull(
                awaitValue<BotToolDetails?>("bots.tools.details") { onError, onDone ->
                    directory.loadBotToolDetails(primary, "github", "busy-bot", onError = onError, onDone = onDone)
                },
            )
            assertEquals("github", toolDetails.name)
            assertEquals("http", toolDetails.transport)
            assertTrue(toolDetails.headers.any { it.key == "Authorization" && it.configured })

            val toolsContext = awaitValue<BotToolsContext>("bots.tools.context") { onError, onDone ->
                directory.loadBotToolsContext(primary, "busy-bot", onError = onError, onDone = onDone)
            }
            assertEquals("/Users/dev/bots/busy-bot", toolsContext.folder)
            assertEquals("claude", toolsContext.agent)

            val cancelledBotProblems = awaitValue<Boolean>("bots.tools.cancelProblems") { onError, onDone ->
                directory.cancelBotToolProblems(primary, "busy-bot", onError = onError, onDone = onDone)
            }
            assertTrue(cancelledBotProblems)

            val signInStatus = awaitValue<BotToolSignInStatus>("bots.tools.signInStatus") { onError, onDone ->
                directory.loadBotToolSignInStatus(primary, "github", "busy-bot", onError = onError, onDone = onDone)
            }
            assertEquals("done", signInStatus.status)

            val turnRows = awaitValue<BotGroupTurnRowsResult>("bots.groups.turnRows") { onError, onDone ->
                directory.loadBotGroupTurnRows(primary, "grp-launch", "op-g1", onError = onError, onDone = onDone)
            }
            assertTrue(turnRows.items.isNotEmpty())
            assertEquals("message", turnRows.items.first().kind)
            assertTrue(turnRows.items.first().text?.contains("CI checks are green") == true)

            groupOrderMutated = true
            val reordered = awaitValue<Boolean>("bots.groups.reorder (3)") { onError, onDone ->
                directory.reorderBotGroup(primary, "grp-launch", 3, onError = onError, onDone = onDone)
            }
            assertTrue(reordered)
            val reorderedBack = awaitValue<Boolean>("bots.groups.reorder (0)") { onError, onDone ->
                directory.reorderBotGroup(primary, "grp-launch", 0, onError = onError, onDone = onDone)
            }
            assertTrue(reorderedBack)
            groupOrderMutated = false

            // MCP Servers (8): problems, cancelProblems, setAgentEnabled, setSharedProcess,
            // setWorkspaces, discover, sessions.restart, agentFiles.allow.
            val mcpProblems = awaitValue<McpServerProblemsResult>("mcpServers.problems") { onError, onDone ->
                directory.checkMcpServerProblems(
                    primary,
                    scope = "all",
                    requestId = "req-r97",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertEquals("sign-in", mcpProblems.problems["mcp-github-1"]?.kind)

            val cancelledMcpProblems = awaitValue<Boolean>("mcpServers.cancelProblems") { onError, onDone ->
                directory.cancelMcpServerProblems(primary, "req-r97", onError = onError, onDone = onDone)
            }
            assertTrue(cancelledMcpProblems)

            mcpAgentMutated = true
            val codexOff = awaitValue<McpServerRow?>("mcpServers.setAgentEnabled (false)") { onError, onDone ->
                directory.setMcpServerAgentEnabled(primary, "mcp-github-1", "codex", false, onError = onError, onDone = onDone)
            }
            assertTrue("codex" in codexOff?.agentsOff.orEmpty())
            val codexOn = awaitValue<McpServerRow?>("mcpServers.setAgentEnabled (true)") { onError, onDone ->
                directory.setMcpServerAgentEnabled(primary, "mcp-github-1", "codex", true, onError = onError, onDone = onDone)
            }
            assertFalse("codex" in codexOn?.agentsOff.orEmpty())
            mcpAgentMutated = false

            mcpSharedMutated = true
            val sharedOn = awaitValue<McpServerRow?>("mcpServers.setSharedProcess (mcp-fs-1 true)") { onError, onDone ->
                directory.setMcpServerSharedProcess(primary, "mcp-fs-1", true, onError = onError, onDone = onDone)
            }
            assertEquals(true, sharedOn?.sharedProcess)
            val sharedOff = awaitValue<McpServerRow?>("mcpServers.setSharedProcess (mcp-fs-1 false)") { onError, onDone ->
                directory.setMcpServerSharedProcess(primary, "mcp-fs-1", false, onError = onError, onDone = onDone)
            }
            assertEquals(false, sharedOff?.sharedProcess)
            mcpSharedMutated = false

            val sharedHttpError = awaitError("mcpServers.setSharedProcess (mcp-github-1 rejected)") { onError, onDone ->
                directory.setMcpServerSharedProcess(primary, "mcp-github-1", true, onError = onError, onDone = onDone)
            }
            assertTrue(
                "expected mcp_server_not_command error, got: $sharedHttpError",
                sharedHttpError.contains("doesn't run a command") ||
                    sharedHttpError.contains("mcp_server_not_command") ||
                    sharedHttpError.contains("share one process", ignoreCase = true),
            )

            mcpWorkspacesMutated = true
            val wsUpdated = awaitValue<McpServerRow?>("mcpServers.setWorkspaces") { onError, onDone ->
                directory.setMcpServerWorkspaces(
                    primary,
                    "mcp-github-1",
                    McpServerWorkspaces(later = true, on = listOf("id:w1"), off = emptyList()),
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertEquals(listOf("id:w1"), wsUpdated?.workspaces?.on)
            val wsRestored = awaitValue<McpServerRow?>("mcpServers.setWorkspaces (restore)") { onError, onDone ->
                directory.setMcpServerWorkspaces(
                    primary,
                    "mcp-github-1",
                    McpServerWorkspaces(later = true, on = emptyList(), off = emptyList()),
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertEquals(emptyList<String>(), wsRestored?.workspaces?.on)
            mcpWorkspacesMutated = false

            val discoveredMcp = awaitValue<McpDiscoverResult>("mcpServers.discover") { onError, onDone ->
                directory.discoverMcpServers(primary, onError = onError, onDone = onDone)
            }
            assertTrue(discoveredMcp.servers.any { it.key == "disc-linear-1" && it.name == "linear" && it.movable })

            val restartedMcp = awaitValue<McpSessionsRestartResult>("mcpServers.sessions.restart") { onError, onDone ->
                directory.restartStaleMcpSessions(primary, onError = onError, onDone = onDone)
            }
            assertEquals(1, restartedMcp.restarted)
            assertEquals(0, restartedMcp.skipped)

            mcpAgentFileMutated = true
            val grokOn = awaitValue<McpAgentFilesResult>("mcpServers.agentFiles.allow (true)") { onError, onDone ->
                directory.setMcpAgentFileAllowed(primary, "grok", true, onError = onError, onDone = onDone)
            }
            assertEquals(true, grokOn.agentFiles["grok"])
            val grokOff = awaitValue<McpAgentFilesResult>("mcpServers.agentFiles.allow (false)") { onError, onDone ->
                directory.setMcpAgentFileAllowed(primary, "grok", false, onError = onError, onDone = onDone)
            }
            assertEquals(false, grokOff.agentFiles["grok"])
            mcpAgentFileMutated = false

            // GitHub Project (8): resolveRef, listLabelsBySlug, listAssignableUsersBySlug,
            // updateItemField, clearItemField, updateIssueBySlug, addIssueCommentBySlug, updatePullRequestBySlug.
            val projectRef = awaitValue<GitHubProjectRefResult>("github.project.resolveRef") { onError, onDone ->
                directory.resolveGitHubProjectRef("dev/1", onError = onError, onDone = onDone)
            }
            assertTrue(projectRef.ok)
            assertEquals("dev", projectRef.owner)
            assertEquals(1, projectRef.number)
            assertEquals("Shop Roadmap", projectRef.title)

            val projectLabels = awaitValue<GitHubSlugLabelsResult>("github.project.listLabelsBySlug") { onError, onDone ->
                directory.listGitHubProjectLabels("dev", "shop", onError = onError, onDone = onDone)
            }
            assertTrue(projectLabels.ok)
            assertTrue("bug" in projectLabels.labels)
            assertTrue("checkout" in projectLabels.labels)

            val projectAssignees = awaitValue<GitHubAssignableUsersResult>("github.project.listAssignableUsersBySlug") { onError, onDone ->
                directory.listGitHubProjectAssignees("dev", "shop", onError = onError, onDone = onDone)
            }
            assertTrue(projectAssignees.ok)
            assertTrue(projectAssignees.users.isNotEmpty())

            projectFieldMutated = true
            val fieldUpdated = awaitValue<GitHubProjectMutationResult>("github.project.updateItemField (OPT_done)") { onError, onDone ->
                directory.updateGitHubProjectItemField(
                    "PVT_kwDO1",
                    "PVTI_1",
                    "F_status",
                    "single-select",
                    "OPT_done",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(fieldUpdated.ok)

            val fieldCleared = awaitValue<GitHubProjectMutationResult>("github.project.clearItemField") { onError, onDone ->
                directory.clearGitHubProjectItemField(
                    "PVT_kwDO1",
                    "PVTI_1",
                    "F_status",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(fieldCleared.ok)

            val fieldRestored = awaitValue<GitHubProjectMutationResult>("github.project.updateItemField (OPT_prog)") { onError, onDone ->
                directory.updateGitHubProjectItemField(
                    "PVT_kwDO1",
                    "PVTI_1",
                    "F_status",
                    "single-select",
                    "OPT_prog",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(fieldRestored.ok)
            projectFieldMutated = false

            val issueUpdated = awaitValue<GitHubProjectMutationResult>("github.project.updateIssueBySlug") { onError, onDone ->
                directory.updateGitHubProjectIssue(
                    "dev",
                    "shop",
                    18,
                    addLabels = listOf("checkout"),
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(issueUpdated.ok)

            val addedComment = awaitValue<GitHubProjectCommentResult>("github.project.addIssueCommentBySlug") { onError, onDone ->
                directory.addGitHubProjectIssueComment(
                    "dev",
                    "shop",
                    18,
                    "LGTM from watch",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(addedComment.ok)
            assertEquals("you", addedComment.author)
            assertEquals("LGTM from watch", addedComment.body)
            assertNotNull(addedComment.commentId)

            val prUpdated = awaitValue<GitHubProjectMutationResult>("github.project.updatePullRequestBySlug") { onError, onDone ->
                directory.updateGitHubProjectPr(
                    "dev",
                    "shop",
                    42,
                    state = "open",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(prUpdated.ok)

            // Session Tabs (2): activate, reopenClosed.
            sessionTabMutated = true
            val activatedTerm = checkNotNull(
                awaitValue<SessionTabsAllSnapshot?>("session.tabs.activate (tab-term-1)") { onError, onDone ->
                    directory.activateSessionTab(primary, "w1", "tab-term-1", onError = onError, onDone = onDone)
                },
            )
            assertEquals("terminal", activatedTerm.activeTabKind)
            assertEquals("Terminal 1", activatedTerm.activeTabTitle)
            val activatedMd = checkNotNull(
                awaitValue<SessionTabsAllSnapshot?>("session.tabs.activate (tab-md-1)") { onError, onDone ->
                    directory.activateSessionTab(primary, "w1", "tab-md-1", onError = onError, onDone = onDone)
                },
            )
            assertEquals("markdown", activatedMd.activeTabKind)
            sessionTabMutated = false

            val reopenedTab = awaitValue<SessionTabReopenResult>("session.tabs.reopenClosed") { onError, onDone ->
                directory.reopenClosedSessionTab(primary, "w1", onError = onError, onDone = onDone)
            }
            assertTrue(reopenedTab.reopened)
            assertEquals("tab-closed-1", reopenedTab.tabId)

            // Accounts (1): selectData.
            dataAccountMutated = true
            val selectedAccount = awaitValue<String?>("accounts.selectData (opencode)") { onError, onDone ->
                directory.selectDataAccount(
                    "opencode",
                    "11111111-1111-4111-8111-111111111111",
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertEquals("11111111-1111-4111-8111-111111111111", selectedAccount)
            val clearedAccount = awaitValue<String?>("accounts.selectData (restore null)") { onError, onDone ->
                directory.selectDataAccount("opencode", null, onError = onError, onDone = onDone)
            }
            assertNull(clearedAccount)
            dataAccountMutated = false

            // Agent Session (2): reveal, readVisual.
            val revealed = awaitValue<AgentSessionRevealResult>("agentSession.reveal") { onError, onDone ->
                directory.revealAgentSession(primary, "quiet-chat", onError = onError, onDone = onDone)
            }
            assertTrue(revealed.ok)
            assertEquals("quiet-chat", revealed.sessionId)
            assertEquals("w1", revealed.workspaceId)
            assertEquals("claude", revealed.agent)
            assertTrue(revealed.readable)

            val visual = awaitValue<AgentSessionVisualResult>("agentSession.readVisual") { onError, onDone ->
                directory.readAgentSessionVisual(primary, "quiet-chat", "status.html", onError = onError, onDone = onDone)
            }
            assertTrue(visual.ok)
            assertFalse(visual.unchanged)
            assertNotNull(visual.revision)
            assertTrue(visual.html?.contains("Checkout Status") == true)

            val visualUnchanged = awaitValue<AgentSessionVisualResult>("agentSession.readVisual (knownRevision)") { onError, onDone ->
                directory.readAgentSessionVisual(
                    primary,
                    "quiet-chat",
                    "status.html",
                    knownRevision = visual.revision,
                    onError = onError,
                    onDone = onDone,
                )
            }
            assertTrue(visualUnchanged.ok)
            assertTrue(visualUnchanged.unchanged)
            assertEquals(visual.revision, visualUnchanged.revision)

            // Terminal (2): getAutoRestoreFit, setAutoRestoreFit.
            val fitBefore = awaitValue<TerminalAutoRestoreFit>("terminal.getAutoRestoreFit") { onError, onDone ->
                directory.loadTerminalAutoRestoreFit(onError = onError, onDone = onDone)
            }
            assertEquals(30_000L, fitBefore.ms)

            autoRestoreFitMutated = true
            val fitUpdated = awaitValue<TerminalAutoRestoreFit>("terminal.setAutoRestoreFit (120000)") { onError, onDone ->
                directory.setTerminalAutoRestoreFit(120_000L, onError = onError, onDone = onDone)
            }
            assertEquals(120_000L, fitUpdated.ms)
            val fitRestored = awaitValue<TerminalAutoRestoreFit>("terminal.setAutoRestoreFit (30000)") { onError, onDone ->
                directory.setTerminalAutoRestoreFit(30_000L, onError = onError, onDone = onDone)
            }
            assertEquals(30_000L, fitRestored.ms)
            autoRestoreFitMutated = false
        } finally {
            if (groupOrderMutated) {
                runCatching {
                    awaitValue<Boolean>("bots.groups.reorder (cleanup)") { onError, onDone ->
                        directory.reorderBotGroup(primary, "grp-launch", 0, onError = onError, onDone = onDone)
                    }
                }
            }
            if (mcpAgentMutated) {
                runCatching {
                    awaitValue<McpServerRow?>("mcpServers.setAgentEnabled (cleanup)") { onError, onDone ->
                        directory.setMcpServerAgentEnabled(primary, "mcp-github-1", "codex", true, onError = onError, onDone = onDone)
                    }
                }
            }
            if (mcpSharedMutated) {
                runCatching {
                    awaitValue<McpServerRow?>("mcpServers.setSharedProcess (cleanup)") { onError, onDone ->
                        directory.setMcpServerSharedProcess(primary, "mcp-fs-1", false, onError = onError, onDone = onDone)
                    }
                }
            }
            if (mcpWorkspacesMutated) {
                runCatching {
                    awaitValue<McpServerRow?>("mcpServers.setWorkspaces (cleanup)") { onError, onDone ->
                        directory.setMcpServerWorkspaces(
                            primary,
                            "mcp-github-1",
                            McpServerWorkspaces(later = true, on = emptyList(), off = emptyList()),
                            onError = onError,
                            onDone = onDone,
                        )
                    }
                }
            }
            if (mcpAgentFileMutated) {
                runCatching {
                    awaitValue<McpAgentFilesResult>("mcpServers.agentFiles.allow (cleanup)") { onError, onDone ->
                        directory.setMcpAgentFileAllowed(primary, "grok", false, onError = onError, onDone = onDone)
                    }
                }
            }
            if (projectFieldMutated) {
                runCatching {
                    awaitValue<GitHubProjectMutationResult>("github.project.updateItemField (cleanup)") { onError, onDone ->
                        directory.updateGitHubProjectItemField(
                            "PVT_kwDO1",
                            "PVTI_1",
                            "F_status",
                            "single-select",
                            "OPT_prog",
                            onError = onError,
                            onDone = onDone,
                        )
                    }
                }
            }
            if (sessionTabMutated) {
                runCatching {
                    awaitValue<SessionTabsAllSnapshot?>("session.tabs.activate (cleanup)") { onError, onDone ->
                        directory.activateSessionTab(primary, "w1", "tab-md-1", onError = onError, onDone = onDone)
                    }
                }
            }
            if (dataAccountMutated) {
                runCatching {
                    awaitValue<String?>("accounts.selectData (cleanup)") { onError, onDone ->
                        directory.selectDataAccount("opencode", null, onError = onError, onDone = onDone)
                    }
                }
            }
            if (autoRestoreFitMutated) {
                runCatching {
                    awaitValue<TerminalAutoRestoreFit>("terminal.setAutoRestoreFit (cleanup)") { onError, onDone ->
                        directory.setTerminalAutoRestoreFit(30_000L, onError = onError, onDone = onDone)
                    }
                }
            }
            onMain { directory.stop() }
        }

        assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        events.clear()
        val reset = connect()
        awaitEvent("connected")
        onMain { reset.call("standin.resetPrComments") { events.add("resetPr") } }
        awaitEvent("resetPr")
        onMain { reset.call("standin.resetMcpSessions") { events.add("resetMcp") } }
        awaitEvent("resetMcp")
    }

    @Test
    fun round98SixtyThreePercentParityInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val primary = busy.host
        val w1Project = checkNotNull(onMain { directory.projects }).single { it.id == "w1" }
        events.clear()

        assertTrue(BOTS_OFFER_ANSWER_CAP in primary.capabilities)
        assertTrue(FILES_READ_DOC_PREVIEW_CAP in primary.capabilities)
        assertTrue(FILES_PATHS_EXIST_CAP in primary.capabilities)
        assertTrue(STAGED_TARGET_SELECTION_CAP in primary.capabilities)
        assertTrue(TEXT_ATTACHMENT_READ_CAP in primary.capabilities)
        assertTrue(LIVE_TEXT_VIEWER_CAP in primary.capabilities)

        var issueTypeMutated = false
        var prBodyMutated = false
        var tabOrderMutated = false
        var sessionTabActivated = false
        var terminalRenamed = false
        try {
            try {
                // Bots (7): chats.own, avatar.read, share.status, request.outcome, import.sources,
                // sendRunAgain, offer.answer.
                val ownChats = awaitValue<BotOwnWorkResult>("bots.chats.own") { onError, onDone ->
                    directory.loadOwnBotChats(primary, onError = onError, onDone = onDone)
                }
                val busyOwnChat = ownChats.chatsByBot["busy-bot"]?.single()
                assertEquals("question-chat", busyOwnChat?.paneKey)
                assertEquals("Which colour?", busyOwnChat?.title)

                val avatar = awaitValue<BotAvatarReadResult>("bots.avatar.read") { onError, onDone ->
                    directory.readBotAvatar(primary, "busy-bot", onError = onError, onDone = onDone)
                }
                assertTrue(avatar.hasAvatar)
                assertFalse(avatar.pngBase64.isNullOrEmpty())

                val shareStatus = awaitValue<BotShareStatusResult>("bots.share.status") { onError, onDone ->
                    directory.loadBotShareStatus(primary, "busy-bot", onError = onError, onDone = onDone)
                }
                assertEquals("ok", shareStatus.status)
                assertTrue(
                    shareStatus.shares.any {
                        it.id == "share-busy-1" && it.name == "bot-busybot" && it.canonical && it.pinnedPublishedAt != null
                    },
                )

                val requestOutcome = awaitValue<BotRequestOutcomeResult>("bots.request.outcome") { onError, onDone ->
                    directory.loadBotRequestOutcome(primary, "mail-req-1", onError = onError, onDone = onDone)
                }
                assertEquals("answered", requestOutcome.outcome)
                assertTrue(requestOutcome.delivered)
                assertEquals("quiet-chat", requestOutcome.chatId)
                assertEquals(listOf("mail-reply-1"), requestOutcome.mailIds)
                assertTrue(requestOutcome.answer?.contains("staging DB failover") == true)

                val importSources = awaitValue<BotImportSourcesResult>("bots.import.sources") { onError, onDone ->
                    directory.loadBotImportSources(primary, onError = onError, onDone = onDone)
                }
                assertTrue(
                    importSources.sources.any { group ->
                        group.app == "openclaw" && group.bots.any { it.agent == "research" && it.name == "Research desk" }
                    },
                )

                val resentRun = checkNotNull(
                    awaitValue<BotSendRunAgainResult?>("bots.sendRunAgain") { onError, onDone ->
                        directory.sendBotRunAgain(
                            primary,
                            "busy-bot",
                            "quiet-chat",
                            "run-not-started-1",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("quiet-chat", resentRun.sessionId)

                val offerAnswer = awaitValue<BotOfferAnswerResult>("bots.offer.answer") { onError, onDone ->
                    directory.answerBotOffer(
                        primary,
                        "busy-bot",
                        "Accept",
                        "quiet-chat",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(offerAnswer.sent)

                // GitHub (5): listIssueTypesBySlug, updateIssueTypeBySlug, updateIssueCommentBySlug,
                // updatePR, addPRReviewComment.
                val issueTypes = awaitValue<GitHubIssueTypesResult>("github.project.listIssueTypesBySlug") { onError, onDone ->
                    directory.listGitHubIssueTypes("dev", "shop", onError = onError, onDone = onDone)
                }
                assertTrue(issueTypes.ok)
                assertTrue(issueTypes.types.any { it.id == "IT_bug" && it.name == "Bug" })
                assertTrue(issueTypes.types.any { it.id == "IT_feat" && it.name == "Feature" })

                issueTypeMutated = true
                val issueTypeSet = awaitValue<GitHubProjectMutationResult>("github.project.updateIssueTypeBySlug (IT_bug)") { onError, onDone ->
                    directory.updateGitHubIssueType("dev", "shop", 18, "IT_bug", onError = onError, onDone = onDone)
                }
                assertTrue(issueTypeSet.ok)
                val issueTypeCleared = awaitValue<GitHubProjectMutationResult>("github.project.updateIssueTypeBySlug (null)") { onError, onDone ->
                    directory.updateGitHubIssueType("dev", "shop", 18, null, onError = onError, onDone = onDone)
                }
                assertTrue(issueTypeCleared.ok)
                issueTypeMutated = false

                val issueDetailsBefore = awaitValue<GitHubProjectWorkItemDetailResult>("github.project.workItemDetailsBySlug (issue #18 before)") { onError, onDone ->
                    directory.loadGitHubProjectWorkItemDetails(
                        owner = "dev",
                        repo = "shop",
                        number = 18,
                        type = "issue",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(issueDetailsBefore.ok)
                val longCommentBefore = issueDetailsBefore.details?.comments?.singleOrNull { it.id == 3_123_456_789L }
                assertNotNull(longCommentBefore)
                assertEquals("Initial project comment", longCommentBefore?.body)

                val commentEdited = awaitValue<GitHubProjectMutationResult>("github.project.updateIssueCommentBySlug") { onError, onDone ->
                    directory.updateGitHubProjectComment(
                        "dev",
                        "shop",
                        801,
                        "Edited from watch",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(commentEdited.ok)

                val longCommentEdited = awaitValue<GitHubProjectMutationResult>("github.project.updateIssueCommentBySlug (64-bit)") { onError, onDone ->
                    directory.updateGitHubProjectComment(
                        "dev",
                        "shop",
                        3_123_456_789L,
                        "Edited 64-bit project comment",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(longCommentEdited.ok)

                val issueDetailsAfter = awaitValue<GitHubProjectWorkItemDetailResult>("github.project.workItemDetailsBySlug (issue #18 after)") { onError, onDone ->
                    directory.loadGitHubProjectWorkItemDetails(
                        owner = "dev",
                        repo = "shop",
                        number = 18,
                        type = "issue",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(issueDetailsAfter.ok)
                assertEquals(
                    "Edited 64-bit project comment",
                    issueDetailsAfter.details?.comments?.singleOrNull { it.id == 3_123_456_789L }?.body,
                )

                prBodyMutated = true
                val prUpdated = awaitValue<GitHubPrMutationResult>("github.updatePR") { onError, onDone ->
                    directory.updateGitHubPr(
                        primary,
                        "r-shop",
                        42,
                        title = "Add checkout tax calculation",
                        body = "Updated body",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(prUpdated.ok)
                val prRestored = awaitValue<GitHubPrMutationResult>("github.updatePR (restore)") { onError, onDone ->
                    directory.updateGitHubPr(
                        primary,
                        "r-shop",
                        42,
                        title = "Add checkout tax calculation",
                        body = "Adds regional half-up tax rounding for checkout totals.",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(prRestored.ok)
                prBodyMutated = false

                val reviewComment = awaitValue<GitHubPrReviewCommentResult>("github.addPRReviewComment") { onError, onDone ->
                    directory.addGitHubPrReviewComment(
                        primary,
                        "r-shop",
                        42,
                        "head0042",
                        "src/tax.ts",
                        2,
                        "Nice rounding fix",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(reviewComment.ok)
                assertNotNull(reviewComment.commentId)
                assertEquals("you", reviewComment.author)
                assertEquals("Nice rounding fix", reviewComment.body)

                // Files (8): list, read, readChunk, readDocPreview, pathsExist, readChatImage, open, openDiff.
                val fileList = awaitValue<WorkspaceFileListResult>("files.list") { onError, onDone ->
                    directory.listWorkspaceFiles(w1Project, onError = onError, onDone = onDone)
                }
                assertEquals("w1", fileList.worktree)
                assertFalse(fileList.truncated)
                assertTrue(fileList.files.any { it.relativePath == "README.md" && it.kind == "text" })

                val readme = checkNotNull(
                    awaitValue<WorkspaceFileReadResult?>("files.read") { onError, onDone ->
                        directory.readWorkspaceFile(w1Project, "README.md", onError = onError, onDone = onDone)
                    },
                )
                assertEquals("README.md", readme.relativePath)
                assertFalse(readme.truncated)
                assertTrue(readme.content.contains("# Shop"))

                val readmeChunk = checkNotNull(
                    awaitValue<WorkspaceFileChunkResult?>("files.readChunk") { onError, onDone ->
                        directory.readWorkspaceFileChunk(w1Project, "README.md", 0, 16, onError = onError, onDone = onDone)
                    },
                )
                assertEquals(16, readmeChunk.bytesRead)
                assertFalse(readmeChunk.eof)
                assertTrue(readmeChunk.decodeUtf8Text().startsWith("# Shop"))

                val docPreview = checkNotNull(
                    awaitValue<DocPreviewFileResult?>("files.readDocPreview") { onError, onDone ->
                        directory.readDocPreviewFile(
                            w1Project,
                            "docs/preview.html",
                            "docs/preview.html",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertFalse(docPreview.isBinary)
                assertTrue(docPreview.content.contains("Checkout Preview"))

                val pathsExist = awaitValue<List<PathExistenceItem>>("files.pathsExist") { onError, onDone ->
                    directory.checkWorkspacePathsExist(
                        w1Project,
                        listOf("README.md", "missing.ts"),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals(
                    listOf(
                        PathExistenceItem(path = "README.md", exists = true, error = null),
                        PathExistenceItem(path = "missing.ts", exists = false, error = null),
                    ),
                    pathsExist,
                )

                val chatImage = checkNotNull(
                    awaitValue<ChatImageReadResult?>("files.readChatImage") { onError, onDone ->
                        directory.readChatImage(
                            w1Project,
                            "/orca/agent-session-attachments/a/plan.png",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("image/png", chatImage.mimeType)
                assertTrue(chatImage.base64.isNotEmpty())

                val openedFile = checkNotNull(
                    awaitValue<FileOpenResult?>("files.open") { onError, onDone ->
                        directory.openWorkspaceFileOnHost(w1Project, "README.md", onError = onError, onDone = onDone)
                    },
                )
                assertTrue(openedFile.opened)
                assertEquals("README.md", openedFile.relativePath)
                assertEquals("markdown", openedFile.kind)

                val openedDiff = checkNotNull(
                    awaitValue<FileOpenResult?>("files.openDiff") { onError, onDone ->
                        directory.openWorkspaceDiffOnHost(w1Project, "src/tax.ts", onError = onError, onDone = onDone)
                    },
                )
                assertTrue(openedDiff.opened)
                assertEquals("src/tax.ts", openedDiff.relativePath)
                assertEquals("text", openedDiff.kind)

                // Session Tabs (2): reorderSessionTabs (before openFile adds an extra tab), openSessionFileTab.
                tabOrderMutated = true
                val reorderedTabs = awaitValue<Boolean>("session.tabs.move (reorder)") { onError, onDone ->
                    directory.reorderSessionTabs(
                        primary,
                        "w1",
                        "tab-term-1",
                        "grp-main",
                        listOf("tab-term-1", "tab-md-1"),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(reorderedTabs)
                val restoredTabOrder = awaitValue<Boolean>("session.tabs.move (restore order)") { onError, onDone ->
                    directory.reorderSessionTabs(
                        primary,
                        "w1",
                        "tab-md-1",
                        "grp-main",
                        listOf("tab-md-1", "tab-term-1"),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(restoredTabOrder)
                tabOrderMutated = false

                val unknownGroupError = awaitError("session.tabs.move (grp-unknown)") { onError, onDone ->
                    directory.reorderSessionTabs(
                        primary,
                        "w1",
                        "tab-md-1",
                        "grp-unknown",
                        listOf("tab-md-1", "tab-term-1"),
                        onError = onError,
                        onDone = { onDone(it) },
                    )
                }
                assertEquals("Tab group changed — refresh and try again", unknownGroupError)

                sessionTabActivated = true
                val openedTabs = awaitValue<List<SessionTabSummary>>("session.tabs.openFile") { onError, onDone ->
                    directory.openSessionFileTab(w1Project, "src/tax.ts", onError = onError, onDone = onDone)
                }
                assertTrue(
                    openedTabs.any {
                        it.id == "tab-file-src-tax-ts" && it.title == "tax.ts" && it.filePath == "/dev/shop/src/tax.ts"
                    },
                )
                val reactivatedMd = checkNotNull(
                    awaitValue<SessionTabsAllSnapshot?>("session.tabs.activate (restore tab-md-1)") { onError, onDone ->
                        directory.activateSessionTab(primary, "w1", "tab-md-1", onError = onError, onDone = onDone)
                    },
                )
                assertEquals("markdown", reactivatedMd.activeTabKind)
                sessionTabActivated = false

                // AI Vault (1): prepareSessionResume.
                val resumePrep = awaitValue<AiVaultPrepareResumeResult>("aiVault.prepareSessionResume") { onError, onDone ->
                    directory.prepareVaultSessionResume(
                        primary,
                        "codex",
                        "/Users/dev/.codex/sessions/1.jsonl",
                        codexHome = null,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertFalse(resumePrep.useRealCodexHome)

                // Orchestration (1): partyOpen.
                val partyOpen = awaitValue<OrchestrationPartyOpenResult>("orchestration.partyOpen") { onError, onDone ->
                    directory.openOrchestrationParty(primary, "dispatch:ctx-codex-1", onError = onError, onDone = onDone)
                }
                assertTrue(partyOpen.opened)
                assertEquals("w1", partyOpen.worktreeId)
                assertEquals("quiet-chat", partyOpen.paneKey)

                // Repo (1): searchRefs.
                val refSearch = awaitValue<RepoRefSearchResult>("repo.searchRefs") { onError, onDone ->
                    directory.searchRepoRefs(primary, "r-shop", "main", onError = onError, onDone = onDone)
                }
                assertTrue("refs/heads/main" in refSearch.refs)
                assertFalse(refSearch.truncated)

                // Terminal (1): rename.
                terminalRenamed = true
                val renamed = checkNotNull(
                    awaitValue<TerminalRenameResult?>("terminal.rename (Tests)") { onError, onDone ->
                        directory.renameTerminal(primary, "term_1", "Tests", onError = onError, onDone = onDone)
                    },
                )
                assertEquals("term_1", renamed.handle)
                assertEquals("tab-term-1", renamed.tabId)
                assertEquals("Tests", renamed.title)
                val renamedBack = checkNotNull(
                    awaitValue<TerminalRenameResult?>("terminal.rename (restore)") { onError, onDone ->
                        directory.renameTerminal(primary, "term_1", "Terminal 1", onError = onError, onDone = onDone)
                    },
                )
                assertEquals("Terminal 1", renamedBack.title)
                terminalRenamed = false
            } finally {
                if (issueTypeMutated) {
                    runCatching {
                        awaitValue<GitHubProjectMutationResult>("github.project.updateIssueTypeBySlug (cleanup)") { onError, onDone ->
                            directory.updateGitHubIssueType("dev", "shop", 18, null, onError = onError, onDone = onDone)
                        }
                    }
                }
                if (prBodyMutated) {
                    runCatching {
                        awaitValue<GitHubPrMutationResult>("github.updatePR (cleanup)") { onError, onDone ->
                            directory.updateGitHubPr(
                                primary,
                                "r-shop",
                                42,
                                title = "Add checkout tax calculation",
                                body = "Adds regional half-up tax rounding for checkout totals.",
                                onError = onError,
                                onDone = onDone,
                            )
                        }
                    }
                }
                if (tabOrderMutated) {
                    runCatching {
                        awaitValue<Boolean>("session.tabs.move (cleanup)") { onError, onDone ->
                            directory.reorderSessionTabs(
                                primary,
                                "w1",
                                "tab-md-1",
                                "grp-main",
                                listOf("tab-md-1", "tab-term-1"),
                                onError = onError,
                                onDone = onDone,
                            )
                        }
                    }
                }
                if (sessionTabActivated) {
                    runCatching {
                        awaitValue<SessionTabsAllSnapshot?>("session.tabs.activate (cleanup)") { onError, onDone ->
                            directory.activateSessionTab(primary, "w1", "tab-md-1", onError = onError, onDone = onDone)
                        }
                    }
                }
                if (terminalRenamed) {
                    runCatching {
                        awaitValue<TerminalRenameResult?>("terminal.rename (cleanup)") { onError, onDone ->
                            directory.renameTerminal(primary, "term_1", "Terminal 1", onError = onError, onDone = onDone)
                        }
                    }
                }
                onMain { directory.stop() }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })

            // AgentSession / Attachment (4): readVisualImage, setTargetSelection, readTextAttachmentChunk, liveTextShown.
            events.clear()
            val chat = chat(busy) { open("quiet-chat") }
            var targetSelectionMutated = false
            try {
                awaitState(description = "quiet-chat loaded") {
                    onMain { chat.loaded && chat.sessionId != null }
                }

                val visualImage = awaitValue<AgentSessionVisualImageResult>("agentSession.readVisualImage") { onError, onDone ->
                    chat.readVisualImage("chart.png", onError = onError, onDone = onDone)
                }
                assertTrue(visualImage.ok)
                assertFalse(visualImage.unchanged)
                assertNotNull(visualImage.revision)
                assertEquals("image/png", visualImage.mimeType)
                assertEquals(852, visualImage.sizeBytes)
                val decodedVisual = Base64.getDecoder().decode(checkNotNull(visualImage.base64))
                assertEquals(852, decodedVisual.size)
                assertTrue(
                    decodedVisual.copyOfRange(0, 4).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)),
                )

                val visualLastPage = awaitValue<AgentSessionVisualImageResult>("agentSession.readVisualImage (page 7 at offset 768)") { onError, onDone ->
                    chat.readVisualImage("chart.png", offset = 768, onError = onError, onDone = onDone)
                }
                assertTrue(visualLastPage.ok)
                assertEquals(768, visualLastPage.offset)
                assertEquals(852, visualLastPage.sizeBytes)
                val decodedLastPage = Base64.getDecoder().decode(checkNotNull(visualLastPage.base64))
                assertEquals(84, decodedLastPage.size)
                assertTrue(decodedLastPage.contentEquals(decodedVisual.copyOfRange(768, 852)))

                val visualTooLarge = awaitValue<AgentSessionVisualImageResult>("agentSession.readVisualImage (maxBytes=64)") { onError, onDone ->
                    chat.readVisualImage("chart.png", maxBytes = 64, onError = onError, onDone = onDone)
                }
                assertFalse(visualTooLarge.ok)
                assertEquals("too_large", visualTooLarge.error)

                val visualImageUnchanged = awaitValue<AgentSessionVisualImageResult>("agentSession.readVisualImage (knownRevision)") { onError, onDone ->
                    chat.readVisualImage(
                        "chart.png",
                        knownRevision = visualImage.revision,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(visualImageUnchanged.ok)
                assertTrue(visualImageUnchanged.unchanged)
                assertEquals(visualImage.revision, visualImageUnchanged.revision)

                val (visualBytesRes, visualBytes) = awaitValue<Pair<AgentSessionVisualImageResult, ByteArray?>>(
                    "agentSession.readVisualImageBytes (chart.png multi-page)",
                ) { onError, onDone ->
                    chat.readVisualImageBytes("chart.png", onError = onError) { res, bytes ->
                        onDone(res to bytes)
                    }
                }
                assertTrue(visualBytesRes.ok)
                assertFalse(visualBytesRes.unchanged)
                assertEquals(visualImage.revision, visualBytesRes.revision)
                assertEquals("image/png", visualBytesRes.mimeType)
                assertEquals(852, visualBytesRes.sizeBytes)
                assertNull(visualBytesRes.base64)
                assertNotNull(visualBytes)
                assertTrue(checkNotNull(visualBytes).contentEquals(decodedVisual))

                val (visualBytesUnchangedRes, visualBytesUnchanged) = awaitValue<Pair<AgentSessionVisualImageResult, ByteArray?>>(
                    "agentSession.readVisualImageBytes (knownRevision)",
                ) { onError, onDone ->
                    chat.readVisualImageBytes("chart.png", knownRevision = visualImage.revision, onError = onError) { res, bytes ->
                        onDone(res to bytes)
                    }
                }
                assertTrue(visualBytesUnchangedRes.ok)
                assertTrue(visualBytesUnchangedRes.unchanged)
                assertEquals(visualImage.revision, visualBytesUnchangedRes.revision)
                assertNull(visualBytesUnchangedRes.base64)
                assertNull(visualBytesUnchanged)

                // Single-page readVisualImageBytes path (fake-orca-host only serves 852-byte multi-page chart.png).
                val singleHostKey = ClientKey.generate()
                val singleClient = OrcaClient(
                    PairingOffer("ws://127.0.0.1:1", "tok", singleHostKey.publicKey),
                    post = { it() },
                    onFailure = {},
                )
                try {
                    val singleSession = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(singleClient) as E2eeSession
                    val singleHello = JSONObject(singleSession.hello())
                    val singleReady = JSONObject()
                        .put("type", "e2ee_ready")
                        .put("v", 2)
                        .put("desktopPublicKeyB64", E2eeSession.b64(singleHostKey.publicKey))
                        .put("clientNonceB64", singleHello.getString("clientNonceB64"))
                        .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
                        .put(
                            "selection",
                            JSONObject()
                                .put("framing", 2)
                                .put("payloadKinds", JSONArray(listOf("text", "binary")))
                                .put("cipher", E2eeSession.CIPHER),
                        )
                        .put(
                            "context",
                            JSONObject()
                                .put("protocol", "orca-mobile-e2ee")
                                .put("initiator", "mobile")
                                .put("responder", "desktop")
                                .put("transport", "direct"),
                        )
                    singleSession.acceptReady(singleReady.toString())
                    val singleWs = Proxy.newProxyInstance(
                        WebSocket::class.java.classLoader,
                        arrayOf(WebSocket::class.java),
                    ) { _, method, _ ->
                        when (method.name) {
                            "send", "close" -> true
                            "queueSize" -> 0L
                            else -> null
                        }
                    } as WebSocket
                    val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
                    val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
                    OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(singleClient, singleWs)
                    OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(singleClient, readyStage)
                    @Suppress("UNCHECKED_CAST")
                    val singleReplies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(singleClient) as MutableMap<Any?, Any?>
                    val singleChat = BotChat(singleClient, busy, onChange = {})
                    BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }.set(singleChat, "single-page-session")

                    val tinyPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
                    val tinyB64 = Base64.getEncoder().encodeToString(tinyPng)
                    var singleRes: AgentSessionVisualImageResult? = null
                    var singleBytes: ByteArray? = null
                    var singleError: String? = null
                    singleChat.readVisualImageBytes("tiny.png", onError = { singleError = it }) { res, bytes ->
                        singleRes = res
                        singleBytes = bytes
                    }
                    val singleReply = checkNotNull(singleReplies.remove("watch-0"))
                    val onResultField = singleReply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
                    @Suppress("UNCHECKED_CAST")
                    (onResultField.get(singleReply) as (JSONObject) -> Unit)(
                        JSONObject()
                            .put("ok", true)
                            .put("revision", "rev-single-1")
                            .put("mimeType", "image/png")
                            .put("sizeBytes", tinyPng.size)
                            .put("offset", 0)
                            .put("bytesRead", tinyPng.size)
                            .put("base64", tinyB64),
                    )
                    assertNull(singleError)
                    val checkedSingle = checkNotNull(singleRes)
                    assertTrue(checkedSingle.ok)
                    assertFalse(checkedSingle.unchanged)
                    assertEquals("rev-single-1", checkedSingle.revision)
                    assertEquals(tinyPng.size, checkedSingle.sizeBytes)
                    assertNull(checkedSingle.base64)
                    assertNotNull(singleBytes)
                    assertTrue(checkNotNull(singleBytes).contentEquals(Base64.getDecoder().decode(tinyB64)))
                } finally {
                    singleClient.close()
                }

                // readVisualImageBytes cancels in-flight RPCs on close() and open(newSession).
                val cancelHostKey = ClientKey.generate()
                val cancelClient = OrcaClient(
                    PairingOffer("ws://127.0.0.1:1", "tok", cancelHostKey.publicKey),
                    post = { it() },
                    onFailure = {},
                    callTimeoutMs = 0L,
                )
                try {
                    val cancelSession = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(cancelClient) as E2eeSession
                    val cancelHello = JSONObject(cancelSession.hello())
                    val cancelReady = JSONObject()
                        .put("type", "e2ee_ready")
                        .put("v", 2)
                        .put("desktopPublicKeyB64", E2eeSession.b64(cancelHostKey.publicKey))
                        .put("clientNonceB64", cancelHello.getString("clientNonceB64"))
                        .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
                        .put(
                            "selection",
                            JSONObject()
                                .put("framing", 2)
                                .put("payloadKinds", JSONArray(listOf("text", "binary")))
                                .put("cipher", E2eeSession.CIPHER),
                        )
                        .put(
                            "context",
                            JSONObject()
                                .put("protocol", "orca-mobile-e2ee")
                                .put("initiator", "mobile")
                                .put("responder", "desktop")
                                .put("transport", "direct"),
                        )
                    cancelSession.acceptReady(cancelReady.toString())
                    val cancelWs = Proxy.newProxyInstance(
                        WebSocket::class.java.classLoader,
                        arrayOf(WebSocket::class.java),
                    ) { _, method, _ ->
                        when (method.name) {
                            "send", "close" -> true
                            "queueSize" -> 0L
                            else -> null
                        }
                    } as WebSocket
                    val cancelStageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
                    val cancelReadyStage = checkNotNull(cancelStageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
                    OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(cancelClient, cancelWs)
                    OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(cancelClient, cancelReadyStage)
                    @Suppress("UNCHECKED_CAST")
                    val cancelReplies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(cancelClient) as MutableMap<Any?, Any?>

                    // First-page call cancelled by close().
                    val closeChat = BotChat(cancelClient, busy, onChange = {})
                    BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }.set(closeChat, "cancel-close-session")
                    val closeErrors = ArrayList<String>()
                    var closeDone = false
                    closeChat.readVisualImageBytes("pending-close.png", onError = { closeErrors += it }) { _, _ ->
                        closeDone = true
                    }
                    val closeCallId = cancelReplies.keys.single()
                    closeChat.close()
                    assertFalse(cancelReplies.containsKey(closeCallId))
                    assertFalse(closeDone)
                    assertEquals(listOf("Chat closed"), closeErrors)

                    // Subsequent call after close() fails immediately without sending an RPC.
                    closeErrors.clear()
                    closeChat.readVisualImageBytes("after-close.png", onError = { closeErrors += it }) { _, _ ->
                        closeDone = true
                    }
                    assertTrue(cancelReplies.isEmpty())
                    assertEquals(listOf("Chat closed"), closeErrors)

                    // In-flight call cancelled when open(newSession) bumps sessionGeneration.
                    val reopenChat = BotChat(cancelClient, busy, onChange = {})
                    BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }.set(reopenChat, "cancel-session-1")
                    val reopenErrors = ArrayList<String>()
                    var reopenDone = false
                    reopenChat.readVisualImageBytes("pending-reopen.png", onError = { reopenErrors += it }) { _, _ ->
                        reopenDone = true
                    }
                    val reopenCallId = cancelReplies.keys.single()
                    reopenChat.open("cancel-session-2")
                    assertFalse(cancelReplies.containsKey(reopenCallId))
                    assertFalse(reopenDone)
                    assertEquals(listOf("Image request cancelled"), reopenErrors)

                    // Multi-page follow-up call cancelled by close().
                    cancelReplies.clear()
                    val pagedChat = BotChat(cancelClient, busy, onChange = {})
                    BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }.set(pagedChat, "cancel-paged-session")
                    val pagedErrors = ArrayList<String>()
                    var pagedDone = false
                    pagedChat.readVisualImageBytes("paged-cancel.png", onError = { pagedErrors += it }) { _, _ ->
                        pagedDone = true
                    }
                    val firstPageReply = checkNotNull(cancelReplies.remove(cancelReplies.keys.single()))
                    val pagedOnResult = firstPageReply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
                    val halfBytes = ByteArray(10) { it.toByte() }
                    @Suppress("UNCHECKED_CAST")
                    (pagedOnResult.get(firstPageReply) as (JSONObject) -> Unit)(
                        JSONObject()
                            .put("ok", true)
                            .put("revision", "rev-paged-cancel")
                            .put("mimeType", "image/png")
                            .put("sizeBytes", 20)
                            .put("offset", 0)
                            .put("bytesRead", halfBytes.size)
                            .put("base64", Base64.getEncoder().encodeToString(halfBytes)),
                    )
                    val page2CallId = cancelReplies.keys.single()
                    pagedChat.close()
                    assertFalse(cancelReplies.containsKey(page2CallId))
                    assertFalse(pagedDone)
                    assertEquals(listOf("Chat closed"), pagedErrors)

                    // queueSend late response does not overwrite in-flight activeSendOp/messageId for op2,
                    // and "end" stream frame resets accountUsageLoadingFor.
                    val queueHost = Host(
                        null,
                        "",
                        capabilities = setOf(
                            BotChat.QUEUED_MESSAGES,
                            BotChat.SEND_RECORDED,
                            BotChat.ACCOUNT_USAGE,
                        ),
                    )
                    val queueBot = Bot(queueHost, "queue-bot", "Queue Bot", paused = false, asksBeforeActing = false)
                    val queueChat = BotChat(cancelClient, queueBot, onChange = {})
                    val activeSendOpField = BotChat::class.java.getDeclaredField("activeSendOp").apply { isAccessible = true }
                    val messageIdField = BotChat::class.java.getDeclaredField("messageId").apply { isAccessible = true }
                    val stateField = BotChat::class.java.getDeclaredField("state").apply { isAccessible = true }
                    val sessionIdField = BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }
                    val accountUsageLoadingForField = BotChat::class.java.getDeclaredField("accountUsageLoadingFor").apply { isAccessible = true }
                    val subscriptionField = BotChat::class.java.getDeclaredField("subscription").apply { isAccessible = true }
                    val endedField = BotChat::class.java.getDeclaredField("ended").apply { isAccessible = true }
                    val chatState = stateField.get(queueChat) as ChatState
                    sessionIdField.set(queueChat, "queue-race-session")
                    chatState.apply(
                        JSONObject(
                            """{
                                "type":"snapshot",
                                "fence":1,
                                "page":{
                                    "epoch":"e1",
                                    "items":[{"itemId":"t1","revision":1,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"running"}}],
                                    "submissions":[]
                                }
                            }""",
                        ),
                    )

                    cancelReplies.clear()
                    val op1 = checkNotNull(queueChat.sendTracked("queued first"))
                    val op1CallId = cancelReplies.keys.single()
                    val op1Reply = checkNotNull(cancelReplies.remove(op1CallId))

                    // Turn finishes; op2 is dispatched directly while op1's response is still in flight.
                    chatState.apply(
                        JSONObject(
                            """{
                                "type":"batch",
                                "fence":2,
                                "batch":{
                                    "items":[{"itemId":"t1","revision":2,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"completed"}}],
                                    "submissions":[]
                                }
                            }""",
                        ),
                    )
                    val op2 = checkNotNull(queueChat.sendTracked("direct second"))
                    val op2CallId = cancelReplies.keys.single()
                    assertEquals(op2, activeSendOpField.get(queueChat))
                    assertEquals(op2, messageIdField.get(queueChat))

                    // Late accepted submission response for op1 must NOT clobber op2.
                    val op1OnResult = op1Reply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
                    @Suppress("UNCHECKED_CAST")
                    (op1OnResult.get(op1Reply) as (JSONObject) -> Unit)(
                        JSONObject()
                            .put("ok", true)
                            .put(
                                "value",
                                JSONObject()
                                    .put("clientMessageId", op1)
                                    .put("submission", JSONObject().put("clientMessageId", op1).put("dispatchState", "accepted")),
                            ),
                    )
                    assertEquals(op2, activeSendOpField.get(queueChat))
                    assertEquals(op2, messageIdField.get(queueChat))

                    // Late uncertain-delivery error for queued op1b whose sendRecorded returns recorded=true must NOT clobber op2.
                    chatState.apply(
                        JSONObject(
                            """{
                                "type":"batch",
                                "fence":2,
                                "batch":{
                                    "items":[{"itemId":"t1","revision":3,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"running"}}],
                                    "submissions":[]
                                }
                            }""",
                        ),
                    )
                    val op1b = checkNotNull(queueChat.sendTracked("queued retry"))
                    val op1bCallId = cancelReplies.keys.first { it != op2CallId }
                    val op1bReply = checkNotNull(cancelReplies.remove(op1bCallId))
                    chatState.apply(
                        JSONObject(
                            """{
                                "type":"batch",
                                "fence":2,
                                "batch":{
                                    "items":[],
                                    "submissions":[{"clientMessageId":"$op1b","dispatchState":"accepted","submittedSequence":2}]
                                }
                            }""",
                        ),
                    )
                    val op1bOnError = op1bReply.javaClass.getDeclaredField("onError").apply { isAccessible = true }
                    @Suppress("UNCHECKED_CAST")
                    (op1bOnError.get(op1bReply) as (RpcError) -> Unit)(RpcError.transport("Orca took too long to answer"))
                    val recordedCallId = cancelReplies.keys.first { it != op2CallId }
                    val recordedReply = checkNotNull(cancelReplies.remove(recordedCallId))
                    val recordedOnResult = recordedReply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
                    @Suppress("UNCHECKED_CAST")
                    (recordedOnResult.get(recordedReply) as (JSONObject) -> Unit)(JSONObject().put("recorded", true))
                    assertEquals(op2, activeSendOpField.get(queueChat))
                    assertEquals(op2, messageIdField.get(queueChat))
                    queueChat.close()

                    // "end" stream frame resets accountUsageLoadingFor.
                    cancelReplies.clear()
                    val endChat = BotChat(cancelClient, queueBot, onChange = {})
                    endChat.open("end-reset-session")
                    accountUsageLoadingForField.set(endChat, "end-reset-session")
                    val subId = checkNotNull(subscriptionField.get(endChat))
                    val subReply = checkNotNull(cancelReplies[subId])
                    val subOnResult = subReply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
                    @Suppress("UNCHECKED_CAST")
                    (subOnResult.get(subReply) as (JSONObject) -> Unit)(JSONObject().put("type", "end"))
                    assertTrue(endedField.getBoolean(endChat))
                    assertNull(accountUsageLoadingForField.get(endChat))
                    endChat.close()
                } finally {
                    cancelClient.close()
                }

                targetSelectionMutated = true
                val targetSet = awaitValue<AgentSessionTargetSelectionResult>("agentSession.setTargetSelection (codex)") { onError, onDone ->
                    chat.setTargetSelection("codex", onError = onError, onDone = onDone)
                }
                assertTrue(targetSet.ok)
                assertEquals("codex", targetSet.stagedAgent)

                val targetCleared = awaitValue<AgentSessionTargetSelectionResult>("agentSession.setTargetSelection (null)") { onError, onDone ->
                    chat.setTargetSelection(null, onError = onError, onDone = onDone)
                }
                assertTrue(targetCleared.ok)
                assertNull(targetCleared.stagedAgent)
                targetSelectionMutated = false

                fun botChatField(name: String) =
                    BotChat::class.java.getDeclaredField(name).apply { isAccessible = true }
                val liveTextSeqField = botChatField("liveTextViewerSeq")
                val liveTextToldField = botChatField("liveTextTold")
                val liveTextDesiredField = botChatField("liveTextDesired")
                val liveTextRegisteredField = botChatField("liveTextRegistered")

                onMain {
                    assertTrue(liveTextRegisteredField.getBoolean(chat))
                    assertEquals(0, liveTextSeqField.getInt(chat))
                    assertFalse(liveTextToldField.getBoolean(chat))
                    // Default initiallyShown = false makes an initial false update a no-op.
                    chat.setLiveTextShown(false)
                    assertEquals(0, liveTextSeqField.getInt(chat))
                    assertFalse(liveTextToldField.getBoolean(chat))
                    chat.setLiveTextShown(true)
                    assertEquals(1, liveTextSeqField.getInt(chat))
                    assertTrue(liveTextToldField.getBoolean(chat))
                    // Redundant true call is deduplicated.
                    chat.setLiveTextShown(true)
                    assertEquals(1, liveTextSeqField.getInt(chat))
                    chat.setLiveTextShown(false)
                    assertEquals(2, liveTextSeqField.getInt(chat))
                    assertFalse(liveTextToldField.getBoolean(chat))
                }

                // Calling setLiveTextShown(true) before the first frame arrives flushes after registration.
                assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
                events.clear()
                val preFrameChat = chat(busy) {
                    open("quiet-chat")
                    setLiveTextShown(true)
                }
                try {
                    awaitState(description = "pre-frame quiet-chat loaded") {
                        onMain { preFrameChat.loaded && preFrameChat.sessionId != null }
                    }
                    onMain {
                        assertTrue(liveTextRegisteredField.getBoolean(preFrameChat))
                        assertTrue(liveTextDesiredField.getBoolean(preFrameChat))
                        assertTrue(liveTextToldField.getBoolean(preFrameChat))
                        assertEquals(1, liveTextSeqField.getInt(preFrameChat))
                    }
                } finally {
                    onMain { preFrameChat.close() }
                }

                val textChunk = awaitValue<TextAttachmentChunkResult>("agentSessionAttachment.readTextChunk") { onError, onDone ->
                    chat.readTextAttachmentChunk(
                        "/orca/agent-session-attachments/a/notes.txt",
                        0,
                        24,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals(24, textChunk.bytesRead)
                assertFalse(textChunk.eof)
                assertEquals(64, textChunk.snapshot.length)
                assertTrue(textChunk.decodeUtf8Text().startsWith("Line 1: Checkout retry"))
            } finally {
                if (targetSelectionMutated) {
                    runCatching {
                        awaitValue<AgentSessionTargetSelectionResult>("agentSession.setTargetSelection (cleanup)") { onError, onDone ->
                            chat.setTargetSelection(null, onError = onError, onDone = onDone)
                        }
                    }
                }
                onMain { chat.close() }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        } finally {
            runCatching {
                events.clear()
                val reset = connect()
                awaitEvent("connected")
                standinCall(reset, "standin.resetPrComments")
                standinCall(reset, "standin.resetMcpSessions")
                standinCall(reset, "standin.resetRound99")
            }
        }
    }

    @Test
    fun round99SixtyEightPercentParityInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val primaryHostId = busy.host.id.orEmpty()
        val control = connect()
        assertEquals("connected", next())
        events.clear()

        var nativeChatSub: NativeChatSubscription? = null
        var tabsSubId = ""
        var allTabsSubId = ""
        var accountsSubId = ""
        var orcaAccountSubId = ""

        try {
            try {
                // 1. markdown.saveTab (happy path + stale-version conflict).
                val savedMd = awaitValue<MarkdownSaveTabResult>("markdown.saveTab") { onError, onDone ->
                    directory.saveMarkdownTab(
                        host = primaryHostId,
                        worktree = "w1",
                        tabId = "tab-md-1",
                        baseVersion = "content:52:0123456789abcdef",
                        content = "# Q4 Checkout Plan\n\n- Updated from watch",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("tab-md-1", savedMd.tabId)
                assertEquals("content:40:45e27d29f69ba8bf", savedMd.version)
                assertFalse(savedMd.isDirty)
                assertEquals("# Q4 Checkout Plan\n\n- Updated from watch", savedMd.content)

                val staleMdError = awaitError("markdown.saveTab (stale conflict)") { onError, onDone ->
                    directory.saveMarkdownTab(
                        host = primaryHostId,
                        worktree = "w1",
                        tabId = "tab-md-1",
                        baseVersion = "content:52:0123456789abcdef",
                        content = "# Stale overwrite",
                        onError = onError,
                        onDone = { onDone(it) },
                    )
                }
                assertEquals("File changed on computer — refresh and try again", staleMdError)

                // 2-3. orchestration.workerChatTouch & orchestration.workerTerminalUserInput.
                onMain {
                    directory.touchWorkerTerminal(
                        host = primaryHostId,
                        terminal = "term_1",
                        paneKey = "tab-term-1:leaf-term-1",
                        sessionId = "quiet-chat",
                    )
                }
                val workerChatTouchReply = standinCall(
                    control,
                    "orchestration.workerChatTouch",
                    buildWorkerSubjectParams(
                        paneKey = "tab-term-1:leaf-term-1",
                        sessionId = "quiet-chat",
                    ),
                )
                assertEquals(0, WorkerTouchResult.parse(workerChatTouchReply)?.changed)
                val workerTerminalTouchReply = standinCall(
                    control,
                    "orchestration.workerTerminalUserInput",
                    buildWorkerSubjectParams(
                        paneKey = "tab-term-1:leaf-term-1",
                        sessionId = "quiet-chat",
                        terminal = "term_1",
                    ),
                )
                assertEquals(0, WorkerTouchResult.parse(workerTerminalTouchReply)?.changed)

                // 4-6. nativeChat.{readSession,subscribe,unsubscribe}.
                val nativePage = awaitValue<NativeChatTranscriptPage>("nativeChat.readSession") { onError, onDone ->
                    directory.readNativeChatSession(
                        host = primaryHostId,
                        agent = "claude",
                        sessionId = "quiet-chat",
                        limit = 40,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals(listOf("nc-msg-1", "nc-msg-2"), nativePage.messages.map { it.id })
                assertFalse(nativePage.hasMore)
                assertEquals(0, nativePage.beforeOffset)
                assertEquals("completed", nativePage.lifecycleState)
                assertEquals("turn-1", nativePage.lifecycleTurnId)

                val nativeSnapshotLatch = CountDownLatch(1)
                val nativeAppendedLatch = CountDownLatch(1)
                val nativeSnapshotRef = AtomicReference<NativeChatTranscriptEvent.Snapshot?>()
                val nativeAppendedRef = AtomicReference<NativeChatTranscriptEvent.Appended?>()
                val nativeErrorRef = AtomicReference<String?>()
                nativeChatSub = onMain {
                    directory.subscribeNativeChatTracked(
                        host = primaryHostId,
                        agent = "claude",
                        sessionId = "quiet-chat",
                        limit = 40,
                        onError = { err ->
                            nativeErrorRef.set(err)
                            nativeSnapshotLatch.countDown()
                            nativeAppendedLatch.countDown()
                        },
                    ) { event ->
                        when (event) {
                            is NativeChatTranscriptEvent.Snapshot -> {
                                nativeSnapshotRef.set(event)
                                nativeSnapshotLatch.countDown()
                            }
                            is NativeChatTranscriptEvent.Appended -> {
                                nativeAppendedRef.set(event)
                                nativeAppendedLatch.countDown()
                            }
                            else -> Unit
                        }
                    }
                }
                assertTrue("nativeChat.subscribe snapshot timed out", nativeSnapshotLatch.await(10, TimeUnit.SECONDS))
                assertTrue("nativeChat.subscribe appended timed out", nativeAppendedLatch.await(10, TimeUnit.SECONDS))
                assertNull(nativeErrorRef.get())
                val activeNativeChatSub = checkNotNull(nativeChatSub)
                assertTrue(activeNativeChatSub.rpcId.startsWith("watch-"))
                assertTrue(activeNativeChatSub.subscriptionId.isNotEmpty())
                assertTrue("subscriptionId must differ from rpcId", activeNativeChatSub.subscriptionId != activeNativeChatSub.rpcId)
                assertNotNull(UUID.fromString(activeNativeChatSub.subscriptionId))
                assertEquals(
                    listOf("nc-msg-1", "nc-msg-2"),
                    nativeSnapshotRef.get()?.page?.messages?.map { it.id },
                )
                val appendedMsg = nativeAppendedRef.get()?.messages?.singleOrNull()
                assertEquals("nc-msg-3", appendedMsg?.id)
                assertEquals("Streaming update received.", appendedMsg?.text)
                assertEquals("turn-2", nativeAppendedRef.get()?.lifecycleTurnId)
                onMain {
                    directory.unsubscribeNativeChat(primaryHostId, activeNativeChatSub.subscriptionId, activeNativeChatSub.rpcId)
                    nativeChatSub = null
                }

                // 7-8. settings.update & settings.updateTerminalQuickCommands.
                val updatedSettings = awaitValue<SettingsUpdateResult>("settings.update") { onError, onDone ->
                    directory.updateSettings(
                        patch = SettingsUpdatePatch(
                            compactWorktreeCards = true,
                            hostNotifications = HostNotificationSettingsPatch(terminalBell = true),
                        ),
                        allowHostNotifications = true,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(updatedSettings.settingsJson.optBoolean("compactWorktreeCards"))
                assertTrue(
                    updatedSettings.settingsJson.optJSONObject("hostNotifications")?.optBoolean("terminalBell") == true,
                )
                assertFalse(updatedSettings.botsBlockedByTeam)

                val quickCommandsResult = awaitValue<JSONObject>("settings.updateTerminalQuickCommands") { onError, onDone ->
                    directory.upsertTerminalQuickCommand(
                        id = "qc-watch-status",
                        label = "Git status",
                        command = "git status -s",
                        appendEnter = true,
                        repoId = "r-shop",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                val quickCommands = checkNotNull(quickCommandsResult.optJSONArray("terminalQuickCommands"))
                val upserted = (0 until quickCommands.length())
                    .map { quickCommands.getJSONObject(it) }
                    .singleOrNull { it.optString("id") == "qc-watch-status" }
                assertNotNull(upserted)
                assertEquals("Git status", upserted?.optString("label"))
                assertEquals("git status -s", upserted?.optString("command"))
                assertEquals("repo", upserted?.optJSONObject("scope")?.optString("type"))
                assertEquals("r-shop", upserted?.optJSONObject("scope")?.optString("repoId"))

                // 10-12. ui.get, ui.set, ui.recordFeatureInteraction (bare string), ui.mutateOrcaHookTrust.
                val initialUiFilters = awaitValue<PairedUiFilters>("ui.get") { onError, onDone ->
                    directory.loadUiFilters(onError = onError, onDone = onDone)
                }
                assertFalse(initialUiFilters.showActiveOnly)
                assertFalse(initialUiFilters.hideSleepingWorkspaces)
                assertFalse(initialUiFilters.hideWorkspacesFromOtherDevices)
                assertTrue(initialUiFilters.otherDevicesSupported)

                val uiUpdated = awaitValue<JSONObject>("ui.set") { onError, onDone ->
                    directory.updateUiFilters(
                        UiFilterPatch(showActiveOnly = true),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(uiUpdated.optJSONObject("ui")?.optBoolean("showActiveOnly") == true)

                val clearedHooks = awaitValue<JSONObject>("ui.recordFeatureInteraction + ui.mutateOrcaHookTrust") { onError, onDone ->
                    directory.recordFeatureInteraction(FEATURE_INTERACTION_TERMINAL_TABS)
                    directory.clearOrcaHookTrust("r-shop", onError = onError, onDone = onDone)
                }
                val uiAfterClear = clearedHooks.optJSONObject("ui")
                assertFalse(uiAfterClear?.optJSONObject("trustedOrcaHooks")?.has("r-shop") == true)
                assertEquals(
                    1,
                    uiAfterClear
                        ?.optJSONObject("featureInteractions")
                        ?.optJSONObject(FEATURE_INTERACTION_TERMINAL_TABS)
                        ?.optInt("interactionCount"),
                )

                // 16. agentSession.create (draft, expectedRuntimeFence = null).
                val createdDraft = awaitValue<AgentSessionMutationAck>("agentSession.create") { onError, onDone ->
                    directory.createAgentSessionDraft(
                        host = primaryHostId,
                        sessionId = "draft-watch-99",
                        worktree = "w1",
                        agent = "claude",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(createdDraft.ok)
                assertFalse(createdDraft.replayed)
                assertEquals(1, createdDraft.fence)
                assertEquals("draft-watch-99", createdDraft.sessionId)
                assertEquals("tab-draft-1", createdDraft.tabId)

                // 18-26. session.tabs.{subscribe,unsubscribe,subscribeAll,unsubscribeAll,terminalShellChoices,createTerminal,close,closeLifecycle} & session.readTerminalScrollback.
                val tabsLatch = CountDownLatch(1)
                val tabsEndLatch = CountDownLatch(1)
                val tabsSnapshotRef = AtomicReference<SessionTabsStreamEvent.Snapshot?>()
                val tabsErrorRef = AtomicReference<String?>()
                tabsSubId = onMain {
                    directory.subscribeSessionTabs(
                        host = primaryHostId,
                        worktree = "w1",
                        onError = { err ->
                            tabsErrorRef.set(err)
                            tabsLatch.countDown()
                            tabsEndLatch.countDown()
                        },
                    ) { event ->
                        when (event) {
                            is SessionTabsStreamEvent.Snapshot -> {
                                tabsSnapshotRef.set(event)
                                tabsLatch.countDown()
                            }
                            SessionTabsStreamEvent.End -> tabsEndLatch.countDown()
                            else -> Unit
                        }
                    }
                }
                assertTrue("session.tabs.subscribe timed out", tabsLatch.await(10, TimeUnit.SECONDS))
                assertNull(tabsErrorRef.get())
                assertEquals("w1", tabsSnapshotRef.get()?.snapshot?.worktree)
                assertTrue(tabsSnapshotRef.get()?.snapshot?.tabs?.any { it.id == "tab-md-1" } == true)
                val dirClient = BotDirectory::class.java.getDeclaredField("client").apply { isAccessible = true }.get(directory) as OrcaClient
                // Send session.tabs.unsubscribe while tabsSubId is still registered so we observe the host's
                // { type: "end" } frame before directory.unsubscribeSessionTabs calls client.forget(tabsSubId).
                val unsubTabsResult = awaitValue<JSONObject>("session.tabs.unsubscribe (end check)") { onError, onDone ->
                    dirClient.call(
                        "session.tabs.unsubscribe",
                        JSONObject().put("worktree", "id:w1").put("subscriptionId", tabsSubId),
                        primaryHostId.ifEmpty { null },
                        onError = onError,
                        onResult = onDone,
                    )
                }
                assertTrue(unsubTabsResult.getBoolean("unsubscribed"))
                assertTrue("session.tabs.unsubscribe end timed out", tabsEndLatch.await(10, TimeUnit.SECONDS))
                assertNull(tabsErrorRef.get())
                onMain {
                    directory.unsubscribeSessionTabs(primaryHostId, "w1", tabsSubId)
                    tabsSubId = ""
                }

                assertTrue(OrcaClient.isStreaming("session.tabs.subscribeAll"))
                val allTabsLatch = CountDownLatch(1)
                val allTabsEndLatch = CountDownLatch(1)
                val allTabsSnapshotRef = AtomicReference<SessionTabsAllStreamEvent.Snapshots?>()
                val allTabsErrorRef = AtomicReference<String?>()
                allTabsSubId = onMain {
                    directory.subscribeAllSessionTabs(
                        host = primaryHostId,
                        onError = { err ->
                            allTabsErrorRef.set(err)
                            allTabsLatch.countDown()
                            allTabsEndLatch.countDown()
                        },
                    ) { event ->
                        when (event) {
                            is SessionTabsAllStreamEvent.Snapshots -> {
                                allTabsSnapshotRef.set(event)
                                allTabsLatch.countDown()
                            }
                            SessionTabsAllStreamEvent.End -> allTabsEndLatch.countDown()
                            else -> Unit
                        }
                    }
                }
                assertTrue("session.tabs.subscribeAll timed out", allTabsLatch.await(10, TimeUnit.SECONDS))
                assertNull(allTabsErrorRef.get())
                assertTrue(allTabsSnapshotRef.get()?.authoritative == true)
                assertTrue(allTabsSnapshotRef.get()?.snapshots?.any { it.worktree == "w1" } == true)
                val unsubAllTabsResult = awaitValue<JSONObject>("session.tabs.unsubscribeAll (end check)") { onError, onDone ->
                    dirClient.call(
                        "session.tabs.unsubscribeAll",
                        JSONObject().put("subscriptionId", allTabsSubId),
                        primaryHostId.ifEmpty { null },
                        onError = onError,
                        onResult = onDone,
                    )
                }
                assertTrue(unsubAllTabsResult.getBoolean("unsubscribed"))
                assertTrue("session.tabs.unsubscribeAll end timed out", allTabsEndLatch.await(10, TimeUnit.SECONDS))
                assertNull(allTabsErrorRef.get())
                onMain {
                    directory.unsubscribeAllSessionTabs(primaryHostId, allTabsSubId)
                    allTabsSubId = ""
                }

                val scrollback = awaitValue<SessionTerminalScrollbackResult>("session.readTerminalScrollback") { onError, onDone ->
                    directory.readTerminalScrollback(
                        host = primaryHostId,
                        worktree = "w1",
                        ref = "v1-0123456789abcdef0123456789abcdef",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(scrollback.buffer.contains("saved scrollback output"))

                val shells = awaitValue<SessionTerminalShellChoices>("session.tabs.terminalShellChoices") { onError, onDone ->
                    directory.terminalShellChoices(
                        host = primaryHostId,
                        worktree = "w1",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals(listOf("powershell", "git-bash"), shells.shells)

                val createdTerminal = awaitValue<SessionTerminalCreatedTab>("session.tabs.createTerminal") { onError, onDone ->
                    directory.createTerminalTab(
                        host = primaryHostId,
                        worktree = "w1",
                        shell = "powershell",
                        activate = false,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("tab-term-2", createdTerminal.tab?.id)
                assertEquals("epoch-1", createdTerminal.publicationEpoch)

                val closedUserTab = awaitValue<SessionTabCloseResult>("session.tabs.close") { onError, onDone ->
                    directory.closeSessionTab(
                        host = primaryHostId,
                        worktree = "w1",
                        tabId = "tab-term-2",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(closedUserTab.closed)
                assertTrue(closedUserTab.retirementConfirmed)
                assertTrue(closedUserTab.snapshotRepublished)

                val closedLifecycleTab = awaitValue<SessionTabCloseResult>("session.tabs.closeLifecycle") { onError, onDone ->
                    directory.closeLifecycleTab(
                        host = primaryHostId,
                        worktree = "w1",
                        tabId = "tab-term-1",
                        reason = "pty-exit",
                        publicationEpoch = "epoch-1",
                        terminal = "term_1",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(closedLifecycleTab.closed)
                assertTrue(closedLifecycleTab.retirementConfirmed)
                assertTrue(closedLifecycleTab.snapshotRepublished)

                // 27-28. accounts.{subscribe,unsubscribe}.
                val accountsReadyLatch = CountDownLatch(1)
                val accountsEndLatch = CountDownLatch(1)
                val accountsReadyRef = AtomicReference<AccountsStreamEvent.Ready?>()
                val accountsErrorRef = AtomicReference<String?>()
                onMain {
                    directory.subscribeAccounts(
                        onError = { err ->
                            accountsErrorRef.set(err)
                            accountsReadyLatch.countDown()
                            accountsEndLatch.countDown()
                        },
                    ) { event ->
                        when (event) {
                            is AccountsStreamEvent.Ready -> {
                                accountsReadyRef.set(event)
                                accountsReadyLatch.countDown()
                            }
                            is AccountsStreamEvent.End -> accountsEndLatch.countDown()
                            else -> Unit
                        }
                    }
                }
                assertTrue("accounts.subscribe ready timed out", accountsReadyLatch.await(10, TimeUnit.SECONDS))
                assertNull(accountsErrorRef.get())
                val accountsReady = checkNotNull(accountsReadyRef.get())
                accountsSubId = accountsReady.subscriptionId
                assertNotNull(accountsReady.overview)
                assertTrue(
                    accountsReady.overview?.opencodeAccounts?.options?.any {
                        it.accountId == "11111111-1111-4111-8111-111111111111"
                    } == true,
                )
                onMain { directory.unsubscribeAccounts(accountsSubId) }
                assertTrue("accounts.unsubscribe end timed out", accountsEndLatch.await(10, TimeUnit.SECONDS))
                accountsSubId = ""

                // 29-31. orcaAccount.{selectOrg,subscribe,unsubscribe}.
                val selectedOrg = awaitValue<OrcaAccountStatus>("orcaAccount.selectOrg") { onError, onDone ->
                    directory.selectOrcaOrg(
                        host = primaryHostId,
                        orgId = "org-labs",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("org-labs", selectedOrg.orgId)
                assertEquals("Orca Labs", selectedOrg.orgName)
                assertEquals(
                    listOf(
                        OrcaAccountOrg("org-acme", "Acme Corp", "owner"),
                        OrcaAccountOrg("org-labs", "Orca Labs", "member"),
                    ),
                    selectedOrg.orgs,
                )

                val orcaAccountReadyLatch = CountDownLatch(1)
                val orcaAccountEndLatch = CountDownLatch(1)
                val orcaAccountReadyRef = AtomicReference<OrcaAccountStreamEvent.Ready?>()
                val orcaAccountErrorRef = AtomicReference<String?>()
                onMain {
                    directory.subscribeOrcaAccount(
                        host = primaryHostId,
                        onError = { err ->
                            orcaAccountErrorRef.set(err)
                            orcaAccountReadyLatch.countDown()
                            orcaAccountEndLatch.countDown()
                        },
                    ) { event ->
                        when (event) {
                            is OrcaAccountStreamEvent.Ready -> {
                                orcaAccountReadyRef.set(event)
                                orcaAccountReadyLatch.countDown()
                            }
                            is OrcaAccountStreamEvent.End -> orcaAccountEndLatch.countDown()
                            else -> Unit
                        }
                    }
                }
                assertTrue("orcaAccount.subscribe ready timed out", orcaAccountReadyLatch.await(10, TimeUnit.SECONDS))
                assertNull(orcaAccountErrorRef.get())
                val orcaAccountReady = checkNotNull(orcaAccountReadyRef.get())
                orcaAccountSubId = orcaAccountReady.subscriptionId
                assertEquals("org-labs", orcaAccountReady.status?.orgId)
                assertEquals("Orca Labs", orcaAccountReady.status?.orgName)
                onMain { directory.unsubscribeOrcaAccount(primaryHostId, orcaAccountSubId) }
                assertTrue("orcaAccount.unsubscribe end timed out", orcaAccountEndLatch.await(10, TimeUnit.SECONDS))
                orcaAccountSubId = ""

                // 32-34. google.{status,default.set,bot.set}.
                val googleStatus = awaitValue<GoogleStatusView>("google.status") { onError, onDone ->
                    directory.loadGoogleStatus(
                        host = primaryHostId,
                        check = true,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(googleStatus.hasClient)
                assertEquals("works", googleStatus.clientKey)
                assertEquals("alex@example.com", googleStatus.defaultAccount)
                assertEquals(listOf("alex@example.com", "ops@example.com"), googleStatus.accounts.map { it.email })

                val newDefaultGoogle = awaitValue<String>("google.default.set") { onError, onDone ->
                    directory.setDefaultGoogleAccount(
                        host = primaryHostId,
                        account = "ops@example.com",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("ops@example.com", newDefaultGoogle)

                val botGoogle = awaitValue<GoogleBotAccessResult>("google.bot.set") { onError, onDone ->
                    directory.setBotGoogleAccess(
                        host = primaryHostId,
                        botId = "watch-bot",
                        on = true,
                        accounts = listOf("ops@example.com"),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("watch-bot", botGoogle.botId)
                assertTrue(botGoogle.on)
                assertEquals(listOf("ops@example.com"), botGoogle.accounts)

                // 35. repo.hooks.
                val repoHooks = awaitValue<RepoHooksInfo>("repo.hooks") { onError, onDone ->
                    directory.loadRepoHooks(
                        host = primaryHostId,
                        repoId = "r-shop",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(repoHooks.hasHooksFile)
                assertEquals("bun install", repoHooks.setupScript)
                assertEquals("echo done", repoHooks.archiveScript)
                assertEquals("ask", repoHooks.setupRunPolicy)
                assertEquals("orca.yaml", repoHooks.source)
                assertEquals("abc123", repoHooks.setupTrustHash)

                // 36. pairing.getDirectEndpoints.
                val directEndpoints = awaitValue<DirectEndpointsResult>("pairing.getDirectEndpoints") { onError, onDone ->
                    directory.loadDirectEndpoints(onError = onError, onDone = onDone)
                }
                assertEquals(1, directEndpoints.version)
                assertEquals(listOf("ws://127.0.0.1:41999"), directEndpoints.endpoints)
            } finally {
                onMain {
                    nativeChatSub?.let { directory.unsubscribeNativeChat(primaryHostId, it.subscriptionId, it.rpcId) }
                    if (tabsSubId.isNotEmpty()) directory.unsubscribeSessionTabs(primaryHostId, "w1", tabsSubId)
                    if (allTabsSubId.isNotEmpty()) directory.unsubscribeAllSessionTabs(primaryHostId, allTabsSubId)
                    if (accountsSubId.isNotEmpty()) directory.unsubscribeAccounts(accountsSubId)
                    if (orcaAccountSubId.isNotEmpty()) directory.unsubscribeOrcaAccount(primaryHostId, orcaAccountSubId)
                    directory.stop()
                }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })

            // Chat-scoped Round 99 RPCs: 9. settings.mutateNativeChatSessionOptions, 13-15. agentSession.{hold,release,close}, 17. agentSession.ensure.
            events.clear()
            val chat = chat(busy) { open("quiet-chat") }
            try {
                awaitState(description = "round99 quiet-chat loaded") {
                    onMain { chat.loaded && chat.sessionId != null }
                }

                onMain {
                    chat.touchWorkerChat(paneKey = "tab-term-1:leaf-term-1")
                    chat.hold("watch-holder-1")
                    chat.release("watch-holder-1")
                }
                val holdReply = standinCall(
                    control,
                    "agentSession.hold",
                    JSONObject().put("sessionId", "quiet-chat").put("holderId", "watch-holder-2"),
                )
                assertTrue(holdReply.optBoolean("held"))
                val releaseReply = standinCall(
                    control,
                    "agentSession.release",
                    JSONObject().put("sessionId", "quiet-chat").put("holderId", "watch-holder-2"),
                )
                assertTrue(releaseReply.optBoolean("released"))

                awaitValue<Unit>("settings.mutateNativeChatSessionOptions") { onError, onDone ->
                    chat.rememberOptionPicks(
                        agent = "claude",
                        picks = listOf(
                            NativeChatOptionPick(
                                optionId = "effort",
                                modelId = "claude-sonnet-4-5",
                                stringValue = "high",
                            ),
                        ),
                        onError = onError,
                        onDone = { onDone(Unit) },
                    )
                }

                val ensured = awaitValue<AgentSessionMutationAck>("agentSession.ensure") { onError, onDone ->
                    chat.ensureSession(
                        location = JSONObject()
                            .put("executionHostId", "local")
                            .put("wslDistro", JSONObject.NULL)
                            .put("workspaceId", "w1")
                            .put("workspaceKind", "git-worktree"),
                        provider = "claude",
                        agent = "claude",
                        accountHome = JSONObject()
                            .put("variable", "CLAUDE_CONFIG_DIR")
                            .put("path", "/Users/dev/.claude"),
                        providerHandle = JSONObject()
                            .put("kind", "claude")
                            .put("sessionId", "quiet-chat")
                            .put("leafUuid", JSONObject.NULL),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(ensured.ok)
                assertFalse(ensured.replayed)
                assertEquals(1, ensured.fence)
                assertEquals("quiet-chat", ensured.sessionId)

                val closedSession = awaitValue<AgentSessionMutationAck>("agentSession.close") { onError, onDone ->
                    chat.closeSession(onError = onError, onDone = onDone)
                }
                assertTrue(closedSession.ok)
            } finally {
                onMain { chat.close() }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        } finally {
            runCatching { standinCall(control, "standin.resetRound99") }
        }
    }

    @Test
    fun round100MilestoneSeventyFourPercentParityInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val primaryHostId = busy.host.id.orEmpty()
        val control = connect()
        assertEquals("connected", next())
        events.clear()

        try {
            try {
                // Cluster A — bots (18).
                val unseen = awaitValue<BotUnseenChats>("bots.chats.unseen") { onError, onDone ->
                    directory.loadUnseenBotChats(
                        host = primaryHostId,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals(mapOf("busy-bot" to 2, "watch-bot" to 1), unseen.counts)

                val ghState = awaitValue<BotGitHubState>("bots.github.state") { onError, onDone ->
                    directory.loadBotGitHubState(
                        host = primaryHostId,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(ghState.ok)
                assertEquals("narun", ghState.account)
                assertEquals("signed-in", ghState.ghStatus)
                assertEquals("busy-bot", ghState.defaultBotId)
                assertTrue(
                    ghState.installations.any {
                        it.installationId == "100" &&
                            it.accountLogin == "acme" &&
                            it.repositories == listOf("acme/shop")
                    },
                )
                assertFalse(ghState.toString().contains("https://"))

                val ghUsers = awaitValue<BotDirectoryMembersResult>("bots.github.users") { onError, onDone ->
                    directory.searchBotGitHubUsers(
                        host = primaryHostId,
                        query = "a",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(ghUsers.ok)
                assertTrue(ghUsers.complete)
                assertEquals(listOf("alice", "bob"), ghUsers.members.map { it.name })

                val setGhDefault = awaitValue<BotSimpleResult>("bots.github.setDefaultBot") { onError, onDone ->
                    directory.setBotGitHubDefault(
                        host = primaryHostId,
                        botId = "watch-bot",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(setGhDefault.ok)
                val updatedGhState = awaitValue<BotGitHubState>("bots.github.state (after default change)") { onError, onDone ->
                    directory.loadBotGitHubState(
                        host = primaryHostId,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("watch-bot", updatedGhState.defaultBotId)

                val linearState = awaitValue<BotLinearState>("bots.linear.state") { onError, onDone ->
                    directory.loadBotLinearState(
                        host = primaryHostId,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(linearState.ok)
                val acmeLinear = linearState.workspaces.single { it.workspaceId == "ws-1" }
                assertEquals("Acme", acmeLinear.name)
                assertTrue(acmeLinear.installed)
                assertEquals("busy-bot", acmeLinear.defaultBotId)
                assertFalse(linearState.toString().contains("https://"))

                val linearMembers = awaitValue<BotDirectoryMembersResult>("bots.linear.members") { onError, onDone ->
                    directory.searchBotLinearMembers(
                        host = primaryHostId,
                        workspaceId = "ws-1",
                        query = "a",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(linearMembers.ok)
                assertTrue(linearMembers.complete)
                assertEquals(listOf("Alice"), linearMembers.members.map { it.name })

                val setLinearDefault = awaitValue<BotSimpleResult>("bots.linear.setDefaultBot") { onError, onDone ->
                    directory.setBotLinearDefault(
                        host = primaryHostId,
                        workspaceId = "ws-1",
                        botId = "watch-bot",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(setLinearDefault.ok)
                val updatedLinearState = awaitValue<BotLinearState>("bots.linear.state (after default change)") { onError, onDone ->
                    directory.loadBotLinearState(
                        host = primaryHostId,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals(
                    "watch-bot",
                    updatedLinearState.workspaces.single { it.workspaceId == "ws-1" }.defaultBotId,
                )

                val slackState = awaitValue<BotSlackState>("bots.slack.state") { onError, onDone ->
                    directory.loadBotSlackState(
                        host = primaryHostId,
                        botId = "busy-bot",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(slackState.ok)
                assertEquals("installed", slackState.state)
                assertEquals("T1", slackState.teamId)
                assertEquals("Acme Slack", slackState.teamName)
                assertEquals(1, slackState.teamCount)

                val slackMembers = awaitValue<BotDirectoryMembersResult>("bots.slack.members") { onError, onDone ->
                    directory.searchBotSlackMembers(
                        host = primaryHostId,
                        botId = "busy-bot",
                        query = "a",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(slackMembers.ok)
                assertTrue(slackMembers.complete)
                assertEquals(listOf("Alice"), slackMembers.members.map { it.name })

                val composioStatus = checkNotNull(
                    awaitValue<BotComposioStatus?>("bots.composio.status") { onError, onDone ->
                        directory.loadBotComposioStatus(
                            host = primaryHostId,
                            botId = "busy-bot",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("ok", composioStatus.keyState)
                assertTrue(composioStatus.added)
                assertNull(composioStatus.retryAt)

                val composioApps = awaitValue<BotComposioAppsResult>("bots.composio.apps") { onError, onDone ->
                    directory.loadBotComposioApps(
                        host = primaryHostId,
                        botId = "busy-bot",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(composioApps.apps.any { it.slug == "notion" && it.name == "Notion" })
                assertNull(composioApps.nextCursor)

                val composioApp = checkNotNull(
                    awaitValue<BotComposioApp?>("bots.composio.app") { onError, onDone ->
                        directory.loadBotComposioApp(
                            host = primaryHostId,
                            botId = "busy-bot",
                            app = "notion",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("notion", composioApp.slug)
                assertEquals("Notion", composioApp.name)
                assertEquals("composio", composioApp.signIn)

                val composioConnections = awaitValue<BotComposioConnectionsResult>("bots.composio.connections") { onError, onDone ->
                    directory.loadBotComposioConnections(
                        host = primaryHostId,
                        botId = "busy-bot",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                val notionConn = composioConnections.connections.single()
                assertEquals("conn-notion-1", notionConn.id)
                assertEquals("notion", notionConn.app)
                assertEquals("active", notionConn.status)
                assertEquals(listOf("slack"), composioConnections.pendingApps)
                assertFalse(composioConnections.toString().contains("http"))
                assertFalse(composioConnections.toString().contains("secret-connect"))
                assertTrue(
                    BotComposioConnectionsResult::class.java.declaredFields.none {
                        it.name.contains("url", ignoreCase = true)
                    },
                )

                val eventsStatus = checkNotNull(
                    awaitValue<BotComposioEventsStatus?>("bots.composio.eventsStatus") { onError, onDone ->
                        directory.loadBotComposioEventsStatus(
                            host = primaryHostId,
                            botId = "busy-bot",
                            hookId = "hook-1",
                            trigger = "SLACK_NEW_MESSAGE",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("ours", eventsStatus.target)
                assertTrue(eventsStatus.on)
                assertEquals(true, eventsStatus.signed)

                val limitCheck = awaitValue<BotComposioLimitCheck>("bots.composio.checkLimit") { onError, onDone ->
                    directory.checkBotComposioLimit(
                        host = primaryHostId,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertFalse(limitCheck.limited)

                val googleSetup = awaitValue<BotGoogleSetupState>("bots.googleSetup.read") { onError, onDone ->
                    directory.loadBotGoogleSetup(
                        host = primaryHostId,
                        botId = "busy-bot",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(googleSetup.hasRun)
                assertEquals("done", googleSetup.status)
                assertNull(googleSetup.blocker)
                assertFalse(googleSetup.keyMissing)

                val sharePartFiles = awaitValue<List<BotSharePartFile>>("bots.share.view") { onError, onDone ->
                    directory.viewBotSharePart(
                        host = primaryHostId,
                        botId = "busy-bot",
                        candidateId = "cand-1",
                        part = "soul",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                val soulFile = sharePartFiles.single()
                assertEquals("SOUL.md", soulFile.path)
                assertEquals("# Shared bot", soulFile.text)
                assertEquals(0, soulFile.flagCount)

                val shareReview = checkNotNull(
                    awaitValue<BotShareReviewResult?>("bots.share.review") { onError, onDone ->
                        directory.reviewBotShare(
                            host = primaryHostId,
                            shareId = "share_123",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("share_123", shareReview.shareId)
                assertEquals("v1", shareReview.versionId)
                assertEquals("alice", shareReview.publisher)
                assertEquals("Helper Bot", shareReview.botName)
                assertEquals(1, shareReview.fileCount)
                assertEquals(0, shareReview.flagCount)
                assertEquals(0, shareReview.leftOutCount)
                assertEquals("rev-1", shareReview.reviewId)
                val publishedAt = checkNotNull(shareReview.publishedAt)
                assertTrue(publishedAt.isNotEmpty())
                assertEquals(listOf("SOUL.md"), shareReview.files.map { it.path })
                assertEquals("# Shared bot", shareReview.files.single().text)
                assertTrue(shareReview.leftOut.isEmpty())

                // Cluster B — files (10).
                val dirBrowse = checkNotNull(
                    awaitValue<ServerDirBrowseResult?>("files.browseServerDir") { onError, onDone ->
                        directory.browseServerDir(
                            host = primaryHostId,
                            path = "/workspace",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("/workspace", dirBrowse.resolvedPath)
                assertTrue(dirBrowse.entries.any { it.name == "shop" && it.isDirectory && it.isGitRepo })
                assertTrue(dirBrowse.entries.any { it.name == "notes" && it.isDirectory && !it.isGitRepo })

                val resolvedPath = awaitValue<TerminalPathResolution>("files.resolveTerminalPath") { onError, onDone ->
                    directory.resolveTerminalPath(
                        host = primaryHostId,
                        worktree = "w1",
                        pathText = "src/app.ts",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("w1", resolvedPath.worktree)
                assertEquals("src/app.ts", resolvedPath.relativePath)
                assertEquals("/workspace/shop/src/app.ts", resolvedPath.absolutePath)
                assertTrue(resolvedPath.exists)
                assertFalse(resolvedPath.isDirectory)

                val artifactPath = "/workspace/shop/artifact.log"
                val artifactStat = checkNotNull(
                    awaitValue<TerminalArtifactStat?>("files.statTerminalArtifact") { onError, onDone ->
                        directory.statTerminalArtifact(
                            host = primaryHostId,
                            worktree = "w1",
                            grantId = "grant-1",
                            absolutePath = artifactPath,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals(42L, artifactStat.size)
                assertFalse(artifactStat.isDirectory)

                val expectedArtifact = "Artifact output line 1\nArtifact output line 2"
                val artifactText = checkNotNull(
                    awaitValue<TerminalArtifactText?>("files.readTerminalArtifact") { onError, onDone ->
                        directory.readTerminalArtifact(
                            host = primaryHostId,
                            worktree = "w1",
                            grantId = "grant-1",
                            absolutePath = artifactPath,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals(expectedArtifact, artifactText.content)
                assertFalse(artifactText.truncated)
                assertEquals(45, artifactText.byteLength)

                val artifactPreview = awaitValue<TerminalArtifactPreview>("files.readTerminalArtifactPreview") { onError, onDone ->
                    directory.readTerminalArtifactPreview(
                        host = primaryHostId,
                        worktree = "w1",
                        grantId = "grant-1",
                        absolutePath = artifactPath,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertFalse(artifactPreview.isBinary)
                assertNotNull(artifactPreview.text)
                assertEquals(expectedArtifact, artifactPreview.text)
                assertFalse(artifactPreview.truncated)

                val chunk1 = checkNotNull(
                    awaitValue<TerminalArtifactChunk?>("files.readTerminalArtifactChunk (1)") { onError, onDone ->
                        directory.readTerminalArtifactChunk(
                            host = primaryHostId,
                            worktree = "w1",
                            grantId = "grant-1",
                            absolutePath = artifactPath,
                            offset = 0,
                            length = 16,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals(0, chunk1.offset)
                assertEquals(16, chunk1.bytesRead)
                assertFalse(chunk1.eof)

                val chunk2 = checkNotNull(
                    awaitValue<TerminalArtifactChunk?>("files.readTerminalArtifactChunk (2)") { onError, onDone ->
                        directory.readTerminalArtifactChunk(
                            host = primaryHostId,
                            worktree = "w1",
                            grantId = "grant-1",
                            absolutePath = artifactPath,
                            offset = 16,
                            length = 64,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals(16, chunk2.offset)
                assertEquals(29, chunk2.bytesRead)
                assertTrue(chunk2.eof)
                val decodedArtifact = String(
                    Base64.getDecoder().decode(chunk1.contentBase64) +
                        Base64.getDecoder().decode(chunk2.contentBase64),
                    Charsets.UTF_8,
                )
                assertEquals(expectedArtifact, decodedArtifact)

                awaitValue<Unit>("files.createDir") { onError, onDone ->
                    directory.createWorkspaceDir(
                        host = primaryHostId,
                        worktree = "w1",
                        relativePath = "notes-dir",
                        onError = onError,
                        onDone = { onDone(Unit) },
                    )
                }
                val dupDirError = awaitError("files.createDir (duplicate)") { onError, onDone ->
                    directory.createWorkspaceDir(
                        host = primaryHostId,
                        worktree = "w1",
                        relativePath = "notes-dir",
                        onError = onError,
                        onDone = { onDone(Unit) },
                    )
                }
                assertTrue("Expected EEXIST error, got: $dupDirError", dupDirError.contains("EEXIST"))

                awaitValue<Unit>("files.createFile") { onError, onDone ->
                    directory.createWorkspaceFile(
                        host = primaryHostId,
                        worktree = "w1",
                        relativePath = "notes-dir/todo.md",
                        onError = onError,
                        onDone = { onDone(Unit) },
                    )
                }
                awaitValue<Unit>("files.rename") { onError, onDone ->
                    directory.renameWorkspaceFile(
                        host = primaryHostId,
                        worktree = "w1",
                        oldRelativePath = "notes-dir/todo.md",
                        newRelativePath = "notes-dir/done.md",
                        onError = onError,
                        onDone = { onDone(Unit) },
                    )
                }
                awaitValue<Unit>("files.copy") { onError, onDone ->
                    directory.copyWorkspaceFile(
                        host = primaryHostId,
                        worktree = "w1",
                        sourceRelativePath = "notes-dir/done.md",
                        destinationRelativePath = "notes-dir/copy.md",
                        onError = onError,
                        onDone = { onDone(Unit) },
                    )
                }

                // Cluster C — mcpServers (2).
                val previewServers = awaitValue<List<McpPastePreviewServer>>("mcpServers.previewPaste") { onError, onDone ->
                    directory.previewMcpPaste(
                        host = primaryHostId,
                        source = "{\"mcpServers\":{\"sqlite\":{\"command\":\"npx\",\"args\":[\"-y\",\"mcp-sqlite\"]}}}",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                val sqlitePreview = previewServers.single()
                assertEquals("sqlite", sqlitePreview.name)
                assertEquals("command", sqlitePreview.transport)
                assertEquals("npx -y mcp-sqlite", sqlitePreview.detail)

                val copiedMcp = awaitValue<JSONObject>("mcpServers.copy") { onError, onDone ->
                    directory.copyMcpServer(
                        host = primaryHostId,
                        key = "claude:sqlite",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                val copiedServer = copiedMcp.optJSONObject("server")
                assertNotNull(copiedServer)
                assertEquals("mcp-copied-1", copiedServer?.optString("id"))
                assertEquals("sqlite", copiedServer?.optString("name"))

                // Cluster D — terminal (3).
                val focusResult = awaitValue<TerminalFocusResult>("terminal.focus") { onError, onDone ->
                    directory.focusTerminal(
                        host = primaryHostId,
                        terminal = "term_1",
                        navigation = "caller",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("term_1", focusResult.handle)
                assertEquals("tab-term-1", focusResult.tabId)
                assertEquals("w1", focusResult.worktreeId)
                assertFalse(focusResult.navigated)

                val displayMode = checkNotNull(
                    awaitValue<TerminalDisplayModeResult?>("terminal.setDisplayMode") { onError, onDone ->
                        directory.setTerminalDisplayMode(
                            host = primaryHostId,
                            terminal = "term_1",
                            mode = "auto",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("auto", displayMode.mode)
                assertEquals(1, displayMode.seq)

                val viewportUpdate = awaitValue<TerminalViewportUpdateResult>("terminal.updateViewport") { onError, onDone ->
                    directory.updateTerminalViewport(
                        host = primaryHostId,
                        terminal = "term_1",
                        clientId = "watch-client-1",
                        cols = 40,
                        rows = 16,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(viewportUpdate.updated)
                assertTrue(viewportUpdate.applied)
                assertEquals(2, viewportUpdate.seq)

                // Cluster E — repo & folderWorkspace (3).
                val savedPreset = checkNotNull(
                    awaitValue<SavedSparsePresetResult?>("repo.saveSparsePreset") { onError, onDone ->
                        directory.saveRepoSparsePreset(
                            host = primaryHostId,
                            repoId = "r-shop",
                            name = "Watch",
                            directories = listOf("wear"),
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("preset-r100", savedPreset.id)
                assertEquals("r-shop", savedPreset.repoId)
                assertEquals("Watch", savedPreset.name)
                assertEquals(listOf("wear"), savedPreset.directories)

                val updatedRepoJson = awaitValue<JSONObject>("repo.update") { onError, onDone ->
                    directory.updateRepoSafePrefs(
                        host = primaryHostId,
                        repoId = "r-shop",
                        updates = RepoSafeUpdates(displayName = "Shop Watch", forkSyncMode = "ask"),
                        onError = onError,
                        onDone = onDone,
                    )
                }
                val updatedRepo = updatedRepoJson.optJSONObject("repo")
                assertEquals("r-shop", updatedRepo?.optString("id"))
                assertEquals("Shop Watch", updatedRepo?.optString("displayName"))
                assertEquals("ask", updatedRepo?.optString("forkSyncMode"))

                val createdFolder = awaitValue<FolderWorkspaceCreateResult>("folderWorkspace.create") { onError, onDone ->
                    directory.createFolderWorkspace(
                        host = primaryHostId,
                        projectGroupId = "pg-core",
                        name = "Notes",
                        folderPath = "/workspace/notes",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("folder-r100", createdFolder.id)
                assertEquals("Notes", createdFolder.name)
                assertEquals("/workspace/notes", createdFolder.folderPath)
            } finally {
                onMain { directory.stop() }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        } finally {
            runCatching { standinCall(control, "standin.resetRound100") }
        }
    }

    @Test
    fun round101CompleteSafeFrontierParityInterop() {
        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val primaryHostId = busy.host.id.orEmpty()
        val control = connect()
        assertEquals("connected", next())
        events.clear()

        try {
            try {
                // 1. browser.tabCreate (safe about:blank + file: rejection).
                val tab = checkNotNull(
                    awaitValue<BrowserTabCreatedResult?>("browser.tabCreate") { onError, onDone ->
                        directory.browserCreateTab(
                            host = primaryHostId,
                            url = "about:blank",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("bpage-1", tab.browserPageId)
                assertEquals(1, tab.frameSeq)

                val fileTabClientError = awaitError("browser.tabCreate (file scheme client)") { onError, onDone ->
                    directory.browserCreateTab(
                        host = primaryHostId,
                        url = "file:///etc/passwd",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("Invalid browser tab request", fileTabClientError)

                val fileTabServerError = awaitError("browser.tabCreate (file scheme server)") { onError, onDone ->
                    control.call(
                        "browser.tabCreate",
                        JSONObject().put("url", "file:///etc/passwd"),
                        primaryHostId.ifEmpty { null },
                        onError,
                    ) { onDone(it) }
                }
                assertTrue("Expected Blocked browser URL error, got: $fileTabServerError", fileTabServerError.contains("Blocked browser URL"))

                // 2. browser.goto (normalized URL + javascript: rejection).
                val gotoPage = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.goto") { onError, onDone ->
                        directory.browserGoto(
                            host = primaryHostId,
                            url = "https://example.com",
                            page = tab.browserPageId,
                            expectUrl = "about:blank",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("https://example.com/", gotoPage.url)
                assertEquals("Example Page", gotoPage.title)

                val jsGotoClientError = awaitError("browser.goto (javascript scheme client)") { onError, onDone ->
                    directory.browserGoto(
                        host = primaryHostId,
                        url = "javascript:alert(1)",
                        page = tab.browserPageId,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("Invalid browser URL", jsGotoClientError)

                val jsGotoServerError = awaitError("browser.goto (javascript scheme server)") { onError, onDone ->
                    control.call(
                        "browser.goto",
                        JSONObject().put("url", "javascript:alert(1)").put("page", tab.browserPageId),
                        primaryHostId.ifEmpty { null },
                        onError,
                    ) { onDone(it) }
                }
                assertTrue("Expected Blocked browser URL error, got: $jsGotoServerError", jsGotoServerError.contains("Blocked browser URL"))

                for (blockedUrl in listOf("blob:https://example.com/1234", "ftp://example.com/file.txt", "about:blank")) {
                    val clientErr = awaitError("browser.goto ($blockedUrl client)") { onError, onDone ->
                        directory.browserGoto(
                            host = primaryHostId,
                            url = blockedUrl,
                            page = tab.browserPageId,
                            onError = onError,
                            onDone = onDone,
                        )
                    }
                    assertEquals("Invalid browser URL", clientErr)

                    val serverErr = awaitError("browser.goto ($blockedUrl server)") { onError, onDone ->
                        control.call(
                            "browser.goto",
                            JSONObject().put("url", blockedUrl).put("page", tab.browserPageId),
                            primaryHostId.ifEmpty { null },
                            onError,
                        ) { onDone(it) }
                    }
                    assertTrue("Expected Blocked browser URL error for $blockedUrl, got: $serverErr", serverErr.contains("Blocked browser URL"))
                }

                // expectUrl mismatch checks on browser.back, browser.forward, browser.reload, browser.dialogDismiss.
                val wrongExpectUrl = "https://stale.example.com/"
                val backMismatch = awaitError("browser.back (expectUrl mismatch)") { onError, onDone ->
                    directory.browserBack(
                        host = primaryHostId,
                        page = tab.browserPageId,
                        expectUrl = wrongExpectUrl,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("Page changed — refresh and try again", backMismatch)

                val forwardMismatch = awaitError("browser.forward (expectUrl mismatch)") { onError, onDone ->
                    directory.browserForward(
                        host = primaryHostId,
                        page = tab.browserPageId,
                        expectUrl = wrongExpectUrl,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("Page changed — refresh and try again", forwardMismatch)

                val reloadMismatch = awaitError("browser.reload (expectUrl mismatch)") { onError, onDone ->
                    directory.browserReload(
                        host = primaryHostId,
                        page = tab.browserPageId,
                        expectUrl = wrongExpectUrl,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("Page changed — refresh and try again", reloadMismatch)

                val dialogMismatch = awaitError("browser.dialogDismiss (expectUrl mismatch)") { onError, onDone ->
                    directory.browserDismissDialog(
                        host = primaryHostId,
                        page = tab.browserPageId,
                        expectUrl = wrongExpectUrl,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("Page changed — refresh and try again", dialogMismatch)

                // 3. browser.back.
                val backPage = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.back") { onError, onDone ->
                        directory.browserBack(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            expectUrl = "https://example.com/",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("about:blank", backPage.url)

                // 4. browser.forward.
                val forwardPage = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.forward") { onError, onDone ->
                        directory.browserForward(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            expectUrl = "about:blank",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("https://example.com/", forwardPage.url)

                // 5. browser.reload.
                val reloadPage = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.reload") { onError, onDone ->
                        directory.browserReload(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            expectUrl = "https://example.com/",
                            ignoreCache = true,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("https://example.com/", reloadPage.url)
                assertEquals("Example Page", reloadPage.title)

                // 6. browser.stop.
                val stopPage = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.stop") { onError, onDone ->
                        directory.browserStop(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("https://example.com/", stopPage.url)
                assertEquals("Example Page", stopPage.title)

                // 7. browser.dialogDismiss.
                val dismissed = checkNotNull(
                    awaitValue<BrowserDialogDismissResult?>("browser.dialogDismiss") { onError, onDone ->
                        directory.browserDismissDialog(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            expectUrl = "https://example.com/",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertFalse(dismissed.accepted)
                assertEquals("bpage-1", dismissed.browserPageId)
                assertEquals("https://example.com/", dismissed.checkedUrl)

                // 8. browser.viewport (set mobile viewport, then reset).
                val viewportSet = checkNotNull(
                    awaitValue<BrowserViewportResult?>("browser.viewport (set)") { onError, onDone ->
                        directory.browserSetViewport(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            width = 390,
                            height = 844,
                            deviceScaleFactor = 2.0,
                            mobile = true,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertFalse(viewportSet.reset)
                assertEquals(390, viewportSet.width)
                assertEquals(844, viewportSet.height)
                assertEquals(2.0, checkNotNull(viewportSet.deviceScaleFactor), 0.001)
                assertEquals(true, viewportSet.mobile)

                val viewportReset = checkNotNull(
                    awaitValue<BrowserViewportResult?>("browser.viewport (reset)") { onError, onDone ->
                        directory.browserSetViewport(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            reset = true,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertTrue(viewportReset.reset)

                // Second browser.tabCreate yields bpage-2 with independent history from bpage-1.
                val tab2 = checkNotNull(
                    awaitValue<BrowserTabCreatedResult?>("browser.tabCreate (second tab)") { onError, onDone ->
                        directory.browserCreateTab(
                            host = primaryHostId,
                            url = "about:blank",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("bpage-2", tab2.browserPageId)
                assertEquals(1, tab2.frameSeq)

                val tab2Goto = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.goto (bpage-2)") { onError, onDone ->
                        directory.browserGoto(
                            host = primaryHostId,
                            url = "https://example.org",
                            page = tab2.browserPageId,
                            expectUrl = "about:blank",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("https://example.org/", tab2Goto.url)

                val tab2Back = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.back (bpage-2)") { onError, onDone ->
                        directory.browserBack(
                            host = primaryHostId,
                            page = tab2.browserPageId,
                            expectUrl = "https://example.org/",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("about:blank", tab2Back.url)

                val tab1StillSame = checkNotNull(
                    awaitValue<BrowserPageResult?>("browser.reload (bpage-1 still on example.com)") { onError, onDone ->
                        directory.browserReload(
                            host = primaryHostId,
                            page = tab.browserPageId,
                            expectUrl = "https://example.com/",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("https://example.com/", tab1StillSame.url)

                // 9. repo.checkCloneTarget (free and taken).
                val cloneFree = checkNotNull(
                    awaitValue<CloneTargetCheckResult?>("repo.checkCloneTarget (free)") { onError, onDone ->
                        directory.checkRepoCloneTarget(
                            host = primaryHostId,
                            url = "https://github.com/acme/demo-repo.git",
                            destination = "/workspace",
                            folderName = "demo-repo",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("free", cloneFree.status)
                assertEquals("demo-repo", cloneFree.folderName)
                assertNull(cloneFree.suggestedFolderName)

                val cloneTaken = checkNotNull(
                    awaitValue<CloneTargetCheckResult?>("repo.checkCloneTarget (taken)") { onError, onDone ->
                        directory.checkRepoCloneTarget(
                            host = primaryHostId,
                            url = "https://github.com/acme/shop.git",
                            destination = "/workspace",
                            folderName = "shop",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("taken", cloneTaken.status)
                assertEquals("shop", cloneTaken.folderName)
                assertEquals("not-empty", cloneTaken.reason)
                assertEquals("shop-2", cloneTaken.suggestedFolderName)

                for (badDest in listOf("workspace", "/workspace/../etc")) {
                    val cloneClientErr = awaitError("repo.checkCloneTarget ($badDest client)") { onError, onDone ->
                        directory.checkRepoCloneTarget(
                            host = primaryHostId,
                            url = "https://github.com/acme/demo-repo.git",
                            destination = badDest,
                            onError = onError,
                            onDone = onDone,
                        )
                    }
                    assertEquals("Invalid clone target request", cloneClientErr)

                    val cloneServerErr = awaitError("repo.checkCloneTarget ($badDest server)") { onError, onDone ->
                        control.call(
                            "repo.checkCloneTarget",
                            JSONObject()
                                .put("url", "https://github.com/acme/demo-repo.git")
                                .put("destination", badDest),
                            primaryHostId.ifEmpty { null },
                            onError,
                        ) { onDone(it) }
                    }
                    assertTrue(
                        "Expected Invalid clone destination error for $badDest, got: $cloneServerErr",
                        cloneServerErr.contains("Invalid clone destination"),
                    )
                }

                // 10. repo.add.
                val addedRepo = checkNotNull(
                    awaitValue<RepoAdmissionResult?>("repo.add") { onError, onDone ->
                        directory.addExistingRepo(
                            host = primaryHostId,
                            path = "/workspace/notes",
                            kind = "folder",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertTrue(addedRepo.ok)
                assertEquals("r-added-1", addedRepo.repoId)
                assertEquals("/workspace/notes", addedRepo.path)

                // 11. repo.create (success and data-returned targetNotEmpty error).
                val createdRepo = checkNotNull(
                    awaitValue<RepoAdmissionResult?>("repo.create (ok)") { onError, onDone ->
                        directory.createNewRepo(
                            host = primaryHostId,
                            parentPath = "/workspace",
                            name = "new-app",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertTrue(createdRepo.ok)
                assertEquals("r-created-1", createdRepo.repoId)
                assertEquals("new-app", createdRepo.displayName)
                assertEquals("/workspace/new-app", createdRepo.path)

                val existingRepo = checkNotNull(
                    awaitValue<RepoAdmissionResult?>("repo.create (exists)") { onError, onDone ->
                        directory.createNewRepo(
                            host = primaryHostId,
                            parentPath = "/workspace",
                            name = "exists",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertFalse(existingRepo.ok)
                assertEquals("targetNotEmpty", existingRepo.errorCode)
                assertEquals("Directory is not empty", existingRepo.error)

                // 12. files.writeIfUnchanged (signature conflict, unchanged, and update).
                val readmeRead = standinCall(
                    control,
                    "files.read",
                    JSONObject().put("worktree", "id:w1").put("relativePath", "README.md"),
                )
                val initialReadme = readmeRead.getString("content")
                assertEquals("# Shop\n\nCheckout service with regional tax rounding.", initialReadme)
                val initialSig = diskBaselineSignature(initialReadme)
                assertEquals("9aec58ef-3df9bb29-34", initialSig)

                val writeConflict = awaitValue<FileWriteIfUnchangedResult>("files.writeIfUnchanged (bad signature)") { onError, onDone ->
                    directory.writeFileIfUnchanged(
                        host = primaryHostId,
                        worktree = "w1",
                        relativePath = "README.md",
                        content = "# Shop\n\nStale edit.",
                        expectedSignature = "0-0-0",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertFalse(writeConflict.ok)
                assertFalse(writeConflict.unchanged)
                assertEquals("changed", writeConflict.diskConflict)

                val writeUnchanged = awaitValue<FileWriteIfUnchangedResult>("files.writeIfUnchanged (unchanged)") { onError, onDone ->
                    directory.writeFileIfUnchanged(
                        host = primaryHostId,
                        worktree = "w1",
                        relativePath = "README.md",
                        content = initialReadme,
                        expectedSignature = initialSig,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(writeUnchanged.ok)
                assertTrue(writeUnchanged.unchanged)
                assertNull(writeUnchanged.diskConflict)

                val updatedReadme = "# Shop\n\nUpdated checkout service notes."
                val writeUpdated = awaitValue<FileWriteIfUnchangedResult>("files.writeIfUnchanged (update)") { onError, onDone ->
                    directory.writeFileIfUnchanged(
                        host = primaryHostId,
                        worktree = "w1",
                        relativePath = "README.md",
                        content = updatedReadme,
                        expectedSignature = initialSig,
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(writeUpdated.ok)
                assertFalse(writeUpdated.unchanged)
                assertNull(writeUpdated.diskConflict)

                val readmeAfter = standinCall(
                    control,
                    "files.read",
                    JSONObject().put("worktree", "id:w1").put("relativePath", "README.md"),
                )
                assertEquals(updatedReadme, readmeAfter.getString("content"))

                // 13. bots.composio.key.
                val composioKey = checkNotNull(
                    awaitValue<BotComposioKeyInfo?>("bots.composio.key") { onError, onDone ->
                        directory.loadBotComposioKeyInfo(
                            host = primaryHostId,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("ok", composioKey.keyState)
                assertEquals("9a7f", composioKey.hint)
                assertEquals("orca-watch-demo", composioKey.eventsProject)
                assertTrue(composioKey.eventsHere)
                assertFalse(composioKey.eventsElsewhere)

                // 14. terminal.wait (satisfied and blocked).
                val waitReady = checkNotNull(
                    awaitValue<TerminalWaitResult?>("terminal.wait (term_1)") { onError, onDone ->
                        directory.waitForTerminal(
                            host = primaryHostId,
                            terminal = "term_1",
                            condition = "tui-idle",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("term_1", waitReady.handle)
                assertEquals("tui-idle", waitReady.condition)
                assertTrue(waitReady.satisfied)
                assertEquals("running", waitReady.status)
                assertNull(waitReady.exitCode)
                assertNull(waitReady.blockedReason)

                val waitBlocked = checkNotNull(
                    awaitValue<TerminalWaitResult?>("terminal.wait (term_blocked)") { onError, onDone ->
                        directory.waitForTerminal(
                            host = primaryHostId,
                            terminal = "term_blocked",
                            condition = "tui-idle",
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("term_blocked", waitBlocked.handle)
                assertEquals("tui-idle", waitBlocked.condition)
                assertFalse(waitBlocked.satisfied)
                assertEquals("running", waitBlocked.status)
                assertNull(waitBlocked.exitCode)
                assertEquals("agent-approval-prompt", waitBlocked.blockedReason)

                val terminalListPayload = standinCall(control, "terminal.list", JSONObject())
                val term1Row = terminalListPayload.getJSONArray("terminals").let { arr ->
                    (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getString("handle") == "term_1" }
                }
                val term1IncarnationId = term1Row.getString("incarnationId")
                assertEquals("inc_1", term1IncarnationId)

                val waitMatchingInc = checkNotNull(
                    awaitValue<TerminalWaitResult?>("terminal.wait (term_1 inc_1)") { onError, onDone ->
                        directory.waitForTerminal(
                            host = primaryHostId,
                            terminal = "term_1",
                            condition = "tui-idle",
                            expectedIncarnationId = term1IncarnationId,
                            onError = onError,
                            onDone = onDone,
                        )
                    },
                )
                assertEquals("term_1", waitMatchingInc.handle)
                assertTrue(waitMatchingInc.satisfied)
                assertEquals("running", waitMatchingInc.status)

                val waitStaleIncErr = awaitError("terminal.wait (term_1 inc-stale)") { onError, onDone ->
                    directory.waitForTerminal(
                        host = primaryHostId,
                        terminal = "term_1",
                        condition = "tui-idle",
                        expectedIncarnationId = "inc-stale",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertEquals("Terminal restarted — reopen it", waitStaleIncErr)

                // 15. speech.dictation.setup.
                val speechSetup = awaitValue<SpeechModelsListResult>("speech.dictation.setup") { onError, onDone ->
                    directory.updateSpeechDictationSetup(
                        enabled = true,
                        modelId = "whisper-small-en",
                        dictationMode = "hold",
                        onError = onError,
                        onDone = onDone,
                    )
                }
                assertTrue(speechSetup.ready)
                assertTrue(speechSetup.models.any { it.id == "whisper-small-en" && it.installed })

                val speechAfter = standinCall(control, "speech.models.list")
                assertTrue(speechAfter.optBoolean("enabled"))
                assertEquals("whisper-small-en", speechAfter.optString("selectedModelId"))
                assertEquals("hold", speechAfter.optString("dictationMode"))
            } finally {
                onMain { directory.stop() }
            }

            assertTrue("unexpected failure events: $events", events.none { it is String && it.startsWith("failed:") })
        } finally {
            runCatching { standinCall(control, "standin.resetRound101") }
        }
    }

    @Test
    fun round107SchemaAndHardeningInterop() {
        val requiredSubmissionFields = listOf(
            "clientMessageId",
            "fence",
            "payloadFingerprint",
            "dispatchState",
            "providerItemId",
            "reason",
            "submittedAt",
            "resolvedAt",
        )
        fun assertSubmissionSchemaFields(label: String, submission: JSONObject) {
            for (field in requiredSubmissionFields) {
                assertTrue("$label missing field '$field': $submission", submission.has(field))
            }
        }

        val directory = directory()
        val busy = directory.bot("Busy bot").bot
        val watch = directory.bot("Watch").bot
        val control = connect()
        awaitEvent("connected")

        // 1. agent.launchReplay journal snapshot submission contains all 8 AgentJournalSubmissionSchema fields.
        val launchRes = standinCall(
            control,
            "agent.launchReplay",
            JSONObject()
                .put("agent", "claude")
                .put("operationId", Mutations.newOperationId())
                .put("target", JSONObject().put("kind", "existing").put("worktree", "id:w1"))
                .put("prompt", JSONObject().put("text", "Round 107 launch schema").put("delivery", "submit"))
                .put("nativeChatDefault", true)
                .put("launchSource", "watch"),
        )
        val launchedSessionId = launchRes.getJSONObject("outcome").getString("sessionId")
        val launchSnapQueue = LinkedBlockingQueue<Any>()
        var launchSubId: String? = null
        onMain {
            launchSubId = control.call(
                "agentSession.subscribe",
                JSONObject().put("sessionId", launchedSessionId),
                onError = { launchSnapQueue.add("err:$it") },
            ) { launchSnapQueue.add(it) }
        }
        try {
            val snap = launchSnapQueue.poll(10, TimeUnit.SECONDS) as? JSONObject
                ?: error("Timed out waiting for launched session snapshot")
            val launchSubmission = snap.getJSONObject("page").getJSONArray("submissions").getJSONObject(0)
            assertSubmissionSchemaFields("agent.launchReplay snapshot submission", launchSubmission)
        } finally {
            launchSubId?.let { id -> onMain { control.forget(id) } }
        }

        // 2. agentSession.send response submission contains all 8 AgentJournalSubmissionSchema fields (isolated fresh session).
        val freshSessionId = standinCall(
            control,
            "bots.session.start",
            JSONObject().put("botId", watch.id),
        ).getString("sessionId")
        val freshSnapQueue = LinkedBlockingQueue<Any>()
        var freshSubId: String? = null
        onMain {
            freshSubId = control.call(
                "agentSession.subscribe",
                JSONObject().put("sessionId", freshSessionId),
                onError = { freshSnapQueue.add("err:$it") },
            ) { freshSnapQueue.add(it) }
        }
        try {
            val freshSnap = freshSnapQueue.poll(10, TimeUnit.SECONDS) as? JSONObject
                ?: error("Timed out waiting for fresh session snapshot")
            val fence = freshSnap.getInt("fence")
            val sendRes = standinCall(
                control,
                "agentSession.send",
                Mutations.send(freshSessionId, fence, Mutations.newOperationId(), "Round 107 send schema"),
            )
            assertTrue(sendRes.optBoolean("ok"))
            val sendSubmission = sendRes.getJSONObject("value").getJSONObject("submission")
            assertSubmissionSchemaFields("agentSession.send submission", sendSubmission)
        } finally {
            freshSubId?.let { id -> onMain { control.forget(id) } }
        }

        // 3. Missing/empty params ({}) return structured Zod validation errors instead of TypeError or crashing host.
        for (method in listOf("runtime.clientCapabilities.update", "agentSession.options", "agentSession.send")) {
            val err = awaitError("$method ({})") { onError, onDone ->
                control.call(method, JSONObject(), onError = onError) { onDone(it) }
            }
            assertTrue("$method error should be non-blank", err.isNotBlank())
            assertFalse("$method returned TypeError instead of Zod error: $err", "TypeError" in err)
        }
        // Host remains healthy after invalid payloads.
        assertTrue(standinCall(control, "terminal.list", JSONObject()).getJSONArray("terminals").length() >= 1)

        // 4. directory.inspectTerminalProcess succeeds when expectedIncarnationId = "inc_1".
        val procInfo = checkNotNull(
            awaitValue<TerminalProcessInfo?>("terminal.inspectProcess (term_1 inc_1)") { onError, onDone ->
                directory.inspectTerminalProcess(
                    busy.host,
                    "term_1",
                    includeForegroundCommandLines = true,
                    expectedIncarnationId = "inc_1",
                    onError = onError,
                    onDone = onDone,
                )
            },
        )
        assertEquals("npm", procInfo.command)
        assertEquals(listOf("npm run dev", "vite"), procInfo.children)
    }

    private fun mockReadyClient(): Pair<OrcaClient, MutableMap<Any?, Any?>> {
        val hostKey = ClientKey.generate()
        val client = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey),
            post = { it() },
            onFailure = {},
        )
        val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(client) as E2eeSession
        val hello = JSONObject(session.hello())
        val ready = JSONObject()
            .put("type", "e2ee_ready")
            .put("v", 2)
            .put("desktopPublicKeyB64", E2eeSession.b64(hostKey.publicKey))
            .put("clientNonceB64", hello.getString("clientNonceB64"))
            .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
            .put(
                "selection",
                JSONObject()
                    .put("framing", 2)
                    .put("payloadKinds", JSONArray(listOf("text", "binary")))
                    .put("cipher", E2eeSession.CIPHER),
            )
            .put(
                "context",
                JSONObject()
                    .put("protocol", "orca-mobile-e2ee")
                    .put("initiator", "mobile")
                    .put("responder", "desktop")
                    .put("transport", "direct"),
            )
        session.acceptReady(ready.toString())
        val ws = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "send", "close" -> true
                "queueSize" -> 0L
                else -> null
            }
        } as WebSocket
        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
        OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, ws)
        OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)
        @Suppress("UNCHECKED_CAST")
        val replies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(client) as MutableMap<Any?, Any?>
        return client to replies
    }

    private fun awaitFrameMatching(
        queue: LinkedBlockingQueue<Any>,
        label: String,
        timeoutMs: Long = 10_000L,
        match: (JSONObject) -> Boolean,
    ): JSONObject {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0L) error("Timed out waiting for $label")
            val item = queue.poll(remainingMs, TimeUnit.MILLISECONDS) ?: error("Timed out waiting for $label")
            if (item is String && item.startsWith("err:")) error("Failed waiting for $label: $item")
            if (item is JSONObject && match(item)) return item
        }
    }

    private fun assertNoFrameWithin(
        queue: LinkedBlockingQueue<Any>,
        label: String,
        windowMs: Long = 300L,
        match: (JSONObject) -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(windowMs)
        while (true) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0L) return
            val item = queue.poll(remainingMs, TimeUnit.MILLISECONDS) ?: return
            if (item is JSONObject && match(item)) {
                throw AssertionError("Unexpected $label: $item")
            }
        }
    }

    private fun assertSlowPushClearedBy(control: OrcaClient, resetMethod: String) {
        val slowClient = connect()
        awaitEvent("connected")
        val slowEvents = LinkedBlockingQueue<Any>()
        var slowSubId: String? = null
        var slowSessionId: String? = null
        var slowFence = 0
        var sent = false
        try {
            val opened = standinCall(slowClient, "bots.chat.open", JSONObject().put("botId", "slow-bot"))
            val sid = opened.getString("sessionId")
            slowSessionId = sid
            slowSubId = onMain {
                slowClient.call(
                    "agentSession.subscribe",
                    JSONObject().put("sessionId", sid),
                    onError = { slowEvents.add("err:$it") },
                ) { slowEvents.add(it) }
            }
            val snap = awaitFrameMatching(slowEvents, "slow-bot snapshot ($resetMethod)") {
                it.optString("type") == "snapshot"
            }
            slowFence = snap.getInt("fence")
            standinCall(
                slowClient,
                "agentSession.send",
                Mutations.send(sid, slowFence, Mutations.newOperationId(), "Round 108 slow push $resetMethod"),
            )
            sent = true
            awaitFrameMatching(slowEvents, "slow-bot running tool batch ($resetMethod)") { frame ->
                if (frame.optString("type") != "batch") return@awaitFrameMatching false
                val items = frame.optJSONObject("batch")?.optJSONArray("items") ?: return@awaitFrameMatching false
                (0 until items.length()).any { items.optJSONObject(it)?.optString("itemId") == "tool" }
            }
            standinCall(control, resetMethod)
            val waitMs = (System.getenv("SLOW_MS")?.toLongOrNull() ?: 1_500L) + 400L
            assertNoFrameWithin(slowEvents, "delayed slow-bot push after $resetMethod", waitMs) { frame ->
                val items = frame.optJSONObject("batch")?.optJSONArray("items") ?: return@assertNoFrameWithin false
                (0 until items.length()).any { idx ->
                    val blocks = items.optJSONObject(idx)?.optJSONObject("body")?.optJSONArray("blocks")
                        ?: return@any false
                    (0 until blocks.length()).any { bIdx ->
                        blocks.optJSONObject(bIdx)?.optString("text").orEmpty().startsWith("Finished:")
                    }
                }
            }
        } finally {
            val sid = slowSessionId
            if (sent && sid != null) {
                standinCall(
                    slowClient,
                    "agentSession.cancel",
                    Mutations.cancel(sid, slowFence, Mutations.newOperationId(), "t"),
                )
            }
            slowSubId?.let { id -> onMain { slowClient.forget(id) } }
            onMain { slowClient.close() }
        }
    }

    @Test
    fun round108HostParamValidationInterop() {
        val control = connect()
        awaitEvent("connected")

        // 1. status.get matches ORCA_SRC StatusGetParams: accepts undefined, { probe: true }, and arbitrary probe values.
        val statusDefault = standinCall(control, "status.get")
        assertNotNull(statusDefault.optJSONArray("capabilities"))
        val statusProbe = standinCall(control, "status.get", JSONObject().put("probe", true))
        assertNotNull(statusProbe.optJSONArray("capabilities"))
        val statusOtherProbe = standinCall(control, "status.get", JSONObject().put("probe", "nope"))
        assertNotNull(statusOtherProbe.optJSONArray("capabilities"))

        // 2. Representative zero-param handlers reject { unexpected: true }.
        val zeroParamMethods = listOf(
            "bots.list",
            "stats.summary",
            "host.platform",
            "bots.github.state",
            "bots.linear.state",
            "ui.get",
            "bots.composio.key",
        )
        for (method in zeroParamMethods) {
            val err = awaitError("$method ({ unexpected: true })") { onError, onDone ->
                control.call(method, JSONObject().put("unexpected", true), onError = onError) { onDone(it) }
            }
            assertTrue("$method should reject unexpected params: $err", "expects no params" in err)
        }

        // 3. standin.agents rejects non-string rename; standin.getCurrentRequestsStats rejects non-string/blank sessionId.
        val agentsErr = awaitError("standin.agents ({ rename: 123 })") { onError, onDone ->
            control.call("standin.agents", JSONObject().put("rename", 123), onError = onError) { onDone(it) }
        }
        assertTrue("standin.agents should reject non-string rename: $agentsErr", "string or null" in agentsErr)
        assertNotNull(standinCall(control, "standin.agents").opt("sent"))

        for (badSid in listOf<Any>(42, "")) {
            val statsErr = awaitError("standin.getCurrentRequestsStats (sessionId=$badSid)") { onError, onDone ->
                control.call(
                    "standin.getCurrentRequestsStats",
                    JSONObject().put("sessionId", badSid),
                    onError = onError,
                ) { onDone(it) }
            }
            assertTrue(
                "standin.getCurrentRequestsStats should reject sessionId=$badSid: $statsErr",
                "non-empty string" in statsErr,
            )
        }
        assertNotNull(standinCall(control, "standin.getCurrentRequestsStats").opt("globalMode"))

        // 4. agentSession.subscribeStatus accepts {} (matching SessionStatus.kt) and rejects unexpected keys.
        val statusEvents = LinkedBlockingQueue<Any>()
        var statusSubId: String? = null
        try {
            statusSubId = onMain {
                control.call(
                    "agentSession.subscribeStatus",
                    JSONObject(),
                    onError = { statusEvents.add("err:$it") },
                ) { statusEvents.add(it) }
            }
            val snap = awaitFrameMatching(statusEvents, "agentSession.subscribeStatus snapshot") {
                it.optString("type") == "snapshot"
            }
            assertNotNull(snap.optJSONArray("sessions"))
            val badStatusSubErr = awaitError("agentSession.subscribeStatus ({ unexpected: true })") { onError, onDone ->
                control.call(
                    "agentSession.subscribeStatus",
                    JSONObject().put("unexpected", true),
                    onError = onError,
                ) { onDone(it) }
            }
            assertTrue(
                "agentSession.subscribeStatus should reject unexpected params: $badStatusSubErr",
                "expects no params" in badStatusSubErr,
            )
        } finally {
            statusSubId?.let { id -> onMain { control.forget(id) } }
            standinCall(control, "standin.resetSessionStatus")
        }

        // Host remains healthy after all validation failures.
        assertNotNull(standinCall(control, "status.get").optJSONArray("capabilities"))
    }

    @Test
    fun round108ResetAndCleanupIsolationInterop() {
        val control = connect()
        awaitEvent("connected")

        // 1. runtime.clientEvents.unsubscribe enforces socket ownership and stops future pushes.
        val clientA = connect()
        awaitEvent("connected")
        val clientB = connect()
        awaitEvent("connected")
        val eventsA = LinkedBlockingQueue<Any>()
        val eventsB = LinkedBlockingQueue<Any>()
        var callA: String? = null
        var callB: String? = null
        var subIdA: String? = null
        var subIdB: String? = null
        var settleCount = 0
        try {
            callA = onMain {
                clientA.call("runtime.clientEvents.subscribe", JSONObject(), onError = { eventsA.add("err:$it") }) {
                    eventsA.add(it)
                }
            }
            subIdA = awaitFrameMatching(eventsA, "clientEvents ready A") { it.optString("type") == "ready" }
                .getString("subscriptionId")
            callB = onMain {
                clientB.call("runtime.clientEvents.subscribe", JSONObject(), onError = { eventsB.add("err:$it") }) {
                    eventsB.add(it)
                }
            }
            subIdB = awaitFrameMatching(eventsB, "clientEvents ready B") { it.optString("type") == "ready" }
                .getString("subscriptionId")

            // Unsubscribe from a different socket must NOT remove clientA's subscription.
            standinCall(clientB, "runtime.clientEvents.unsubscribe", JSONObject().put("subscriptionId", subIdA))
            standinCall(control, "standin.settle")
            settleCount++
            fun isStatusChange(frame: JSONObject): Boolean =
                frame.optString("type") == "botsChanged" &&
                    frame.optJSONArray("kinds")?.optString(0) == "status"
            awaitFrameMatching(eventsA, "clientA status botsChanged after cross-socket unsub") { isStatusChange(it) }
            awaitFrameMatching(eventsB, "clientB status botsChanged after 1st settle") { isStatusChange(it) }

            // Unsubscribe from owning socket stops future pushes while clientB still receives them.
            standinCall(clientA, "runtime.clientEvents.unsubscribe", JSONObject().put("subscriptionId", subIdA))
            subIdA = null
            eventsA.clear()
            eventsB.clear()
            standinCall(control, "standin.settle")
            settleCount++
            awaitFrameMatching(eventsB, "clientB status botsChanged after 2nd settle") { isStatusChange(it) }
            assertNoFrameWithin(eventsA, "clientA botsChanged after owning unsub") {
                it.optString("type") == "botsChanged"
            }
        } finally {
            subIdA?.let { id -> standinCall(clientA, "runtime.clientEvents.unsubscribe", JSONObject().put("subscriptionId", id)) }
            subIdB?.let { id -> standinCall(clientB, "runtime.clientEvents.unsubscribe", JSONObject().put("subscriptionId", id)) }
            callA?.let { id -> onMain { clientA.forget(id) } }
            callB?.let { id -> onMain { clientB.forget(id) } }
            if (settleCount % 2 != 0) standinCall(control, "standin.settle")
            onMain {
                clientA.close()
                clientB.close()
            }
        }

        // 2. standin.resetWorkers clears workerStreams so stale subscribers receive no subsequent approval pushes.
        val workerClientA = connect()
        awaitEvent("connected")
        val workerClientB = connect()
        awaitEvent("connected")
        val workerEventsA = LinkedBlockingQueue<Any>()
        val workerEventsB = LinkedBlockingQueue<Any>()
        var workerSubA: String? = null
        var workerSubB: String? = null
        try {
            standinCall(control, "standin.resetWorkers")
            val chatTree = standinCall(control, "bots.chatTree", JSONObject().put("botId", "busy-bot"))
            val chats = chatTree.getJSONArray("chats")
            val workerSession = (0 until chats.length())
                .map { chats.getJSONObject(it) }
                .first { it.optString("origin") == "home" }
                .getString("liveSessionId")
            workerSubA = onMain {
                workerClientA.call(
                    "orchestration.workerApprovalsSubscribe",
                    JSONObject().put("party", "orca_session_id:$workerSession"),
                    onError = { workerEventsA.add("err:$it") },
                ) { workerEventsA.add(it) }
            }
            awaitFrameMatching(workerEventsA, "workerSubA initial complete") { it.optString("type") == "complete" }

            standinCall(control, "standin.resetWorkers")
            workerEventsA.clear()
            workerSubB = onMain {
                workerClientB.call(
                    "orchestration.workerApprovalsSubscribe",
                    JSONObject().put("party", "orca_session_id:$workerSession"),
                    onError = { workerEventsB.add("err:$it") },
                ) { workerEventsB.add(it) }
            }
            awaitFrameMatching(workerEventsB, "workerSubB initial complete") { it.optString("type") == "complete" }
            workerEventsB.clear()

            standinCall(
                control,
                "orchestration.approvalAnswer",
                JSONObject()
                    .put("dispatch", "d-fix")
                    .put("prompt", "wa-1")
                    .put("decision", "allow"),
            )
            awaitFrameMatching(workerEventsB, "workerSubB complete after approvalAnswer") { it.optString("type") == "complete" }
            assertNoFrameWithin(workerEventsA, "stale workerSubA push after resetWorkers") {
                it.optString("type") == "begin" || it.optString("type") == "complete"
            }
        } finally {
            workerSubA?.let { id -> onMain { workerClientA.forget(id) } }
            workerSubB?.let { id -> onMain { workerClientB.forget(id) } }
            standinCall(control, "standin.resetWorkers")
            onMain {
                workerClientA.close()
                workerClientB.close()
            }
        }

        // 3. standin.resetSessionStatus resets quiet status, clears statusStreams, and clears tellSlow/slowTimer.
        val statusClientA = connect()
        awaitEvent("connected")
        val statusClientB = connect()
        awaitEvent("connected")
        val statusEventsA = LinkedBlockingQueue<Any>()
        val statusEventsB = LinkedBlockingQueue<Any>()
        var statusSubA: String? = null
        var statusSubB: String? = null
        try {
            standinCall(control, "standin.resetSessionStatus")
            statusSubA = onMain {
                statusClientA.call("agentSession.subscribeStatus", JSONObject(), onError = { statusEventsA.add("err:$it") }) {
                    statusEventsA.add(it)
                }
            }
            awaitFrameMatching(statusEventsA, "statusSubA initial snapshot") { it.optString("type") == "snapshot" }
            standinCall(
                control,
                "agentSession.skipAsyncQuestions",
                JSONObject().put("sessionId", "quiet-chat").put("itemId", "aq-1"),
            )
            awaitFrameMatching(statusEventsA, "statusSubA skipped status") { frame ->
                frame.optString("type") == "status" &&
                    frame.optJSONObject("session")?.optString("asyncQuestionsSkippedThrough") == "aq-1"
            }

            standinCall(control, "standin.resetSessionStatus")
            statusEventsA.clear()
            statusSubB = onMain {
                statusClientB.call("agentSession.subscribeStatus", JSONObject(), onError = { statusEventsB.add("err:$it") }) {
                    statusEventsB.add(it)
                }
            }
            val resetSnap = awaitFrameMatching(statusEventsB, "statusSubB clean snapshot after reset") {
                it.optString("type") == "snapshot"
            }
            val sessions = resetSnap.getJSONArray("sessions")
            val quietStatus = (0 until sessions.length())
                .map { sessions.getJSONObject(it) }
                .first { it.optString("sessionId") == "quiet-chat" }
            assertTrue(
                "asyncQuestionsSkippedThrough should be cleared after resetSessionStatus",
                !quietStatus.has("asyncQuestionsSkippedThrough") || quietStatus.isNull("asyncQuestionsSkippedThrough"),
            )
            assertEquals("scheduled", quietStatus.getJSONObject("usageLimitContinue").getString("state"))

            standinCall(
                control,
                "agentSession.skipAsyncQuestions",
                JSONObject().put("sessionId", "quiet-chat").put("itemId", "aq-1"),
            )
            awaitFrameMatching(statusEventsB, "statusSubB skipped status") { frame ->
                frame.optString("type") == "status" &&
                    frame.optJSONObject("session")?.optString("asyncQuestionsSkippedThrough") == "aq-1"
            }
            assertNoFrameWithin(statusEventsA, "stale statusSubA push after resetSessionStatus") {
                it.optString("type") == "status"
            }
            assertSlowPushClearedBy(control, "standin.resetSessionStatus")
        } finally {
            statusSubA?.let { id -> onMain { statusClientA.forget(id) } }
            statusSubB?.let { id -> onMain { statusClientB.forget(id) } }
            standinCall(control, "standin.resetSessionStatus")
            onMain {
                statusClientA.close()
                statusClientB.close()
            }
        }

        // 4. standin.resetCurrentRequests clears sessionSubs, resets stats/modes, and clears tellSlow/slowTimer.
        val crClientA = connect()
        awaitEvent("connected")
        val crClientB = connect()
        awaitEvent("connected")
        val crEventsA = LinkedBlockingQueue<Any>()
        val crEventsB = LinkedBlockingQueue<Any>()
        var crSubA: String? = null
        var crSubB: String? = null
        try {
            crSubA = onMain {
                crClientA.call(
                    "agentSession.subscribe",
                    JSONObject().put("sessionId", "quiet-chat"),
                    onError = { crEventsA.add("err:$it") },
                ) { crEventsA.add(it) }
            }
            awaitFrameMatching(crEventsA, "crSubA snapshot") { it.optString("type") == "snapshot" }

            standinCall(control, "standin.resetCurrentRequests")
            val stats = standinCall(control, "standin.getCurrentRequestsStats")
            assertEquals(0, stats.getInt("calls"))
            assertEquals("normal", stats.getString("globalMode"))
            crEventsA.clear()

            crSubB = onMain {
                crClientB.call(
                    "agentSession.subscribe",
                    JSONObject().put("sessionId", "quiet-chat"),
                    onError = { crEventsB.add("err:$it") },
                ) { crEventsB.add(it) }
            }
            awaitFrameMatching(crEventsB, "crSubB snapshot") { it.optString("type") == "snapshot" }
            standinCall(
                control,
                "standin.setCurrentRequestsMode",
                JSONObject().put("mode", "empty-override").put("sessionId", "quiet-chat"),
            )
            awaitFrameMatching(crEventsB, "crSubB batch after mode change") { it.optString("type") == "batch" }
            assertNoFrameWithin(crEventsA, "stale crSubA batch after resetCurrentRequests") {
                it.optString("type") == "batch"
            }
            assertSlowPushClearedBy(control, "standin.resetCurrentRequests")
        } finally {
            crSubA?.let { id -> onMain { crClientA.forget(id) } }
            crSubB?.let { id -> onMain { crClientB.forget(id) } }
            standinCall(control, "standin.resetCurrentRequests")
            onMain {
                crClientA.close()
                crClientB.close()
            }
        }

        // 5. standin.resetRound99 sends end to and clears all Round 99 streams, and clears tellSlow/slowTimer.
        val accountsQ = LinkedBlockingQueue<Any>()
        val orcaAccountQ = LinkedBlockingQueue<Any>()
        val tabsQ = LinkedBlockingQueue<Any>()
        val tabsAllQ = LinkedBlockingQueue<Any>()
        val nativeChatQ = LinkedBlockingQueue<Any>()
        val subIds = ArrayList<String>()
        try {
            subIds += onMain {
                control.call("accounts.subscribe", null, onError = { accountsQ.add("err:$it") }) { accountsQ.add(it) }
            }
            subIds += onMain {
                control.call("orcaAccount.subscribe", null, onError = { orcaAccountQ.add("err:$it") }) { orcaAccountQ.add(it) }
            }
            subIds += onMain {
                control.call("session.tabs.subscribe", JSONObject().put("worktree", "id:w1"), onError = { tabsQ.add("err:$it") }) {
                    tabsQ.add(it)
                }
            }
            subIds += onMain {
                control.call("session.tabs.subscribeAll", null, onError = { tabsAllQ.add("err:$it") }) { tabsAllQ.add(it) }
            }
            subIds += onMain {
                control.call(
                    "nativeChat.subscribe",
                    JSONObject()
                        .put("agent", "claude")
                        .put("sessionId", "quiet-chat")
                        .put("limit", 40)
                        .put("subscriptionId", "r108-nc-sub"),
                    onError = { nativeChatQ.add("err:$it") },
                ) { nativeChatQ.add(it) }
            }
            awaitFrameMatching(accountsQ, "accounts ready") { it.optString("type") == "ready" }
            awaitFrameMatching(orcaAccountQ, "orcaAccount ready") { it.optString("type") == "ready" }
            awaitFrameMatching(tabsQ, "session.tabs snapshot") { it.optString("type") == "snapshot" }
            awaitFrameMatching(tabsAllQ, "session.tabs.subscribeAll snapshots") { it.optString("type") == "snapshots" }
            awaitFrameMatching(nativeChatQ, "nativeChat snapshot") { it.optString("type") == "snapshot" }

            standinCall(control, "standin.resetRound99")
            awaitFrameMatching(accountsQ, "accounts end") { it.optString("type") == "end" }
            awaitFrameMatching(orcaAccountQ, "orcaAccount end") { it.optString("type") == "end" }
            awaitFrameMatching(tabsQ, "session.tabs end") { it.optString("type") == "end" }
            awaitFrameMatching(tabsAllQ, "session.tabs.subscribeAll end") { it.optString("type") == "end" }
            awaitFrameMatching(nativeChatQ, "nativeChat end") { it.optString("type") == "end" }
            assertSlowPushClearedBy(control, "standin.resetRound99")
        } finally {
            subIds.forEach { id -> onMain { control.forget(id) } }
            standinCall(control, "standin.resetRound99")
        }
    }

    @Test
    fun round108BotChatAndPreviewHardeningInterop() {
        val (client, replies) = mockReadyClient()
        try {
            val host = Host(
                null,
                "",
                capabilities = setOf(
                    BotChat.QUEUED_MESSAGES,
                    BotChat.SEND_RECORDED,
                    BotChat.THREAD_GOAL,
                ),
            )
            val bot = Bot(host, "r108-bot", "Round 108 Bot", paused = false, asksBeforeActing = false)
            fun botChatField(name: String) =
                BotChat::class.java.getDeclaredField(name).apply { isAccessible = true }
            val activeSendOpField = botChatField("activeSendOp")
            val messageIdField = botChatField("messageId")
            val lastSettledSendSeqField = botChatField("lastSettledSendSeq")
            val stateField = botChatField("state")
            val sessionIdField = botChatField("sessionId")
            val problemField = botChatField("problem")
            val rewindingField = botChatField("rewinding")
            val subscriptionField = botChatField("subscription")

            @Suppress("UNCHECKED_CAST")
            fun invokeResult(reply: Any, payload: JSONObject) {
                val field = reply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
                (field.get(reply) as (JSONObject) -> Unit)(payload)
            }

            @Suppress("UNCHECKED_CAST")
            fun invokeError(reply: Any, error: RpcError) {
                val field = reply.javaClass.getDeclaredField("onError").apply { isAccessible = true }
                (field.get(reply) as (RpcError) -> Unit)(error)
            }

            fun queuedResponse(op: String) = JSONObject()
                .put("ok", true)
                .put(
                    "value",
                    JSONObject()
                        .put("clientMessageId", op)
                        .put("queued", JSONObject().put("messageId", op).put("position", 0).put("state", "waiting")),
                )

            fun submissionResponse(op: String) = JSONObject()
                .put("ok", true)
                .put(
                    "value",
                    JSONObject()
                        .put("clientMessageId", op)
                        .put("submission", JSONObject().put("clientMessageId", op).put("dispatchState", "accepted")),
                )

            // 1a. Delayed queueSend (submission) after newer dispatchSend (queued) must NOT clobber messageId.
            val qChat1 = BotChat(client, bot, onChange = {})
            try {
                val chatState1 = stateField.get(qChat1) as ChatState
                sessionIdField.set(qChat1, "round108-queue-seq-1")
                chatState1.apply(
                    JSONObject(
                        """{
                            "type":"snapshot",
                            "fence":1,
                            "page":{
                                "epoch":"e1",
                                "items":[{"itemId":"t1","revision":1,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"running"}}],
                                "submissions":[]
                            }
                        }""",
                    ),
                )
                replies.clear()
                val op1 = checkNotNull(qChat1.sendTracked("queued first"))
                val op1Reply = checkNotNull(replies.remove(replies.keys.single()))

                chatState1.apply(
                    JSONObject(
                        """{
                            "type":"batch",
                            "fence":2,
                            "batch":{
                                "items":[{"itemId":"t1","revision":2,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"completed"}}],
                                "submissions":[]
                            }
                        }""",
                    ),
                )
                val op2 = checkNotNull(qChat1.sendTracked("direct second"))
                val op2Reply = checkNotNull(replies.remove(replies.keys.single()))
                invokeResult(op2Reply, queuedResponse(op2))
                assertNull(activeSendOpField.get(qChat1))
                assertNull(qChat1.messageId)
                assertEquals(2, lastSettledSendSeqField.getInt(qChat1))

                invokeResult(op1Reply, submissionResponse(op1))
                assertNull(activeSendOpField.get(qChat1))
                assertNull(qChat1.messageId)
                assertEquals(2, lastSettledSendSeqField.getInt(qChat1))

                // Delayed uncertain-delivery sendRecorded callback for op1b must NOT clobber settled op2b either.
                chatState1.apply(
                    JSONObject(
                        """{
                            "type":"batch",
                            "fence":2,
                            "batch":{
                                "items":[{"itemId":"t1","revision":3,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"running"}}],
                                "submissions":[]
                            }
                        }""",
                    ),
                )
                val op1b = checkNotNull(qChat1.sendTracked("queued retry"))
                val op1bReply = checkNotNull(replies.remove(replies.keys.single()))
                chatState1.apply(
                    JSONObject(
                        """{
                            "type":"batch",
                            "fence":2,
                            "batch":{
                                "items":[{"itemId":"t1","revision":4,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"completed"}}],
                                "submissions":[]
                            }
                        }""",
                    ),
                )
                val op2b = checkNotNull(qChat1.sendTracked("direct retry"))
                val op2bReply = checkNotNull(replies.remove(replies.keys.single()))
                invokeResult(op2bReply, queuedResponse(op2b))
                assertNull(qChat1.messageId)
                assertEquals(4, lastSettledSendSeqField.getInt(qChat1))

                chatState1.apply(
                    JSONObject(
                        """{
                            "type":"batch",
                            "fence":2,
                            "batch":{
                                "items":[],
                                "submissions":[{"clientMessageId":"$op1b","dispatchState":"accepted","submittedSequence":2}]
                            }
                        }""",
                    ),
                )
                invokeError(op1bReply, RpcError.transport("Orca took too long to answer"))
                val recordedReply = checkNotNull(replies.remove(replies.keys.single()))
                invokeResult(recordedReply, JSONObject().put("recorded", true))
                assertNull(activeSendOpField.get(qChat1))
                assertNull(qChat1.messageId)
                assertEquals(4, lastSettledSendSeqField.getInt(qChat1))
            } finally {
                qChat1.close()
            }

            // 1b. Delayed queueSend (submission) after newer queueSend (submission) must NOT clobber messageId.
            val qChat2 = BotChat(client, bot, onChange = {})
            try {
                val chatState2 = stateField.get(qChat2) as ChatState
                sessionIdField.set(qChat2, "round108-queue-seq-2")
                chatState2.apply(
                    JSONObject(
                        """{
                            "type":"snapshot",
                            "fence":1,
                            "page":{
                                "epoch":"e1",
                                "items":[{"itemId":"t1","revision":1,"sequence":1,"body":{"kind":"turn","turnId":"turn-1","state":"running"}}],
                                "submissions":[]
                            }
                        }""",
                    ),
                )
                replies.clear()
                val op1 = checkNotNull(qChat2.sendTracked("queued first"))
                val op1Key = replies.keys.single()
                val op1Reply = checkNotNull(replies.remove(op1Key))
                val op2 = checkNotNull(qChat2.sendTracked("queued second"))
                val op2Reply = checkNotNull(replies.remove(replies.keys.single()))

                invokeResult(op2Reply, submissionResponse(op2))
                assertEquals(op2, qChat2.messageId)
                assertEquals(2, lastSettledSendSeqField.getInt(qChat2))

                invokeResult(op1Reply, submissionResponse(op1))
                assertNull(activeSendOpField.get(qChat2))
                assertEquals(op2, qChat2.messageId)
                assertEquals(2, lastSettledSendSeqField.getInt(qChat2))
            } finally {
                qChat2.close()
            }

            // 2. BotChat.runThreadGoalAction generation guard drops stale callbacks after reopen and stream end.
            val goalChat = BotChat(client, bot, onChange = {})
            try {
                val goalState = stateField.get(goalChat) as ChatState
                sessionIdField.set(goalChat, "round108-goal-session-1")
                goalState.apply(
                    JSONObject(
                        """{"type":"snapshot","fence":1,"page":{"epoch":"e1","items":[],"submissions":[]}}""",
                    ),
                )
                replies.clear()
                val stale1Errors = ArrayList<String>()
                var stale1Done = 0
                goalChat.setThreadGoal("Goal 1", onError = { stale1Errors += it }, onDone = { stale1Done++ })
                assertTrue(goalChat.updatingGoal)
                val goal1Reply = checkNotNull(replies.remove(replies.keys.single()))

                goalChat.open("round108-goal-session-2")
                assertFalse(goalChat.updatingGoal)
                val beforeGoal2 = replies.keys.toSet()
                val stale2Errors = ArrayList<String>()
                var stale2Done = 0
                goalChat.setThreadGoal("Goal 2", onError = { stale2Errors += it }, onDone = { stale2Done++ })
                assertTrue(goalChat.updatingGoal)
                val goal2Key = replies.keys.single { it !in beforeGoal2 }
                val goal2Reply = checkNotNull(replies[goal2Key])

                val replyCountBeforeStale = replies.size
                invokeResult(
                    goal1Reply,
                    JSONObject().put("ok", false).put("refusal", JSONObject().put("message", "stale refusal")),
                )
                invokeResult(goal1Reply, JSONObject().put("ok", true))
                assertTrue(goalChat.updatingGoal)
                assertNull(goalChat.problem)
                assertTrue(stale1Errors.isEmpty())
                assertEquals(0, stale1Done)
                assertEquals(replyCountBeforeStale, replies.size)

                goalChat.open("round108-goal-session-3")
                val beforeGoal3 = replies.keys.toSet()
                val stale3Errors = ArrayList<String>()
                var stale3Done = 0
                goalChat.setThreadGoal("Goal 3", onError = { stale3Errors += it }, onDone = { stale3Done++ })
                assertTrue(goalChat.updatingGoal)
                val goal3Key = replies.keys.single { it !in beforeGoal3 }
                val goal3Reply = checkNotNull(replies[goal3Key])

                invokeError(goal2Reply, RpcError.transport("stale boom"))
                assertTrue(goalChat.updatingGoal)
                assertNull(goalChat.problem)
                assertTrue(stale2Errors.isEmpty())
                assertEquals(0, stale2Done)

                val subReply = checkNotNull(replies[checkNotNull(subscriptionField.get(goalChat))])
                invokeResult(subReply, JSONObject().put("type", "end"))
                assertEquals("Orca closed this chat", goalChat.problem)
                invokeError(goal3Reply, RpcError.transport("stale closed error"))
                assertEquals("Orca closed this chat", goalChat.problem)
                assertFalse(goalChat.updatingGoal)
                assertTrue(stale3Errors.isEmpty())
                assertEquals(0, stale3Done)
            } finally {
                goalChat.close()
            }

            // 3. BotChat pre-flight onError visibility sets problem/olderHistoryError and fires onChange.
            var preflightChanges = 0
            val preflightChat = BotChat(client, bot, onChange = { preflightChanges++ })
            try {
                fun assertPreflight(expected: String, invoke: ((String) -> Unit) -> Unit) {
                    problemField.set(preflightChat, null)
                    val before = preflightChanges
                    var reported: String? = null
                    invoke { reported = it }
                    assertEquals(expected, reported)
                    assertEquals(expected, preflightChat.problem)
                    assertEquals(before + 1, preflightChanges)
                }

                replies.clear()
                assertPreflight("Chat is not open") { preflightChat.sendQueuedMessage("q-1", onError = it) }
                assertPreflight("Chat is not open") { preflightChat.deleteQueuedMessage("q-1", onError = it) }
                assertPreflight("Chat is not open") { preflightChat.resumeQueuedMessages(onError = it) }
                assertPreflight("Chat is not open") { preflightChat.setThreadGoal("Ship it", onError = it) }
                assertPreflight("Chat is not open") { preflightChat.setThreadGoalStatus("paused", onError = it) }
                assertPreflight("Chat is not open") { preflightChat.clearThreadGoal(onError = it) }

                sessionIdField.set(preflightChat, "round108-history-session")
                assertPreflight("Chat is still loading") { preflightChat.sendQueuedMessage("q-1", onError = it) }

                val preflightState = stateField.get(preflightChat) as ChatState
                preflightState.apply(
                    JSONObject(
                        """{
                            "type":"snapshot",
                            "fence":1,
                            "page":{
                                "epoch":"e1",
                                "hasOlder":true,
                                "window":{
                                    "oldest":{"epoch":"e1","sequence":10},
                                    "newest":{"epoch":"e1","sequence":20}
                                },
                                "items":[],
                                "submissions":[]
                            }
                        }""",
                    ),
                )
                assertPreflight("Goal objective cannot be empty") { preflightChat.setThreadGoal("   ", onError = it) }
                assertTrue(preflightChat.hasOlderHistory)
                rewindingField.setBoolean(preflightChat, true)
                val beforeHistory = preflightChanges
                var historyErr: String? = null
                var historyDone: Int? = null
                preflightChat.loadOlderHistory(onError = { historyErr = it }, onDone = { historyDone = it })
                assertEquals("Chat is rewinding", historyErr)
                assertNull(historyDone)
                assertEquals("Chat is rewinding", preflightChat.olderHistoryError)
                assertEquals(beforeHistory + 1, preflightChanges)
                assertTrue("pre-flight failures must not send RPCs", replies.isEmpty())
            } finally {
                preflightChat.close()
            }

            // 4. BotDirectory.isAllowedHttpsPreviewUrl rejects userinfo and format-char URLs before hitting host.
            val dir = BotDirectory(client, onChange = {})
            replies.clear()
            for (badUrl in listOf(
                "https://user:pass@example.com/a.png",
                "https://example.com/\u202Ea.png",
                "https://example.com/a\u200B.png",
                "http://example.com/a.png",
            )) {
                var err: String? = null
                var done = false
                dir.loadLinkPreviewImage(badUrl, onError = { err = it }) { done = true }
                assertEquals("Only https:// image URLs are allowed", err)
                assertFalse(done)
                assertTrue("invalid preview URL must not send RPC: $badUrl", replies.isEmpty())
            }
            var validErr: String? = null
            dir.loadLinkPreviewImage("https://example.com/a.png", onError = { validErr = it }) {}
            assertNull(validErr)
            assertEquals(1, replies.size)
        } finally {
            client.close()
        }
    }

    private class MockReadyClient(
        val client: OrcaClient,
        val session: E2eeSession,
        val socket: WebSocket,
        val replies: MutableMap<Any?, Any?>,
        val sentRequests: MutableList<JSONObject>,
        val failures: MutableList<String>,
    ) {
        @Suppress("UNCHECKED_CAST")
        fun invokeResult(reply: Any, payload: JSONObject) {
            val field = reply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
            (field.get(reply) as (JSONObject) -> Unit)(payload)
        }

        @Suppress("UNCHECKED_CAST")
        fun invokeError(reply: Any, message: String) {
            val field = reply.javaClass.getDeclaredField("onError").apply { isAccessible = true }
            (field.get(reply) as (RpcError) -> Unit)(RpcError.transport(message))
        }
    }

    private fun mockReadyClientWithSent(post: (() -> Unit) -> Unit = { it() }): MockReadyClient {
        val hostKey = ClientKey.generate()
        val failures = ArrayList<String>()
        val client = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey),
            post = post,
            onFailure = { failures += it },
        )
        val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(client) as E2eeSession
        val hello = JSONObject(session.hello())
        val ready = JSONObject()
            .put("type", "e2ee_ready")
            .put("v", 2)
            .put("desktopPublicKeyB64", E2eeSession.b64(hostKey.publicKey))
            .put("clientNonceB64", hello.getString("clientNonceB64"))
            .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
            .put(
                "selection",
                JSONObject()
                    .put("framing", 2)
                    .put("payloadKinds", JSONArray(listOf("text", "binary")))
                    .put("cipher", E2eeSession.CIPHER),
            )
            .put(
                "context",
                JSONObject()
                    .put("protocol", "orca-mobile-e2ee")
                    .put("initiator", "mobile")
                    .put("responder", "desktop")
                    .put("transport", "direct"),
            )
        session.acceptReady(ready.toString())
        val keys = E2eeSession::class.java.getDeclaredField("keys").apply { isAccessible = true }.get(session) as SessionKeys
        val sentRequests = ArrayList<JSONObject>()
        var sendCounter = 0L
        val ws = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, args ->
            when (method.name) {
                "send" -> {
                    val wire = Base64.getDecoder().decode(args!![0] as String)
                    val iv = wire.copyOfRange(0, 12)
                    val tag = wire.copyOfRange(12, 28)
                    val body = wire.copyOfRange(28, wire.size)
                    val javaOrder = ByteArray(body.size + tag.size)
                    System.arraycopy(body, 0, javaOrder, 0, body.size)
                    System.arraycopy(tag, 0, javaOrder, body.size, tag.size)
                    val aad = ByteBuffer.allocate(42)
                        .put(keys.sessionId)
                        .put(E2eeSession.FROM_CLIENT.toByte())
                        .put(E2eeSession.TEXT.toByte())
                        .putLong(sendCounter++)
                        .array()
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                        init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.toHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, iv))
                        updateAAD(aad)
                    }
                    sentRequests += JSONObject(String(cipher.doFinal(javaOrder), Charsets.UTF_8))
                    true
                }
                "close" -> true
                "queueSize" -> 0L
                else -> null
            }
        } as WebSocket
        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
        OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, ws)
        OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)
        @Suppress("UNCHECKED_CAST")
        val replies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(client) as MutableMap<Any?, Any?>
        return MockReadyClient(client, session, ws, replies, sentRequests, failures)
    }

    @Test
    fun round109SessionTabUnsubscribeAndBotDirGuardsTest() {
        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val dir = BotDirectory(client, onChange = {})
            val nextIdField = OrcaClient::class.java.getDeclaredField("nextId").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val hosts = BotDirectory::class.java.getDeclaredField("hosts").apply { isAccessible = true }.get(dir) as MutableMap<String?, Host>
            @Suppress("UNCHECKED_CAST")
            val restartByHost = BotDirectory::class.java.getDeclaredField("restartByHost").apply { isAccessible = true }.get(dir) as Map<*, *>
            @Suppress("UNCHECKED_CAST")
            val pairedAsksByHost = BotDirectory::class.java.getDeclaredField("pairedAsksByHost").apply { isAccessible = true }.get(dir) as Map<*, *>
            @Suppress("UNCHECKED_CAST")
            val workItemCounts = BotDirectory::class.java.getDeclaredField("workItemCounts").apply { isAccessible = true }.get(dir) as MutableMap<*, *>
            val pruneRemovedHosts = BotDirectory::class.java.getDeclaredMethod("pruneRemovedHosts", Set::class.java).apply { isAccessible = true }
            val invalidateWorkItemCounts = BotDirectory::class.java.getDeclaredMethod(
                "invalidateWorkItemCounts",
                String::class.java,
                String::class.java,
            ).apply { isAccessible = true }

            fun seedWatch7() {
                nextIdField.setInt(client, 7)
                assertEquals("watch-7", client.call("session.tabs.subscribe") {})
                assertTrue("watch-7" in replies)
            }

            // 1. unsubscribeSessionTabs and unsubscribeAllSessionTabs forget locally and send the stream id (watch-* or sub-*).
            seedWatch7()
            var sentBefore = sent.size
            dir.unsubscribeSessionTabs("", "w1", "watch-7")
            assertFalse("watch-7" in replies)
            assertEquals(sentBefore + 1, sent.size)
            val unsubWatchReq = sent.last()
            assertEquals("session.tabs.unsubscribe", unsubWatchReq.getString("method"))
            assertEquals("watch-7", unsubWatchReq.getJSONObject("params").getString("subscriptionId"))
            assertEquals("id:w1", unsubWatchReq.getJSONObject("params").getString("worktree"))
            replies.remove(unsubWatchReq.getString("id"))

            seedWatch7()
            sentBefore = sent.size
            dir.unsubscribeSessionTabs("", "w1", "sub-1", rpcId = "watch-7")
            assertFalse("watch-7" in replies)
            assertEquals(sentBefore + 1, sent.size)
            val unsubReq = sent.last()
            assertEquals("session.tabs.unsubscribe", unsubReq.getString("method"))
            assertEquals("sub-1", unsubReq.getJSONObject("params").getString("subscriptionId"))
            assertEquals("id:w1", unsubReq.getJSONObject("params").getString("worktree"))
            replies.remove(unsubReq.getString("id"))

            seedWatch7()
            sentBefore = sent.size
            dir.unsubscribeAllSessionTabs("", "watch-7")
            assertFalse("watch-7" in replies)
            assertEquals(sentBefore + 1, sent.size)
            val unsubAllWatchReq = sent.last()
            assertEquals("session.tabs.unsubscribeAll", unsubAllWatchReq.getString("method"))
            assertEquals("watch-7", unsubAllWatchReq.getJSONObject("params").getString("subscriptionId"))
            replies.remove(unsubAllWatchReq.getString("id"))

            seedWatch7()
            sentBefore = sent.size
            dir.unsubscribeAllSessionTabs("", "sub-1", rpcId = "watch-7")
            assertFalse("watch-7" in replies)
            assertEquals(sentBefore + 1, sent.size)
            val unsubAllReq = sent.last()
            assertEquals("session.tabs.unsubscribeAll", unsubAllReq.getString("method"))
            assertEquals("sub-1", unsubAllReq.getJSONObject("params").getString("subscriptionId"))
            replies.remove(unsubAllReq.getString("id"))

            // 2. Overlapping restart-offer and paired-ask replies drop stale results and never re-insert removed hosts.
            val localHost = Host(null, "Local")
            val hostA = Host(
                "h1",
                "Host One",
                capabilities = setOf(
                    BotDirectory.RESTART_RESUME,
                    BotDirectory.CLIENT_AGENT_ASKS,
                    BotDirectory.CLI_UPDATE_MOBILE,
                ),
            )
            hosts[null] = localHost
            hosts["h1"] = hostA
            replies.clear()

            fun restartPayload(sessionId: String) = JSONObject()
                .put("sessions", JSONArray().put(JSONObject().put("sessionId", sessionId).put("agent", "claude")))
                .put("failed", JSONArray())

            fun pairedAskPayload(messageId: String) = JSONObject()
                .put(
                    "cards",
                    JSONArray().put(
                        JSONObject()
                            .put("messageId", messageId)
                            .put("serverName", "Build Box")
                            .put("botId", "b1"),
                    ),
                )

            // readRestartResumable (stale) vs continueRestartOffers (newer)
            dir.loadRestartResumable()
            val readReply1 = checkNotNull(replies.remove(replies.keys.single()))
            dir.continueRestartOffers(hostA, listOf("s-new"), onError = {}, onDone = {})
            val continueReply1 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(continueReply1, restartPayload("s-new"))
            assertEquals(listOf("s-new"), dir.restartResumable.map { it.sessionId })
            mock.invokeResult(readReply1, restartPayload("s-stale-read"))
            assertEquals(listOf("s-new"), dir.restartResumable.map { it.sessionId })

            // continueRestartOffers (stale) vs dismissRestartOffers (newer)
            dir.continueRestartOffers(hostA, listOf("s-old-cont"), onError = {}, onDone = {})
            val continueReply2 = checkNotNull(replies.remove(replies.keys.single()))
            dir.dismissRestartOffers(hostA, listOf("s-dismissed"), onError = {}, onDone = {})
            val dismissReply1 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(dismissReply1, restartPayload("s-dismissed"))
            assertEquals(listOf("s-dismissed"), dir.restartResumable.map { it.sessionId })
            mock.invokeResult(continueReply2, restartPayload("s-stale-cont"))
            assertEquals(listOf("s-dismissed"), dir.restartResumable.map { it.sessionId })

            // dismissRestartOffers (stale) vs readRestartResumable (newer)
            dir.dismissRestartOffers(hostA, listOf("s-stale-dis"), onError = {}, onDone = {})
            val dismissReply2 = checkNotNull(replies.remove(replies.keys.single()))
            dir.loadRestartResumable()
            val readReply2 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(readReply2, restartPayload("s-latest"))
            assertEquals(listOf("s-latest"), dir.restartResumable.map { it.sessionId })
            mock.invokeResult(dismissReply2, restartPayload("s-stale-dis"))
            assertEquals(listOf("s-latest"), dir.restartResumable.map { it.sessionId })

            // Removed host must not be re-inserted by in-flight read/continue/dismiss replies.
            dir.loadRestartResumable()
            val readReply3 = checkNotNull(replies.remove(replies.keys.single()))
            dir.continueRestartOffers(hostA, listOf("s-ghost"), onError = {}, onDone = {})
            val continueReply3 = checkNotNull(replies.remove(replies.keys.single()))
            dir.dismissRestartOffers(hostA, listOf("s-ghost"), onError = {}, onDone = {})
            val dismissReply3 = checkNotNull(replies.remove(replies.keys.single()))
            pruneRemovedHosts.invoke(dir, setOf<String?>(null))
            mock.invokeResult(readReply3, restartPayload("s-ghost-read"))
            mock.invokeResult(continueReply3, restartPayload("s-ghost-cont"))
            mock.invokeResult(dismissReply3, restartPayload("s-ghost-dis"))
            assertFalse("h1" in restartByHost)
            assertTrue(dir.restartResumable.isEmpty())

            // loadPairedServerAsks: out-of-order stale reply dropped; removed host not re-inserted.
            hosts["h1"] = hostA
            val staleAsks = ArrayList<List<PairedServerAsk>>()
            val freshAsks = ArrayList<List<PairedServerAsk>>()
            dir.loadPairedServerAsks(hostA, onError = {}) { staleAsks += it }
            val askReply1 = checkNotNull(replies.remove(replies.keys.single()))
            dir.loadPairedServerAsks(hostA, onError = {}) { freshAsks += it }
            val askReply2 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(askReply2, pairedAskPayload("m-fresh"))
            assertEquals(listOf("m-fresh"), dir.pairedAsks("h1").map { it.messageId })
            assertEquals(1, freshAsks.size)
            mock.invokeResult(askReply1, pairedAskPayload("m-stale"))
            assertEquals(listOf("m-fresh"), dir.pairedAsks("h1").map { it.messageId })
            assertEquals(listOf(listOf("m-fresh")), staleAsks.map { list -> list.map { it.messageId } })

            dir.loadPairedServerAsks(hostA, onError = {}) {}
            val askReply3 = checkNotNull(replies.remove(replies.keys.single()))
            pruneRemovedHosts.invoke(dir, setOf<String?>(null))
            mock.invokeResult(askReply3, pairedAskPayload("m-ghost"))
            assertFalse("h1" in pairedAsksByHost)
            assertTrue(dir.pairedAsks("h1").isEmpty())

            // 3. countGitHubWorkItems respects invalidateWorkItemCounts while in flight and rejects non-integer BigDecimal.
            val project = Project(localHost, "w1", "App", "app", "main", 0L, repoId = "r1")
            replies.clear()
            var inFlightCount: Int? = -1
            dir.countGitHubWorkItems(project, "issue", "is:open") { inFlightCount = it }
            val countReply1 = checkNotNull(replies.remove(replies.keys.single()))
            invalidateWorkItemCounts.invoke(dir, null, "r1")
            mock.invokeResult(countReply1, JSONObject().put("value", 42))
            assertEquals(42, inFlightCount)
            assertTrue(workItemCounts.isEmpty())

            var decimalCount: Int? = -1
            dir.countGitHubWorkItems(project, "issue", "is:open label:bug") { decimalCount = it }
            val countReply2 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(countReply2, JSONObject().put("value", BigDecimal("1.00000000000000001")))
            assertNull(decimalCount)
            assertTrue(workItemCounts.isEmpty())

            // 4. MetadataCache invalidations (botRosterCache, botAgentChoicesCache, workItemCounts).
            hosts["h1"] = hostA
            val localBot = Bot(localHost, "b-local", "Local Bot", paused = false, asksBeforeActing = false)

            fun cacheLocalRoster() {
                sentBefore = sent.size
                dir.loadBotRoster(localHost, allComputers = false) {}
                assertEquals(sentBefore + 1, sent.size)
                assertEquals("bots.roster", sent.last().getString("method"))
                val r = checkNotNull(replies.remove(replies.keys.single()))
                mock.invokeResult(r, JSONObject().put("bots", JSONArray()))
                // Confirm cache hit.
                sentBefore = sent.size
                dir.loadBotRoster(localHost, allComputers = false) {}
                assertEquals(sentBefore, sent.size)
            }

            cacheLocalRoster()
            dir.answerSharedBot("share-1", accept = true, onError = {}, onDone = {})
            val answerFalseReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(answerFalseReply, JSONObject().put("answered", false))
            sentBefore = sent.size
            dir.loadBotRoster(localHost, allComputers = false) {}
            assertEquals("answered=false must keep roster cache", sentBefore, sent.size)

            dir.answerSharedBot("share-1", accept = true, onError = {}, onDone = {})
            val answerTrueReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(answerTrueReply, JSONObject().put("answered", true))
            cacheLocalRoster()

            dir.resetHomeChat(localBot, onError = {}, onDone = {})
            val resetReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(resetReply, JSONObject())
            replies.clear() // Clear follow-up readChats call.
            cacheLocalRoster()

            fun cacheHostAAgentChoices() {
                sentBefore = sent.size
                dir.loadBotAgentChoices(hostA) {}
                assertEquals(sentBefore + 1, sent.size)
                assertEquals("bots.agentChoices", sent.last().getString("method"))
                val r = checkNotNull(replies.remove(replies.keys.single()))
                mock.invokeResult(r, JSONObject().put("agents", JSONArray().put("claude")))
                // Confirm cache hit.
                sentBefore = sent.size
                dir.loadBotAgentChoices(hostA) {}
                assertEquals(sentBefore, sent.size)
            }

            cacheHostAAgentChoices()
            dir.refreshAgents(hostA, onError = {}, onDone = {})
            val refreshReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(refreshReply, JSONObject())
            cacheHostAAgentChoices()

            dir.runCliUpdate(hostA, "claude", onError = {}, onDone = {})
            val cliReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(cliReply, JSONObject().put("ok", true))
            cacheHostAAgentChoices()

            fun cacheWorkItemCount() {
                sentBefore = sent.size
                dir.countGitHubWorkItems(project, "issue", "is:open") {}
                assertEquals(sentBefore + 1, sent.size)
                val r = checkNotNull(replies.remove(replies.keys.single()))
                mock.invokeResult(r, JSONObject().put("value", 5))
                assertEquals(1, workItemCounts.size)
            }

            cacheWorkItemCount()
            dir.updateGitHubProjectIssue("org", "repo", 1, state = "closed", onError = {}, onDone = {})
            val issueReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(issueReply, JSONObject().put("ok", true))
            assertTrue(workItemCounts.isEmpty())

            cacheWorkItemCount()
            dir.updateGitHubProjectPr("org", "repo", 2, state = "closed", onError = {}, onDone = {})
            val prReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(prReply, JSONObject().put("ok", true))
            assertTrue(workItemCounts.isEmpty())

            // 5. MetadataCache.inFlight stays bounded at 64 entries under 70 distinct pending keys.
            val agentChoicesCache = BotDirectory::class.java.getDeclaredField("botAgentChoicesCache")
                .apply { isAccessible = true }
                .get(dir)
            @Suppress("UNCHECKED_CAST")
            val inFlight = agentChoicesCache.javaClass.getDeclaredField("inFlight")
                .apply { isAccessible = true }
                .get(agentChoicesCache) as Map<*, *>
            replies.clear()
            for (i in 0 until 70) {
                dir.loadBotAgentChoices(hostA, proposedName = "bot-$i") {}
            }
            assertEquals(70, replies.size)
            assertTrue("expected inFlight.size <= 64, got ${inFlight.size}", inFlight.size <= 64)
            assertEquals(64, inFlight.size)

            // 6. loadPicture rejects Base64 payloads over MAX_PICTURE_BASE64_CHARS before decoding.
            replies.clear()
            var pictureErr: String? = null
            var pictureBytes: ByteArray? = null
            dir.loadPicture(
                localBot,
                Picture("/tmp/big.png", "big.png"),
                onError = { pictureErr = it },
                onPicture = { pictureBytes = it },
            )
            val picReply = checkNotNull(replies.remove(replies.keys.single()))
            // Non-Base64 '!' ensures decoding did not execute before the length check.
            val oversizedPic = "!".repeat(8 * 1024 * 1024 + 1)
            mock.invokeResult(picReply, JSONObject().put("isImage", true).put("content", oversizedPic))
            assertEquals("File is too large for the watch", pictureErr)
            assertNull(pictureBytes)

            // 7. rememberFact rejects blank/whitespace text without sending any RPC.
            sentBefore = sent.size
            var rememberErr: String? = null
            var rememberSaved: Boolean? = null
            dir.rememberFact(
                localBot,
                "   \t\n  ",
                onError = { rememberErr = it },
                onSaved = { rememberSaved = it },
            )
            assertEquals("Nothing to remember", rememberErr)
            assertNull(rememberSaved)
            assertEquals(sentBefore, sent.size)

            // 8. isAllowedHttpsPreviewUrl rejects NBSP/figure/narrow-NBSP whitespace before sending any RPC.
            for (badUrl in listOf(
                "https://example.com/\u00A0a.png",
                "https://example.com/\u2007a.png",
                "https://example.com/\u202Fa.png",
            )) {
                sentBefore = sent.size
                var previewErr: String? = null
                var previewDone = false
                dir.loadLinkPreviewImage(badUrl, onError = { previewErr = it }) { previewDone = true }
                assertEquals("Only https:// image URLs are allowed", previewErr)
                assertFalse(previewDone)
                assertEquals("invalid preview URL must not send RPC: $badUrl", sentBefore, sent.size)
            }

            // 9. coderProblemsByHost keeps distinct entries for two remote hosts sharing a display label.
            hosts.clear()
            val remote1 = Host("r-1", "Shared Mac")
            val remote2 = Host("r-2", "Shared Mac")
            hosts["r-1"] = remote1
            hosts["r-2"] = remote2

            fun dispatchCoders(): Map<String, Any> {
                replies.clear()
                val startSent = sent.size
                dir.loadCoders(includeRestartResumable = false)
                val byHost = HashMap<String, Any>()
                for (i in startSent until sent.size) {
                    val req = sent[i]
                    val id = req.getString("id")
                    val hostId = req.getString("executionHost")
                    byHost[hostId] = checkNotNull(replies.remove(id))
                }
                assertEquals(setOf("r-1", "r-2"), byHost.keys)
                return byHost
            }

            val round1 = dispatchCoders()
            mock.invokeError(checkNotNull(round1["r-1"]), "boom 1")
            mock.invokeError(checkNotNull(round1["r-2"]), "boom 2")
            assertEquals(listOf("Shared Mac: boom 1", "Shared Mac: boom 2"), dir.coderProblems)

            val round2 = dispatchCoders()
            mock.invokeResult(checkNotNull(round2["r-1"]), JSONObject().put("worktrees", JSONArray()))
            mock.invokeError(checkNotNull(round2["r-2"]), "still down")
            assertEquals(listOf("Shared Mac: still down"), dir.coderProblems)
        } finally {
            client.close()
        }
    }

    @Test
    fun round109OrcaClientAndRelaySafetyTest() {
        // 1. close() before Listener.onOpen must not call webSocket.send(...).
        val hostKey = ClientKey.generate()
        val earlyClient = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey),
            post = { it() },
            onFailure = {},
        )
        val sendCalls = AtomicInteger(0)
        val cancelCalls = AtomicInteger(0)
        val earlyWs = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "send" -> {
                    sendCalls.incrementAndGet()
                    true
                }
                "cancel" -> {
                    cancelCalls.incrementAndGet()
                    null
                }
                "close" -> true
                "queueSize" -> 0L
                else -> null
            }
        } as WebSocket
        OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(earlyClient, earlyWs)
        val listenerClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Listener" }
        val listenerCtor = listenerClass.getDeclaredConstructor(OrcaClient::class.java).apply { isAccessible = true }
        val earlyListener = listenerCtor.newInstance(earlyClient) as WebSocketListener
        earlyClient.close()
        val openResponse = Response.Builder()
            .request(Request.Builder().url("http://127.0.0.1:1").build())
            .protocol(Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()
        earlyListener.onOpen(earlyWs, openResponse)
        assertEquals(0, sendCalls.get())
        assertTrue(cancelCalls.get() > 0)

        // 2. Inbound text frame exceeding MAX_INBOUND_FRAME_BYTES fails with OrcaProtocolException without decoding.
        val oversized = "!".repeat(OrcaClient.MAX_INBOUND_FRAME_BYTES + 1)
        val mock1 = mockReadyClientWithSent()
        try {
            val receiveMethod = OrcaClient::class.java.getDeclaredMethod(
                "receive",
                WebSocket::class.java,
                String::class.java,
            ).apply { isAccessible = true }
            val receivedField = E2eeSession::class.java.getDeclaredField("received").apply { isAccessible = true }
            var caught: OrcaProtocolException? = null
            try {
                receiveMethod.invoke(mock1.client, mock1.socket, oversized)
            } catch (e: InvocationTargetException) {
                caught = e.cause as? OrcaProtocolException
            }
            assertNotNull("expected OrcaProtocolException for oversized frame", caught)
            assertEquals("Orca sent a message that is too large", caught!!.message)
            assertEquals(0L, receivedField.getLong(mock1.session))
        } finally {
            mock1.client.close()
        }

        val mock2 = mockReadyClientWithSent()
        try {
            val listener2 = listenerCtor.newInstance(mock2.client) as WebSocketListener
            val receivedField = E2eeSession::class.java.getDeclaredField("received").apply { isAccessible = true }
            listener2.onMessage(mock2.socket, oversized)
            assertEquals(listOf("Orca sent a message that is too large"), mock2.failures)
            assertEquals(0L, receivedField.getLong(mock2.session))
        } finally {
            mock2.client.close()
        }

        // 3. RelaySetup.keep(...) returning false calls onError and never sends pairing.getEndpoints or pairing.provisionRelay.
        val mock3 = mockReadyClientWithSent()
        try {
            val saveAttempts = AtomicInteger(0)
            val setup = RelaySetup(
                client = mock3.client,
                memoryProvider = { RelayMemory() },
                plain = true,
                save = {},
                onSave = {
                    saveAttempts.incrementAndGet()
                    false
                },
            )
            var relayErr: String? = null
            var relayDone = false
            setup.turnOn(onError = { relayErr = it }, onDone = { relayDone = true })
            assertEquals(1, saveAttempts.get())
            assertEquals("Could not save away access request", relayErr)
            assertFalse(relayDone)
            assertTrue(mock3.sentRequests.isEmpty())
            assertTrue(mock3.replies.isEmpty())

            // Retry also reaches onSave (flags reset cleanly) and still sends zero RPCs.
            var retryErr: String? = null
            setup.turnOn(onError = { retryErr = it }, onDone = { relayDone = true })
            assertEquals(2, saveAttempts.get())
            assertEquals("Could not save away access request", retryErr)
            assertFalse(relayDone)
            assertTrue(mock3.sentRequests.isEmpty())

            // Commit-stage keep(...) returning false also fails cleanly without invoking onDone or sending RPCs.
            var finishErr: String? = null
            var finishDone = false
            setup.finish(
                route = RelayRoute("https://director.example", "https://cell.example", "0123456789abcdef"),
                pending = RelayMemory.Pending("tok", "watch-req"),
                expiresAt = 9_999_999_999L,
                onError = { finishErr = it },
                onDone = { finishDone = true },
            )
            assertEquals(3, saveAttempts.get())
            assertEquals("Could not save away access pass", finishErr)
            assertFalse(finishDone)
            assertTrue(mock3.sentRequests.isEmpty())
        } finally {
            mock3.client.close()
        }
    }

    @Test
    fun round110BotDirectoryAndChatGuardsTest() {
        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val dir = BotDirectory(client, onChange = {})

            @Suppress("UNCHECKED_CAST")
            val hosts = BotDirectory::class.java.getDeclaredField("hosts").apply { isAccessible = true }.get(dir) as MutableMap<String?, Host>
            @Suppress("UNCHECKED_CAST")
            val states = BotDirectory::class.java.getDeclaredField("states").apply { isAccessible = true }.get(dir) as MutableMap<String, BotState>
            @Suppress("UNCHECKED_CAST")
            val pairedAsksByHost = BotDirectory::class.java.getDeclaredField("pairedAsksByHost").apply { isAccessible = true }.get(dir) as Map<*, *>
            val pruneRemovedHosts = BotDirectory::class.java.getDeclaredMethod("pruneRemovedHosts", Set::class.java).apply { isAccessible = true }
            val readPairedAsks = BotDirectory::class.java.getDeclaredMethod("readPairedAsks", Host::class.java).apply { isAccessible = true }
            val readBots = BotDirectory::class.java.getDeclaredMethod("readBots", Host::class.java).apply { isAccessible = true }
            val readServer = BotDirectory::class.java.getDeclaredMethod("readServer", JSONObject::class.java).apply { isAccessible = true }

            val localHost = Host(null, "", setOf("bots.items.v1"))
            val hostA = Host("h1", "Host One", setOf(BotDirectory.CLIENT_AGENT_ASKS))
            hosts[null] = localHost
            hosts["h1"] = hostA

            fun pairedAskPayload(messageId: String) = JSONObject().put(
                "cards",
                JSONArray().put(
                    JSONObject()
                        .put("messageId", messageId)
                        .put("serverName", "Build Box")
                        .put("botId", "b1"),
                ),
            )

            // 1. decidePairedServerAsk bumps pairedAsksGenByHost so an earlier in-flight readPairedAsks cannot resurrect the card.
            dir.loadPairedServerAsks(hostA, onError = {}) {}
            val seedAskReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(seedAskReply, pairedAskPayload("m-1"))
            assertEquals(listOf("m-1"), dir.pairedAsks("h1").map { it.messageId })

            readPairedAsks.invoke(dir, hostA)
            val staleReadAskReply = checkNotNull(replies.remove(replies.keys.single()))
            var decideErr: String? = null
            var decideDone = false
            dir.decidePairedServerAsk(
                hostA,
                "m-1",
                "once",
                onError = { decideErr = it },
                onDone = { decideDone = it },
            )
            val decideReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(decideReply, JSONObject().put("decided", true))
            assertTrue(decideDone)
            assertNull(decideErr)
            assertTrue(dir.pairedAsks("h1").isEmpty())

            mock.invokeResult(staleReadAskReply, pairedAskPayload("m-1"))
            assertTrue("stale readPairedAsks must not resurrect decided ask", dir.pairedAsks("h1").isEmpty())

            // 2. loadPairedServerAsks settles onAsks on stale generation drop and when host is removed.
            val staleDropSettled = ArrayList<List<PairedServerAsk>>()
            val freshDropSettled = ArrayList<List<PairedServerAsk>>()
            dir.loadPairedServerAsks(hostA, onError = {}) { staleDropSettled += it }
            val askReply1 = checkNotNull(replies.remove(replies.keys.single()))
            dir.loadPairedServerAsks(hostA, onError = {}) { freshDropSettled += it }
            val askReply2 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(askReply2, pairedAskPayload("m-current"))
            assertEquals(1, freshDropSettled.size)
            assertEquals(listOf("m-current"), freshDropSettled.single().map { it.messageId })
            mock.invokeResult(askReply1, pairedAskPayload("m-stale"))
            assertEquals(1, staleDropSettled.size)
            assertEquals(listOf("m-current"), staleDropSettled.single().map { it.messageId })
            assertEquals(listOf("m-current"), dir.pairedAsks("h1").map { it.messageId })

            val removedSettled = ArrayList<List<PairedServerAsk>>()
            dir.loadPairedServerAsks(hostA, onError = {}) { removedSettled += it }
            val askReply3 = checkNotNull(replies.remove(replies.keys.single()))
            pruneRemovedHosts.invoke(dir, setOf<String?>(null))
            mock.invokeResult(askReply3, pairedAskPayload("m-removed"))
            assertEquals(1, removedSettled.size)
            assertTrue(removedSettled.single().isEmpty())
            assertFalse("h1" in pairedAsksByHost)

            // 3. MetadataCache.get synchronous fetch throw clears inFlight, drains waiters, rethrows, and lets next call succeed/cache.
            val cacheClass = BotDirectory::class.java.declaredClasses.first { it.simpleName == "MetadataCache" }
            val cacheCtor = cacheClass.getDeclaredConstructor(
                Function0::class.java,
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val cacheGet = cacheClass.getDeclaredMethod(
                "get",
                Any::class.java,
                Boolean::class.javaPrimitiveType,
                Function1::class.java,
                Function1::class.java,
                Function2::class.java,
            ).apply { isAccessible = true }
            val cacheInFlightField = cacheClass.getDeclaredField("inFlight").apply { isAccessible = true }
            val cacheEntriesField = cacheClass.getDeclaredField("entries").apply { isAccessible = true }

            val nowFn: () -> Long = { 1_000L }
            val cache = cacheCtor.newInstance(nowFn, 60_000L, 64, 16)
            @Suppress("UNCHECKED_CAST")
            val cacheInFlight = cacheInFlightField.get(cache) as Map<*, *>

            val primaryErrs = ArrayList<String>()
            val primaryVals = ArrayList<String>()
            val primaryOnErr: (String) -> Unit = { primaryErrs += it }
            val primaryOnOk: (String) -> Unit = { primaryVals += it }
            val waiterErrs = ArrayList<String>()
            val waiterVals = ArrayList<String>()
            val waiterOnErr: (String) -> Unit = { waiterErrs += it }
            val waiterOnOk: (String) -> Unit = { waiterVals += it }
            val noopFetch: ((String) -> Unit, (String) -> Unit) -> Unit = { _, _ -> }
            val throwingFetch: ((String) -> Unit, (String) -> Unit) -> Unit = { _, _ ->
                // Join inFlight before throwing so we verify all waiters are drained.
                cacheGet.invoke(cache, "k1", false, waiterOnErr, waiterOnOk, noopFetch)
                throw IllegalStateException("sync boom")
            }
            var thrown: Throwable? = null
            try {
                cacheGet.invoke(cache, "k1", false, primaryOnErr, primaryOnOk, throwingFetch)
            } catch (e: InvocationTargetException) {
                thrown = e.cause
            }
            assertTrue("expected IllegalStateException, got $thrown", thrown is IllegalStateException)
            assertEquals("sync boom", thrown?.message)
            assertFalse("k1" in cacheInFlight)
            assertEquals(listOf("sync boom"), primaryErrs)
            assertTrue(primaryVals.isEmpty())
            assertEquals(listOf("sync boom"), waiterErrs)
            assertTrue(waiterVals.isEmpty())

            var fetchCount = 0
            val recoveredVals = ArrayList<String>()
            val recoveredErrs = ArrayList<String>()
            val recoveredOnErr: (String) -> Unit = { recoveredErrs += it }
            val recoveredOnOk: (String) -> Unit = { recoveredVals += it }
            val recoverFetch: ((String) -> Unit, (String) -> Unit) -> Unit = { _, onOk ->
                fetchCount++
                onOk("recovered")
            }
            cacheGet.invoke(cache, "k1", false, recoveredOnErr, recoveredOnOk, recoverFetch)
            assertEquals(1, fetchCount)
            assertEquals(listOf("recovered"), recoveredVals)
            assertTrue(recoveredErrs.isEmpty())

            val cachedVals = ArrayList<String>()
            val cachedErrs = ArrayList<String>()
            val cachedOnErr: (String) -> Unit = { cachedErrs += it }
            val cachedOnOk: (String) -> Unit = { cachedVals += it }
            cacheGet.invoke(cache, "k1", false, cachedOnErr, cachedOnOk, recoverFetch)
            assertEquals("expected cache hit after recovery", 1, fetchCount)
            assertEquals(listOf("recovered"), cachedVals)
            assertTrue(cachedErrs.isEmpty())

            // 4. readBots needsYouOnly is guarded by itemsGenByBot so stale responses cannot resurrect cleared needsYou items.
            replies.clear()
            val sentStart = sent.size
            readBots.invoke(dir, localHost)
            val botListReq = sent.subList(sentStart, sent.size).single { it.getString("method") == "bots.list" }
            val botListReply = checkNotNull(replies.remove(botListReq.getString("id")))
            val afterBotListSent = sent.size
            mock.invokeResult(
                botListReply,
                JSONObject().put("bots", JSONArray().put(JSONObject().put("id", "b1").put("name", "Watch Bot"))),
            )
            val needsYouReq = sent.subList(afterBotListSent, sent.size).single {
                it.getString("method") == "bots.items.owner.list" &&
                    it.optJSONObject("params")?.optBoolean("needsYouOnly") == true
            }
            val staleNeedsYouReply = checkNotNull(replies.remove(needsYouReq.getString("id")))
            replies.clear()

            val localBot = dir.bots.single { it.bot.id == "b1" }.bot
            val waitingItem = Item(
                uid = "i-1",
                number = 1,
                title = "Approve?",
                status = "needs_you",
                gist = null,
                askedIn = null,
                lastActivityAt = 100L,
                snoozedUntil = 0L,
                othersLast = "e5",
                lastEventId = "e5",
            )
            states[localBot.key] = checkNotNull(states[localBot.key]).copy(needsYou = listOf(waitingItem))
            assertEquals(listOf("i-1"), dir.bots.single { it.bot.id == "b1" }.needsYou.map { it.uid })

            var clearErr: String? = null
            var cleared = false
            dir.clearItemAlert(localBot, waitingItem, onError = { clearErr = it }, onDone = { cleared = true })
            val markReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(markReply, JSONObject().put("marks", JSONObject().put("i-1", JSONObject().put("cleared", 5))))
            assertTrue(cleared)
            assertNull(clearErr)
            assertTrue(dir.bots.single { it.bot.id == "b1" }.needsYou.isEmpty())

            mock.invokeResult(
                staleNeedsYouReply,
                JSONObject().put(
                    "items",
                    JSONArray().put(
                        JSONObject()
                            .put("uid", "i-1")
                            .put("number", 1)
                            .put("title", "Approve?")
                            .put("status", "needs_you")
                            .put("lastActivityAt", 100L)
                            .put("snoozedUntil", 0L),
                    ),
                ),
            )
            assertTrue("stale needsYouOnly reply must not resurrect cleared item", dir.bots.single { it.bot.id == "b1" }.needsYou.isEmpty())

            // 5. readServer non-ready invalidates autoRestoreFitCache (both entries and inFlight) for that host only.
            hosts["h1"] = hostA
            val fitCache = BotDirectory::class.java.getDeclaredField("autoRestoreFitCache").apply { isAccessible = true }.get(dir)
            @Suppress("UNCHECKED_CAST")
            val fitEntries = cacheEntriesField.get(fitCache) as Map<*, *>
            @Suppress("UNCHECKED_CAST")
            val fitInFlight = cacheInFlightField.get(fitCache) as Map<*, *>
            val noopFitErr: (String) -> Unit = {}
            val noopFitOk: (TerminalAutoRestoreFit) -> Unit = {}
            val h1FitFetch: ((String) -> Unit, (TerminalAutoRestoreFit) -> Unit) -> Unit = { _, onOk ->
                onOk(TerminalAutoRestoreFit(5_000L))
            }
            val h2FitFetch: ((String) -> Unit, (TerminalAutoRestoreFit) -> Unit) -> Unit = { _, onOk ->
                onOk(TerminalAutoRestoreFit(9_000L))
            }
            val pendingFitFetch: ((String) -> Unit, (TerminalAutoRestoreFit) -> Unit) -> Unit = { _, _ -> }
            cacheGet.invoke(fitCache, "h1", false, noopFitErr, noopFitOk, h1FitFetch)
            cacheGet.invoke(fitCache, "h2", false, noopFitErr, noopFitOk, h2FitFetch)
            cacheGet.invoke(fitCache, "h1", true, noopFitErr, noopFitOk, pendingFitFetch)
            assertTrue("h1" in fitEntries)
            assertTrue("h1" in fitInFlight)
            assertTrue("h2" in fitEntries)

            readServer.invoke(dir, JSONObject().put("hostId", "h1").put("label", "Host One").put("relay", "offline"))
            assertFalse("h1" in fitEntries)
            assertFalse("h1" in fitInFlight)
            assertTrue("h2" in fitEntries)

            // 6. BotChat dispatchSend(op1) returning { submission: {} } clears activeSendOp and advances lastSettledSendSeq,
            // so a subsequent queueSend(op2) returning { submission: {} } sets chat.messageId == op2.
            val chat = BotChat(client, localBot, onChange = {})
            val stateObj = BotChat::class.java.getDeclaredField("state").apply { isAccessible = true }.get(chat) as ChatState
            ChatState::class.java.getDeclaredField("fence").apply { isAccessible = true }.set(stateObj, 1)
            BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }.set(chat, "s-1")
            val activeSendOpField = BotChat::class.java.getDeclaredField("activeSendOp").apply { isAccessible = true }
            val lastSettledSendSeqField = BotChat::class.java.getDeclaredField("lastSettledSendSeq").apply { isAccessible = true }
            val dispatchSend = BotChat::class.java.getDeclaredMethod(
                "dispatchSend",
                String::class.java,
                Int::class.javaPrimitiveType,
                String::class.java,
            ).apply { isAccessible = true }
            val queueSend = BotChat::class.java.getDeclaredMethod(
                "queueSend",
                String::class.java,
                Int::class.javaPrimitiveType,
                String::class.java,
            ).apply { isAccessible = true }

            replies.clear()
            val op1 = dispatchSend.invoke(chat, "s-1", 1, "first") as String
            assertEquals(op1, chat.messageId)
            assertEquals(op1, activeSendOpField.get(chat))
            val sendReply1 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(sendReply1, JSONObject().put("ok", true).put("value", JSONObject().put("submission", JSONObject())))
            assertNull(activeSendOpField.get(chat))
            assertEquals(1, lastSettledSendSeqField.getInt(chat))

            val op2 = queueSend.invoke(chat, "s-1", 1, "second") as String
            val sendReply2 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(sendReply2, JSONObject().put("ok", true).put("value", JSONObject().put("submission", JSONObject())))
            assertEquals(op2, chat.messageId)
            assertNull(activeSendOpField.get(chat))
            assertEquals(2, lastSettledSendSeqField.getInt(chat))
        } finally {
            client.close()
        }
    }

    @Test
    fun round110RelayOrcaClientSafetyTest() {
        fun sealFromHost(session: E2eeSession, counter: Long, payload: JSONObject): String {
            val keys = E2eeSession::class.java.getDeclaredField("keys").apply { isAccessible = true }.get(session) as SessionKeys
            val iv = ByteBuffer.allocate(12)
                .put(keys.sessionId[0])
                .put(keys.sessionId[1])
                .put(2.toByte())
                .put(((E2eeSession.FROM_HOST shl 1) or E2eeSession.TEXT).toByte())
                .putLong(counter)
                .array()
            val aad = ByteBuffer.allocate(42)
                .put(keys.sessionId)
                .put(E2eeSession.FROM_HOST.toByte())
                .put(E2eeSession.TEXT.toByte())
                .putLong(counter)
                .array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.fromHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, iv))
                updateAAD(aad)
            }
            val sealed = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
            val tagAt = sealed.size - E2eeSession.TAG_BYTES
            val wire = ByteArray(iv.size + sealed.size)
            System.arraycopy(iv, 0, wire, 0, iv.size)
            System.arraycopy(sealed, tagAt, wire, iv.size, E2eeSession.TAG_BYTES)
            System.arraycopy(sealed, 0, wire, iv.size + E2eeSession.TAG_BYTES, tagAt)
            return E2eeSession.b64(wire)
        }

        // 1. RelaySetup.renew() with onSave = { false } calls onError and never calls onDone().
        val relayMock = mockReadyClientWithSent()
        try {
            val route = RelayRoute("https://director.example", "https://cell.example", "0123456789abcdef")
            val pass = RelayPass(route, "tok-1", expiresAt = 1_000L)
            val renewMemory = RelayMemory(pass = pass)
            val renewSetup = RelaySetup(
                client = relayMock.client,
                memoryProvider = { renewMemory },
                plain = true,
                save = {},
                onSave = { false },
            )
            var renewErr: String? = null
            var renewDone = false
            renewSetup.renew(direct = false, now = 500L, onError = { renewErr = it }, onDone = { renewDone = true })
            val renewConfirmReqId = relayMock.sentRequests.single()
                .getJSONObject("params")
                .getString("resumeConfirmReqId")
            val renewReply = checkNotNull(relayMock.replies.remove(relayMock.replies.keys.single()))
            relayMock.invokeResult(
                renewReply,
                JSONObject()
                    .put(
                        "resumeConfirmation",
                        JSONObject()
                            .put("reqId", renewConfirmReqId)
                            .put("acceptedAs", "current")
                            .put("resumeExpiresAt", 9_999_999L),
                    )
                    .put("relay", route.toJson()),
            )
            assertEquals("Could not save renewed away access", renewErr)
            assertFalse(renewDone)
            val inFlightField = RelaySetup::class.java.getDeclaredField("inFlight").apply { isAccessible = true }
            assertFalse(inFlightField.getBoolean(renewSetup))

            // 2. Stale-hash handleProvisionRefused() with onSave = { false } calls onError and never calls onRetryWithoutHash().
            val refusedMemory = RelayMemory(
                pass = pass,
                pending = RelayMemory.Pending("tok-p", "watch-req"),
                lastHash = pass.hash,
            )
            val refusedSetup = RelaySetup(
                client = relayMock.client,
                memoryProvider = { refusedMemory },
                plain = true,
                save = {},
                onSave = { false },
            )
            var refusedErr: String? = null
            var retriedWithoutHash = false
            refusedSetup.handleProvisionRefused(
                replaces = pass.hash,
                why = "expected hash mismatch",
                onError = { refusedErr = it },
                onRetryWithoutHash = { retriedWithoutHash = true },
            )
            assertEquals("Could not clear old away access request", refusedErr)
            assertFalse(retriedWithoutHash)
        } finally {
            relayMock.client.close()
        }

        // 3. cancelPendingSubscription sentinel keeps reply.timeout non-null after a non-end streaming frame without subscriptionId.
        val receiveMethod = OrcaClient::class.java.getDeclaredMethod(
            "receive",
            WebSocket::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val closedField = OrcaClient::class.java.getDeclaredField("closed").apply { isAccessible = true }
        val socketField = OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }
        val askingField = OrcaClient::class.java.getDeclaredField("asking").apply { isAccessible = true }
        val receivedField = E2eeSession::class.java.getDeclaredField("received").apply { isAccessible = true }
        val listenerClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Listener" }
        val listenerCtor = listenerClass.getDeclaredConstructor(OrcaClient::class.java).apply { isAccessible = true }

        val sentinelMock = mockReadyClientWithSent()
        try {
            val rpcId = sentinelMock.client.call("session.tabs.subscribe") {}
            var unsubFired = false
            sentinelMock.client.cancelPendingSubscription(rpcId) { unsubFired = true }
            val sentinel = checkNotNull(sentinelMock.replies[rpcId])
            val timeoutField = sentinel.javaClass.getDeclaredField("timeout").apply { isAccessible = true }
            assertNotNull(timeoutField.get(sentinel))

            val nonEndFrame = JSONObject()
                .put("id", rpcId)
                .put("ok", true)
                .put("streaming", true)
                .put("result", JSONObject().put("type", "snapshot"))
            receiveMethod.invoke(sentinelMock.client, sentinelMock.socket, sealFromHost(sentinelMock.session, 0L, nonEndFrame))
            assertTrue(sentinelMock.replies[rpcId] === sentinel)
            assertNotNull("sentinel timeout must remain scheduled after non-end frame without subscriptionId", timeoutField.get(sentinel))
            assertFalse(unsubFired)
        } finally {
            sentinelMock.client.close()
        }

        // 4. cancelPendingSubscription called after receive() sets waiting.terminated = true (before deliver()) installs NO sentinel.
        val posted = ArrayDeque<() -> Unit>()
        val deferredMock = mockReadyClientWithSent(post = { posted.addLast(it) })
        try {
            val rpcId = deferredMock.client.call("session.tabs.subscribe") {}
            val waiting = checkNotNull(deferredMock.replies[rpcId])
            val terminatedField = waiting.javaClass.getDeclaredField("terminated").apply { isAccessible = true }
            val finalFrame = JSONObject()
                .put("id", rpcId)
                .put("ok", true)
                .put("streaming", false)
                .put("result", JSONObject())
            receiveMethod.invoke(deferredMock.client, deferredMock.socket, sealFromHost(deferredMock.session, 0L, finalFrame))
            assertTrue(terminatedField.getBoolean(waiting))
            assertTrue(deferredMock.replies[rpcId] === waiting)

            var unsubFired = false
            deferredMock.client.cancelPendingSubscription(rpcId) { unsubFired = true }
            assertFalse("no sentinel may be installed after waiting.terminated = true", rpcId in deferredMock.replies)
            assertFalse(unsubFired)
            while (posted.isNotEmpty()) posted.removeFirst().invoke()
            assertFalse(rpcId in deferredMock.replies)
            assertFalse(unsubFired)
        } finally {
            deferredMock.client.close()
        }

        // 5. connect() after close() does nothing.
        val hostKey = ClientKey.generate()
        val closedClient = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey),
            post = { it() },
            onFailure = {},
        )
        closedClient.close()
        var readyCalled = false
        closedClient.connect { readyCalled = true }
        assertTrue(closedField.getBoolean(closedClient))
        assertNull(socketField.get(closedClient))
        assertNull(askingField.get(closedClient))
        assertFalse(readyCalled)

        // 6. Binary onMessage ignores non-current socket !== webSocket.
        val binMock = mockReadyClientWithSent()
        try {
            val otherWs = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "close" -> true
                    "queueSize" -> 0L
                    else -> null
                }
            } as WebSocket
            val listener = listenerCtor.newInstance(binMock.client) as WebSocketListener
            listener.onMessage(otherWs, ByteString.of(*byteArrayOf(1, 2, 3)))
            assertTrue(binMock.failures.isEmpty())
            assertEquals(0L, receivedField.getLong(binMock.session))
            assertFalse(closedField.getBoolean(binMock.client))
        } finally {
            binMock.client.close()
        }
    }

    @Test
    fun round110FakeHostInteropTest() {
        val client = connect()
        assertEquals("connected", next())

        fun callExpectError(method: String, params: JSONObject? = null): String {
            val outcomes = LinkedBlockingQueue<String>()
            onMain {
                client.call(
                    method,
                    params,
                    onError = { outcomes.add("err:$it") },
                ) { outcomes.add("ok:$it") }
            }
            val outcome = outcomes.poll(10, TimeUnit.SECONDS) ?: error("$method timed out")
            assertTrue("expected $method to fail, got $outcome", outcome.startsWith("err:"))
            return outcome.removePrefix("err:")
        }

        val opencodeId = "11111111-1111-4111-8111-111111111111"
        val devinId = "22222222-2222-4222-8222-222222222222"
        try {
            // 1. standin.resetAccounts resets fakeDataAccounts (opencode/devin active IDs).
            val beforeAccounts = standinCall(client, "accounts.list")
            assertTrue(beforeAccounts.getJSONObject("opencode").isNull("activeAccountId"))
            assertEquals(devinId, beforeAccounts.getJSONObject("devin").getString("activeAccountId"))

            standinCall(client, "accounts.selectData", JSONObject().put("provider", "opencode").put("accountId", opencodeId))
            standinCall(client, "accounts.selectData", JSONObject().put("provider", "devin").put("accountId", JSONObject.NULL))
            val mutatedAccounts = standinCall(client, "accounts.list")
            assertEquals(opencodeId, mutatedAccounts.getJSONObject("opencode").getString("activeAccountId"))
            assertTrue(mutatedAccounts.getJSONObject("devin").isNull("activeAccountId"))

            standinCall(client, "standin.resetAccounts")
            val resetAccounts = standinCall(client, "accounts.list")
            assertTrue(resetAccounts.getJSONObject("opencode").isNull("activeAccountId"))
            assertEquals(devinId, resetAccounts.getJSONObject("devin").getString("activeAccountId"))

            // 2. standin.resetPrComments resets prBody / pr42FileViewed (prBody has no read RPC in fake-orca-host.ts).
            val updatedPr = standinCall(
                client,
                "github.updatePR",
                JSONObject()
                    .put("repo", "r-shop")
                    .put("prNumber", 42)
                    .put("updates", JSONObject().put("body", "Temporary Round 110 body")),
            )
            assertTrue(updatedPr.getBoolean("ok"))
            val markedViewed = standinCall(
                client,
                "github.setPRFileViewed",
                JSONObject()
                    .put("repo", "r-shop")
                    .put("pullRequestId", "PR_kwDO42")
                    .put("path", "src/tax.ts")
                    .put("viewed", true),
            )
            assertTrue(markedViewed.getBoolean("value"))
            val prDetailsBefore = standinCall(
                client,
                "github.workItemDetails",
                JSONObject().put("repo", "r-shop").put("number", 42).put("type", "pr"),
            )
            val fileBefore = prDetailsBefore.getJSONArray("files").getJSONObject(0)
            assertTrue(fileBefore.getBoolean("viewed"))
            assertEquals("VIEWED", fileBefore.getString("viewerViewedState"))

            standinCall(client, "standin.resetPrComments")
            val prDetailsAfter = standinCall(
                client,
                "github.workItemDetails",
                JSONObject().put("repo", "r-shop").put("number", 42).put("type", "pr"),
            )
            val fileAfter = prDetailsAfter.getJSONArray("files").getJSONObject(0)
            assertFalse(fileAfter.getBoolean("viewed"))
            assertEquals("UNVIEWED", fileAfter.getString("viewerViewedState"))

            // 3. standin.setRewindCheckpoint rejects non-boolean filesRollbackIncomplete.
            val badRewindErr = callExpectError(
                "standin.setRewindCheckpoint",
                JSONObject().put("canRestoreFiles", true).put("filesRollbackIncomplete", "yes"),
            )
            assertTrue(
                "expected boolean filesRollbackIncomplete error, got: $badRewindErr",
                "standin.setRewindCheckpoint requires boolean filesRollbackIncomplete" in badRewindErr,
            )

            // 4. Representative standin.reset* reject unexpected params with "expects no params".
            val unexpected = JSONObject().put("unexpected", true)
            for (method in listOf("standin.resetSessionStatus", "standin.resetAccounts")) {
                val err = callExpectError(method, unexpected)
                assertTrue("expected '$method expects no params', got: $err", "$method expects no params" in err)
            }
        } finally {
            runCatching { standinCall(client, "standin.resetAccounts") }
            runCatching { standinCall(client, "standin.resetPrComments") }
            runCatching { standinCall(client, "standin.resetRewindCheckpoint") }
        }
    }

    @Test
    fun round111BotChatDirectoryClientRelayTest() {
        fun sealFromHost(session: E2eeSession, counter: Long, payload: JSONObject): String {
            val keys = E2eeSession::class.java.getDeclaredField("keys").apply { isAccessible = true }.get(session) as SessionKeys
            val iv = ByteBuffer.allocate(12)
                .put(keys.sessionId[0])
                .put(keys.sessionId[1])
                .put(2.toByte())
                .put(((E2eeSession.FROM_HOST shl 1) or E2eeSession.TEXT).toByte())
                .putLong(counter)
                .array()
            val aad = ByteBuffer.allocate(42)
                .put(keys.sessionId)
                .put(E2eeSession.FROM_HOST.toByte())
                .put(E2eeSession.TEXT.toByte())
                .putLong(counter)
                .array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.fromHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, iv))
                updateAAD(aad)
            }
            val sealed = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
            val tagAt = sealed.size - E2eeSession.TAG_BYTES
            val wire = ByteArray(iv.size + sealed.size)
            System.arraycopy(iv, 0, wire, 0, iv.size)
            System.arraycopy(sealed, tagAt, wire, iv.size, E2eeSession.TAG_BYTES)
            System.arraycopy(sealed, 0, wire, iv.size + E2eeSession.TAG_BYTES, tagAt)
            return E2eeSession.b64(wire)
        }

        val chatStateField = BotChat::class.java.getDeclaredField("state").apply { isAccessible = true }
        val chatSessionIdField = BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }
        val chatRewindingField = BotChat::class.java.getDeclaredField("rewinding").apply { isAccessible = true }
        val chatActiveSendOpField = BotChat::class.java.getDeclaredField("activeSendOp").apply { isAccessible = true }
        val chatLastSettledSendSeqField = BotChat::class.java.getDeclaredField("lastSettledSendSeq").apply { isAccessible = true }
        val stateFenceField = ChatState::class.java.getDeclaredField("fence").apply { isAccessible = true }
        val stateHasOlderField = ChatState::class.java.getDeclaredField("hasOlder").apply { isAccessible = true }
        val stateOldestCursorField = ChatState::class.java.getDeclaredField("oldestCursor").apply { isAccessible = true }
        val dispatchSend = BotChat::class.java.getDeclaredMethod(
            "dispatchSend",
            String::class.java,
            Int::class.javaPrimitiveType,
            String::class.java,
        ).apply { isAccessible = true }
        val queueSend = BotChat::class.java.getDeclaredMethod(
            "queueSend",
            String::class.java,
            Int::class.javaPrimitiveType,
            String::class.java,
        ).apply { isAccessible = true }

        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val localHost = Host(null, "", setOf("bots.items.v1"))
            val localBot = Bot(host = localHost, id = "b1", name = "Watch Bot", paused = false, asksBeforeActing = false)

            // 1. BotChat.loadOlderHistory while rewinding: reopening inside onChange suppresses onError.
            var reopenHook: (BotChat) -> Unit = {}
            val reopenChat = BotChat(client, localBot, onChange = { reopenHook(it) })
            val reopenState = chatStateField.get(reopenChat) as ChatState
            stateHasOlderField.setBoolean(reopenState, true)
            stateOldestCursorField.set(reopenState, JournalCursor("ep-1", 10L))
            chatSessionIdField.set(reopenChat, "session-r111-1")
            chatRewindingField.setBoolean(reopenChat, true)
            assertTrue(reopenChat.hasOlderHistory)
            var reopenSawError: String? = null
            var reopenErr: String? = null
            var reopenDone: Int? = null
            reopenHook = { chat ->
                reopenSawError = chat.olderHistoryError
                reopenHook = {}
                chat.open("session-r111-2")
            }
            reopenChat.loadOlderHistory(
                onError = { reopenErr = it },
                onDone = { reopenDone = it },
            )
            assertEquals("Chat is rewinding", reopenSawError)
            assertEquals("session-r111-2", reopenChat.sessionId)
            assertNull("onError must not fire when session is reopened inside onChange", reopenErr)
            assertNull(reopenDone)
            reopenChat.close()
            replies.clear()

            // 1b. BotChat.loadOlderHistory while rewinding: closing inside onChange suppresses onError.
            var closeHook: (BotChat) -> Unit = {}
            val closeChat = BotChat(client, localBot, onChange = { closeHook(it) })
            val closeState = chatStateField.get(closeChat) as ChatState
            stateHasOlderField.setBoolean(closeState, true)
            stateOldestCursorField.set(closeState, JournalCursor("ep-1", 10L))
            chatSessionIdField.set(closeChat, "session-r111-3")
            chatRewindingField.setBoolean(closeChat, true)
            assertTrue(closeChat.hasOlderHistory)
            var closeSawError: String? = null
            var closeErr: String? = null
            var closeDone: Int? = null
            closeHook = { chat ->
                closeSawError = chat.olderHistoryError
                closeHook = {}
                chat.close()
            }
            closeChat.loadOlderHistory(
                onError = { closeErr = it },
                onDone = { closeDone = it },
            )
            assertEquals("Chat is rewinding", closeSawError)
            assertNull("onError must not fire when chat is closed inside onChange", closeErr)
            assertNull(closeDone)
            replies.clear()

            // 2. BotChat.runConversationCommand("clear", reopenLocally = false) fires onChange after sessionId = null and before onDone.
            val clearEvents = ArrayList<String>()
            val clearChat = BotChat(
                client,
                localBot,
                onChange = { chat -> clearEvents += "change:${chat.sessionId}:${chat.runningCommand}" },
            )
            val clearState = chatStateField.get(clearChat) as ChatState
            stateFenceField.set(clearState, 3)
            chatSessionIdField.set(clearChat, "session-r111-clear")
            var clearErr: String? = null
            clearChat.runConversationCommand(
                command = "clear",
                reopenLocally = false,
                onError = { clearErr = it },
                onDone = { replacement -> clearEvents += "done:$replacement" },
            )
            val clearReply = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(
                clearReply,
                JSONObject()
                    .put("ok", true)
                    .put("value", JSONObject().put("replacementSessionId", "session-r111-next")),
            )
            assertNull(clearErr)
            assertNull(clearChat.sessionId)
            assertEquals(
                listOf(
                    "change:session-r111-clear:true",
                    "change:null:false",
                    "done:session-r111-next",
                ),
                clearEvents,
            )
            clearChat.close()
            replies.clear()

            // 3. BotChat.dispatchSend returning { ok: true, value: {} } clears activeSendOp and advances lastSettledSendSeq.
            val sendChat = BotChat(client, localBot, onChange = {})
            val sendState = chatStateField.get(sendChat) as ChatState
            stateFenceField.set(sendState, 1)
            chatSessionIdField.set(sendChat, "session-r111-send")
            val op1 = dispatchSend.invoke(sendChat, "session-r111-send", 1, "hello") as String
            assertEquals(op1, chatActiveSendOpField.get(sendChat))
            assertEquals(0, chatLastSettledSendSeqField.getInt(sendChat))
            val sendReply1 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(sendReply1, JSONObject().put("ok", true).put("value", JSONObject()))
            assertNull(chatActiveSendOpField.get(sendChat))
            assertEquals(1, chatLastSettledSendSeqField.getInt(sendChat))
            assertFalse(sendChat.wasQueued(op1))

            val op2 = queueSend.invoke(sendChat, "session-r111-send", 1, "second") as String
            val sendReply2 = checkNotNull(replies.remove(replies.keys.single()))
            mock.invokeResult(sendReply2, JSONObject().put("ok", true).put("value", JSONObject().put("submission", JSONObject())))
            assertEquals(op2, sendChat.messageId)
            assertNull(chatActiveSendOpField.get(sendChat))
            assertEquals(2, chatLastSettledSendSeqField.getInt(sendChat))
            sendChat.close()
            replies.clear()

            // 4. BotDirectory.loadPairedServerAsks and decidePairedServerAsk invoke onChange only when state actually changes.
            var dirChanges = 0
            val dir = BotDirectory(client, onChange = { dirChanges++ })
            @Suppress("UNCHECKED_CAST")
            val hosts = BotDirectory::class.java.getDeclaredField("hosts").apply { isAccessible = true }.get(dir) as MutableMap<String?, Host>
            @Suppress("UNCHECKED_CAST")
            val states = BotDirectory::class.java.getDeclaredField("states").apply { isAccessible = true }.get(dir) as MutableMap<String, BotState>
            val hostA = Host("h1", "Host One", setOf(BotDirectory.CLIENT_AGENT_ASKS))
            val hostNoCap = Host("h2", "Host Two")
            val askBot = Bot(host = hostA, id = "b1", name = "Ask Bot", paused = false, asksBeforeActing = false)
            hosts[null] = localHost
            hosts["h1"] = hostA
            hosts["h2"] = hostNoCap
            states[askBot.key] = BotState(askBot)

            fun pairedAskPayload(vararg messageIds: String) = JSONObject().put(
                "cards",
                JSONArray().apply {
                    messageIds.forEach { messageId ->
                        put(
                            JSONObject()
                                .put("messageId", messageId)
                                .put("serverName", "Build Box")
                                .put("botId", "b1"),
                        )
                    }
                },
            )

            val receivedAskLists = ArrayList<List<PairedServerAsk>>()
            dir.loadPairedServerAsks(hostA, onError = {}) { receivedAskLists += it }
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), pairedAskPayload("m-1"))
            assertEquals(1, dirChanges)
            assertEquals(listOf("m-1"), dir.pairedAsks("h1").map { it.messageId })
            assertEquals(listOf("m-1"), states[askBot.key]?.pairedAsks?.map { it.messageId })

            dir.loadPairedServerAsks(hostA, onError = {}) { receivedAskLists += it }
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), pairedAskPayload("m-1"))
            assertEquals("duplicate identical paired asks must not invoke onChange", 1, dirChanges)
            assertEquals(2, receivedAskLists.size)
            assertEquals(listOf("m-1"), receivedAskLists.last().map { it.messageId })

            dir.loadPairedServerAsks(hostA, onError = {}) { receivedAskLists += it }
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), pairedAskPayload())
            assertEquals(2, dirChanges)
            assertTrue(dir.pairedAsks("h1").isEmpty())

            dir.loadPairedServerAsks(hostA, onError = {}) { receivedAskLists += it }
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), pairedAskPayload())
            assertEquals("duplicate empty paired asks must not invoke onChange", 2, dirChanges)

            dir.loadPairedServerAsks(hostNoCap, onError = {}) { receivedAskLists += it }
            assertEquals("unsupported host with no cached asks must not invoke onChange", 2, dirChanges)

            dir.loadPairedServerAsks(hostA, onError = {}) { receivedAskLists += it }
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), pairedAskPayload("m-2"))
            assertEquals(3, dirChanges)

            var decideDone = false
            var decideErr: String? = null
            dir.decidePairedServerAsk(hostA, "m-2", "once", onError = { decideErr = it }, onDone = { decideDone = it })
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), JSONObject().put("decided", true))
            assertTrue(decideDone)
            assertNull(decideErr)
            assertEquals(4, dirChanges)

            var dupDone = false
            var dupErr: String? = null
            dir.decidePairedServerAsk(hostA, "m-2", "once", onError = { dupErr = it }, onDone = { dupDone = it })
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), JSONObject().put("decided", false))
            assertFalse(dupDone)
            assertEquals("Ask was already answered", dupErr)
            assertEquals("deciding an already-removed ask must not invoke onChange", 4, dirChanges)

            var missingDone = false
            var missingErr: String? = null
            dir.decidePairedServerAsk(hostA, "m-missing", "once", onError = { missingErr = it }, onDone = { missingDone = it })
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), JSONObject().put("decided", true))
            assertTrue(missingDone)
            assertNull(missingErr)
            assertEquals("deciding an unknown ask must not invoke onChange", 4, dirChanges)

            // 5. unsubscribeSessionTabs with blank worktree forgets rpcId locally before returning and sends zero RPCs.
            val nextIdField = OrcaClient::class.java.getDeclaredField("nextId").apply { isAccessible = true }
            nextIdField.setInt(client, 7)
            assertEquals("watch-7", client.call("session.tabs.subscribe") {})
            assertTrue("watch-7" in replies)
            val sentBeforeBlankUnsub = sent.size
            dir.unsubscribeSessionTabs("", "   ", "sub-1", rpcId = "watch-7")
            assertFalse("blank worktree must still forget watch-7", "watch-7" in replies)
            assertEquals(sentBeforeBlankUnsub, sent.size)

            // 6. readServer non-ready invalidates autoRestoreFitCache key null (entries and inFlight) alongside the host key.
            val readServer = BotDirectory::class.java.getDeclaredMethod("readServer", JSONObject::class.java).apply { isAccessible = true }
            val cacheClass = BotDirectory::class.java.declaredClasses.first { it.simpleName == "MetadataCache" }
            val cacheGet = cacheClass.getDeclaredMethod(
                "get",
                Any::class.java,
                Boolean::class.javaPrimitiveType,
                Function1::class.java,
                Function1::class.java,
                Function2::class.java,
            ).apply { isAccessible = true }
            val cacheEntriesField = cacheClass.getDeclaredField("entries").apply { isAccessible = true }
            val cacheInFlightField = cacheClass.getDeclaredField("inFlight").apply { isAccessible = true }
            val fitCache = BotDirectory::class.java.getDeclaredField("autoRestoreFitCache").apply { isAccessible = true }.get(dir)
            @Suppress("UNCHECKED_CAST")
            val fitEntries = cacheEntriesField.get(fitCache) as Map<*, *>
            @Suppress("UNCHECKED_CAST")
            val fitInFlight = cacheInFlightField.get(fitCache) as Map<*, *>
            val noopFitErr: (String) -> Unit = {}
            val noopFitOk: (TerminalAutoRestoreFit) -> Unit = {}
            val h1FitFetch: ((String) -> Unit, (TerminalAutoRestoreFit) -> Unit) -> Unit = { _, onOk ->
                onOk(TerminalAutoRestoreFit(5_000L))
            }
            val nullFitFetch: ((String) -> Unit, (TerminalAutoRestoreFit) -> Unit) -> Unit = { _, onOk ->
                onOk(TerminalAutoRestoreFit(7_000L))
            }
            val h2FitFetch: ((String) -> Unit, (TerminalAutoRestoreFit) -> Unit) -> Unit = { _, onOk ->
                onOk(TerminalAutoRestoreFit(9_000L))
            }
            val pendingFitFetch: ((String) -> Unit, (TerminalAutoRestoreFit) -> Unit) -> Unit = { _, _ -> }
            cacheGet.invoke(fitCache, "h1", false, noopFitErr, noopFitOk, h1FitFetch)
            cacheGet.invoke(fitCache, "h1", true, noopFitErr, noopFitOk, pendingFitFetch)
            cacheGet.invoke(fitCache, null, false, noopFitErr, noopFitOk, nullFitFetch)
            cacheGet.invoke(fitCache, null, true, noopFitErr, noopFitOk, pendingFitFetch)
            cacheGet.invoke(fitCache, "h2", false, noopFitErr, noopFitOk, h2FitFetch)
            assertTrue("h1" in fitEntries && "h1" in fitInFlight)
            assertTrue(null in fitEntries && null in fitInFlight)
            assertTrue("h2" in fitEntries)

            readServer.invoke(dir, JSONObject().put("hostId", "h1").put("label", "Host One").put("relay", "offline"))
            assertFalse("h1" in fitEntries)
            assertFalse("h1" in fitInFlight)
            assertFalse("null key entry must be invalidated on non-ready server", null in fitEntries)
            assertFalse("null key inFlight must be invalidated on non-ready server", null in fitInFlight)
            assertTrue("h2" in fitEntries)
        } finally {
            client.close()
        }

        // 7. OrcaClient.receive(otherWs, text) ignores non-current socket !== webSocket (no failure, no deliver).
        val receiveMethod = OrcaClient::class.java.getDeclaredMethod(
            "receive",
            WebSocket::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val receivedField = E2eeSession::class.java.getDeclaredField("received").apply { isAccessible = true }
        val recvMock = mockReadyClientWithSent()
        try {
            val otherWs = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "close" -> true
                    "queueSize" -> 0L
                    else -> null
                }
            } as WebSocket
            var deliveredRes: JSONObject? = null
            var deliveredErr: String? = null
            val rpcId = recvMock.client.call(
                "bots.list",
                onError = { deliveredErr = it },
            ) { deliveredRes = it }
            val sealedReply = sealFromHost(
                recvMock.session,
                0L,
                JSONObject()
                    .put("id", rpcId)
                    .put("ok", true)
                    .put("result", JSONObject().put("bots", JSONArray())),
            )
            receiveMethod.invoke(recvMock.client, otherWs, sealedReply)
            assertTrue(recvMock.failures.isEmpty())
            assertNull(deliveredRes)
            assertNull(deliveredErr)
            assertTrue(rpcId in recvMock.replies)
            assertEquals(0L, receivedField.getLong(recvMock.session))

            // Same sealed frame is still valid on the current socket.
            receiveMethod.invoke(recvMock.client, recvMock.socket, sealedReply)
            assertNotNull(deliveredRes)
            assertNull(deliveredErr)
            assertFalse(rpcId in recvMock.replies)
            assertEquals(1L, receivedField.getLong(recvMock.session))
        } finally {
            recvMock.client.close()
        }

        // 8. waiting.readyResult is NOT overwritten by a second streaming frame carrying subscriptionId.
        val readyMock = mockReadyClientWithSent()
        try {
            val rpcId = readyMock.client.call("session.tabs.subscribe") {}
            val waiting = checkNotNull(readyMock.replies[rpcId])
            val readyResultField = waiting.javaClass.getDeclaredField("readyResult").apply { isAccessible = true }
            val frame1 = JSONObject()
                .put("id", rpcId)
                .put("ok", true)
                .put("streaming", true)
                .put("result", JSONObject().put("subscriptionId", "sub-first").put("type", "snapshot"))
            val frame2 = JSONObject()
                .put("id", rpcId)
                .put("ok", true)
                .put("streaming", true)
                .put("result", JSONObject().put("subscriptionId", "sub-second").put("type", "updated"))
            receiveMethod.invoke(readyMock.client, readyMock.socket, sealFromHost(readyMock.session, 0L, frame1))
            val firstReady = checkNotNull(readyResultField.get(waiting) as? JSONObject)
            assertEquals("sub-first", firstReady.getString("subscriptionId"))
            receiveMethod.invoke(readyMock.client, readyMock.socket, sealFromHost(readyMock.session, 1L, frame2))
            val afterSecond = readyResultField.get(waiting) as? JSONObject
            assertTrue("readyResult must retain the first subscriptionId frame", afterSecond === firstReady)
            assertEquals("sub-first", afterSecond?.getString("subscriptionId"))
            assertEquals("snapshot", afterSecond?.getString("type"))
        } finally {
            readyMock.client.close()
        }

        // 9. RelaySetup.handleProvisionRefused("oldHash", "Unexpected relay error", ...) calls onError,
        // keeps pending intact, and does not invoke onRetryWithoutHash().
        val relayMock = mockReadyClientWithSent()
        try {
            val route = RelayRoute("https://director.example", "https://cell.example", "0123456789abcdef")
            val pass = RelayPass(route, "tok-1", expiresAt = 1_000L)
            val pending = RelayMemory.Pending("tok-p", "watch-req")
            var storedMemory = RelayMemory(pass = pass, pending = pending, lastHash = "oldHash")
            var saveCount = 0
            val refusedSetup = RelaySetup(
                client = relayMock.client,
                memoryProvider = { storedMemory },
                plain = true,
                save = { storedMemory = it },
                onSave = {
                    saveCount++
                    storedMemory = it
                    true
                },
            )
            var refusedErr: String? = null
            var retriedWithoutHash = false
            refusedSetup.handleProvisionRefused(
                replaces = "oldHash",
                why = "Unexpected relay error",
                onError = { refusedErr = it },
                onRetryWithoutHash = { retriedWithoutHash = true },
            )
            assertEquals("Unexpected relay error", refusedErr)
            assertFalse(retriedWithoutHash)
            assertEquals(0, saveCount)
            assertTrue(storedMemory.pending === pending)
            assertEquals("watch-req", storedMemory.pending?.requestId)
            assertEquals("tok-p", storedMemory.pending?.token)
        } finally {
            relayMock.client.close()
        }
    }

    @Test
    fun round111FakeHostParamValidationTest() {
        val client = connect()
        assertEquals("connected", next())

        fun callWithParamExpectError(method: String, params: Any?): String {
            val outcomes = LinkedBlockingQueue<String>()
            onMain {
                client.callWithParam(
                    method,
                    params,
                    onError = { outcomes.add("err:$it") },
                ) { outcomes.add("ok:$it") }
            }
            val outcome = outcomes.poll(10, TimeUnit.SECONDS) ?: error("$method timed out")
            assertTrue("expected $method($params) to fail, got $outcome", outcome.startsWith("err:"))
            return outcome.removePrefix("err:")
        }

        val methods = listOf(
            "standin.setSshSummariesMissing",
            "standin.setManagedServerDefer",
            "standin.setUpdaterState",
            "standin.setCliUpdateResult",
            "standin.setRewindCheckpoint",
            "standin.setCurrentRequestsMode",
        )
        try {
            for (method in methods) {
                val arrayErr = callWithParamExpectError(method, JSONArray())
                assertTrue("expected plain object error for $method([]), got: $arrayErr", "$method params must be a plain object" in arrayErr)

                val stringErr = callWithParamExpectError(method, "not-an-object")
                assertTrue("expected plain object error for $method(string), got: $stringErr", "$method params must be a plain object" in stringErr)

                val typoErr = callWithParamExpectError(method, JSONObject().put("typo", true))
                assertTrue("expected unexpected param error for $method({typo:true}), got: $typoErr", "$method received unexpected param: typo" in typoErr)
            }

            val badCommandErr = callWithParamExpectError(
                "standin.setCliUpdateResult",
                JSONObject()
                    .put("ok", false)
                    .put("output", "update failed")
                    .put("command", 123),
            )
            assertTrue(
                "expected command string-or-null error, got: $badCommandErr",
                "standin.setCliUpdateResult command must be a string or null" in badCommandErr,
            )
        } finally {
            runCatching { standinCall(client, "standin.setSshSummariesMissing", JSONObject().put("missing", false)) }
            runCatching { standinCall(client, "standin.resetManagedServer") }
            runCatching { standinCall(client, "standin.resetUpdater") }
            runCatching { standinCall(client, "standin.resetCliUpdate") }
            runCatching { standinCall(client, "standin.resetRewindCheckpoint") }
            runCatching { standinCall(client, "standin.resetCurrentRequests") }
        }
    }

    @Test
    fun round112BotChatAndDirectoryTest() {
        val chatStateField = BotChat::class.java.getDeclaredField("state").apply { isAccessible = true }
        val chatSessionIdField = BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }
        val chatBackgroundOnlyField = BotChat::class.java.getDeclaredField("backgroundOnly").apply { isAccessible = true }
        val chatSubscriptionField = BotChat::class.java.getDeclaredField("subscription").apply { isAccessible = true }
        val chatAccountUsageSupportedField = BotChat::class.java.getDeclaredField("accountUsageSupported").apply { isAccessible = true }
        val stateFenceField = ChatState::class.java.getDeclaredField("fence").apply { isAccessible = true }
        val rewindSeq = BotChat::class.java.getDeclaredMethod(
            "rewindSeq",
            JSONObject::class.java,
            String::class.java,
        ).apply { isAccessible = true }

        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val localHost = Host(null, "", setOf("bots.items.v1", BotChat.ACCOUNT_USAGE))
            val localBot = Bot(host = localHost, id = "b1", name = "Watch Bot", paused = false, asksBeforeActing = false)

            // 1. BotChat.resumeBackground stays lightweight, ignores duplicate resumeBackground, and upgrades cleanly via open().
            val bgSession = "session-r112-bg"
            val bgChat = BotChat(client, localBot, onChange = {})
            val bgState = chatStateField.get(bgChat) as ChatState
            bgChat.resumeBackground(bgSession, message = "msg-1")
            assertEquals("msg-1", bgChat.messageId)
            assertEquals(bgSession, bgChat.sessionId)
            assertTrue(chatBackgroundOnlyField.getBoolean(bgChat))
            assertEquals(listOf("agentSession.subscribe"), sent.map { it.getString("method") })
            val subId = checkNotNull(chatSubscriptionField.get(bgChat) as? String)
            val subReply = checkNotNull(replies[subId])
            chatAccountUsageSupportedField.setBoolean(bgChat, true)

            val runningTurn = JSONObject()
                .put("itemId", "turn-1")
                .put("revision", 1)
                .put("sequence", 1)
                .put("body", JSONObject().put("kind", "turn").put("state", "running").put("turnId", "t1"))
            val completedTurn = JSONObject()
                .put("itemId", "turn-1")
                .put("revision", 2)
                .put("sequence", 2)
                .put("body", JSONObject().put("kind", "turn").put("state", "completed").put("turnId", "t1"))
            mock.invokeResult(
                subReply,
                JSONObject()
                    .put("type", "snapshot")
                    .put("fence", 1)
                    .put("page", JSONObject().put("epoch", "ep-1").put("sequence", 1).put("items", JSONArray().put(runningTurn)))
                    .put("backgroundTasks", JSONObject().put("workerDock", JSONObject().put("revision", "rev-1"))),
            )
            assertTrue(bgState.working)
            mock.invokeResult(
                subReply,
                JSONObject()
                    .put("type", "batch")
                    .put("fence", 1)
                    .put(
                        "batch",
                        JSONObject()
                            .put("cursor", JSONObject().put("epoch", "ep-1").put("sequence", 2))
                            .put("items", JSONArray().put(completedTurn)),
                    )
                    .put("backgroundTasks", JSONObject().put("workerDock", JSONObject().put("revision", "rev-2"))),
            )
            assertFalse(bgState.working)
            mock.invokeResult(
                subReply,
                JSONObject()
                    .put("type", "reset")
                    .put("fence", 2)
                    .put("page", JSONObject().put("epoch", "ep-2").put("sequence", 3).put("items", JSONArray()))
                    .put("backgroundTasks", JSONObject().put("workerDock", JSONObject().put("revision", "rev-3"))),
            )
            assertEquals(
                "background reactive frames must not trigger options, workerDockRead, or accountUsage",
                listOf("agentSession.subscribe"),
                sent.map { it.getString("method") },
            )

            bgChat.resumeBackground(bgSession, message = "msg-2")
            assertTrue(chatBackgroundOnlyField.getBoolean(bgChat))
            assertEquals(subId, chatSubscriptionField.get(bgChat))
            assertTrue(subId in replies)
            assertEquals(listOf("agentSession.subscribe"), sent.map { it.getString("method") })

            bgChat.open(bgSession)
            assertFalse(chatBackgroundOnlyField.getBoolean(bgChat))
            assertEquals(subId, chatSubscriptionField.get(bgChat))
            assertTrue("upgrade must keep existing agentSession.subscribe", subId in replies)
            assertEquals(
                listOf(
                    "agentSession.subscribe",
                    "agentSession.hold",
                    "agentSession.options",
                    "orchestration.workerDockSubscribe",
                ),
                sent.map { it.getString("method") },
            )

            bgChat.resumeBackground(bgSession)
            assertFalse("resumeBackground on live foreground session must not downgrade", chatBackgroundOnlyField.getBoolean(bgChat))
            assertEquals(subId, chatSubscriptionField.get(bgChat))
            assertTrue(subId in replies)
            assertEquals(
                listOf(
                    "agentSession.subscribe",
                    "agentSession.hold",
                    "agentSession.options",
                    "orchestration.workerDockSubscribe",
                ),
                sent.map { it.getString("method") },
            )
            bgChat.close()
            replies.clear()
            sent.clear()

            // 2. BotChat.rewindSeq handles exact BigInteger/BigDecimal values and rejects fractional/overflow/negative values.
            val seqChat = BotChat(client, localBot, onChange = {})
            assertEquals(9007199254740993L, rewindSeq.invoke(seqChat, JSONObject().put("seq", BigInteger("9007199254740993")), "seq") as Long?)
            assertEquals(9223372036854775807L, rewindSeq.invoke(seqChat, JSONObject().put("seq", BigInteger("9223372036854775807")), "seq") as Long?)
            assertEquals(9007199254740993L, rewindSeq.invoke(seqChat, JSONObject().put("seq", BigDecimal("9007199254740993")), "seq") as Long?)
            assertEquals(9223372036854775807L, rewindSeq.invoke(seqChat, JSONObject().put("seq", BigDecimal("9223372036854775807")), "seq") as Long?)
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", BigDecimal("1.5")), "seq"))
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", BigDecimal("9223372036854775808.0")), "seq"))
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", BigInteger("9223372036854775808")), "seq"))
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", BigInteger("-1")), "seq"))
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", BigDecimal("-1")), "seq"))
            seqChat.close()

            // 3. BotDirectory.decidePairedServerAsk does not remove ask from states or fire onChange when host.id !in hosts.
            var dirChanges = 0
            val dir = BotDirectory(client, onChange = { dirChanges++ })
            @Suppress("UNCHECKED_CAST")
            val hosts = BotDirectory::class.java.getDeclaredField("hosts").apply { isAccessible = true }.get(dir) as MutableMap<String?, Host>
            @Suppress("UNCHECKED_CAST")
            val states = BotDirectory::class.java.getDeclaredField("states").apply { isAccessible = true }.get(dir) as MutableMap<String, BotState>
            val remoteHost = Host("h-remote", "Remote Host", setOf(BotDirectory.CLIENT_AGENT_ASKS))
            val remoteBot = Bot(host = remoteHost, id = "b-remote", name = "Remote Bot", paused = false, asksBeforeActing = false)
            hosts["h-remote"] = remoteHost
            states[remoteBot.key] = BotState(remoteBot)

            dir.loadPairedServerAsks(remoteHost, onError = {}) {}
            mock.invokeResult(
                checkNotNull(replies.remove(replies.keys.single())),
                JSONObject().put(
                    "cards",
                    JSONArray().put(
                        JSONObject()
                            .put("messageId", "m-remote")
                            .put("serverName", "Remote Host")
                            .put("botId", "b-remote"),
                    ),
                ),
            )
            assertEquals(1, dirChanges)
            assertEquals(listOf("m-remote"), dir.pairedAsks("h-remote").map { it.messageId })
            assertEquals(listOf("m-remote"), states[remoteBot.key]?.pairedAsks?.map { it.messageId })

            hosts.remove("h-remote")
            var decideDone = false
            var decideErr: String? = null
            dir.decidePairedServerAsk(remoteHost, "m-remote", "once", onError = { decideErr = it }, onDone = { decideDone = it })
            mock.invokeResult(checkNotNull(replies.remove(replies.keys.single())), JSONObject().put("decided", true))
            assertTrue(decideDone)
            assertNull(decideErr)
            assertEquals("decidePairedServerAsk for unknown host must not invoke onChange", 1, dirChanges)
            assertEquals(listOf("m-remote"), states[remoteBot.key]?.pairedAsks?.map { it.messageId })
            assertEquals(listOf("m-remote"), dir.pairedAsks("h-remote").map { it.messageId })
        } finally {
            client.close()
        }

        // 4. BotChat.runConversationCommand("clear") with replacement == null does not call onChange(this)
        // after readOptions synchronously changes sessionGeneration or closes the chat.
        val syncMock = mockReadyClientWithSent()
        try {
            val baseSocket = syncMock.socket
            var syncSendHook: (JSONObject) -> Unit = {}
            val wrappedSocket = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "send" -> {
                        val ok = baseSocket.send(args!![0] as String)
                        if (ok) syncSendHook(syncMock.sentRequests.last())
                        ok
                    }
                    "close" -> true
                    "queueSize" -> 0L
                    else -> null
                }
            } as WebSocket
            OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(syncMock.client, wrappedSocket)

            val localHost = Host(null, "", setOf("bots.items.v1"))
            val localBot = Bot(host = localHost, id = "b1", name = "Watch Bot", paused = false, asksBeforeActing = false)

            // 4a. Synchronous reopen inside readOptions callback bumps sessionGeneration.
            val reopenEvents = ArrayList<String>()
            var reopenOptionsHook: (BotChat) -> Unit = {}
            val reopenChat = BotChat(
                syncMock.client,
                localBot,
                onChange = { chat ->
                    reopenEvents += "change:${chat.sessionId}:${chat.runningCommand}"
                    reopenOptionsHook(chat)
                },
            )
            stateFenceField.set(chatStateField.get(reopenChat) as ChatState, 3)
            chatSessionIdField.set(reopenChat, "session-r112-clear-gen")
            var reopenErr: String? = null
            var reopenDoneCalled = false
            reopenChat.runConversationCommand(
                command = "clear",
                onError = { reopenErr = it },
                onDone = { reopenDoneCalled = true },
            )
            val reopenClearReply = checkNotNull(syncMock.replies.remove(syncMock.replies.keys.single()))
            reopenOptionsHook = { chat ->
                reopenOptionsHook = {}
                reopenEvents += "hook:reopen"
                chat.open("session-r112-reopened")
            }
            syncSendHook = { req ->
                if (req.getString("method") == "agentSession.options") {
                    syncSendHook = {}
                    val optReply = checkNotNull(syncMock.replies.remove(req.getString("id")))
                    syncMock.invokeResult(optReply, JSONObject())
                }
            }
            syncMock.invokeResult(reopenClearReply, JSONObject().put("ok", true).put("value", JSONObject()))
            assertNull(reopenErr)
            assertFalse(reopenDoneCalled)
            assertEquals("session-r112-reopened", reopenChat.sessionId)
            assertEquals(
                listOf(
                    "change:session-r112-clear-gen:true",
                    "change:session-r112-clear-gen:false",
                    "hook:reopen",
                ),
                reopenEvents,
            )
            reopenChat.close()
            syncMock.replies.clear()
            syncMock.sentRequests.clear()

            // 4b. Synchronous close inside readOptions callback marks chat closed.
            val closeEvents = ArrayList<String>()
            var closeOptionsHook: (BotChat) -> Unit = {}
            val closeChat = BotChat(
                syncMock.client,
                localBot,
                onChange = { chat ->
                    closeEvents += "change:${chat.sessionId}:${chat.runningCommand}"
                    closeOptionsHook(chat)
                },
            )
            stateFenceField.set(chatStateField.get(closeChat) as ChatState, 3)
            chatSessionIdField.set(closeChat, "session-r112-clear-close")
            var closeErr: String? = null
            var closeDoneCalled = false
            closeChat.runConversationCommand(
                command = "clear",
                onError = { closeErr = it },
                onDone = { closeDoneCalled = true },
            )
            val closeClearReply = checkNotNull(syncMock.replies.remove(syncMock.replies.keys.single()))
            closeOptionsHook = { chat ->
                closeOptionsHook = {}
                closeEvents += "hook:close"
                chat.close()
            }
            syncSendHook = { req ->
                if (req.getString("method") == "agentSession.options") {
                    syncSendHook = {}
                    val optReply = checkNotNull(syncMock.replies.remove(req.getString("id")))
                    syncMock.invokeResult(optReply, JSONObject())
                }
            }
            syncMock.invokeResult(closeClearReply, JSONObject().put("ok", true).put("value", JSONObject()))
            assertNull(closeErr)
            assertFalse(closeDoneCalled)
            assertEquals(
                listOf(
                    "change:session-r112-clear-close:true",
                    "change:session-r112-clear-close:false",
                    "hook:close",
                ),
                closeEvents,
            )
        } finally {
            syncMock.client.close()
        }
    }

    @Test
    fun round112FakeHostParamAndResetTest() {
        val client = connect()
        assertEquals("connected", next())

        fun callWithParamExpectError(method: String, params: Any?): String {
            val outcomes = LinkedBlockingQueue<String>()
            onMain {
                client.callWithParam(
                    method,
                    params,
                    onError = { outcomes.add("err:$it") },
                ) { outcomes.add("ok:$it") }
            }
            val outcome = outcomes.poll(10, TimeUnit.SECONDS) ?: error("$method timed out")
            assertTrue("expected $method($params) to fail, got $outcome", outcome.startsWith("err:"))
            return outcome.removePrefix("err:")
        }

        fun readRunIds(): List<String> {
            val runs = standinCall(
                client,
                "automation.runs",
                JSONObject()
                    .put("automationId", "auto")
                    .put("limit", 6)
                    .put("preview", true),
            ).getJSONArray("runs")
            return (0 until runs.length()).map { runs.getJSONObject(it).getString("id") }
        }

        try {
            for (method in listOf("standin.agents", "standin.getCurrentRequestsStats")) {
                val typoErr = callWithParamExpectError(method, JSONObject().put("typo", true))
                assertTrue("expected unexpected param error for $method({typo:true}), got: $typoErr", "$method received unexpected param: typo" in typoErr)

                val arrayErr = callWithParamExpectError(method, JSONArray())
                assertTrue("expected plain object error for $method([]), got: $arrayErr", "$method params must be a plain object" in arrayErr)
            }

            standinCall(client, "standin.resetAutomations")
            val initialIds = readRunIds()
            assertEquals(listOf("run-fail", "run-ok"), initialIds)

            standinCall(client, "automation.runNow", JSONObject().put("id", "auto"))
            val afterRunIds = readRunIds()
            assertEquals(initialIds.size + 1, afterRunIds.size)
            assertTrue("expected new manual run id, got: $afterRunIds", afterRunIds.first().startsWith("run-"))
            assertEquals(initialIds, afterRunIds.drop(1))

            standinCall(client, "standin.resetAutomations")
            assertEquals(initialIds, readRunIds())
        } finally {
            runCatching { standinCall(client, "standin.resetAutomations") }
        }
    }

    @Test
    fun round113BotDirectoryWaitForTerminalAndCancelCallTest() {
        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val dir = BotDirectory(client, onChange = {})

            val invalidCases = listOf(
                Triple("   ", "exit", null),
                Triple("term-1", "bogus", null),
                Triple("term-1", "exit", "inc\u00001"),
            )
            for ((terminal, condition, incarnationId) in invalidCases) {
                var err: String? = null
                var done = false
                val id = dir.waitForTerminal(
                    host = "",
                    terminal = terminal,
                    condition = condition,
                    expectedIncarnationId = incarnationId,
                    onError = { err = it },
                    onDone = { done = true },
                )
                assertEquals("", id)
                assertEquals("Invalid terminal wait request", err)
                assertFalse(done)
                assertTrue("invalid waitForTerminal must not register reply", replies.isEmpty())
                assertTrue("invalid waitForTerminal must not send RPC", sent.isEmpty())
            }

            var waitErr: String? = null
            var waitDone = false
            val callId = dir.waitForTerminal(
                host = "",
                terminal = "term-1",
                condition = "exit",
                timeoutMs = 15_000L,
                onError = { waitErr = it },
                onDone = { waitDone = true },
            )
            assertTrue("expected non-blank callId", callId.isNotBlank())
            assertTrue("expected pending reply for $callId", callId in replies)
            assertEquals(listOf("terminal.wait"), sent.map { it.getString("method") })
            val params = sent.single().getJSONObject("params")
            assertEquals("term-1", params.getString("terminal"))
            assertEquals("exit", params.getString("for"))
            assertEquals(15_000L, params.getLong("timeoutMs"))

            dir.cancelCall("")
            dir.cancelCall("   ")
            dir.cancelCall(null)
            assertTrue("blank/null cancelCall must be no-op", callId in replies)

            dir.cancelCall(callId)
            assertFalse("cancelCall must remove pending request from replies", callId in replies)
            assertTrue(replies.isEmpty())
            assertNull(waitErr)
            assertFalse(waitDone)

            // Repeating cancelCall on an already-cancelled id is a safe no-op.
            dir.cancelCall(callId)
            assertTrue(replies.isEmpty())
        } finally {
            client.close()
        }
    }

    @Test
    fun round113BotChatHardeningTest() {
        val chatStateField = BotChat::class.java.getDeclaredField("state").apply { isAccessible = true }
        val chatSessionIdField = BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }
        val chatBackgroundOnlyField = BotChat::class.java.getDeclaredField("backgroundOnly").apply { isAccessible = true }
        val chatSubscriptionField = BotChat::class.java.getDeclaredField("subscription").apply { isAccessible = true }
        val chatResumedField = BotChat::class.java.getDeclaredField("resumed").apply { isAccessible = true }
        val chatStateFenceField = ChatState::class.java.getDeclaredField("fence").apply { isAccessible = true }
        val chatRewindSupportField = BotChat::class.java.getDeclaredField("rewindSupport").apply { isAccessible = true }
        val rewindSeq = BotChat::class.java.getDeclaredMethod(
            "rewindSeq",
            JSONObject::class.java,
            String::class.java,
        ).apply { isAccessible = true }

        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val localHost = Host(null, "", setOf("bots.items.v1"))
            val localBot = Bot(host = localHost, id = "b1", name = "Watch Bot", paused = false, asksBeforeActing = false)

            // 1. resumeBackground on an already-open live session does not overwrite messageId or resumed.
            val bgSession = "session-r113-bg-live"
            val bgChat = BotChat(client, localBot, onChange = {})
            bgChat.resumeBackground(bgSession, message = "msg-orig")
            assertEquals("msg-orig", bgChat.messageId)
            assertTrue(chatResumedField.getBoolean(bgChat))
            assertTrue(chatBackgroundOnlyField.getBoolean(bgChat))
            val bgSubId = checkNotNull(chatSubscriptionField.get(bgChat) as? String)
            bgChat.resumeBackground(bgSession, message = "msg-overwrite")
            assertEquals("msg-orig", bgChat.messageId)
            assertTrue(chatResumedField.getBoolean(bgChat))
            assertTrue(chatBackgroundOnlyField.getBoolean(bgChat))
            assertEquals(bgSubId, chatSubscriptionField.get(bgChat))
            assertEquals(listOf("agentSession.subscribe"), sent.map { it.getString("method") })
            bgChat.close()
            replies.clear()
            sent.clear()

            val fgSession = "session-r113-fg-live"
            val fgChat = BotChat(client, localBot, onChange = {})
            fgChat.open(fgSession)
            assertNull(fgChat.messageId)
            assertFalse(chatResumedField.getBoolean(fgChat))
            assertFalse(chatBackgroundOnlyField.getBoolean(fgChat))
            val sentCountBeforeBg = sent.size
            val fgSubId = checkNotNull(chatSubscriptionField.get(fgChat) as? String)
            fgChat.resumeBackground(fgSession, message = "msg-should-ignore")
            assertNull(fgChat.messageId)
            assertFalse(chatResumedField.getBoolean(fgChat))
            assertFalse(chatBackgroundOnlyField.getBoolean(fgChat))
            assertEquals(fgSubId, chatSubscriptionField.get(fgChat))
            assertEquals(sentCountBeforeBg, sent.size)
            fgChat.close()
            replies.clear()
            sent.clear()

            // 2. rewindSeq Double/Float precision boundaries.
            val seqChat = BotChat(client, localBot, onChange = {})
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", 1.5), "seq"))
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", 9_007_199_254_740_992.0), "seq"))
            assertNull(rewindSeq.invoke(seqChat, JSONObject().put("seq", 20_000_000f), "seq"))
            assertEquals(
                9_007_199_254_740_991L,
                rewindSeq.invoke(seqChat, JSONObject().put("seq", 9_007_199_254_740_991.0), "seq") as Long?,
            )
            assertEquals(
                16_777_216L,
                rewindSeq.invoke(seqChat, JSONObject().put("seq", 16_777_216f), "seq") as Long?,
            )
            seqChat.close()
        } finally {
            client.close()
        }

        // 3. Re-entrancy guards in full openInternal, setOption, compact, rewindTo, and runThreadGoalAction
        // when readOptions synchronously closes or reopens the chat.
        val syncMock = mockReadyClientWithSent()
        try {
            val baseSocket = syncMock.socket
            var syncSendHook: (JSONObject) -> Unit = {}
            val wrappedSocket = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "send" -> {
                        val ok = baseSocket.send(args!![0] as String)
                        if (ok) syncSendHook(syncMock.sentRequests.last())
                        ok
                    }
                    "close" -> true
                    "queueSize" -> 0L
                    else -> null
                }
            } as WebSocket
            OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(syncMock.client, wrappedSocket)

            val baseHost = Host(null, "", setOf("bots.items.v1"))
            val baseBot = Bot(host = baseHost, id = "b1", name = "Watch Bot", paused = false, asksBeforeActing = false)
            val rewindHost = Host(null, "", setOf("bots.items.v1", BotChat.PHONE_REWIND))
            val rewindBot = Bot(host = rewindHost, id = "b1", name = "Watch Bot", paused = false, asksBeforeActing = false)

            fun resetSync() {
                syncSendHook = {}
                syncMock.replies.clear()
                syncMock.sentRequests.clear()
            }

            fun armOptionsReply(payload: JSONObject = JSONObject()) {
                syncSendHook = { req ->
                    if (req.getString("method") == "agentSession.options") {
                        syncSendHook = {}
                        val optReply = checkNotNull(syncMock.replies.remove(req.getString("id")))
                        syncMock.invokeResult(optReply, payload)
                    }
                }
            }

            // 3a. Full openInternal (close & reopen during readOptions).
            val openCloseEvents = ArrayList<String>()
            var openCloseHook: (BotChat) -> Unit = {}
            val openCloseChat = BotChat(
                syncMock.client,
                baseBot,
                onChange = { chat ->
                    openCloseEvents += "change:${chat.sessionId}"
                    openCloseHook(chat)
                },
            )
            openCloseHook = { chat ->
                openCloseHook = {}
                openCloseEvents += "hook:close"
                chat.close()
            }
            armOptionsReply()
            openCloseChat.open("session-r113-open-close")
            assertEquals(listOf("change:session-r113-open-close", "hook:close"), openCloseEvents)
            assertEquals(
                listOf("agentSession.hold", "agentSession.options", "agentSession.release"),
                syncMock.sentRequests.map { it.getString("method") },
            )
            assertNull(chatSubscriptionField.get(openCloseChat))
            resetSync()

            val openReopenEvents = ArrayList<String>()
            var openReopenHook: (BotChat) -> Unit = {}
            val openReopenChat = BotChat(
                syncMock.client,
                baseBot,
                onChange = { chat ->
                    openReopenEvents += "change:${chat.sessionId}"
                    openReopenHook(chat)
                },
            )
            openReopenHook = { chat ->
                openReopenHook = {}
                openReopenEvents += "hook:reopen"
                chat.open("session-r113-open-reopened")
            }
            armOptionsReply()
            openReopenChat.open("session-r113-open-close")
            assertEquals(listOf("change:session-r113-open-close", "hook:reopen"), openReopenEvents)
            assertEquals("session-r113-open-reopened", openReopenChat.sessionId)
            assertEquals(
                listOf(
                    "agentSession.hold",
                    "agentSession.options",
                    "agentSession.hold",
                    "agentSession.options",
                    "orchestration.workerDockSubscribe",
                    "agentSession.subscribe",
                ),
                syncMock.sentRequests.map { it.getString("method") },
            )
            assertEquals(
                "session-r113-open-reopened",
                syncMock.sentRequests.single { it.getString("method") == "agentSession.subscribe" }
                    .getJSONObject("params").getString("sessionId"),
            )
            assertEquals(
                "orca_session_id:session-r113-open-reopened",
                syncMock.sentRequests.single { it.getString("method") == "orchestration.workerDockSubscribe" }
                    .getJSONObject("params").getString("party"),
            )
            openReopenChat.close()
            resetSync()

            // 3b. setOption (close & reopen during readOptions).
            for (reopen in listOf(false, true)) {
                val sid = if (reopen) "session-r113-opt-reopen" else "session-r113-opt-close"
                val eventsLog = ArrayList<String>()
                var hook: (BotChat) -> Unit = {}
                val chat = BotChat(
                    syncMock.client,
                    baseBot,
                    onChange = { c ->
                        eventsLog += "change:${c.sessionId}:${c.currentModel}"
                        hook(c)
                    },
                )
                chatStateFenceField.set(chatStateField.get(chat) as ChatState, 3)
                chatSessionIdField.set(chat, sid)
                var err: String? = null
                var done = false
                chat.setOption("model", "claude-opus", onError = { err = it }, onDone = { done = true })
                val reply = checkNotNull(syncMock.replies.remove(syncMock.replies.keys.single()))
                hook = { c ->
                    hook = {}
                    if (reopen) {
                        eventsLog += "hook:reopen"
                        c.open("session-r113-opt-reopened")
                    } else {
                        eventsLog += "hook:close"
                        c.close()
                    }
                }
                armOptionsReply(JSONObject().put("current", JSONObject().put("model", "claude-opus")))
                syncMock.invokeResult(reply, JSONObject().put("ok", true).put("value", JSONObject()))
                assertNull(err)
                assertFalse(done)
                if (reopen) {
                    assertEquals("session-r113-opt-reopened", chat.sessionId)
                    assertEquals(listOf("change:$sid:claude-opus", "hook:reopen"), eventsLog)
                } else {
                    assertEquals(listOf("change:$sid:claude-opus", "hook:close"), eventsLog)
                }
                chat.close()
                resetSync()
            }

            // 3c. compact (close & reopen during readOptions).
            for (reopen in listOf(false, true)) {
                val sid = if (reopen) "session-r113-compact-reopen" else "session-r113-compact-close"
                val eventsLog = ArrayList<String>()
                var hook: (BotChat) -> Unit = {}
                val chat = BotChat(
                    syncMock.client,
                    baseBot,
                    onChange = { c ->
                        eventsLog += "change:${c.sessionId}:${c.runningCommand}"
                        hook(c)
                    },
                )
                chatStateFenceField.set(chatStateField.get(chat) as ChatState, 3)
                chatSessionIdField.set(chat, sid)
                var err: String? = null
                var done = false
                chat.runConversationCommand("compact", onError = { err = it }, onDone = { done = true })
                val reply = checkNotNull(syncMock.replies.remove(syncMock.replies.keys.single()))
                hook = { c ->
                    hook = {}
                    if (reopen) {
                        eventsLog += "hook:reopen"
                        c.open("session-r113-compact-reopened")
                    } else {
                        eventsLog += "hook:close"
                        c.close()
                    }
                }
                armOptionsReply()
                syncMock.invokeResult(reply, JSONObject().put("ok", true).put("value", JSONObject()))
                assertNull(err)
                assertFalse(done)
                if (reopen) {
                    assertEquals("session-r113-compact-reopened", chat.sessionId)
                    assertEquals(listOf("change:$sid:true", "change:$sid:false", "hook:reopen"), eventsLog)
                } else {
                    assertEquals(listOf("change:$sid:true", "change:$sid:false", "hook:close"), eventsLog)
                }
                chat.close()
                resetSync()
            }

            // 3d. rewindTo (close & reopen during readOptions).
            val rewindSnapshot = JSONObject()
                .put("type", "snapshot")
                .put("fence", 3)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "ep-1")
                        .put("sequence", 2)
                        .put(
                            "items",
                            JSONArray().put(
                                JSONObject()
                                    .put("itemId", "u1")
                                    .put("sequence", 1)
                                    .put("body", JSONObject().put("kind", "message").put("role", "user")),
                            ),
                        ),
                )
            for (reopen in listOf(false, true)) {
                val sid = if (reopen) "session-r113-rewind-reopen" else "session-r113-rewind-close"
                val eventsLog = ArrayList<String>()
                var hook: (BotChat) -> Unit = {}
                val chat = BotChat(
                    syncMock.client,
                    rewindBot,
                    onChange = { c ->
                        eventsLog += "change:${c.sessionId}:${c.rewinding}"
                        hook(c)
                    },
                )
                (chatStateField.get(chat) as ChatState).apply(rewindSnapshot)
                chatRewindSupportField.set(chat, RewindSupport(supported = true, portable = true))
                chatSessionIdField.set(chat, sid)
                var err: String? = null
                var done = false
                chat.rewindTo("u1", expectedEpoch = "ep-1", onError = { err = it }, onDone = { _, _ -> done = true })
                assertTrue("rewindTo must start rewinding for $sid", chat.rewinding)
                val reply = checkNotNull(syncMock.replies.remove(syncMock.replies.keys.single()))
                hook = { c ->
                    hook = {}
                    if (reopen) {
                        eventsLog += "hook:reopen"
                        c.open("session-r113-rewind-reopened")
                    } else {
                        eventsLog += "hook:close"
                        c.close()
                    }
                }
                armOptionsReply()
                syncMock.invokeResult(reply, JSONObject().put("ok", true).put("value", JSONObject()))
                assertNull(err)
                assertFalse(done)
                if (reopen) {
                    assertEquals("session-r113-rewind-reopened", chat.sessionId)
                    assertEquals(listOf("change:$sid:true", "change:$sid:false", "hook:reopen"), eventsLog)
                } else {
                    assertEquals(listOf("change:$sid:true", "change:$sid:false", "hook:close"), eventsLog)
                }
                chat.close()
                resetSync()
            }

            // 3e. runThreadGoalAction (close & reopen during readOptions).
            for (reopen in listOf(false, true)) {
                val sid = if (reopen) "session-r113-goal-reopen" else "session-r113-goal-close"
                val eventsLog = ArrayList<String>()
                var hook: (BotChat) -> Unit = {}
                val chat = BotChat(
                    syncMock.client,
                    baseBot,
                    onChange = { c ->
                        eventsLog += "change:${c.sessionId}:${c.updatingGoal}"
                        hook(c)
                    },
                )
                chatStateFenceField.set(chatStateField.get(chat) as ChatState, 3)
                chatSessionIdField.set(chat, sid)
                var err: String? = null
                var done = false
                chat.setThreadGoal("Ship round 113", onError = { err = it }, onDone = { done = true })
                val reply = checkNotNull(syncMock.replies.remove(syncMock.replies.keys.single()))
                hook = { c ->
                    hook = {}
                    if (reopen) {
                        eventsLog += "hook:reopen"
                        c.open("session-r113-goal-reopened")
                    } else {
                        eventsLog += "hook:close"
                        c.close()
                    }
                }
                armOptionsReply()
                syncMock.invokeResult(reply, JSONObject().put("ok", true).put("value", JSONObject()))
                assertNull(err)
                assertFalse(done)
                if (reopen) {
                    assertEquals("session-r113-goal-reopened", chat.sessionId)
                    assertEquals(listOf("change:$sid:true", "change:$sid:false", "hook:reopen"), eventsLog)
                } else {
                    assertEquals(listOf("change:$sid:true", "change:$sid:false", "hook:close"), eventsLog)
                }
                chat.close()
                resetSync()
            }
        } finally {
            syncMock.client.close()
        }
    }

    @Test
    fun round113FakeHostWhitespaceAndResetInteropTest() {
        val client = connect()
        assertEquals("connected", next())

        fun callWithParamExpectError(method: String, params: Any?): String {
            val outcomes = LinkedBlockingQueue<String>()
            onMain {
                client.callWithParam(
                    method,
                    params,
                    onError = { outcomes.add("err:$it") },
                ) { outcomes.add("ok:$it") }
            }
            val outcome = outcomes.poll(10, TimeUnit.SECONDS) ?: error("$method timed out")
            assertTrue("expected $method($params) to fail, got $outcome", outcome.startsWith("err:"))
            return outcome.removePrefix("err:")
        }

        try {
            // 1. Whitespace-only strings are rejected by standin validation.
            val deferErr = callWithParamExpectError(
                "standin.setManagedServerDefer",
                JSONObject().put("defer", true).put("code", "   "),
            )
            assertTrue(
                "expected setManagedServerDefer code error, got: $deferErr",
                "standin.setManagedServerDefer code must be a non-empty string" in deferErr,
            )

            val modeErr = callWithParamExpectError(
                "standin.setCurrentRequestsMode",
                JSONObject().put("mode", "normal").put("sessionId", "   "),
            )
            assertTrue(
                "expected setCurrentRequestsMode sessionId error, got: $modeErr",
                "standin.setCurrentRequestsMode sessionId must be a non-empty string" in modeErr,
            )

            val statsErr = callWithParamExpectError(
                "standin.getCurrentRequestsStats",
                JSONObject().put("sessionId", "   "),
            )
            assertTrue(
                "expected getCurrentRequestsStats sessionId error, got: $statsErr",
                "standin.getCurrentRequestsStats sessionId must be a non-empty string" in statsErr,
            )

            // 2. standin.resetMcpSessions resets MCP session state and clears cancelledMcpProblemRequestIds
            // (note: cancelledMcpProblemRequestIds is write-only in tools/fake-orca-host.ts).
            standinCall(client, "standin.resetMcpSessions")
            val cancelRes = standinCall(
                client,
                "mcpServers.cancelProblems",
                JSONObject().put("requestId", "req-r113"),
            )
            assertTrue(cancelRes.getBoolean("cancelled"))
            val restarted = standinCall(client, "mcpServers.sessions.restart", JSONObject())
            assertEquals(1, restarted.getInt("restarted"))
            val staleBeforeReset = standinCall(client, "mcpServers.sessions.stale", JSONObject())
            assertEquals(0, staleBeforeReset.getInt("count"))
            assertEquals(0, staleBeforeReset.getInt("restartable"))
            standinCall(client, "standin.resetMcpSessions")
            val staleAfterReset = standinCall(client, "mcpServers.sessions.stale", JSONObject())
            assertEquals(1, staleAfterReset.getInt("count"))
            assertEquals(1, staleAfterReset.getInt("restartable"))

            // 3. standin.resetRound99 clears sentAgainRunIds (observable via duplicate rejection) and accepts
            // writes for botOfferAnswersLog / stagedTargetSelectionBySession / liveTextViewers (write-only in fake host).
            standinCall(client, "standin.resetRound99")
            val sendAgainParams = JSONObject()
                .put("botId", "busy-bot")
                .put("sessionId", "quiet-chat")
                .put("runId", "run-not-started-1")
            assertEquals(
                "quiet-chat",
                standinCall(client, "bots.sendRunAgain", sendAgainParams).getString("sessionId"),
            )
            val dupErr = callWithParamExpectError("bots.sendRunAgain", sendAgainParams)
            assertTrue(
                "expected duplicate sendRunAgain error before resetRound99, got: $dupErr",
                "This run was already sent again." in dupErr,
            )

            val offerRes = standinCall(
                client,
                "bots.offer.answer",
                JSONObject()
                    .put("botId", "busy-bot")
                    .put("sessionId", "quiet-chat")
                    .put("text", "Accept"),
            )
            assertTrue(offerRes.getBoolean("sent"))

            val directory = directory()
            try {
                val busy = directory.bot("Busy bot").bot
                val liveChat = chat(busy) { open("quiet-chat") }
                try {
                    awaitState(description = "r113 quiet-chat loaded") {
                        onMain { liveChat.loaded && liveChat.sessionId != null }
                    }
                    val targetOutcomes = LinkedBlockingQueue<String>()
                    onMain {
                        liveChat.setTargetSelection(
                            "codex",
                            onError = { targetOutcomes.add("err:$it") },
                        ) { res -> targetOutcomes.add("ok:${res.ok}:${res.stagedAgent}") }
                    }
                    assertEquals("ok:true:codex", targetOutcomes.poll(10, TimeUnit.SECONDS))
                } finally {
                    onMain { liveChat.close() }
                }
            } finally {
                onMain { directory.stop() }
            }
            events.clear()

            val liveTextRes = standinCall(
                client,
                "agentSession.liveTextShown",
                JSONObject()
                    .put("sessionId", "quiet-chat")
                    .put("viewerId", "viewer-round-113-0001")
                    .put("shown", true)
                    .put("seq", 1),
            )
            assertTrue(liveTextRes.getBoolean("ok"))

            standinCall(client, "standin.resetRound99")
            assertEquals(
                "quiet-chat",
                standinCall(client, "bots.sendRunAgain", sendAgainParams).getString("sessionId"),
            )
        } finally {
            runCatching { standinCall(client, "standin.resetManagedServer") }
            runCatching { standinCall(client, "standin.resetCurrentRequests") }
            runCatching { standinCall(client, "standin.resetMcpSessions") }
            runCatching { standinCall(client, "standin.resetRound99") }
        }
    }

    @Test
    fun round114E2eeOutboundAndAuthSafetyTest() {
        fun sealFromHost(session: E2eeSession, counter: Long, payload: JSONObject): String {
            val keys = E2eeSession::class.java.getDeclaredField("keys").apply { isAccessible = true }.get(session) as SessionKeys
            val iv = ByteBuffer.allocate(12)
                .put(keys.sessionId[0])
                .put(keys.sessionId[1])
                .put(2.toByte())
                .put(((E2eeSession.FROM_HOST shl 1) or E2eeSession.TEXT).toByte())
                .putLong(counter)
                .array()
            val aad = ByteBuffer.allocate(42)
                .put(keys.sessionId)
                .put(E2eeSession.FROM_HOST.toByte())
                .put(E2eeSession.TEXT.toByte())
                .putLong(counter)
                .array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.fromHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, iv))
                updateAAD(aad)
            }
            val sealed = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
            val tagAt = sealed.size - E2eeSession.TAG_BYTES
            val wire = ByteArray(iv.size + sealed.size)
            System.arraycopy(iv, 0, wire, 0, iv.size)
            System.arraycopy(sealed, tagAt, wire, iv.size, E2eeSession.TAG_BYTES)
            System.arraycopy(sealed, 0, wire, iv.size + E2eeSession.TAG_BYTES, tagAt)
            return E2eeSession.b64(wire)
        }

        fun openFromClient(keys: SessionKeys, counter: Long, sealedB64: String): JSONObject {
            val wire = Base64.getDecoder().decode(sealedB64)
            val iv = wire.copyOfRange(0, E2eeSession.IV_BYTES)
            val tag = wire.copyOfRange(E2eeSession.IV_BYTES, E2eeSession.IV_BYTES + E2eeSession.TAG_BYTES)
            val body = wire.copyOfRange(E2eeSession.IV_BYTES + E2eeSession.TAG_BYTES, wire.size)
            val javaOrder = ByteArray(body.size + tag.size)
            System.arraycopy(body, 0, javaOrder, 0, body.size)
            System.arraycopy(tag, 0, javaOrder, body.size, tag.size)
            val aad = ByteBuffer.allocate(42)
                .put(keys.sessionId)
                .put(E2eeSession.FROM_CLIENT.toByte())
                .put(E2eeSession.TEXT.toByte())
                .putLong(counter)
                .array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.toHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, iv))
                updateAAD(aad)
            }
            return JSONObject(String(cipher.doFinal(javaOrder), Charsets.UTF_8))
        }

        val sessionField = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }
        val keysField = E2eeSession::class.java.getDeclaredField("keys").apply { isAccessible = true }
        val sentField = E2eeSession::class.java.getDeclaredField("sent").apply { isAccessible = true }
        val socketField = OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }
        val stageField = OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }
        val closedField = OrcaClient::class.java.getDeclaredField("closed").apply { isAccessible = true }
        val repliesField = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }
        val receiveMethod = OrcaClient::class.java.getDeclaredMethod(
            "receive",
            WebSocket::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
        val authStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "AUTH" }
        val listenerClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Listener" }
        val listenerCtor = listenerClass.getDeclaredConstructor(OrcaClient::class.java).apply { isAccessible = true }

        class ControlledSocketClient(
            val client: OrcaClient,
            val session: E2eeSession,
            val keys: SessionKeys,
            val socket: WebSocket,
            val replies: Map<*, *>,
            val sentFrames: MutableList<String>,
            val failures: MutableList<String>,
            var queueSizeBytes: Long = 0L,
            var sendResult: Boolean = true,
            var closeCalls: Int = 0,
            var cancelCalls: Int = 0,
        )

        fun controlledClient(initialStage: Any): ControlledSocketClient {
            val hostKey = ClientKey.generate()
            val failures = ArrayList<String>()
            val sentFrames = ArrayList<String>()
            val client = OrcaClient(
                PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey),
                post = { it() },
                onFailure = { failures += it },
            )
            val session = sessionField.get(client) as E2eeSession
            val hello = JSONObject(session.hello())
            val ready = JSONObject()
                .put("type", "e2ee_ready")
                .put("v", 2)
                .put("desktopPublicKeyB64", E2eeSession.b64(hostKey.publicKey))
                .put("clientNonceB64", hello.getString("clientNonceB64"))
                .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
                .put(
                    "selection",
                    JSONObject()
                        .put("framing", 2)
                        .put("payloadKinds", JSONArray(listOf("text", "binary")))
                        .put("cipher", E2eeSession.CIPHER),
                )
                .put(
                    "context",
                    JSONObject()
                        .put("protocol", "orca-mobile-e2ee")
                        .put("initiator", "mobile")
                        .put("responder", "desktop")
                        .put("transport", "direct"),
                )
            session.acceptReady(ready.toString())
            val keys = keysField.get(session) as SessionKeys
            val replies = repliesField.get(client) as Map<*, *>
            lateinit var holder: ControlledSocketClient
            val ws = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "send" -> {
                        val frame = checkNotNull(args?.firstOrNull() as? String)
                        sentFrames += frame
                        holder.sendResult
                    }
                    "queueSize" -> holder.queueSizeBytes
                    "close" -> {
                        holder.closeCalls++
                        true
                    }
                    "cancel" -> {
                        holder.cancelCalls++
                        null
                    }
                    else -> null
                }
            } as WebSocket
            holder = ControlledSocketClient(client, session, keys, ws, replies, sentFrames, failures)
            socketField.set(client, ws)
            stageField.set(client, initialStage)
            return holder
        }

        // 1. Backpressure and oversized frame rejections preserve E2eeSession.sent and do not call ws.send.
        val outbound = controlledClient(readyStage)
        try {
            val samplePlaintext = JSONObject()
                .put("id", "watch-0")
                .put("method", "status.get")
                .put("params", JSONObject())
                .toString()
            val exactEstimated = OrcaClient.estimateSealedFrameLength(samplePlaintext)

            outbound.queueSizeBytes = OrcaClient.MAX_OUTBOUND_QUEUE_BYTES - (exactEstimated - 1L)
            var busyErr: RpcError? = null
            var busyRes: JSONObject? = null
            outbound.client.callDetailedWithParam(
                method = "status.get",
                params = JSONObject(),
                onError = { busyErr = it },
            ) { busyRes = it }
            assertEquals("Connection is busy. Try again.", busyErr?.message)
            assertNull(busyRes)
            assertEquals(0L, sentField.getLong(outbound.session))
            assertTrue(outbound.sentFrames.isEmpty())
            assertTrue(outbound.replies.isEmpty())

            // Oversized ASCII plaintext (> MAX_PLAINTEXT_FRAME_BYTES = 786_304).
            outbound.queueSizeBytes = 0L
            var asciiErr: RpcError? = null
            var asciiRes: JSONObject? = null
            outbound.client.callDetailedWithParam(
                method = "status.get",
                params = JSONObject().put("blob", "a".repeat(786_305)),
                onError = { asciiErr = it },
            ) { asciiRes = it }
            assertEquals("Request is too large for Orca", asciiErr?.message)
            assertNull(asciiRes)
            assertEquals(0L, sentField.getLong(outbound.session))
            assertTrue(outbound.sentFrames.isEmpty())
            assertTrue(outbound.replies.isEmpty())

            // Oversized multi-byte UTF-8 plaintext (length < 786_304, UTF-8 byte count > 786_304).
            var utf8Err: RpcError? = null
            var utf8Res: JSONObject? = null
            outbound.client.callDetailedWithParam(
                method = "status.get",
                params = JSONObject().put("blob", "\u00e9".repeat(400_000)),
                onError = { utf8Err = it },
            ) { utf8Res = it }
            assertEquals("Request is too large for Orca", utf8Err?.message)
            assertNull(utf8Res)
            assertEquals(0L, sentField.getLong(outbound.session))
            assertTrue(outbound.sentFrames.isEmpty())
            assertTrue(outbound.replies.isEmpty())

            // Subsequent normal call right at MAX_OUTBOUND_QUEUE_BYTES succeeds using counter 0.
            outbound.queueSizeBytes = OrcaClient.MAX_OUTBOUND_QUEUE_BYTES - exactEstimated.toLong()
            var okErr: RpcError? = null
            var okRes: JSONObject? = null
            val normalId = outbound.client.callDetailedWithParam(
                method = "status.get",
                params = JSONObject(),
                onError = { okErr = it },
            ) { okRes = it }
            assertNull(okErr)
            assertEquals(1, outbound.sentFrames.size)
            assertEquals(1L, sentField.getLong(outbound.session))
            val sentJson = openFromClient(outbound.keys, 0L, outbound.sentFrames.single())
            assertEquals(normalId, sentJson.getString("id"))
            assertEquals("status.get", sentJson.getString("method"))
            receiveMethod.invoke(
                outbound.client,
                outbound.socket,
                sealFromHost(
                    outbound.session,
                    0L,
                    JSONObject()
                        .put("id", normalId)
                        .put("ok", true)
                        .put("result", JSONObject().put("capabilities", JSONArray())),
                ),
            )
            assertNotNull(okRes)
            assertTrue(outbound.replies.isEmpty())
            assertTrue(outbound.failures.isEmpty())
        } finally {
            outbound.client.close()
        }

        // 2. ws.send(sealed) returning false removes replies[id], calls onError, and closes/fails the socket.
        val failedSend = controlledClient(readyStage)
        try {
            failedSend.sendResult = false
            var sendErr: RpcError? = null
            var sendRes: JSONObject? = null
            val failedId = failedSend.client.callDetailedWithParam(
                method = "status.get",
                params = JSONObject(),
                onError = { sendErr = it },
            ) { sendRes = it }
            assertEquals(1, failedSend.sentFrames.size)
            assertEquals(1L, sentField.getLong(failedSend.session))
            assertFalse(failedSend.replies.keys.any { it == failedId })
            assertTrue(failedSend.replies.isEmpty())
            assertEquals("Lost the connection to Orca", sendErr?.message)
            assertNull(sendRes)
            assertEquals(listOf("Lost the connection to Orca"), failedSend.failures)
            assertTrue(closedField.getBoolean(failedSend.client))
            assertNull(socketField.get(failedSend.client))
            assertEquals(1, failedSend.closeCalls)
            assertEquals(0, failedSend.cancelCalls)
        } finally {
            failedSend.client.close()
        }

        // 3. Stage.AUTH e2ee_error registry_unavailable yields AUTH_REGISTRY_UNAVAILABLE (retryable), not AUTH_REJECTED.
        val authUnavailable = controlledClient(authStage)
        try {
            val listener = listenerCtor.newInstance(authUnavailable.client) as WebSocketListener
            val errorFrame = sealFromHost(
                authUnavailable.session,
                0L,
                JSONObject()
                    .put("type", "e2ee_error")
                    .put("error", JSONObject().put("code", "registry_unavailable")),
            )
            listener.onMessage(authUnavailable.socket, errorFrame)
            assertEquals(listOf(OrcaClient.AUTH_REGISTRY_UNAVAILABLE), authUnavailable.failures)
            val why = authUnavailable.failures.single()
            assertEquals("Orca is temporarily unavailable. Try again.", why)
            assertFalse(why == OrcaClient.AUTH_REJECTED)
            assertTrue(shouldRetryHomeOrScan(why))
            assertTrue(closedField.getBoolean(authUnavailable.client))
            assertNull(socketField.get(authUnavailable.client))
            assertEquals(0, authUnavailable.closeCalls)
            assertEquals(1, authUnavailable.cancelCalls)
        } finally {
            authUnavailable.client.close()
        }

        // Contrast: other Stage.AUTH e2ee_error codes still yield non-retryable AUTH_REJECTED.
        val authRejected = controlledClient(authStage)
        try {
            val listener = listenerCtor.newInstance(authRejected.client) as WebSocketListener
            val errorFrame = sealFromHost(
                authRejected.session,
                0L,
                JSONObject()
                    .put("type", "e2ee_error")
                    .put("error", JSONObject().put("code", "invalid_token")),
            )
            listener.onMessage(authRejected.socket, errorFrame)
            assertEquals(listOf(OrcaClient.AUTH_REJECTED), authRejected.failures)
            assertFalse(shouldRetryHomeOrScan(authRejected.failures.single()))
            assertTrue(closedField.getBoolean(authRejected.client))
            assertNull(socketField.get(authRejected.client))
        } finally {
            authRejected.client.close()
        }
    }

    @Test
    fun round114FakeHostStaleHashInteropTest() {
        val client = connect()
        assertEquals("connected", next())

        val reqId = "watch-${url64(ByteArray(16) { 0x42.toByte() })}"
        val newHash = RelayPass.hashOf(url64(ByteArray(32) { 0x11.toByte() }))
        val mismatchedHash = RelayPass.hashOf(url64(ByteArray(32) { 0x22.toByte() }))
        val params = JSONObject()
            .put("reqId", reqId)
            .put("newResumeTokenHash", newHash)
            .put("expectedCurrentHash", mismatchedHash)

        // tools/fake-orca-host.ts checks expectedCurrentHash before mutating pass or installs (and has no standin.resetRelay).
        try {
            val beforeEndpoints = standinCall(
                client,
                "pairing.getEndpoints",
                JSONObject().put("installReqId", reqId),
            )
            assertEquals("not-found", beforeEndpoints.getJSONObject("installStatus").getString("state"))

            val outcomes = LinkedBlockingQueue<String>()
            onMain {
                client.call(
                    "pairing.provisionRelay",
                    params,
                    onError = { outcomes.add("err:$it") },
                ) { outcomes.add("ok:$it") }
            }
            val outcome = outcomes.poll(10, TimeUnit.SECONDS) ?: error("pairing.provisionRelay timed out")
            assertTrue("expected pairing.provisionRelay to fail, got $outcome", outcome.startsWith("err:"))
            val errorMessage = outcome.removePrefix("err:")
            assertEquals("Current hash mismatch", errorMessage)
            assertTrue(
                "expected isStaleRelayHashError to match '$errorMessage'",
                isStaleRelayHashError(errorMessage),
            )

            val afterEndpoints = standinCall(
                client,
                "pairing.getEndpoints",
                JSONObject().put("installReqId", reqId),
            )
            assertEquals("not-found", afterEndpoints.getJSONObject("installStatus").getString("state"))
        } finally {
            client.close()
        }
    }

    @Test
    fun round115BotChatSendAndContextHardeningTest() {
        val chatStateField = BotChat::class.java.getDeclaredField("state").apply { isAccessible = true }
        val chatSessionIdField = BotChat::class.java.getDeclaredField("sessionId").apply { isAccessible = true }
        val chatSessionGenField = BotChat::class.java.getDeclaredField("sessionGeneration").apply { isAccessible = true }
        val chatActiveSendOpField = BotChat::class.java.getDeclaredField("activeSendOp").apply { isAccessible = true }
        val chatMessageIdField = BotChat::class.java.getDeclaredField("messageId").apply { isAccessible = true }
        val chatOnlyLookingField = BotChat::class.java.getDeclaredField("onlyLooking").apply { isAccessible = true }
        val chatProblemField = BotChat::class.java.getDeclaredField("problem").apply { isAccessible = true }
        val chatStateFenceField = ChatState::class.java.getDeclaredField("fence").apply { isAccessible = true }
        val readOptionsMethod = BotChat::class.java.getDeclaredMethod("readOptions", String::class.java)
            .apply { isAccessible = true }

        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val host = Host(null, "", setOf(BotChat.SEND_RECORDED, BotChat.QUEUED_MESSAGES))
            val bot = Bot(host = host, id = "b-r115", name = "Watch Bot", paused = false, asksBeforeActing = false)

            // 1. dispatchSend onNotRecorded must not tear down state when a newer send started (activeSendOp != operation).
            var chat1Changes = 0
            val chat1 = BotChat(client, bot, onChange = { chat1Changes++ })
            chatSessionIdField.set(chat1, "s-r115-send")
            val state1 = checkNotNull(chatStateField.get(chat1) as? ChatState)
            chatStateFenceField.set(state1, 1)

            val op1 = checkNotNull(chat1.sendTracked("first"))
            assertEquals(1, sent.size)
            assertEquals("agentSession.send", sent.last().getString("method"))
            assertEquals(op1, sent.last().getJSONObject("params").getJSONObject("envelope").getString("clientOperationId"))
            val op1Reply = checkNotNull(replies.remove(sent.last().getString("id")))
            mock.invokeError(op1Reply, "Request timed out")

            assertEquals(2, sent.size)
            assertEquals("agentSession.sendRecorded", sent.last().getString("method"))
            assertEquals(op1, sent.last().getJSONObject("params").getString("clientMessageId"))
            val rec1Reply = checkNotNull(replies.remove(sent.last().getString("id")))

            // Simulate the stream settling the prior turn before sendRecorded returned so sendTracked enters dispatchSend.
            chatMessageIdField.set(chat1, null)
            val op2 = checkNotNull(chat1.sendTracked("second"))
            assertTrue(op2 != op1)
            assertEquals(op2, chatActiveSendOpField.get(chat1))
            assertEquals(op2, chat1.messageId)
            assertNull(chat1.problem)
            val op2Reply = checkNotNull(replies.remove(sent.last().getString("id")))

            val genBeforeRec1 = chatSessionGenField.getInt(chat1)
            val changesBeforeRec1 = chat1Changes
            mock.invokeResult(rec1Reply, JSONObject().put("recorded", false))
            assertEquals(op2, chatActiveSendOpField.get(chat1))
            assertEquals(op2, chat1.messageId)
            assertNull(chat1.problem)
            assertEquals("s-r115-send", chat1.sessionId)
            assertFalse(chatOnlyLookingField.getBoolean(chat1))
            assertEquals(genBeforeRec1, chatSessionGenField.getInt(chat1))
            assertEquals(changesBeforeRec1, chat1Changes)
            assertNull(chat1.unsent)

            mock.invokeError(op2Reply, "lost the connection")
            assertEquals("agentSession.sendRecorded", sent.last().getString("method"))
            assertEquals(op2, sent.last().getJSONObject("params").getString("clientMessageId"))
            val rec2Reply = checkNotNull(replies.remove(sent.last().getString("id")))

            chatMessageIdField.set(chat1, null)
            val op3 = checkNotNull(chat1.sendTracked("third"))
            assertTrue(op3 != op2)
            val changesBeforeRec2 = chat1Changes
            mock.invokeError(rec2Reply, "lost the connection")
            assertEquals(op3, chatActiveSendOpField.get(chat1))
            assertEquals(op3, chat1.messageId)
            assertNull(chat1.problem)
            assertEquals("s-r115-send", chat1.sessionId)
            assertEquals(changesBeforeRec2, chat1Changes)
            chat1.close()
            replies.clear()
            sent.clear()

            // 2. sendTracked still queues when active && canQueue even if a non-fatal problem != null is present.
            val chat2 = BotChat(client, bot, onChange = {})
            assertTrue(chat2.canQueue)
            chatSessionIdField.set(chat2, "s-r115-queue")
            val state2 = checkNotNull(chatStateField.get(chat2) as? ChatState)
            chatStateFenceField.set(state2, 2)
            state2.apply(
                JSONObject()
                    .put("type", "snapshot")
                    .put(
                        "page",
                        JSONObject().put(
                            "items",
                            JSONArray().put(
                                JSONObject()
                                    .put("itemId", "turn-1")
                                    .put("sequence", 1)
                                    .put(
                                        "body",
                                        JSONObject()
                                            .put("kind", "turn")
                                            .put("state", "running")
                                            .put("turnId", "t-1"),
                                    ),
                            ),
                        ),
                    ),
            )
            assertTrue(state2.working)
            chatProblemField.set(chat2, "Previous queue warning")

            val queuedOp = checkNotNull(chat2.sendTracked("follow up while working"))
            assertNull(chat2.unsent)
            assertEquals(1, sent.size)
            assertEquals("agentSession.send", sent.single().getString("method"))
            val queueParams = sent.single().getJSONObject("params")
            assertEquals("queue-if-active", queueParams.getString("delivery"))
            assertEquals(queuedOp, queueParams.getJSONObject("envelope").getString("clientOperationId"))
            assertEquals(queuedOp, chat2.lastQueuedOpId)
            assertEquals("Previous queue warning", chat2.problem)
            val queueReply = checkNotNull(replies.remove(sent.single().getString("id")))
            mock.invokeResult(
                queueReply,
                JSONObject()
                    .put("ok", true)
                    .put("value", JSONObject().put("queued", JSONObject().put("id", "q-1"))),
            )
            assertTrue(chat2.wasQueued(queuedOp))
            chat2.close()
            replies.clear()
            sent.clear()

            // 3. loadItemDetail truncates at MAX_ITEM_DETAIL_CHARS without leaving a dangling high surrogate.
            val chat3 = BotChat(client, bot, onChange = {})
            chatSessionIdField.set(chat3, "s-r115-detail")
            val suffix = "\n… (more in Orca)"
            val straddlingText = "a".repeat(11_999) + "\uD83D\uDE00"
            assertEquals(12_001, straddlingText.length)
            assertTrue(Character.isHighSurrogate(straddlingText[11_999]))

            var detailErr: String? = null
            var detailText: String? = null
            chat3.loadItemDetail("item-surrogate", onError = { detailErr = it }, onText = { detailText = it })
            assertEquals("agentSession.item", sent.last().getString("method"))
            val detailReply1 = checkNotNull(replies.remove(sent.last().getString("id")))
            mock.invokeResult(
                detailReply1,
                JSONObject().put(
                    "item",
                    JSONObject().put(
                        "body",
                        JSONObject()
                            .put("kind", "message")
                            .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", straddlingText))),
                    ),
                ),
            )
            assertNull(detailErr)
            val got1 = checkNotNull(detailText)
            assertTrue(got1.endsWith(suffix))
            val prefix1 = got1.removeSuffix(suffix)
            assertEquals(11_999, prefix1.length)
            assertEquals("a".repeat(11_999), prefix1)
            assertFalse(Character.isHighSurrogate(prefix1.last()))

            val plainLongText = "b".repeat(12_000) + "z"
            detailText = null
            chat3.loadItemDetail("item-plain", onError = { detailErr = it }, onText = { detailText = it })
            val detailReply2 = checkNotNull(replies.remove(sent.last().getString("id")))
            mock.invokeResult(
                detailReply2,
                JSONObject().put(
                    "item",
                    JSONObject().put(
                        "body",
                        JSONObject()
                            .put("kind", "message")
                            .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", plainLongText))),
                    ),
                ),
            )
            assertNull(detailErr)
            val got2 = checkNotNull(detailText)
            assertTrue(got2.endsWith(suffix))
            assertEquals("b".repeat(12_000), got2.removeSuffix(suffix))
            chat3.close()
            replies.clear()
            sent.clear()

            // 4. BotChat options handler reads contextUsage.current.used (report, percentage, estimate) and ignores flat percentage.
            val chat4 = BotChat(client, bot, onChange = {})
            chatSessionIdField.set(chat4, "s-r115-options")
            fun applyOptions(contextUsage: JSONObject) {
                readOptionsMethod.invoke(chat4, "s-r115-options")
                val req = sent.last()
                assertEquals("agentSession.options", req.getString("method"))
                val reply = checkNotNull(replies.remove(req.getString("id")))
                mock.invokeResult(
                    reply,
                    JSONObject()
                        .put("models", JSONArray())
                        .put("accountUsage", false)
                        .put("contextUsage", contextUsage),
                )
                assertTrue(chat4.optionsLoaded)
            }

            applyOptions(
                JSONObject().put(
                    "current",
                    JSONObject().put("used", JSONObject().put("kind", "report").put("percentage", 37.6)),
                ),
            )
            assertEquals(38, chat4.contextPercent)

            applyOptions(
                JSONObject().put(
                    "current",
                    JSONObject().put("used", JSONObject().put("kind", "percentage").put("percentage", 64)),
                ),
            )
            assertEquals(64, chat4.contextPercent)

            applyOptions(
                JSONObject().put(
                    "current",
                    JSONObject()
                        .put("window", JSONObject().put("tokens", 200_000))
                        .put(
                            "used",
                            JSONObject()
                                .put("kind", "estimate")
                                .put(
                                    "usage",
                                    JSONObject()
                                        .put("inputTokens", 40_000)
                                        .put("cacheCreationInputTokens", 10_000)
                                        .put("cacheReadInputTokens", 50_000),
                                ),
                        ),
                ),
            )
            assertEquals(50, chat4.contextPercent)

            applyOptions(JSONObject().put("current", JSONObject().put("percentage", 88)))
            assertNull(chat4.contextPercent)
            chat4.close()
        } finally {
            client.close()
        }
    }

    @Test
    fun round115BotDirectoryDeltaAndReadChatsHardeningTest() {
        val hostsField = BotDirectory::class.java.getDeclaredField("hosts").apply { isAccessible = true }
        val statesField = BotDirectory::class.java.getDeclaredField("states").apply { isAccessible = true }
        val freshField = BotDirectory::class.java.getDeclaredField("fresh").apply { isAccessible = true }
        val readCoders = BotDirectory::class.java.getDeclaredMethod(
            "readCoders",
            Host::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Long::class.javaObjectType,
            Function0::class.java,
        ).apply { isAccessible = true }
        val readChats = BotDirectory::class.java.getDeclaredMethod("readChats", Bot::class.java)
            .apply { isAccessible = true }

        val mock = mockReadyClientWithSent()
        val client = mock.client
        val replies = mock.replies
        val sent = mock.sentRequests
        try {
            val host = Host("h-r115", "Mac Mini", emptySet())
            val removedBot = Bot(host = host, id = "bot-removed", name = "Gone Bot", paused = false, asksBeforeActing = false)
            val keptBot = Bot(host = host, id = "bot-kept", name = "Kept Bot", paused = false, asksBeforeActing = false)
            val coderLists = HashMap<String?, CoderList>()
            var dirChanges = 0
            val dir = BotDirectory(
                client,
                known = listOf(BotState(removedBot), BotState(keptBot)),
                coderLists = coderLists,
                onChange = { dirChanges++ },
            )
            val hostsObj = checkNotNull(hostsField.get(dir))
            hostsObj.javaClass.getMethod("put", Any::class.java, Any::class.java).invoke(hostsObj, host.id, host)

            // 1. readCoders falls back to a full read (allowDelta = false) on corrupt/out-of-range/non-integer rowsFromBase entries.
            var initDone = 0
            val initOnDone: () -> Unit = { initDone++ }
            readCoders.invoke(dir, host, true, false, null, initOnDone)
            val initReq = sent.last()
            assertEquals("worktree.ps", initReq.getString("method"))
            val initReply = checkNotNull(replies.remove(initReq.getString("id")))
            val baseRow = JSONObject()
                .put("worktreeId", "repo-base::wt-base")
                .put("repo", "dartfish")
                .put("displayName", "Base")
            mock.invokeResult(
                initReply,
                JSONObject()
                    .put("snapshotId", "snap-0")
                    .put("worktrees", JSONArray().put(baseRow)),
            )
            assertEquals(1, initDone)
            assertEquals("snap-0", coderLists[host.id]?.snapshot)
            assertEquals(listOf("repo-base::wt-base"), dir.projects?.map { it.id })

            val validRow = JSONObject()
                .put("worktreeId", "repo-valid::wt-valid")
                .put("repo", "dartfish")
                .put("displayName", "Valid")
            val badEntries = listOf<Any>(5, -1, 0.5, "0", JSONObject.NULL)
            badEntries.forEachIndexed { idx, badEntry ->
                val expectedBase = checkNotNull(coderLists[host.id]?.snapshot)
                var doneCount = 0
                val onDone: () -> Unit = { doneCount++ }
                val sentBefore = sent.size
                readCoders.invoke(dir, host, true, false, null, onDone)
                assertEquals(sentBefore + 1, sent.size)
                val deltaReq = sent.last()
                assertEquals("worktree.ps", deltaReq.getString("method"))
                val deltaParams = deltaReq.getJSONObject("params")
                assertTrue(deltaParams.optBoolean("acceptRowDelta"))
                assertEquals(expectedBase, deltaParams.getString("afterSnapshotId"))
                val deltaReply = checkNotNull(replies.remove(deltaReq.getString("id")))

                mock.invokeResult(
                    deltaReply,
                    JSONObject()
                        .put("snapshotId", "snap-bad-$idx")
                        .put("baseSnapshotId", expectedBase)
                        .put("rowsFromBase", JSONArray().put(validRow).put(badEntry)),
                )
                assertEquals("bad entry $badEntry must trigger full fallback before completing", 0, doneCount)
                assertEquals(sentBefore + 2, sent.size)
                val fullReq = sent.last()
                assertEquals("worktree.ps", fullReq.getString("method"))
                val fullParams = fullReq.getJSONObject("params")
                assertFalse(fullParams.has("acceptRowDelta"))
                assertTrue(fullParams.isNull("afterSnapshotId"))

                val expectedFullId = "repo-full::wt-$idx"
                val expectedFullSnap = "snap-full-$idx"
                val fullRow = JSONObject()
                    .put("worktreeId", expectedFullId)
                    .put("repo", "dartfish")
                    .put("displayName", "Full $idx")
                val fullReply = checkNotNull(replies.remove(fullReq.getString("id")))
                mock.invokeResult(
                    fullReply,
                    JSONObject()
                        .put("snapshotId", expectedFullSnap)
                        .put("worktrees", JSONArray().put(fullRow)),
                )
                assertEquals(1, doneCount)
                assertEquals(expectedFullSnap, coderLists[host.id]?.snapshot)
                assertEquals(listOf(expectedFullId), dir.projects?.map { it.id })
            }

            // 2. readChats must not mark fresh when the bot is removed from states before the reply lands.
            val freshSet = checkNotNull(freshField.get(dir) as? Set<*>)
            val statesObj = checkNotNull(statesField.get(dir))

            readChats.invoke(dir, removedBot)
            val removedReq = sent.last()
            assertEquals("bots.chatTree", removedReq.getString("method"))
            val removedReply = checkNotNull(replies.remove(removedReq.getString("id")))
            statesObj.javaClass.getMethod("remove", Any::class.java).invoke(statesObj, removedBot.key)

            val changesBeforeRemoved = dirChanges
            mock.invokeResult(
                removedReply,
                JSONObject().put(
                    "chats",
                    JSONArray().put(
                        JSONObject()
                            .put("liveSessionId", "s-gone")
                            .put("title", "Home")
                            .put("origin", "home")
                            .put("lastActiveAt", 100L),
                    ),
                ),
            )
            assertFalse("${removedBot.key}/chat/" in freshSet)
            assertFalse(dir.covers("${removedBot.key}/chat/"))
            assertFalse(dir.covers("${removedBot.key}/chat/s-gone"))
            assertTrue(dir.bots.none { it.bot.key == removedBot.key })
            // finished(round) fires onChange once; readChats returned early before fresh += or update(bot).
            assertEquals(changesBeforeRemoved + 1, dirChanges)

            // Control: when the bot remains in states, readChats records fresh and updates chats.
            readChats.invoke(dir, keptBot)
            val keptReq = sent.last()
            assertEquals("bots.chatTree", keptReq.getString("method"))
            val keptReply = checkNotNull(replies.remove(keptReq.getString("id")))
            val changesBeforeKept = dirChanges
            mock.invokeResult(
                keptReply,
                JSONObject().put(
                    "chats",
                    JSONArray().put(
                        JSONObject()
                            .put("liveSessionId", "s-kept")
                            .put("title", "Home")
                            .put("origin", "home")
                            .put("lastActiveAt", 200L),
                    ),
                ),
            )
            assertTrue("${keptBot.key}/chat/" in freshSet)
            assertTrue(dir.covers("${keptBot.key}/chat/s-kept"))
            assertEquals(listOf("s-kept"), dir.bots.single { it.bot.key == keptBot.key }.chats.map { it.sessionId })
            // update(bot) only mutates states; finished(round) fires onChange once.
            assertEquals(changesBeforeKept + 1, dirChanges)
        } finally {
            client.close()
        }
    }
}
