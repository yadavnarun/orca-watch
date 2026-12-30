package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemAndChatModelsTest {
    @Test
    fun questionLineStripsMarkdownAndMatchesItalicDelimiters() {
        assertEquals("Which columns in users?", ItemQuestion.questionLine("## Which **columns** in `users`?"))
        assertEquals("Quoted line", ItemQuestion.questionLine("> Quoted line"))
        assertEquals("Bullet item", ItemQuestion.questionLine("- Bullet item"))
        assertEquals("Star bullet", ItemQuestion.questionLine("* Star bullet"))
        assertEquals("Plus bullet", ItemQuestion.questionLine("+ Plus bullet"))
        assertEquals("Numbered item", ItemQuestion.questionLine("2. Numbered item"))
        assertEquals("See Docs now", ItemQuestion.questionLine("See [Docs](https://example.com) now"))
        assertEquals("Logo here", ItemQuestion.questionLine("![Logo](https://example.com/logo.png) here"))
        assertEquals("bold and strong", ItemQuestion.questionLine("**bold** and __strong__"))
        assertEquals("my_var", ItemQuestion.questionLine("*my_var*"))
        assertEquals("*foo_ bar", ItemQuestion.questionLine("*foo_ bar"))
        assertEquals("foo_bar_baz", ItemQuestion.questionLine("foo_bar_baz"))
        assertEquals("Run check()", ItemQuestion.questionLine("\n  \n  Run `check()`  "))
        assertEquals("plain", ItemQuestion.questionLine("_plain_"))
        assertEquals("x", ItemQuestion.questionLine("*x*"))
    }

    @Test
    fun answerTextHandlesEmptySingleMultiSortedLineBreaksAndOutOfRange() {
        val multi = ItemQuestion(
            eventId = "e1",
            context = "Context",
            asks = listOf(
                Ask("## First **choice**", listOf(Ask.Option("A"), Ask.Option("B"))),
                Ask("Notes?", emptyList()),
            ),
            pictures = emptyList(),
            partlyAnswered = false,
        )
        assertNull(multi.answerText(emptyMap()))
        assertNull(multi.answerText(mapOf(0 to Answer(words = "   "))))
        assertNull(multi.answerText(mapOf(5 to Answer(words = "out of range"))))
        assertNull(multi.answerText(mapOf(-1 to Answer(words = "negative"))))

        val formatted = multi.answerText(
            linkedMapOf(
                1 to Answer(words = "line1\r\nline2\rline3\nline4"),
                5 to Answer(words = "ignored"),
                0 to Answer(picks = listOf(Ask.Option("A"), Ask.Option("B"))),
            ),
        )
        assertEquals("First choice → A, B\nNotes? → line1 line2 line3 line4", formatted)

        val single = multi.copy(asks = listOf(multi.asks.first()))
        assertNull(single.answerText(mapOf(1 to Answer(words = "wrong index"))))
        assertEquals("Pick", single.answerText(mapOf(0 to Answer(words = "Pick"))))

        val prose = multi.copy(asks = emptyList())
        assertEquals("Freeform", prose.answerText(mapOf(2 to Answer(words = "Freeform"))))
    }

    @Test
    fun itemQuestionOfEventParsesStructuredAndProseEvents() {
        val structured = JSONObject()
            .put("id", "ev-1")
            .put(
                "data",
                JSONObject()
                    .put("images", JSONArray().put(JSONObject().put("path", "/tmp/a.png").put("name", "a.png")))
                    .put(
                        "ask",
                        JSONObject()
                            .put("context", "Build passed")
                            .put(
                                "questions",
                                JSONArray().put(
                                    JSONObject()
                                        .put("prompt", "Deploy?")
                                        .put("multi", true)
                                        .put("recommended", 1)
                                        .put(
                                            "options",
                                            JSONArray()
                                                .put(JSONObject().put("label", "Now").put("detail", "Immediately"))
                                                .put(JSONObject().put("label", "Later")),
                                        ),
                                ),
                            ),
                    ),
            )
        val parsedStructured = ItemQuestion.ofEvent(structured, partlyAnswered = true)
        assertEquals("ev-1", parsedStructured.eventId)
        assertEquals("Build passed", parsedStructured.context)
        assertTrue(parsedStructured.partlyAnswered)
        assertEquals(1, parsedStructured.pictures.size)
        assertEquals("a.png", parsedStructured.pictures.single().name)
        val ask = parsedStructured.asks.single()
        assertEquals("Deploy?", ask.prompt)
        assertTrue(ask.multi)
        assertFalse(ask.options[0].recommended)
        assertEquals("Immediately", ask.options[0].detail)
        assertTrue(ask.options[1].recommended)

        val prose = JSONObject()
            .put("id", "ev-2")
            .put("data", JSONObject().put("text", "What vendor should I use?"))
        val parsedProse = ItemQuestion.ofEvent(prose, partlyAnswered = false)
        assertEquals("ev-2", parsedProse.eventId)
        assertEquals("What vendor should I use?", parsedProse.context)
        assertTrue(parsedProse.asks.isEmpty())
        assertTrue(parsedProse.pictures.isEmpty())
        assertFalse(parsedProse.partlyAnswered)
    }

    @Test
    fun itemParseTreatsEmptyImagesAsSimpleAndSkipsMissingReplyLabels() {
        val emptyImages = JSONObject()
            .put("uid", "i-1")
            .put("number", 7)
            .put("title", "Pick a day")
            .put("status", "needs_you")
            .put("snoozedUntil", 1000L)
            .put(
                "question",
                JSONObject()
                    .put("eventId", "e2")
                    .put("images", JSONArray())
                    .put("partiallyAnswered", false)
                    .put(
                        "decisions",
                        JSONArray().put(
                            JSONObject()
                                .put("question", "When?")
                                .put("multi", false)
                                .put(
                                    "replies",
                                    JSONArray()
                                        .put(JSONObject().put("label", "Today"))
                                        .put(JSONObject().put("detail", "No label"))
                                        .put(JSONObject().put("label", "Monday")),
                                ),
                        ),
                    ),
            )
        val simpleItem = Item.parse(emptyImages)
        assertTrue(simpleItem.simple)
        assertEquals(listOf("Today", "Monday"), simpleItem.choices)
        assertEquals("When?", simpleItem.gist)
        assertEquals("e2", simpleItem.askedIn)
        assertTrue(simpleItem.isOpen)
        assertTrue(simpleItem.needsYou(1000L))
        assertFalse(simpleItem.needsYou(999L))
        assertFalse(simpleItem.copy(status = "working").needsYou(2000L))

        val withImage = JSONObject(emptyImages.toString())
        withImage.getJSONObject("question").put(
            "images",
            JSONArray().put(JSONObject().put("path", "/tmp/pic.png").put("name", "pic.png")),
        )
        val visualItem = Item.parse(withImage)
        assertFalse(visualItem.simple)
        assertTrue(visualItem.choices.isEmpty())
    }

    @Test
    fun itemDetailParseHandlesNullWaitingIdAndMissingEventIds() {
        val result = JSONObject()
            .put(
                "item",
                JSONObject()
                    .put("uid", "i-2")
                    .put("number", 12)
                    .put("title", "Status check")
                    .put("status", "working")
                    .put("description", "Background context"),
            )
            .put(
                "events",
                JSONArray()
                    .put(JSONObject().put("kind", "made").put("data", JSONObject()))
                    .put(
                        JSONObject()
                            .put("kind", "commented")
                            .put("actor", JSONObject().put("kind", "bot"))
                            .put("data", JSONObject().put("text", "No id")),
                    )
                    .put(
                        JSONObject()
                            .put("id", "e-kept")
                            .put("kind", "commented")
                            .put("actor", JSONObject().put("kind", "owner"))
                            .put("data", JSONObject().put("text", "Kept")),
                    ),
            )
        val detail = ItemDetail.parse(result, "Watch")
        assertNull(detail.question)
        assertFalse(detail.questionInOrca)
        assertEquals(listOf("About"), detail.about.map { it.who })
        assertEquals(listOf(Line("You", "Kept")), detail.comments)
    }

    @Test
    fun itemDetailParseFlagsMissingQuestionInOrcaAndCapsCommentsAtFive() {
        val events = JSONArray()
        for (i in 1..7) {
            events.put(
                JSONObject()
                    .put("id", "c-$i")
                    .put("kind", "commented")
                    .put("actor", JSONObject().put("kind", "bot"))
                    .put("data", JSONObject().put("text", "Comment $i")),
            )
        }
        val missingQuestion = JSONObject()
            .put(
                "item",
                JSONObject()
                    .put("uid", "i-3")
                    .put("number", 14)
                    .put("title", "Old wait")
                    .put("status", "needs_you")
                    .put("waitingAsk", "e-missing"),
            )
            .put("events", events)
        val detail = ItemDetail.parse(missingQuestion, "Busy bot")
        assertNull(detail.question)
        assertTrue(detail.questionInOrca)
        assertEquals(
            listOf("Comment 3", "Comment 4", "Comment 5", "Comment 6", "Comment 7"),
            detail.comments.map { it.text },
        )
    }

    @Test
    fun chatParseUsesLiveSessionIdAndExcludesIdleWorkers() {
        val withLive = Chat.parse(
            JSONObject()
                .put("chatId", "fallback-chat")
                .put("liveSessionId", "live-session-1")
                .put("title", "Main")
                .put("origin", "home")
                .put("live", "replying")
                .put("closed", false)
                .put("lastActiveAt", 42L)
                .put(
                    "running",
                    JSONArray()
                        .put(JSONObject().put("state", "running").put("title", "Active").put("idle", false))
                        .put(JSONObject().put("state", "running").put("title", "Idle worker").put("idle", true))
                        .put(JSONObject().put("state", "asking-bot").put("title", "Asking"))
                        .put(JSONObject().put("state", "needs-you").put("title", "Approve rm")),
                ),
        )
        assertEquals("live-session-1", withLive.sessionId)
        assertTrue(withLive.isHome)
        assertTrue(withLive.replying)
        assertTrue(withLive.working)
        assertEquals(listOf("Active", "Asking"), withLive.busyWith)
        assertEquals(listOf("Approve rm"), withLive.waitingWorkers)

        val fallback = Chat.parse(
            JSONObject()
                .put("chatId", "chat-only")
                .put("liveSessionId", "   ")
                .put("title", "Side")
                .put("origin", "side")
                .put("live", "idle"),
        )
        assertEquals("chat-only", fallback.sessionId)
        assertFalse(fallback.isHome)
        assertFalse(fallback.working)
    }

    @Test
    fun botStateExcludesClosedChatsFromWaitingAndHome() {
        val bot = Bot(Host(null, "Mac"), "b1", "Watch", paused = false, asksBeforeActing = false)
        val openWaiting = Chat("s1", "Open", "side", needsYou = true, replying = false, busyWith = emptyList(), closed = false, lastActiveAt = 1L, waitingWorkers = listOf("W1"))
        val closedWaiting = Chat("s2", "Closed", "home", needsYou = true, replying = false, busyWith = emptyList(), closed = true, lastActiveAt = 2L, waitingWorkers = listOf("W2"))
        val item = Item("i1", 1, "Item", "needs_you", null, null, 1L, 0L)
        val state = BotState(bot = bot, needsYou = listOf(item), chats = listOf(closedWaiting, openWaiting))

        assertEquals(listOf(openWaiting), state.waitingChats)
        assertEquals(listOf("W1"), state.waitingWorkers)
        assertNull(state.home)
        assertEquals(3, state.waitingCount)
    }

    @Test
    fun launchResultParseCoversStructuredDisposalsAndTerminalOutcome() {
        val journaled = LaunchResult.parse(
            JSONObject()
                .put("outcome", JSONObject().put("kind", "structured").put("sessionId", "sess-1"))
                .put("prompt", JSONObject().put("outcome", "journaled").put("messageId", "msg-1"))
                .put("warning", "Heads up"),
        )
        assertEquals("sess-1", journaled.sessionId)
        assertTrue(journaled.promptSent)
        assertEquals("msg-1", journaled.messageId)
        assertEquals("Heads up", journaled.warning)
        assertNull(journaled.terminalDetail)

        val notDelivered = LaunchResult.parse(
            JSONObject()
                .put("outcome", JSONObject().put("kind", "structured").put("sessionId", "sess-2"))
                .put("prompt", JSONObject().put("outcome", "not-delivered")),
        )
        assertEquals("sess-2", notDelivered.sessionId)
        assertFalse(notDelivered.promptSent)
        assertNull(notDelivered.messageId)

        val unconfirmed = LaunchResult.parse(
            JSONObject()
                .put("outcome", JSONObject().put("kind", "structured").put("sessionId", "sess-3"))
                .put("prompt", JSONObject().put("outcome", "unconfirmed").put("messageId", "ignored")),
        )
        assertEquals("sess-3", unconfirmed.sessionId)
        assertTrue(unconfirmed.promptSent)
        assertNull(unconfirmed.messageId)

        val terminal = LaunchResult.parse(
            JSONObject()
                .put("outcome", JSONObject().put("kind", "terminal"))
                .put("receipt", JSONObject().put("detail", "Started in pane 2")),
        )
        assertNull(terminal.sessionId)
        assertTrue(terminal.promptSent)
        assertNull(terminal.messageId)
        assertEquals("Started in pane 2", terminal.terminalDetail)
    }

    @Test
    fun gitSummaryParseDistinguishesFalseUpstreamFromAbsent() {
        val noUpstream = GitSummary.parse(
            JSONObject()
                .put("entries", JSONArray())
                .put(
                    "upstreamStatus",
                    JSONObject()
                        .put("hasUpstream", false)
                        .put("ahead", 4)
                        .put("behind", 2),
                ),
        )!!
        assertEquals(false, noUpstream.hasUpstream)
        assertEquals(0, noUpstream.ahead)
        assertEquals(0, noUpstream.behind)

        val absentUpstream = GitSummary.parse(JSONObject().put("entries", JSONArray()))!!
        assertNull(absentUpstream.hasUpstream)
        assertEquals(0, absentUpstream.ahead)
        assertEquals(0, absentUpstream.behind)
    }

    @Test
    fun botStatePairedAsksDeduplicatesHomeChatWhileKeepingSideChatAndUpdatingCount() {
        val bot = Bot(Host(null, "Mac"), "busy-bot", "Busy bot", paused = false, asksBeforeActing = false)
        val homeWaiting = Chat("home-1", "Home", "home", needsYou = true, replying = false, busyWith = emptyList(), closed = false, lastActiveAt = 10L, waitingWorkers = emptyList())
        val sideWaiting = Chat("side-1", "Side", "side", needsYou = true, replying = false, busyWith = emptyList(), closed = false, lastActiveAt = 20L, waitingWorkers = listOf("Worker 1"))
        val item = Item("i1", 1, "Item", "needs_you", null, null, 1L, 0L)
        val ask1 = PairedServerAsk("mail-srv-1", "Build Box", "busy-bot", "Busy bot", "Access", null, isServerAccess = true, waitingCount = 1, createdAt = null)
        val ask2 = PairedServerAsk("mail-srv-2", "CI Box", "busy-bot", "Busy bot", "Logs", null, isServerAccess = true, waitingCount = 1, createdAt = null)

        val withoutAsks = BotState(bot = bot, needsYou = listOf(item), chats = listOf(homeWaiting, sideWaiting))
        assertEquals(listOf(homeWaiting, sideWaiting), withoutAsks.waitingChats)
        assertEquals(4, withoutAsks.waitingCount)

        val withOneAsk = withoutAsks.copy(pairedAsks = listOf(ask1))
        assertEquals(homeWaiting, withOneAsk.home)
        assertEquals(listOf(sideWaiting), withOneAsk.waitingChats)
        assertEquals(listOf("Worker 1"), withOneAsk.waitingWorkers)
        // 1 item + 1 side chat + 1 worker + 1 paired ask (Home chat deduplicated)
        assertEquals(4, withOneAsk.waitingCount)

        val withTwoAsks = withoutAsks.copy(pairedAsks = listOf(ask1, ask2))
        assertEquals(listOf(sideWaiting), withTwoAsks.waitingChats)
        assertEquals(5, withTwoAsks.waitingCount)
    }

    @Test
    fun coversAlertKeyHandlesAllFiveAlertKeyKinds() {
        val itemKey = "null/busy-bot/i-1/e-1"
        val chatKey = "null/busy-bot/chat/s-1/100"
        val workerKey = "null/busy-bot/chat/worker/s-1/Approve rm"
        val pairedAskKey = "null/busy-bot/paired-ask/mail-srv-1"
        val remotePairedAskKey = "studio/busy-bot/paired-ask/mail-srv-2"
        val coderKey = "null/${Coder.PREFIX}s-42/1000"

        assertTrue(BotDirectory.coversAlertKey(setOf("null/busy-bot/"), itemKey))
        assertTrue(BotDirectory.coversAlertKey(setOf("null/busy-bot/chat/"), chatKey))
        assertTrue(BotDirectory.coversAlertKey(setOf("null/busy-bot/chat/"), workerKey))
        assertTrue(BotDirectory.coversAlertKey(setOf("paired-ask:null"), pairedAskKey))
        assertTrue(BotDirectory.coversAlertKey(setOf("paired-ask:studio"), remotePairedAskKey))
        assertTrue(BotDirectory.coversAlertKey(setOf("null/${Coder.PREFIX}"), coderKey))

        assertFalse(BotDirectory.coversAlertKey(setOf("null/busy-bot/chat/"), itemKey))
        assertFalse(BotDirectory.coversAlertKey(setOf("null/busy-bot/"), coderKey))
        assertFalse(BotDirectory.coversAlertKey(setOf("paired-ask:null"), remotePairedAskKey))
        assertFalse(BotDirectory.coversAlertKey(setOf("paired-ask:null"), itemKey))
    }

    @Test
    fun coversAlertKeyDoesNotTreatBotItemsPrefixAsCoveringPairedAskOrChatKeys() {
        val fresh = setOf("null/busy-bot/")
        assertTrue(BotDirectory.coversAlertKey(fresh, "null/busy-bot/i-1/e-1"))
        assertFalse(BotDirectory.coversAlertKey(fresh, "null/busy-bot/paired-ask/mail-srv-1"))
        assertFalse(BotDirectory.coversAlertKey(fresh, "null/busy-bot/chat/s-1/100"))
        assertFalse(BotDirectory.coversAlertKey(fresh, "null/busy-bot/chat/worker/s-1/Approve rm"))
    }
}
