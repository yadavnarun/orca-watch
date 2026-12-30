package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStateTest {
    private val chat = ChatState()

    private fun batch(items: String = "", submission: String = """{"clientMessageId":"m","dispatchState":"accepted","submittedSequence":10,"providerItemId":null}""") =
        chat.apply(JSONObject("""{"type":"batch","fence":3,"batch":{"items":[$items],"removedItemIds":[],"submissions":[$submission]}}"""))

    private fun turn(id: String, sequence: Int, state: String) =
        """{"itemId":"$id","revision":1,"sequence":$sequence,"body":{"kind":"turn","turnId":"x","state":"$state"}}"""

    private fun row(id: String, sequence: Int, body: String, turn: String = "t", extra: String = "") =
        """{"itemId":"$id","revision":2,"sequence":$sequence,"turnScope":{"kind":"turn","turnItemId":"$turn"},"body":$body$extra}"""

    private fun says(text: String) = """{"kind":"message","role":"assistant","blocks":[{"type":"text","text":"$text"}]}"""

    private fun approval(options: String, more: String = "") =
        """{"kind":"approval","title":"Run command","detail":"rm file","options":$options,"resolution":{"state":"pending"}$more}"""

    private val yesNo = """[{"id":"always","label":"Always","intent":"allow_always"},{"id":"yes","label":"Yes","intent":"allow_once"},{"id":"no","label":"No","intent":"reject_once"}]"""

    @Test
    fun repliesWithWordsAfterTheLastTool() {
        batch("${turn("old", 5, "completed")},${row("o", 6, says("Old answer"), "old")},${turn("t", 11, "running")}")
        assertEquals(Progress.Working, chat.progressOf("m"))
        batch("${row("a", 12, says("Checking"))},${row("b", 13, """{"kind":"tool-call","name":"Bash","state":"completed"}""")},${row("c", 14, says("All good"))},${turn("t", 11, "completed")}")
        assertEquals(Progress.Done("All good"), chat.progressOf("m"))
    }

    @Test
    fun offersOnlyTheOneTimeChoice() {
        batch("${turn("t", 11, "running")},${row("p", 12, approval(yesNo))}")
        assertEquals(Prompt.Approve(Approval("p", 2, "Run command", "rm file", "yes", "no")), chat.prompt())
        // The turn ended without an answer, so there is nothing left to approve.
        batch(turn("t", 11, "interrupted"))
        assertEquals(null, chat.prompt())
    }

    @Test
    fun sendsAnythingItOnlyHasPartOfToOrca() {
        val cases = listOf(
            row("p", 12, approval(yesNo), extra = ""","shortened":true"""),
            row("p", 12, approval(yesNo, ""","subject":{"kind":"plan"}""")),
            row("p", 12, approval("""[{"id":"always","label":"Always","intent":"allow_always"}]""")),
            row("p", 12, """{"kind":"question","question":"Password?","options":[],"resolution":{"state":"pending"}}"""),
        )
        for (case in cases) {
            batch("${turn("t", 11, "running")},$case")
            assertTrue(case.take(300), chat.prompt() is Prompt.InOrca)
        }
    }

    @Test
    fun listsTheConversationInOrder() {
        batch("${row("b", 13, says("Hello"))},${row("a", 12, """{"kind":"message","role":"user","blocks":[{"type":"text","text":"Hi"}]}""")},${row("s", 14, says("Hidden helper"), extra = ""","agentId":"x"""")}")
        assertEquals(listOf(Line("You", "Hi", itemId = "a"), Line("Bot", "Hello", itemId = "b")), chat.lines("Bot"))
    }

    @Test
    fun namesOtherAgentsThatWriteInThePersonsPlace() {
        fun sent(senders: String) = """{"kind":"message","role":"user","from":{"kind":"agent","senders":[$senders],"orchestration":null},"blocks":[{"type":"text","text":"Mail"}]}"""
        batch("${row("a", 12, sent("""{"name":"Worker"}"""))},${row("b", 13, sent("""{"name":null}"""))}")
        assertEquals(listOf(Line("From Worker", "Mail", itemId = "a"), Line("From Orca", "Mail", itemId = "b")), chat.lines("Bot"))
    }

    @Test
    fun leavesOutWhatOrcaHidesToo() {
        val notice = """{"kind":"message","role":"user","from":{"kind":"agent","senders":[{"name":null}],"orchestration":{"message":"mail-notice","messages":[{"from":"orca:items"}]}},"blocks":[{"type":"text","text":"Item changed"}]}"""
        batch("${row("a", 12, notice)},${row("b", 13, says("NO_REPLY"))},${row("c", 14, says("`NO_REPLY`gm"))},${row("d", 15, says("Use NO_REPLY_TOKEN"))},${row("e", 16, says("Done\\nNO_REPLY"))}")
        assertEquals(listOf(Line("Bot", "Use NO_REPLY_TOKEN", itemId = "d"), Line("Bot", "Done", itemId = "e")), chat.lines("Bot"))
    }

    @Test
    fun saysWhenAMessageWasNotDelivered() {
        batch(submission = """{"clientMessageId":"m","dispatchState":"rejected","reason":"Signed out"}""")
        assertEquals(Progress.Failed("Signed out"), chat.progressOf("m"))
    }

    @Test
    fun saysEachStepPlainly() {
        assertEquals("Run the tests", step("Bash", JSONObject().put("command", "npm test").put("description", "Run the tests")))
        assertEquals("Running a command", step("shell", JSONObject().put("command", "ls")))
        assertEquals("Editing Hub.kt", step("Edit", "{\"file_path\":\"/a/b/Hub.kt\"}"))
        assertEquals("Reading a file", step("Read", "{cut off"))
        assertEquals("Using my server", step("mcp__my_server__do", null))
        assertEquals("Using Sing", step("Sing", null))
        assertEquals("Reading Stage.kt", step("read_file", JSONObject().put("Path", "/a/Stage.kt")))
        assertEquals("Unit test execution", step("run_command", JSONObject().put("toolSummary", "Unit test execution")))
        assertEquals("Codebase Researcher", step("invoke_subagent", JSONObject().put("Role", "Codebase Researcher")))
    }

    @Test
    fun clearsStateOnSnapshotAndResetAndAppliesRemovedItemIdsAndFence() {
        batch(
            items = """${row("a", 1, says("Old"))},${row("b", 2, says("Keep"))}""",
            submission = """{"clientMessageId":"old-msg","dispatchState":"accepted","submittedSequence":0,"providerItemId":null}""",
        )
        assertEquals(3, chat.fence)
        assertTrue(chat.knows("old-msg"))

        chat.apply(JSONObject("""{"type":"batch","batch":{"items":[],"removedItemIds":["a"],"submissions":[]}}"""))
        assertEquals(3, chat.fence)
        assertEquals(listOf(Line("Bot", "Keep", itemId = "b")), chat.lines("Bot"))

        chat.apply(
            JSONObject(
                """{"type":"snapshot","fence":5,"page":{"items":[${row("c", 1, says("Snap"))}],"submissions":[{"clientMessageId":"snap-msg","dispatchState":"accepted","submittedSequence":0}]}}""",
            ),
        )
        assertEquals(5, chat.fence)
        assertFalse(chat.knows("old-msg"))
        assertTrue(chat.knows("snap-msg"))
        assertEquals(listOf(Line("Bot", "Snap", itemId = "c")), chat.lines("Bot"))

        chat.apply(JSONObject("""{"type":"reset","page":{"items":[],"submissions":[]}}"""))
        assertEquals(5, chat.fence)
        assertFalse(chat.knows("snap-msg"))
        assertTrue(chat.lines("Bot").isEmpty())
    }

    @Test
    fun reportsUnknownEmptyCompletedAndEmptyInterruptedProgress() {
        batch(submission = """{"clientMessageId":"u","dispatchState":"unknown"}""")
        assertEquals(Progress.Failed("Delivery not confirmed. Check Orca before trying again."), chat.progressOf("u"))
        assertTrue(chat.knows("u"))
        assertFalse(chat.knows("missing"))

        batch(
            items = turn("t1", 11, "completed"),
            submission = """{"clientMessageId":"c","dispatchState":"accepted","submittedSequence":10,"providerItemId":null}""",
        )
        assertEquals(Progress.Done("Done, with no reply."), chat.progressOf("c"))

        batch(
            items = turn("t1", 11, "interrupted"),
            submission = """{"clientMessageId":"f","dispatchState":"accepted","submittedSequence":10,"providerItemId":null}""",
        )
        assertEquals(Progress.Failed("The agent stopped before replying"), chat.progressOf("f"))
    }

    @Test
    fun matchesTurnByProviderItemIdOrFallsBackToEarliestSequence() {
        val turnOther = """{"itemId":"t1","revision":1,"sequence":11,"body":{"kind":"turn","turnId":"x1","userItemId":"other","state":"completed"}}"""
        val turnMine = """{"itemId":"t2","revision":1,"sequence":12,"body":{"kind":"turn","turnId":"x2","userItemId":"u1","state":"completed"}}"""
        batch(
            items = "$turnOther,$turnMine,${row("r1", 13, says("Wrong"), "t1")},${row("r2", 14, says("Matched"), "t2")}",
            submission = """{"clientMessageId":"by-id","dispatchState":"accepted","submittedSequence":10,"providerItemId":"u1"}""",
        )
        assertEquals(Progress.Done("Matched"), chat.progressOf("by-id"))

        batch(
            submission = """{"clientMessageId":"by-seq","dispatchState":"accepted","submittedSequence":10,"providerItemId":null}""",
        )
        assertEquals(Progress.Done("Wrong"), chat.progressOf("by-seq"))
    }

    @Test
    fun tracksRunningTurnAndDoingIgnoringSubagentRows() {
        val mainTurn = """{"itemId":"t1","revision":1,"sequence":1,"body":{"kind":"turn","turnId":"turn-main","state":"running"}}"""
        val subTurn = """{"itemId":"ts","revision":1,"sequence":2,"agentId":"helper","body":{"kind":"turn","turnId":"turn-sub","state":"running"}}"""
        val runningCall = row("c1", 3, """{"kind":"tool-call","name":"Read","input":{"file_path":"/a/Hub.kt"},"state":"running"}""", "t1")
        val subCall = row("cs", 4, """{"kind":"tool-call","name":"Bash","input":{"description":"Ignored"},"state":"running"}""", "t1", extra = ""","agentId":"helper"""")
        batch("$mainTurn,$subTurn,$runningCall,$subCall")
        assertEquals("turn-main", chat.runningTurn)
        assertEquals("Reading Hub.kt", chat.doing)

        batch(row("c1", 3, """{"kind":"tool-call","name":"Read","input":{"file_path":"/a/Hub.kt"},"state":"completed"}""", "t1"))
        assertNull(chat.doing)
        assertEquals("turn-main", chat.runningTurn)
    }

    @Test
    fun parsesGroupedSingleAndFreeTextQuestionsAndUnknownPromptKinds() {
        val grouped = """{"kind":"question","resolution":{"state":"pending"},"questions":[
            {"id":"q-multi","question":"Pick targets","multiSelect":true,"options":[{"id":"a","label":"Watch","description":"Wear OS"},{"id":"b","label":"Phone"}]},
            {"freeTextQuestionId":"ft-1","question":"Anything else?","options":[]}
        ]}"""
        batch("${turn("t", 11, "running")},${row("p1", 12, grouped)}")
        assertEquals(
            Prompt.Question(
                "p1",
                2,
                listOf(
                    Ask("Pick targets", listOf(Ask.Option("Watch", "Wear OS", id = "a"), Ask.Option("Phone", id = "b")), multi = true, canSpeak = false, id = "q-multi"),
                    Ask("Anything else?", emptyList(), multi = false, canSpeak = true, id = "ft-1"),
                ),
            ),
            chat.prompt(),
        )

        val single = """{"kind":"question","question":"Deploy?","options":[{"id":"y","label":"Yes"}],"freeTextQuestionId":"ft-2","freeTextInput":{"typedValue":"later"},"resolution":{"state":"pending"}}"""
        batch(row("p1", 12, single))
        assertEquals(
            Prompt.Question("p1", 2, listOf(Ask("Deploy?", listOf(Ask.Option("Yes", id = "y")), multi = false, canSpeak = false, id = "ft-2"))),
            chat.prompt(),
        )

        val alreadyTypedEmpty = """{"kind":"question","question":"Name?","options":[],"freeTextQuestionId":"ft-3","freeTextInput":{"typedValue":"draft"},"resolution":{"state":"pending"}}"""
        batch(row("p1", 12, alreadyTypedEmpty))
        assertTrue(chat.prompt() is Prompt.InOrca)

        batch(row("p1", 12, """{"kind":"unknown-kind","resolution":{"state":"pending"}}"""))
        assertEquals(Prompt.InOrca("This chat waits on you. Open it in Orca."), chat.prompt())
    }

    @Test
    fun repliesAfterLastDiffIgnoringSubagentsAndFallingBackToEarlierProse() {
        batch(
            items = listOf(
                turn("t", 11, "completed"),
                row("a", 12, says("Before diff")),
                row("d", 13, """{"kind":"diff"}"""),
                row("b", 14, says("After diff")),
                row("s", 15, says("Subagent noise"), extra = ""","agentId":"sub""""),
            ).joinToString(","),
        )
        assertEquals(Progress.Done("After diff"), chat.progressOf("m"))

        val fallback = ChatState()
        fallback.apply(
            JSONObject(
                """{"type":"snapshot","page":{"items":[
                    ${turn("t", 11, "completed")},
                    ${row("a", 12, says("Only earlier prose"))},
                    ${row("d", 13, """{"kind":"tool-call","name":"Bash","state":"completed"}""")}
                ],"submissions":[{"clientMessageId":"m","dispatchState":"accepted","submittedSequence":10}]}}""",
            ),
        )
        assertEquals(Progress.Done("Only earlier prose"), fallback.progressOf("m"))
    }

    @Test
    fun formatsRemainingStepToolNamesAndPaths() {
        assertEquals("Editing patch.kt", step("apply_patch", JSONObject().put("path", "/a/patch.kt")))
        assertEquals("Editing New.kt", step("write_file", JSONObject().put("filePath", "/a/New.kt")))
        assertEquals("Editing files", step("edit_file", null))
        assertEquals("Searching", step("grep", null))
        assertEquals("Searching", step("glob", null))
        assertEquals("Searching", step("ls", null))
        assertEquals("Searching the web", step("web_search", null))
        assertEquals("Reading a web page", step("web_fetch", null))
        assertEquals("Audit code", step("task", JSONObject().put("description", "Audit code")))
        assertEquals("Working with a helper", step("agent", null))
        assertEquals("Working", step("   ", null))
        assertEquals("Reading Foo.kt", step("read_file", "/a/b/Foo.kt"))
        assertEquals("Reading dir", step("Read", "/a/b/dir/"))
    }

    @Test
    fun parsesWorkerApprovalFallbacksAndDedupedDetail() {
        val allowOnly = WorkerApproval.parse(
            JSONObject()
                .put("worker", JSONObject().put("task", JSONObject().put("title", "Build APK")))
                .put(
                    "approval",
                    JSONObject()
                        .put("approvalId", "a1")
                        .put("state", "open")
                        .put("worker", JSONObject().put("dispatchId", "d1"))
                        .put("summary", JSONObject().put("tool", "Bash").put("detail", "same").put("reason", "same"))
                        .put("allowedActions", JSONArray().put("allow")),
                ),
        )!!
        assertEquals("Build APK", allowOnly.workerName)
        assertEquals("Bash", allowOnly.title)
        assertEquals("same", allowOnly.detail)
        assertTrue(allowOnly.canAllow)
        assertFalse(allowOnly.canDeny)

        val denyOnly = WorkerApproval.parse(
            JSONObject().put(
                "approval",
                JSONObject()
                    .put("approvalId", "a2")
                    .put("state", "open")
                    .put("worker", JSONObject().put("dispatchId", "d2"))
                    .put("summary", JSONObject().put("detail", "cmd").put("reason", "risky"))
                    .put("allowedActions", JSONArray().put("deny")),
            ),
        )!!
        assertEquals("Worker", denyOnly.workerName)
        assertEquals("Approve this action?", denyOnly.title)
        assertEquals("cmd\n\nrisky", denyOnly.detail)
        assertFalse(denyOnly.canAllow)
        assertTrue(denyOnly.canDeny)
    }

    @Test
    fun ordersLinesBySequenceIndexSkipsUnknownRolesAndDropsQuietOnlyMessages() {
        batch(
            listOf(
                row("b", 12, says("Second"), extra = ""","sequenceIndex":2"""),
                row("a", 12, says("First"), extra = ""","sequenceIndex":1"""),
                row("sys", 13, """{"kind":"message","role":"system","blocks":[{"type":"text","text":"Ignore"}]}"""),
                row("q", 14, says("  NO_REPLY  \\n  ")),
            ).joinToString(","),
        )
        assertEquals(listOf(Line("Bot", "First", itemId = "a"), Line("Bot", "Second", itemId = "b")), chat.lines("Bot"))
    }

    @Test
    fun parsesAccountUsageWindowsHighFlagAndFailures() {
        val ok = AccountUsage.parse(
            JSONObject(
                """{"status":"ok","account":{"kind":"managed","email":"dev@orca.test","displayName":"Work"},""" +
                    """"rateLimits":{"provider":"claude","status":"ok",""" +
                    """"session":{"usedPercent":42.4,"resetDescription":"4:00 PM"},""" +
                    """"weekly":{"usedPercent":18,"resetDescription":"Thu"}}}""",
            ),
        )!!
        assertEquals("5h 42% · 7d 18%", ok.summary)
        assertEquals("Work · resets 4:00 PM", ok.detail)
        assertFalse(ok.high)

        val high = AccountUsage.parse(
            JSONObject("""{"status":"ok","account":{"kind":"system","email":"a@b.c"},"rateLimits":{"status":"ok","monthly":{"usedPercent":84.6,"resetDescription":"May 1"}}}"""),
        )!!
        assertEquals("30d 85%", high.summary)
        assertEquals("a@b.c · resets May 1", high.detail)
        assertTrue(high.high)

        assertNull(AccountUsage.parse(JSONObject("""{"status":"unsupported","reason":"apiKeyAuth"}""")))
        assertNull(AccountUsage.parse(JSONObject("""{"status":"ok","rateLimits":{"status":"error"}}""")))
        assertNull(AccountUsage.parse(JSONObject("""{"status":"ok","rateLimits":{"status":"ok"}}""")))
    }

    @Test
    fun detectsInterruptedTurnFromOrcaStopCutOnlyWhenNotSuperseded() {
        val t1 = turn("t1", 1, "interrupted")
        val s1Update = row("s1", 2, """{"kind":"status","orcaStop":{"cause":"update"}}""", turn = "t1")
        val s1Crash = row("s1", 2, """{"kind":"status","orcaStop":{"cause":"crash"}}""", turn = "t1")
        val rootUser = """{"itemId":"u2","revision":1,"sequence":3,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"Try again"}]}}"""

        // Interrupted turn WITH matching orcaStop cause -> eligible.
        batch(listOf(t1, s1Update).joinToString(","))
        assertEquals("t1", chat.interruptedTurnItemId)

        // Pending submission blocks Continue.
        chat.apply(
            JSONObject(
                """{"type":"batch","fence":2,"batch":{"items":[$s1Update],"submissions":[{"clientMessageId":"m-pending","dispatchState":"pending","submittedSequence":3}]}}""",
            ),
        )
        assertNull(chat.interruptedTurnItemId)

        // Clear submissions; newer root user message supersedes the cut turn.
        chat.apply(
            JSONObject(
                """{"type":"snapshot","fence":2,"page":{"items":[$t1,$s1Crash,$rootUser],"submissions":[]}}""",
            ),
        )
        assertNull(chat.interruptedTurnItemId)

        // Interruption WITHOUT an orcaStop status row is NOT eligible.
        chat.apply(
            JSONObject(
                """{"type":"snapshot","fence":3,"page":{"items":[${turn("t2", 1, "interrupted")}],"submissions":[]}}""",
            ),
        )
        assertNull(chat.interruptedTurnItemId)
    }

    @Test
    fun interruptedTurnHandlesAllValidCausesSteerSubagentsExplicitNullAndPreTurnStatus() {
        for (cause in listOf("update", "quit", "crash", "reboot")) {
            val s = ChatState()
            val t = turn("t-$cause", 2, "interrupted")
            val st = row("s-$cause", 2, """{"kind":"status","orcaStop":{"cause":"$cause"}}""", turn = "t-$cause", extra = ""","sequenceIndex":-1""")
            s.apply(JSONObject("""{"type":"snapshot","fence":1,"page":{"items":[$st,$t],"submissions":[]}}"""))
            assertEquals("cause=$cause should be eligible", "t-$cause", s.interruptedTurnItemId)
        }

        // Unknown cause is rejected.
        val unknown = ChatState()
        unknown.apply(
            JSONObject(
                """{"type":"snapshot","fence":1,"page":{"items":[${turn("t1", 1, "interrupted")},${row("s1", 2, """{"kind":"status","orcaStop":{"cause":"manual"}}""", turn = "t1")}],"submissions":[]}}""",
            ),
        )
        assertNull(unknown.interruptedTurnItemId)

        // Steer user message does NOT supersede; root user message (even with explicit "agentId": null) DOES supersede.
        val steered = ChatState()
        val t1 = """{"itemId":"t1","revision":1,"sequence":2,"agentId":null,"body":{"kind":"turn","turnId":"x","state":"completed","outcome":"interrupted"}}"""
        val s1 = """{"itemId":"s1","revision":1,"sequence":2,"sequenceIndex":0,"agentId":null,"turnScope":{"kind":"turn","turnItemId":"t1"},"body":{"kind":"status","orcaStop":{"cause":"crash"}}}"""
        val steerMsg = row("u-steer", 3, """{"kind":"message","role":"user","blocks":[{"type":"text","text":"wait"}]}""", turn = "t1")
        val subTurn = """{"itemId":"t-sub","revision":1,"sequence":4,"agentId":"sub","body":{"kind":"turn","turnId":"xs","state":"completed"}}"""
        val subUser = """{"itemId":"u-sub","revision":1,"sequence":5,"agentId":"sub","body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"sub"}]}}"""
        steered.apply(JSONObject("""{"type":"snapshot","fence":1,"page":{"items":[$s1,$t1,$steerMsg,$subTurn,$subUser],"submissions":[]}}"""))
        assertEquals("t1", steered.interruptedTurnItemId)

        val rootUserNullAgent = """{"itemId":"u-root","revision":1,"sequence":6,"agentId":null,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"go"}]}}"""
        steered.apply(JSONObject("""{"type":"batch","batch":{"items":[$rootUserNullAgent],"submissions":[]}}"""))
        assertNull(steered.interruptedTurnItemId)

        // Subagent orcaStop status row is ignored for a root turn.
        val subStop = ChatState()
        val subStatus = row("s-sub", 2, """{"kind":"status","orcaStop":{"cause":"reboot"}}""", turn = "t1", extra = ""","agentId":"sub"""")
        subStop.apply(JSONObject("""{"type":"snapshot","fence":1,"page":{"items":[$t1,$subStatus],"submissions":[]}}"""))
        assertNull(subStop.interruptedTurnItemId)
    }

    @Test
    fun accountUsageClampsRoundsThresholdHandlesNullStatusAndDoesNotLeakMonthlyReset() {
        val clamped = AccountUsage.parse(
            JSONObject()
                .put("status", "ok")
                .put(
                    "rateLimits",
                    JSONObject()
                        .put("status", JSONObject.NULL)
                        .put("session", JSONObject().put("usedPercent", -5.0))
                        .put("weekly", JSONObject().put("usedPercent", 140.0))
                        .put("monthly", JSONObject().put("usedPercent", 50.0).put("resetDescription", "May 1")),
                ),
        )!!
        assertEquals("5h 0% · 7d 100%", clamped.summary)
        assertNull(clamped.detail)
        assertTrue(clamped.high)

        val below = AccountUsage.parse(
            JSONObject("""{"status":"ok","rateLimits":{"status":"ok","session":{"usedPercent":79.4}}}"""),
        )!!
        assertEquals("5h 79%", below.summary)
        assertFalse(below.high)

        val atThreshold = AccountUsage.parse(
            JSONObject("""{"status":"ok","rateLimits":{"status":"ok","session":{"usedPercent":79.5}}}"""),
        )!!
        assertEquals("5h 80%", atThreshold.summary)
        assertTrue(atThreshold.high)

        val nonFinite = AccountUsage.parse(
            JSONObject()
                .put("status", "ok")
                .put(
                    "rateLimits",
                    JSONObject()
                        .put("status", "ok")
                        .put("session", JSONObject().put("usedPercent", "NaN"))
                        .put("weekly", JSONObject().put("usedPercent", "Infinity"))
                        .put("monthly", JSONObject().put("usedPercent", "-Infinity")),
                ),
        )
        assertNull(nonFinite)

        assertNull(AccountUsage.parse(JSONObject().put("status", JSONObject.NULL).put("rateLimits", JSONObject().put("session", JSONObject().put("usedPercent", 10)))))
        assertNull(AccountUsage.parse(JSONObject("""{"status":"ok","rateLimits":{"status":"degraded","session":{"usedPercent":10}}}""")))
    }

    @Test
    fun queuedMessagesFollowSnapshotBatchHandoffOriginAndPauseRules() {
        val state = ChatState()
        // boundedFrames-style snapshot with no queuedMessages clears/starts empty.
        state.apply(JSONObject("""{"type":"snapshot","fence":1,"page":{"items":[],"submissions":[]}}"""))
        assertTrue(state.queuedMessages.isEmpty())
        assertNull(state.queuePauseReason)
        assertFalse(state.hasResumeEligibleQueue)

        // Side-batch carrying queuedMessages and queuePause.
        val queuedBatch = JSONObject(
            """{
                "type":"batch",
                "fence":2,
                "batch":{"items":[],"submissions":[
                    {"clientMessageId":"c-handed","state":"accepted","queuedMessageId":"q-handed"},
                    {"clientMessageId":"c-rejected","state":"rejected","queuedMessageId":"q-rejected"},
                    {"clientMessageId":"c-ret","state":"accepted","queuedMessageId":"q-ret"}
                ]},
                "queuedMessages":[
                    {"messageId":"q-2","position":2,"state":"waiting","body":{"blocks":[{"type":"image-ref"},{"type":"image-ref"}]}},
                    {"messageId":"q-1","position":1,"state":"waiting","body":{"blocks":[{"type":"image-ref"}]}},
                    {"messageId":"q-cmd","position":3,"state":"waiting","paused":true,"pausedReason":"send_failed","body":{"command":{"name":"compact"},"blocks":[]}},
                    {"messageId":"q-empty","position":4,"state":"waiting","paused":true,"body":{"blocks":[]}},
                    {"messageId":"q-handed","position":0,"state":"waiting","body":{"blocks":[{"type":"text","text":"Already sent"}]}},
                    {"messageId":"q-rejected","position":5,"state":"waiting","body":{"blocks":[{"type":"text","text":"Still queued"}]}},
                    {"messageId":"q-ret","position":6,"state":"returned","returnedReason":"Rate limited","body":{"origin":"bot-created","blocks":[{"type":"text","text":"Retry me"}]}},
                    {"messageId":"q-int-unatt-live","position":7,"state":"waiting","unattended":true,"queuePaused":false,"body":{"origin":"bot-created","blocks":[{"type":"text","text":"Hidden internal"}]}},
                    {"messageId":"q-int-paused","position":8,"state":"waiting","unattended":true,"queuePaused":true,"body":{"origin":"automation-run","blocks":[{"type":"text","text":"Visible paused internal"}]}}
                ],
                "queuePause":{"reason":"send_failed"}
            }""",
        )
        state.apply(queuedBatch)
        assertEquals("send_failed", state.queuePauseReason)
        assertTrue(state.hasResumeEligibleQueue)
        val projected = state.queuedMessages
        assertEquals(
            listOf("q-1", "q-2", "q-cmd", "q-empty", "q-rejected", "q-ret", "q-int-paused"),
            projected.map { it.messageId },
        )
        assertEquals("[Image]", projected[0].text)
        assertEquals("Queued", projected[0].statusLabel)
        assertEquals("2 images", projected[1].text)
        assertEquals("/compact", projected[2].text)
        assertTrue(projected[2].isCommand)
        assertEquals("Failed to send", projected[2].statusLabel)
        assertEquals("(message)", projected[3].text)
        assertEquals("Paused", projected[3].statusLabel)
        assertEquals("Still queued", projected[4].text)
        assertTrue(projected[5].isReturned)
        assertEquals("Rate limited", projected[5].statusLabel)
        assertEquals("Visible paused internal", projected[6].text)

        // Subsequent batch WITHOUT queuedMessages preserves existing queue state.
        state.apply(JSONObject("""{"type":"batch","fence":3,"batch":{"items":[${row("r1", 1, says("hi"))}],"submissions":[]}}"""))
        assertEquals("send_failed", state.queuePauseReason)
        assertEquals(7, state.queuedMessages.size)

        // Unpaused queue hides normal internal origins, and hasResumeEligibleQueue becomes false.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "batch":{"items":[],"submissions":[]},
                    "queuedMessages":[
                        {"messageId":"q-int","position":0,"state":"waiting","body":{"origin":"card-answer","blocks":[{"type":"text","text":"Internal"}]}},
                        {"messageId":"q-ret-plain","position":1,"state":"returned","body":{"origin":"took-over","blocks":[{"type":"text","text":"Returned plain"}]}}
                    ]
                }""",
            ),
        )
        assertNull(state.queuePauseReason)
        assertFalse(state.hasResumeEligibleQueue)
        assertEquals(listOf("q-ret-plain"), state.queuedMessages.map { it.messageId })
        assertEquals("Returned", state.queuedMessages.single().statusLabel)

        // Explicit empty [] clears queuedMessages and queuePauseReason.
        state.apply(JSONObject("""{"type":"batch","batch":{"items":[],"submissions":[]},"queuedMessages":[]}"""))
        assertTrue(state.queuedMessages.isEmpty())
        assertNull(state.queuePauseReason)

        // Snapshot page.queuedMessages is read; explicit JSON null clears.
        state.apply(
            JSONObject(
                """{"type":"snapshot","fence":4,"page":{"items":[],"submissions":[],"queuedMessages":[{"messageId":"q-p","position":0,"state":"waiting","body":{"blocks":[{"type":"text","text":"In page"}]}}],"queuePause":{"reason":"user"}}}""",
            ),
        )
        assertEquals(listOf("q-p"), state.queuedMessages.map { it.messageId })
        assertEquals("user", state.queuePauseReason)
        assertTrue(state.hasResumeEligibleQueue)

        state.apply(JSONObject().put("type", "batch").put("batch", JSONObject().put("items", JSONArray()).put("submissions", JSONArray())).put("queuedMessages", JSONObject.NULL))
        assertTrue(state.queuedMessages.isEmpty())
        assertNull(state.queuePauseReason)
    }

    private fun goalJson(
        objective: String = "Ship tests",
        status: String = "active",
        tokenBudget: Any? = 5000L,
        tokensUsed: Any? = 120L,
        timeUsedSeconds: Any? = 45L,
        createdAt: Any? = 1000L,
        updatedAt: Any? = 2000L,
    ): JSONObject = JSONObject()
        .put("objective", objective)
        .put("status", status)
        .put("tokenBudget", tokenBudget ?: JSONObject.NULL)
        .put("tokensUsed", tokensUsed)
        .put("timeUsedSeconds", timeUsedSeconds)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)

    private fun goalRow(id: String, sequence: Int, goal: JSONObject, extra: String = ""): String =
        """{"itemId":"$id","revision":1,"sequence":$sequence,"body":{"kind":"status","threadGoal":{"state":"set","goal":$goal}}$extra}"""

    private fun goalCheckRow(id: String, sequence: Int, text: String, extra: String = ""): String =
        """{"itemId":"$id","revision":1,"sequence":$sequence,"body":{"kind":"status","presentation":"goal-check","text":${JSONObject.quote(text)}}$extra}"""

    @Test
    fun tracksEpochAcrossSnapshotResetAndBatchCursor() {
        val state = ChatState()
        assertNull(state.epoch)

        state.apply(JSONObject("""{"type":"snapshot","fence":1,"page":{"epoch":"e1","items":[],"submissions":[]}}"""))
        assertEquals("e1", state.epoch)

        // Batch without cursor.epoch keeps existing epoch.
        state.apply(JSONObject("""{"type":"batch","fence":2,"batch":{"items":[],"submissions":[]}}"""))
        assertEquals("e1", state.epoch)

        // Batch with cursor.epoch updates epoch.
        state.apply(JSONObject("""{"type":"batch","fence":3,"batch":{"cursor":{"epoch":"e2","sequence":4},"items":[],"submissions":[]}}"""))
        assertEquals("e2", state.epoch)

        // Reset replaces epoch (and clears when omitted).
        state.apply(JSONObject("""{"type":"reset","page":{"epoch":"e3","items":[],"submissions":[]}}"""))
        assertEquals("e3", state.epoch)
        state.apply(JSONObject("""{"type":"reset","page":{"items":[],"submissions":[]}}"""))
        assertNull(state.epoch)
    }

    @Test
    fun parsesThreadGoalStatusesLabelsAndRunningTurnStartedAt() {
        val active = ThreadGoal.parse(goalJson(status = "active"))!!
        assertTrue(active.isOpen)
        assertEquals("paused", active.nextStatusChange)
        assertFalse(active.needsAttention)
        assertEquals("Pursuing goal", active.statusLabel(working = true))
        assertEquals("Goal set", active.statusLabel(working = false))
        assertEquals(5000L, active.tokenBudget)

        val paused = ThreadGoal.parse(goalJson(status = "paused", tokenBudget = -5))!!
        assertTrue(paused.isOpen)
        assertEquals("active", paused.nextStatusChange)
        assertFalse(paused.needsAttention)
        assertEquals("Paused goal", paused.statusLabel(working = false))
        assertNull(paused.tokenBudget)

        val blocked = ThreadGoal.parse(goalJson(status = "blocked", tokenBudget = null))!!
        assertTrue(blocked.isOpen)
        assertEquals("active", blocked.nextStatusChange)
        assertTrue(blocked.needsAttention)
        assertEquals("Goal blocked", blocked.statusLabel(working = true))
        assertNull(blocked.tokenBudget)

        val usageLimited = ThreadGoal.parse(goalJson(status = "usageLimited"))!!
        assertEquals("active", usageLimited.nextStatusChange)
        assertTrue(usageLimited.needsAttention)
        assertEquals("Goal limited", usageLimited.statusLabel(working = false))

        val budgetLimited = ThreadGoal.parse(goalJson(status = "budgetLimited"))!!
        assertNull(budgetLimited.nextStatusChange)
        assertTrue(budgetLimited.needsAttention)
        assertEquals("Goal limited", budgetLimited.statusLabel(working = true))

        val complete = ThreadGoal.parse(goalJson(status = "complete"))!!
        assertFalse(complete.isOpen)
        assertNull(complete.nextStatusChange)
        assertFalse(complete.needsAttention)
        assertNull(complete.statusLabel(working = false))

        // Rejects invalid status, blank objective, and negative/non-finite required numbers.
        assertNull(ThreadGoal.parse(goalJson(objective = "   ")))
        assertNull(ThreadGoal.parse(goalJson(status = "unknown")))
        assertNull(ThreadGoal.parse(goalJson(tokensUsed = -1)))
        assertNull(ThreadGoal.parse(goalJson(timeUsedSeconds = "NaN")))
        assertNull(ThreadGoal.parse(goalJson(createdAt = "1000")))
        assertNull(ThreadGoal.parse(goalJson(updatedAt = "Infinity")))

        // runningTurnStartedAt accepts finite positive numbers and ignores subagents / invalid values.
        val s = ChatState()
        s.apply(JSONObject("""{"type":"snapshot","page":{"items":[{"itemId":"t1","revision":1,"sequence":1,"body":{"kind":"turn","turnId":"x","state":"running","startedAt":1700000000000}},{"itemId":"ts","revision":1,"sequence":2,"agentId":"sub","body":{"kind":"turn","turnId":"xs","state":"running","startedAt":1800000000000}}],"submissions":[]}}"""))
        assertEquals(1700000000000L, s.runningTurnStartedAt)

        for (bad in listOf<Any>(0, -10, "1700000000000", "NaN", JSONObject.NULL)) {
            val badState = ChatState()
            badState.apply(
                JSONObject()
                    .put("type", "snapshot")
                    .put(
                        "page",
                        JSONObject()
                            .put(
                                "items",
                                JSONArray().put(
                                    JSONObject()
                                        .put("itemId", "t1")
                                        .put("sequence", 1)
                                        .put("body", JSONObject().put("kind", "turn").put("turnId", "x").put("state", "running").put("startedAt", bad)),
                                ),
                            )
                            .put("submissions", JSONArray()),
                    ),
            )
            assertNull("bad startedAt=$bad", badState.runningTurnStartedAt)
        }
    }

    @Test
    fun parsesThreadGoalOptionReportPreferringHostOverReported() {
        assertNull(ThreadGoalOptionReport.parse(JSONObject()))

        val hostAndReported = JSONObject()
            .put(
                "threadGoal",
                JSONObject()
                    .put("current", goalJson(objective = "Host goal"))
                    .put("contextFloor", JSONObject().put("epoch", "e1").put("sequence", 12)),
            )
            .put("reportedThreadGoal", JSONObject().put("current", goalJson(objective = "Reported goal")))
        val hostReport = ThreadGoalOptionReport.parse(hostAndReported)!!
        assertTrue(hostReport.hostChanges)
        assertEquals("Host goal", hostReport.current?.objective)
        assertEquals("e1", hostReport.contextFloorEpoch)
        assertEquals(12L, hostReport.contextFloorSequence)

        val reportedOnly = JSONObject()
            .put("threadGoal", JSONObject.NULL)
            .put(
                "reportedThreadGoal",
                JSONObject()
                    .put("current", goalJson(objective = "Agent goal"))
                    .put("contextFloor", JSONObject().put("epoch", "e2").put("sequence", 4)),
            )
        val reportedReport = ThreadGoalOptionReport.parse(reportedOnly)!!
        assertFalse(reportedReport.hostChanges)
        assertEquals("Agent goal", reportedReport.current?.objective)
        assertEquals("e2", reportedReport.contextFloorEpoch)
        assertEquals(4L, reportedReport.contextFloorSequence)
    }

    @Test
    fun threadGoalHonorsContextFloorEpochClearHarnessSwitchAndChecks() {
        val fallback = ThreadGoalOptionReport(
            current = ThreadGoal.parse(goalJson(objective = "Fallback goal")),
            contextFloorEpoch = "e1",
            contextFloorSequence = 10L,
            hostChanges = true,
        )

        // Matching epoch ignores rows at or below floor, falls back to report.current.
        val matched = ChatState()
        matched.apply(
            JSONObject(
                """{"type":"snapshot","page":{"epoch":"e1","items":[
                    ${goalRow("g-old", 10, goalJson(objective = "Below floor"))},
                    ${goalCheckRow("c1", 11, "Stop hook feedback: First check")},
                    ${goalCheckRow("c2", 12, "Stop hook feedback:   ")},
                    ${goalCheckRow("c-sub", 13, "Subagent check", extra = ""","agentId":"helper"""")},
                    ${goalRow("g-sub", 14, goalJson(objective = "Subagent goal"), extra = ""","agentId":"helper"""")}
                ],"submissions":[]}}""",
            ),
        )
        val fromFallback = matched.threadGoal(fallback)!!
        assertEquals("Fallback goal", fromFallback.objective)
        assertEquals(2, fromFallback.checks)
        assertEquals("First check", fromFallback.lastCheck)

        // Mismatched epoch ignores floor so older row IS read; newest non-blank goal-check wins.
        val mismatched = ChatState()
        mismatched.apply(
            JSONObject(
                """{"type":"snapshot","page":{"epoch":"e2","items":[
                    ${goalRow("g-old", 5, goalJson(objective = "Epoch 2 goal"))},
                    ${goalCheckRow("c1", 6, "Stop hook feedback: Older")},
                    ${goalCheckRow("c2", 7, "Stop hook feedback: Newer")}
                ],"submissions":[]}}""",
            ),
        )
        val fromRow = mismatched.threadGoal(fallback)!!
        assertEquals("Epoch 2 goal", fromRow.objective)
        assertEquals(2, fromRow.checks)
        assertEquals("Newer", fromRow.lastCheck)

        // contextClear (even with agentId set) clears goal and hides fallback.
        val cleared = ChatState()
        val clearRow = """{"itemId":"clr","revision":1,"sequence":20,"agentId":"helper","body":{"kind":"status","contextClear":{"operationId":"op-1","afterFence":2,"clearedAt":12345}}}"""
        cleared.apply(
            JSONObject(
                """{"type":"snapshot","page":{"epoch":"e1","items":[${goalRow("g1", 15, goalJson())},$clearRow],"submissions":[]}}""",
            ),
        )
        assertNull(cleared.threadGoal(fallback))

        // Invalid contextClear (empty operationId) is ignored.
        val badClear = ChatState()
        val invalidClearRow = """{"itemId":"clr","revision":1,"sequence":20,"body":{"kind":"status","contextClear":{"operationId":"","afterFence":2,"clearedAt":12345}}}"""
        badClear.apply(
            JSONObject(
                """{"type":"snapshot","page":{"epoch":"e1","items":[${goalRow("g1", 15, goalJson(objective = "Still here"))},$invalidClearRow],"submissions":[]}}""",
            ),
        )
        assertEquals("Still here", badClear.threadGoal(fallback)?.objective)

        // Cross-provider harness-switched breaks scan to fallback; same-provider switch does not break.
        val crossSwitch = ChatState()
        val crossDivider = """{"itemId":"hs","revision":1,"sequence":20,"body":{"kind":"status","presentation":"harness-switched","harnessSwitch":{"fromAgent":"claude","toAgent":"codex"}}}"""
        crossSwitch.apply(
            JSONObject(
                """{"type":"snapshot","page":{"epoch":"e1","items":[${goalRow("g1", 15, goalJson(objective = "Pre-switch"))},$crossDivider,${goalCheckRow("c3", 21, "Post-switch check")}],"submissions":[]}}""",
            ),
        )
        val crossGoal = crossSwitch.threadGoal(fallback)!!
        assertEquals("Fallback goal", crossGoal.objective)
        assertEquals(1, crossGoal.checks)
        assertEquals("Post-switch check", crossGoal.lastCheck)

        val untypedDivider = """{"itemId":"hs2","revision":1,"sequence":20,"body":{"kind":"status","presentation":"harness-switched"}}"""
        crossSwitch.apply(JSONObject("""{"type":"snapshot","page":{"epoch":"e1","items":[${goalRow("g1", 15, goalJson(objective = "Pre-switch"))},$untypedDivider],"submissions":[]}}"""))
        assertEquals("Fallback goal", crossSwitch.threadGoal(fallback)?.objective)

        val sameSwitch = ChatState()
        val sameDivider = """{"itemId":"hs3","revision":1,"sequence":20,"body":{"kind":"status","presentation":"harness-switched","harnessSwitch":{"fromAgent":"claude","toAgent":"claude"}}}"""
        sameSwitch.apply(
            JSONObject(
                """{"type":"snapshot","page":{"epoch":"e1","items":[${goalRow("g1", 15, goalJson(objective = "Kept across same agent"))},$sameDivider],"submissions":[]}}""",
            ),
        )
        assertEquals("Kept across same agent", sameSwitch.threadGoal(fallback)?.objective)
    }

    @Test
    fun threadGoalCompleteClearedAndLegacyCodexFrameHideEarlierGoalWithoutFallback() {
        val fallback = ThreadGoalOptionReport(
            current = ThreadGoal.parse(goalJson(objective = "Should not fall back")),
            contextFloorEpoch = null,
            contextFloorSequence = 0L,
            hostChanges = true,
        )

        val completeState = ChatState()
        completeState.apply(
            JSONObject(
                """{"type":"snapshot","page":{"items":[
                    ${goalRow("g1", 1, goalJson(objective = "Earlier active", status = "active"))},
                    ${goalRow("g2", 2, goalJson(objective = "Finished", status = "complete"))}
                ],"submissions":[]}}""",
            ),
        )
        val finished = completeState.threadGoal(fallback)!!
        assertEquals("complete", finished.status)
        assertFalse(finished.isOpen)

        val clearedState = ChatState()
        clearedState.apply(
            JSONObject(
                """{"type":"snapshot","page":{"items":[
                    ${goalRow("g1", 1, goalJson(objective = "Earlier active", status = "active"))},
                    {"itemId":"g2","revision":1,"sequence":2,"body":{"kind":"status","threadGoal":{"state":"cleared"}}}
                ],"submissions":[]}}""",
            ),
        )
        assertNull(clearedState.threadGoal(fallback))

        for (kind in listOf("notification:thread/goal/updated", "notification:thread/goal/cleared")) {
            val legacy = ChatState()
            legacy.apply(
                JSONObject(
                    """{"type":"snapshot","page":{"items":[
                        ${goalRow("g1", 1, goalJson(objective = "Earlier active", status = "active"))},
                        {"itemId":"g2","revision":1,"sequence":2,"body":{"kind":"status","providerFrame":{"provider":"codex","kind":"$kind"}}}
                    ],"submissions":[]}}""",
                ),
            )
            assertNull("legacy $kind should clear without fallback", legacy.threadGoal(fallback))
        }

        // Non-codex frame does not clear.
        val otherProvider = ChatState()
        otherProvider.apply(
            JSONObject(
                """{"type":"snapshot","page":{"items":[
                    ${goalRow("g1", 1, goalJson(objective = "Still active", status = "active"))},
                    {"itemId":"g2","revision":1,"sequence":2,"body":{"kind":"status","providerFrame":{"provider":"claude","kind":"notification:thread/goal/cleared"}}}
                ],"submissions":[]}}""",
            ),
        )
        assertEquals("Still active", otherProvider.threadGoal(fallback)?.objective)
    }

    @Test
    fun threadGoalComputesAndFormatsElapsedSeconds() {
        val active = ThreadGoal.parse(goalJson(status = "active", timeUsedSeconds = 120L))!!
        assertEquals(125L, active.elapsedSeconds(nowMs = 15_900L, turnRunning = true, runningTurnStartedAt = 10_000L))
        assertEquals(120L, active.elapsedSeconds(nowMs = 9_000L, turnRunning = true, runningTurnStartedAt = 10_000L))
        assertEquals(120L, active.elapsedSeconds(nowMs = 15_000L, turnRunning = false, runningTurnStartedAt = 10_000L))
        assertEquals(120L, active.elapsedSeconds(nowMs = 15_000L, turnRunning = true, runningTurnStartedAt = null))

        val paused = active.copy(status = "paused")
        assertEquals(120L, paused.elapsedSeconds(nowMs = 50_000L, turnRunning = true, runningTurnStartedAt = 10_000L))

        val negativeBase = active.copy(timeUsedSeconds = -5L)
        assertEquals(3L, negativeBase.elapsedSeconds(nowMs = 13_000L, turnRunning = true, runningTurnStartedAt = 10_000L))

        assertEquals("0s", ThreadGoal.formatElapsed(-10L))
        assertEquals("0s", ThreadGoal.formatElapsed(0L))
        assertEquals("59s", ThreadGoal.formatElapsed(59L))
        assertEquals("1m", ThreadGoal.formatElapsed(60L))
        assertEquals("59m", ThreadGoal.formatElapsed(3599L))
        assertEquals("1h 0m", ThreadGoal.formatElapsed(3600L))
        assertEquals("1h 2m", ThreadGoal.formatElapsed(3725L))
    }

    @Test
    fun parsesAndClearsQueueBatchMetadataAndExposesActiveTurnId() {
        val state = ChatState()
        assertNull(state.queueBatchRevision)
        assertNull(state.queueBatchBlock)
        assertNull(state.activeTurnId)

        // First element supplies batchRevision and batchBlock; active turn exposes activeTurnId.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":1,
                    "page":{
                        "items":[${turn("t-live", 1, "running")}],
                        "submissions":[],
                        "queuedMessages":[
                            {"messageId":"q-1","position":0,"state":"waiting","batchRevision":"rev-1","batchBlock":"command_pending","body":{"blocks":[{"type":"text","text":"First"}]}},
                            {"messageId":"q-2","position":1,"state":"waiting","batchRevision":"rev-other","body":{"blocks":[{"type":"text","text":"Second"}]}}
                        ]
                    }
                }""",
            ),
        )
        assertEquals("rev-1", state.queueBatchRevision)
        assertEquals("command_pending", state.queueBatchBlock)
        assertEquals("x", state.activeTurnId)

        // Batch without queuedMessages preserves batch metadata.
        state.apply(JSONObject("""{"type":"batch","fence":2,"batch":{"items":[],"submissions":[]}}"""))
        assertEquals("rev-1", state.queueBatchRevision)
        assertEquals("command_pending", state.queueBatchBlock)

        // Updated queue without batchBlock clears block while keeping revision; blank values become null.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "fence":3,
                    "batch":{"items":[],"submissions":[]},
                    "queuedMessages":[
                        {"messageId":"q-1","position":0,"state":"waiting","batchRevision":"rev-2","batchBlock":"   ","body":{"blocks":[{"type":"text","text":"First"}]}},
                        {"messageId":"q-2","position":1,"state":"waiting","body":{"blocks":[{"type":"text","text":"Second"}]}}
                    ]
                }""",
            ),
        )
        assertEquals("rev-2", state.queueBatchRevision)
        assertNull(state.queueBatchBlock)

        // Emptying the queue clears both revision and block.
        state.apply(JSONObject("""{"type":"batch","batch":{"items":[],"submissions":[]},"queuedMessages":[]}"""))
        assertNull(state.queueBatchRevision)
        assertNull(state.queueBatchBlock)

        // Snapshot omitting queuedMessages also clears both revision and block.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "batch":{"items":[],"submissions":[]},
                    "queuedMessages":[
                        {"messageId":"q-3","position":0,"state":"waiting","batchRevision":"rev-3","batchBlock":"paused","body":{"blocks":[{"type":"text","text":"Third"}]}}
                    ]
                }""",
            ),
        )
        assertEquals("rev-3", state.queueBatchRevision)
        assertEquals("paused", state.queueBatchBlock)
        state.apply(JSONObject("""{"type":"snapshot","fence":4,"page":{"items":[],"submissions":[]}}"""))
        assertNull(state.queueBatchRevision)
        assertNull(state.queueBatchBlock)
        assertNull(state.activeTurnId)
    }

    @Test
    fun parsesQueueBatchMetadataFromPositionSortedFirstRawObjectWhenWireOrderReversed() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":1,
                    "page":{
                        "items":[],
                        "submissions":[],
                        "queuedMessages":[
                            {"messageId":"q-later","position":2,"state":"waiting","batchRevision":"rev-wrong","batchBlock":"wrong_block","body":{"blocks":[{"type":"text","text":"Later"}]}},
                            {"messageId":"q-first","position":0,"state":"waiting","batchRevision":"rev-first","batchBlock":"first_block","body":{"blocks":[{"type":"text","text":"First"}]}},
                            {"messageId":"q-mid","position":1,"state":"waiting","batchRevision":"rev-mid","body":{"blocks":[{"type":"text","text":"Middle"}]}}
                        ]
                    }
                }""",
            ),
        )
        assertEquals("rev-first", state.queueBatchRevision)
        assertEquals("first_block", state.queueBatchBlock)
        assertEquals(listOf("q-first", "q-mid", "q-later"), state.queuedMessages.map { it.messageId })

        // Missing position falls back to wire index.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "fence":2,
                    "batch":{"items":[],"submissions":[]},
                    "queuedMessages":[
                        {"messageId":"q-idx0","state":"waiting","batchRevision":"rev-idx0","body":{"blocks":[{"type":"text","text":"Zero"}]}},
                        {"messageId":"q-idx1","position":1,"state":"waiting","batchRevision":"rev-idx1","batchBlock":"later_block","body":{"blocks":[{"type":"text","text":"One"}]}}
                    ]
                }""",
            ),
        )
        assertEquals("rev-idx0", state.queueBatchRevision)
        assertNull(state.queueBatchBlock)
    }

    @Test
    fun parsesQueueBatchMetadataFromFirstVisibleQueuedEntrySkippingFilteredItems() {
        val state = ChatState()
        // Position 0 is handed-off with no batchRevision and stale batchBlock; positions 1 & 2 are visible.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":1,
                    "page":{
                        "items":[],
                        "submissions":[
                            {"clientMessageId":"c-handed","state":"accepted","queuedMessageId":"q-handed"}
                        ],
                        "queuedMessages":[
                            {"messageId":"q-handed","position":0,"state":"waiting","batchBlock":"stale_block","body":{"blocks":[{"type":"text","text":"Already handed off"}]}},
                            {"messageId":"q-vis-1","position":1,"state":"waiting","batchRevision":"rev-visible","body":{"blocks":[{"type":"text","text":"First visible"}]}},
                            {"messageId":"q-vis-2","position":2,"state":"waiting","batchRevision":"rev-visible","body":{"blocks":[{"type":"text","text":"Second visible"}]}}
                        ]
                    }
                }""",
            ),
        )
        assertEquals(listOf("q-vis-1", "q-vis-2"), state.queuedMessages.map { it.messageId })
        assertEquals("rev-visible", state.queueBatchRevision)
        assertNull(state.queueBatchBlock)

        // Hidden unattended internal-origin position 0 (queuePaused=false) is skipped even while queue is paused.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "fence":2,
                    "batch":{"items":[],"submissions":[]},
                    "queuedMessages":[
                        {"messageId":"q-internal","position":0,"state":"waiting","unattended":true,"queuePaused":false,"batchRevision":"rev-stale","batchBlock":"stale_internal","body":{"origin":"bot-created","blocks":[{"type":"text","text":"Hidden internal"}]}},
                        {"messageId":"q-vis-1","position":1,"state":"waiting","batchRevision":"rev-visible","body":{"blocks":[{"type":"text","text":"First visible"}]}},
                        {"messageId":"q-vis-2","position":2,"state":"waiting","batchRevision":"rev-visible","body":{"blocks":[{"type":"text","text":"Second visible"}]}}
                    ],
                    "queuePause":{"reason":"send_failed"}
                }""",
            ),
        )
        assertEquals(listOf("q-vis-1", "q-vis-2"), state.queuedMessages.map { it.messageId })
        assertEquals("rev-visible", state.queueBatchRevision)
        assertNull(state.queueBatchBlock)

        // Transitioning from paused to unpaused in the same batch applies the new queuePauseReason before filtering.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "fence":3,
                    "batch":{"items":[],"submissions":[]},
                    "queuedMessages":[
                        {"messageId":"q-internal-unpaused","position":0,"state":"waiting","batchRevision":"rev-stale","batchBlock":"stale_unpaused","body":{"origin":"bot-created","blocks":[{"type":"text","text":"Hidden after unpause"}]}},
                        {"messageId":"q-vis-1","position":1,"state":"waiting","batchRevision":"rev-visible","body":{"blocks":[{"type":"text","text":"First visible"}]}},
                        {"messageId":"q-vis-2","position":2,"state":"waiting","batchRevision":"rev-visible","body":{"blocks":[{"type":"text","text":"Second visible"}]}}
                    ]
                }""",
            ),
        )
        assertNull(state.queuePauseReason)
        assertEquals(listOf("q-vis-1", "q-vis-2"), state.queuedMessages.map { it.messageId })
        assertEquals("rev-visible", state.queueBatchRevision)
        assertNull(state.queueBatchBlock)

        // Falls back to sortedRaw.firstOrNull() when no entry passes the visible-item filter.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":4,
                    "page":{
                        "items":[],
                        "submissions":[
                            {"clientMessageId":"c-only","state":"accepted","queuedMessageId":"q-only"}
                        ],
                        "queuedMessages":[
                            {"messageId":"q-only","position":0,"state":"waiting","batchRevision":"rev-fallback","batchBlock":"fallback_block","body":{"blocks":[{"type":"text","text":"Hidden only"}]}}
                        ]
                    }
                }""",
            ),
        )
        assertTrue(state.queuedMessages.isEmpty())
        assertEquals("rev-fallback", state.queueBatchRevision)
        assertEquals("fallback_block", state.queueBatchBlock)
    }

    @Test
    fun populatesLineItemIdAndShortenedFlags() {
        batch(
            listOf(
                row("m-plain", 1, says("Normal")),
                row("m-short", 2, says("Cut off"), extra = ""","shortened":true"""),
                row("m-out", 3, """{"kind":"message","role":"assistant","blocks":[{"type":"text","text":"Out cut"}],"output":{"truncated":true}}"""),
                row("m-patch", 4, """{"kind":"message","role":"assistant","blocks":[{"type":"text","text":"Patch cut"}],"patch":{"truncated":true}}"""),
                row("m-false", 5, """{"kind":"message","role":"assistant","blocks":[{"type":"text","text":"Whole"}],"output":{"truncated":false},"patch":{"truncated":false}}""", extra = ""","shortened":false"""),
            ).joinToString(","),
        )
        assertEquals(
            listOf(
                Line("Bot", "Normal", itemId = "m-plain", shortened = false),
                Line("Bot", "Cut off", itemId = "m-short", shortened = true),
                Line("Bot", "Out cut", itemId = "m-out", shortened = true),
                Line("Bot", "Patch cut", itemId = "m-patch", shortened = true),
                Line("Bot", "Whole", itemId = "m-false", shortened = false),
            ),
            chat.lines("Bot"),
        )
    }

    @Test
    fun extractsItemDetailTextForMessageToolCallDiffAndUnknownBodies() {
        val message = JSONObject(
            """{"body":{"kind":"message","blocks":[
                {"type":"text","text":"Line 1"},
                {"type":"image-ref","id":"img"},
                {"type":"text","text":null},
                {"type":"text","text":"Line 2"}
            ]}}""",
        )
        assertEquals("Line 1\n\nLine 2", extractItemDetailText(message))

        val blankMessage = JSONObject("""{"body":{"kind":"message","blocks":[{"type":"text","text":"   "},{"type":"image-ref"}]}}""")
        assertNull(extractItemDetailText(blankMessage))

        val toolCall = JSONObject("""{"body":{"kind":"tool-call","output":{"head":"stdout text","truncated":true}}}""")
        assertEquals("stdout text", extractItemDetailText(toolCall))
        assertNull(extractItemDetailText(JSONObject("""{"body":{"kind":"tool-call","output":{"head":"  "}}}""")))
        assertNull(extractItemDetailText(JSONObject("""{"body":{"kind":"tool-call"}}""")))

        val diff = JSONObject("""{"body":{"kind":"diff","patch":{"head":"@@ -1 +1 @@\n-a\n+b"}}}""")
        assertEquals("@@ -1 +1 @@\n-a\n+b", extractItemDetailText(diff))
        assertNull(extractItemDetailText(JSONObject("""{"body":{"kind":"diff","patch":{}}}""")))

        assertNull(extractItemDetailText(JSONObject("""{"body":{"kind":"status","text":"ignored"}}""")))
        assertNull(extractItemDetailText(JSONObject()))
    }

    @Test
    fun parsesSessionMcpResultStatusesServersAndNullOrInvalidEntries() {
        val ok = SessionMcpResult.parse(
            JSONObject(
                """{
                    "status":"ok",
                    "servers":[
                        {"name":"github","status":"connected","source":"user","toolCount":12,"error":null,"canReconnect":true,"canToggle":true,"orcaChange":null},
                        {"name":"linear","status":"failed","source":"project","toolCount":null,"error":"Auth expired","canReconnect":true,"canToggle":false,"orcaChange":"restart-required"},
                        {"name":"playwright","status":"disabled","source":null,"toolCount":0,"error":"   ","canReconnect":false,"canToggle":true,"orcaChange":"enable"},
                        {"name":"sqlite","status":"pending"}
                    ]
                }""",
            ),
        )
        assertEquals("ok", ok.status)
        assertNull(ok.message)
        assertEquals(
            listOf(
                SessionMcpServer("github", "connected", "user", 12, null, canReconnect = true, canToggle = true, orcaChange = null),
                SessionMcpServer("linear", "failed", "project", null, "Auth expired", canReconnect = true, canToggle = false, orcaChange = "restart-required"),
                SessionMcpServer("playwright", "disabled", null, 0, null, canReconnect = false, canToggle = true, orcaChange = "enable"),
                SessionMcpServer("sqlite", "pending", null, null, null, canReconnect = false, canToggle = false, orcaChange = null),
            ),
            ok.servers,
        )

        val notRunning = SessionMcpResult.parse(JSONObject("""{"status":"not-running","servers":[]}"""))
        assertEquals(SessionMcpResult("not-running", emptyList(), null), notRunning)

        val unsupported = SessionMcpResult.parse(JSONObject("""{"status":"unsupported"}"""))
        assertEquals(SessionMcpResult("unsupported", emptyList(), null), unsupported)

        val failed = SessionMcpResult.parse(JSONObject("""{"status":"failed","message":"Provider timed out","servers":null}"""))
        assertEquals(SessionMcpResult("failed", emptyList(), "Provider timed out"), failed)

        val filtered = SessionMcpResult.parse(
            JSONObject()
                .put("status", JSONObject.NULL)
                .put("message", JSONObject.NULL)
                .put(
                    "servers",
                    JSONArray()
                        .put(JSONObject.NULL)
                        .put("not-an-object")
                        .put(JSONObject())
                        .put(JSONObject().put("name", JSONObject.NULL).put("status", "connected"))
                        .put(JSONObject().put("name", "   ").put("status", "connected"))
                        .put(JSONObject().put("name", "no-status").put("status", JSONObject.NULL))
                        .put(
                            JSONObject()
                                .put("name", "bad-fields")
                                .put("status", "connected")
                                .put("source", JSONObject.NULL)
                                .put("toolCount", -3)
                                .put("error", JSONObject.NULL)
                                .put("orcaChange", JSONObject.NULL),
                        )
                        .put(
                            JSONObject()
                                .put("name", "huge-count")
                                .put("status", "connected")
                                .put("toolCount", Long.MAX_VALUE),
                        )
                        .put(
                            JSONObject()
                                .put("name", "nan-count")
                                .put("status", "connected")
                                .put("toolCount", "NaN"),
                        ),
                ),
        )
        assertEquals("failed", filtered.status)
        assertNull(filtered.message)
        assertEquals(
            listOf(
                SessionMcpServer("bad-fields", "connected", null, null, null, canReconnect = false, canToggle = false, orcaChange = null),
                SessionMcpServer("huge-count", "connected", null, null, null, canReconnect = false, canToggle = false, orcaChange = null),
                SessionMcpServer("nan-count", "connected", null, null, null, canReconnect = false, canToggle = false, orcaChange = null),
            ),
            filtered.servers,
        )

        assertNull(SessionMcpServer.parse(JSONObject().put("name", JSONObject.NULL).put("status", "connected")))
        assertNull(SessionMcpServer.parse(JSONObject().put("name", "alpha").put("status", "   ")))
    }

    @Test
    fun parsesSessionCommandsResultKindsAvailabilityPendingAndSlashText() {
        val result = SessionCommandsResult.parse(
            JSONObject(
                """{
                    "commands":[
                        {"name":"review","kind":"command","description":"Review diff","argumentHint":"[target]","builtin":true,"path":"/a/review","unavailableReason":null,"mcp":false},
                        {"name":"/review","kind":"skill","kindUnspecified":false,"description":"Run review skill","mcp":true},
                        {"name":"legacy","kind":"skill","kindUnspecified":true,"unavailableReason":"   "},
                        {"name":"custom","kind":"workflow","unavailableReason":"Disabled by policy"},
                        {"name":"missing-kind"},
                        {"name":"   ","kind":"command"},
                        {"name":"/","kind":"command"},
                        {"kind":"command"}
                    ]
                }""",
            ),
        )
        assertFalse(result.commandsPending)
        assertEquals(
            listOf(
                SessionSlashCommand(
                    name = "review",
                    kind = "command",
                    kindUnspecified = false,
                    description = "Review diff",
                    argumentHint = "[target]",
                    builtin = true,
                    path = "/a/review",
                    unavailableReason = null,
                    mcp = false,
                ),
                SessionSlashCommand(
                    name = "/review",
                    kind = "skill",
                    kindUnspecified = false,
                    description = "Run review skill",
                    mcp = true,
                ),
                SessionSlashCommand(
                    name = "legacy",
                    kind = "skill",
                    kindUnspecified = true,
                    unavailableReason = null,
                ),
                SessionSlashCommand(
                    name = "custom",
                    kind = "command",
                    unavailableReason = "Disabled by policy",
                ),
                SessionSlashCommand(
                    name = "missing-kind",
                    kind = "command",
                ),
            ),
            result.commands,
        )

        val (cmd, skill, unspecifiedSkill, unavailableCmd, missingKind) = result.commands
        assertFalse(cmd.isSkill)
        assertTrue(cmd.isAvailable)
        assertEquals("/review", cmd.slashText)

        assertTrue(skill.isSkill)
        assertTrue(skill.isAvailable)
        assertEquals("/review", skill.slashText)

        assertFalse(unspecifiedSkill.isSkill)
        assertTrue(unspecifiedSkill.isAvailable)

        assertEquals("command", unavailableCmd.kind)
        assertFalse(unavailableCmd.isSkill)
        assertFalse(unavailableCmd.isAvailable)

        assertEquals("command", missingKind.kind)
        assertTrue(missingKind.isAvailable)

        val pending = SessionCommandsResult.parse(
            JSONObject()
                .put("commandsPending", true)
                .put(
                    "commands",
                    JSONArray()
                        .put(JSONObject.NULL)
                        .put("not-an-object")
                        .put(JSONObject().put("name", JSONObject.NULL))
                        .put(JSONObject().put("name", "  //  "))
                        .put(JSONObject().put("name", "help").put("unavailableReason", JSONObject.NULL)),
                ),
        )
        assertTrue(pending.commandsPending)
        assertEquals(listOf(SessionSlashCommand("help", "command")), pending.commands)
        assertTrue(pending.commands.single().isAvailable)
        assertEquals("/help", pending.commands.single().slashText)
    }

    @Test
    fun parsesRewindSupportAndTracksSequence() {
        assertNull(RewindSupport.parse(JSONObject()))

        val fromUsage = RewindSupport.parse(
            JSONObject(
                """{
                    "rewind":{"supported":true,"portable":true,"reason":"  "},
                    "contextUsage":{"contextFloor":{"epoch":"e1","sequence":12}},
                    "threadGoal":{"contextFloor":{"epoch":"e2","sequence":99}}
                }""",
            ),
        )
        assertEquals(RewindSupport(supported = true, portable = true, reason = null, contextFloorEpoch = "e1", contextFloorSequence = 12L), fromUsage)

        val fromGoal = RewindSupport.parse(
            JSONObject(
                """{
                    "rewind":{"supported":false,"reason":"No snapshots"},
                    "threadGoal":{"contextFloor":{"epoch":"e2","sequence":7}}
                }""",
            ),
        )
        assertEquals(RewindSupport(supported = false, portable = false, reason = "No snapshots", contextFloorEpoch = "e2", contextFloorSequence = 7L), fromGoal)

        val state = ChatState()
        assertNull(state.sequence)
        state.apply(JSONObject("""{"type":"snapshot","page":{"epoch":"e1","cursor":{"sequence":10},"items":[],"submissions":[]}}"""))
        assertEquals(10L, state.sequence)
        state.apply(JSONObject("""{"type":"snapshot","page":{"epoch":"e1","sequence":14,"items":[],"submissions":[]}}"""))
        assertEquals(14L, state.sequence)
        state.apply(JSONObject("""{"type":"batch","batch":{"cursor":{"epoch":"e1","sequence":18},"items":[],"submissions":[]}}"""))
        assertEquals(18L, state.sequence)
        // Batch without cursor.sequence preserves existing sequence.
        state.apply(JSONObject("""{"type":"batch","batch":{"items":[],"submissions":[]}}"""))
        assertEquals(18L, state.sequence)
        state.apply(JSONObject("""{"type":"reset","page":{"epoch":"e2","cursor":{"sequence":3},"items":[],"submissions":[]}}"""))
        assertEquals(3L, state.sequence)
        state.apply(JSONObject("""{"type":"reset","page":{"epoch":"e2","items":[],"submissions":[]}}"""))
        assertNull(state.sequence)
    }

    @Test
    fun computesRewindTargetIdsAndSetsLineCanRewind() {
        fun userMsg(id: String, seq: Int, extraBody: String = "", extraItem: String = "") =
            """{"itemId":"$id","revision":1,"sequence":$seq,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"$id"}]$extraBody}$extraItem}"""
        fun openerTurn(turnId: String, seq: Int, userItemId: String) =
            """{"itemId":"$turnId","revision":1,"sequence":$seq,"body":{"kind":"turn","turnId":"$turnId","userItemId":"$userItemId","state":"completed"}}"""

        val noEpoch = ChatState()
        noEpoch.apply(JSONObject("""{"type":"snapshot","page":{"items":[${userMsg("claude:s:u", 1)}],"submissions":[]}}"""))
        assertTrue(noEpoch.rewindTargetIds(RewindSupport(supported = true, portable = true)).isEmpty())

        // contextFloor alone filters at/below sequence when epoch matches, and is ignored on epoch mismatch.
        val floorOnly = ChatState()
        floorOnly.apply(JSONObject("""{"type":"snapshot","page":{"epoch":"e1","items":[${userMsg("u5", 5)},${userMsg("u6", 6)}],"submissions":[]}}"""))
        assertEquals(setOf("u6"), floorOnly.rewindTargetIds(RewindSupport(supported = true, portable = true, contextFloorEpoch = "e1", contextFloorSequence = 5L)))
        assertEquals(setOf("u5", "u6"), floorOnly.rewindTargetIds(RewindSupport(supported = true, portable = true, contextFloorEpoch = "e2", contextFloorSequence = 5L)))

        // contextClear alone raises floor even without contextFloor.
        val clearOnly = ChatState()
        clearOnly.apply(
            JSONObject(
                """{"type":"snapshot","page":{"epoch":"e1","items":[
                    ${userMsg("u-old", 6)},
                    {"itemId":"clr","revision":1,"sequence":7,"body":{"kind":"status","contextClear":{"operationId":"op-1","afterFence":1,"clearedAt":100}}},
                    ${userMsg("u-new", 8)}
                ],"submissions":[]}}""",
            ),
        )
        assertEquals(setOf("u-new"), clearOnly.rewindTargetIds(RewindSupport(supported = true, portable = true)))

        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "items":[
                            ${userMsg("u-before-fork", 8)},
                            {"itemId":"fk","revision":1,"sequence":9,"body":{"kind":"status","presentation":"forked-from"}},
                            ${openerTurn("t-open", 10, "claude:sess:u1")},
                            ${userMsg("claude:sess:u1", 10, extraItem = ""","turnScope":{"kind":"turn","turnItemId":"t-open"}""")},
                            ${userMsg("u-mid-turn", 11, extraItem = ""","turnScope":{"kind":"turn","turnItemId":"t-open"}""")},
                            ${userMsg("u-unknown-scope", 12, extraItem = ""","turnScope":{"kind":"unknown"}""")},
                            ${userMsg("u-auto", 13, extraBody = ""","origin":"automation-run"""")},
                            ${userMsg("u-sub", 14, extraItem = ""","agentId":"helper"""")},
                            ${userMsg("u-from-obj", 15, extraBody = ""","from":{"kind":"agent","senders":[{"name":"Worker"}]}""")},
                            ${userMsg("u-from-str", 16, extraBody = ""","from":"agent"""")},
                            ${userMsg("codex:t:turn:0", 17)},
                            ${userMsg("local-portable", 18)},
                            ${userMsg("u-rejected", 19)},
                            ${userMsg("u-queued", 20)},
                            ${userMsg("u-accepted-mapped", 21)},
                            ${userMsg("claude:sess:", 22)},
                            ${userMsg("codex:t:turn:-1", 23)},
                            ${row("a-reply", 24, says("Done"), "t-open")}
                        ],
                        "submissions":[
                            {"clientMessageId":"u-rejected","state":"rejected"},
                            {"clientMessageId":"u-queued","dispatchState":"pending","handoverRecorded":true},
                            {"clientMessageId":"u-accepted-mapped","dispatchState":"accepted","providerItemId":"claude:sess:mapped"}
                        ]
                    }
                }""",
            ),
        )

        val portableSupport = RewindSupport(supported = true, portable = true, contextFloorEpoch = "e1", contextFloorSequence = 5L)
        assertTrue(state.rewindTargetIds(null).isEmpty())
        assertTrue(state.rewindTargetIds(portableSupport.copy(supported = false)).isEmpty())
        assertEquals(
            setOf("claude:sess:u1", "codex:t:turn:0", "local-portable", "u-accepted-mapped", "claude:sess:", "codex:t:turn:-1"),
            state.rewindTargetIds(portableSupport),
        )

        val nonPortable = portableSupport.copy(portable = false)
        assertEquals(
            setOf("claude:sess:u1", "codex:t:turn:0", "u-accepted-mapped"),
            state.rewindTargetIds(nonPortable),
        )

        // Line.canRewind is set strictly on "You" lines whose itemId is in rewindTargets.
        val targets = setOf("local-portable", "u-from-obj", "a-reply")
        val lines = state.lines("Bot", limit = 20, rewindTargets = targets)
        val byId = lines.associateBy { it.itemId }
        assertTrue(byId.getValue("local-portable").canRewind)
        assertFalse(byId.getValue("claude:sess:u1").canRewind)
        assertFalse(byId.getValue("u-from-obj").canRewind)
        assertFalse(byId.getValue("a-reply").canRewind)
    }

    @Test
    fun snapshotAndResetTrackLiveCursorWindowCursorsAndHasOlder() {
        val state = ChatState()
        assertFalse(state.hasOlder)
        assertNull(state.oldestCursor)

        // Prefers liveCursor over window.nextCursor, cursor, and sequence; uses window.oldest for oldestCursor.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "liveCursor":{"epoch":"e1","sequence":50},
                        "window":{"oldest":{"epoch":"e1","sequence":12},"nextCursor":{"epoch":"e1","sequence":40}},
                        "cursor":{"epoch":"e1","sequence":30},
                        "sequence":20,
                        "items":[${row("m-15", 15, says("Hello"))}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(50L, state.sequence)
        assertEquals(JournalCursor("e1", 12L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Falls back to window.nextCursor for sequence, and min item sequence + epoch for oldestCursor.
        state.apply(
            JSONObject(
                """{
                    "type":"reset",
                    "page":{
                        "epoch":"e2",
                        "hasOlder":true,
                        "window":{"nextCursor":{"epoch":"e2","sequence":40}},
                        "cursor":{"epoch":"e2","sequence":30},
                        "sequence":20,
                        "items":[${row("m-25", 25, says("B"))},${row("m-18", 18, says("A"))}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(40L, state.sequence)
        assertEquals(JournalCursor("e2", 18L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Falls back to window.nextCursor for oldestCursor when window.oldest and items are absent.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e2",
                        "hasOlder":true,
                        "window":{"nextCursor":{"epoch":"e2","sequence":35}},
                        "items":[],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(35L, state.sequence)
        assertEquals(JournalCursor("e2", 35L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Missing oldestCursor forces hasOlder to false even when page.hasOlder is true.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e2",
                        "hasOlder":true,
                        "items":[],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertNull(state.oldestCursor)
        assertFalse(state.hasOlder)

        // Subagent contextClear does NOT suppress hasOlder; root contextClear DOES (snapshot and batch).
        val subClear = """{"itemId":"sub-clr","revision":1,"sequence":12,"agentId":"helper","body":{"kind":"status","contextClear":{"operationId":"op-sub","afterFence":1,"clearedAt":100}}}"""
        val rootClear = """{"itemId":"root-clr","revision":1,"sequence":13,"body":{"kind":"status","contextClear":{"operationId":"op-root","afterFence":2,"clearedAt":200}}}"""
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e3",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e3","sequence":10}},
                        "items":[$subClear],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertTrue(state.hasOlder)

        state.apply(JSONObject("""{"type":"batch","batch":{"items":[$rootClear],"submissions":[]}}"""))
        assertFalse(state.hasOlder)

        state.apply(
            JSONObject(
                """{
                    "type":"reset",
                    "page":{
                        "epoch":"e4",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e4","sequence":10}},
                        "items":[$rootClear],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertFalse(state.hasOlder)
    }

    @Test
    fun applyOlderPageMergesWithGuardsAndUpdatesRewindTargets() {
        fun userMsg(id: String, seq: Int, rev: Int = 1, text: String = id) =
            """{"itemId":"$id","revision":$rev,"sequence":$seq,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"$text"}]}}"""

        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "liveCursor":{"epoch":"e1","sequence":20},
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[
                            ${userMsg("u-10", 10, rev = 2, text = "Live v2")},
                            ${row("a-11", 11, says("Reply v1"))},
                            ${row("drop-me", 12, says("Temporary"))}
                        ],
                        "submissions":[
                            {"clientMessageId":"c-live","dispatchState":"accepted","submittedSequence":10,"providerItemId":"u-10"}
                        ]
                    }
                }""",
            ),
        )
        // Rejects ok:false (e.g. epoch_changed).
        assertFalse(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 10L,
                result = JSONObject("""{"ok":false,"error":"epoch_changed"}"""),
            ),
        )
        // Rejects missing page.
        assertFalse(state.applyOlderPage("e1", 10L, JSONObject("""{"ok":true}""")))
        // Rejects epoch mismatch against state and page.
        assertFalse(state.applyOlderPage("e2", 10L, JSONObject("""{"ok":true,"page":{"epoch":"e2","items":[],"submissions":[]}}""")))
        assertFalse(state.applyOlderPage("e1", 10L, JSONObject("""{"ok":true,"page":{"epoch":"e2","items":[],"submissions":[]}}""")))
        // Rejects moved anchor (currentOldestSeq = 10 > requestedSeq = 9).
        assertFalse(
            state.applyOlderPage(
                "e1",
                9L,
                JSONObject("""{"ok":true,"page":{"epoch":"e1","hasOlder":true,"window":{"oldest":{"epoch":"e1","sequence":5}},"items":[${userMsg("u-5", 5)}],"submissions":[]}}"""),
            ),
        )
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Applies valid older page: guards revisions, removes removedItemIds, does not regress live submission.
        val applied = state.applyOlderPage(
            requestedEpoch = "e1",
            requestedSeq = 10L,
            result = JSONObject(
                """{
                    "ok":true,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":5}},
                        "items":[
                            ${userMsg("claude:sess:u5", 5, rev = 1, text = "Older prompt")},
                            ${userMsg("u-10", 10, rev = 1, text = "Stale v1")},
                            {"itemId":"a-11","revision":3,"sequence":11,"turnScope":{"kind":"turn","turnItemId":"t"},"body":${says("Reply v3")}}
                        ],
                        "removedItemIds":["drop-me"],
                        "submissions":[
                            {"clientMessageId":"c-live","dispatchState":"rejected","reason":"stale"},
                            {"clientMessageId":"c-old","dispatchState":"accepted","submittedSequence":5,"providerItemId":"claude:sess:u5"}
                        ]
                    }
                }""",
            ),
        )
        assertTrue(applied)
        assertEquals(JournalCursor("e1", 5L), state.oldestCursor)
        assertTrue(state.hasOlder)
        assertTrue(state.knows("c-old"))
        assertFalse(state.progressOf("c-live") is Progress.Failed)
        assertEquals(
            listOf("Older prompt", "Live v2", "Reply v3"),
            state.lines("Bot", limit = 10).map { it.text },
        )
        // Rewind targets include eligible older user message under both portable and non-portable support.
        assertTrue("claude:sess:u5" in state.rewindTargetIds(RewindSupport(supported = true, portable = true)))
        assertTrue("claude:sess:u5" in state.rewindTargetIds(RewindSupport(supported = true, portable = false)))

        // Falls back to window.nextCursor when window.oldest is omitted, and advances cursor.
        val fallbackApplied = state.applyOlderPage(
            requestedEpoch = "e1",
            requestedSeq = 5L,
            result = JSONObject(
                """{
                    "ok":true,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"nextCursor":{"epoch":"e1","sequence":3}},
                        "items":[${userMsg("u-3", 3, rev = 1, text = "Earlier")}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertTrue(fallbackApplied)
        assertEquals(JournalCursor("e1", 3L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Stalled cursor (candidate.sequence >= requestedSeq) stops hasOlder to avoid infinite loop.
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 3L,
                result = JSONObject(
                    """{
                        "ok":true,
                        "page":{
                            "epoch":"e1",
                            "hasOlder":true,
                            "window":{"oldest":{"epoch":"e1","sequence":3}},
                            "items":[],
                            "submissions":[]
                        }
                    }""",
                ),
            ),
        )
        assertFalse(state.hasOlder)

        // Root contextClear arriving in an older page suppresses hasOlder even when cursor moves back.
        val withClear = ChatState()
        withClear.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[${userMsg("u-10", 10)}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        val rootClear = """{"itemId":"clr","revision":1,"sequence":6,"body":{"kind":"status","contextClear":{"operationId":"op-1","afterFence":1,"clearedAt":100}}}"""
        assertTrue(
            withClear.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 10L,
                result = JSONObject(
                    """{
                        "ok":true,
                        "page":{
                            "epoch":"e1",
                            "hasOlder":true,
                            "window":{"oldest":{"epoch":"e1","sequence":5}},
                            "items":[${userMsg("u-5", 5)},$rootClear],
                            "submissions":[]
                        }
                    }""",
                ),
            ),
        )
        assertEquals(JournalCursor("e1", 5L), withClear.oldestCursor)
        assertFalse(withClear.hasOlder)
    }

    @Test
    fun batchRemovingOldestItemAdvancesOldestCursorSoOlderPageStillApplies() {
        fun userMsg(id: String, seq: Int, text: String = id) =
            """{"itemId":"$id","revision":1,"sequence":$seq,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"$text"}]}}"""

        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[${userMsg("u-10", 10)},${userMsg("u-12", 12)},${userMsg("u-15", 15)}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)

        // Removing a non-oldest item keeps oldestCursor intact.
        state.apply(JSONObject("""{"type":"batch","batch":{"items":[],"removedItemIds":["u-15"],"submissions":[]}}"""))
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)

        // Removing the oldest item advances oldestCursor to the new minimum item sequence.
        state.apply(JSONObject("""{"type":"batch","batch":{"items":[],"removedItemIds":["u-10"],"submissions":[]}}"""))
        assertEquals(JournalCursor("e1", 12L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Subsequent applyOlderPage at the advanced cursor succeeds instead of wedging.
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 12L,
                result = JSONObject(
                    """{
                        "ok":true,
                        "page":{
                            "epoch":"e1",
                            "hasOlder":false,
                            "window":{"oldest":{"epoch":"e1","sequence":8}},
                            "items":[${userMsg("u-8", 8, "Loaded older")}],
                            "submissions":[]
                        }
                    }""",
                ),
            ),
        )
        assertEquals(JournalCursor("e1", 8L), state.oldestCursor)
        assertEquals(listOf("Loaded older", "u-12"), state.lines("Bot", limit = 10).map { it.text })
    }

    @Test
    fun snapshotAndResetIgnoreMismatchedEpochCursors() {
        val state = ChatState()
        // Mismatched liveCursor, window.nextCursor, and window.oldest are ignored; matching cursor and item min seq win.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "liveCursor":{"epoch":"e2","sequence":99},
                        "window":{"oldest":{"epoch":"e2","sequence":2},"nextCursor":{"epoch":"e2","sequence":88}},
                        "cursor":{"epoch":"e1","sequence":20},
                        "items":[${row("m-15", 15, says("Stay"))}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(20L, state.sequence)
        assertEquals(JournalCursor("e1", 15L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // On reset with no items and only mismatched window cursors, oldestCursor is null and hasOlder is false;
        // mismatched page.cursor falls back to page.sequence.
        state.apply(
            JSONObject(
                """{
                    "type":"reset",
                    "page":{
                        "epoch":"e3",
                        "hasOlder":true,
                        "liveCursor":{"epoch":"e1","sequence":77},
                        "window":{"oldest":{"epoch":"e1","sequence":5},"nextCursor":{"epoch":"e1","sequence":66}},
                        "cursor":{"epoch":"e1","sequence":55},
                        "sequence":12,
                        "items":[],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(12L, state.sequence)
        assertNull(state.oldestCursor)
        assertFalse(state.hasOlder)

        // Null-epoch liveCursor is still accepted when page.epoch is set.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e4",
                        "hasOlder":true,
                        "liveCursor":{"sequence":42},
                        "window":{"nextCursor":{"epoch":"e4","sequence":40}},
                        "items":[],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(42L, state.sequence)
        assertEquals(JournalCursor("e4", 40L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // When page.epoch is omitted (null), cursors carrying an epoch are still accepted.
        state.apply(
            JSONObject(
                """{
                    "type":"reset",
                    "page":{
                        "hasOlder":true,
                        "liveCursor":{"epoch":"e5","sequence":30},
                        "window":{"oldest":{"epoch":"e5","sequence":10}},
                        "items":[],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(30L, state.sequence)
        assertEquals(JournalCursor("e5", 10L), state.oldestCursor)
        assertTrue(state.hasOlder)
    }

    @Test
    fun applyOlderPageDoesNotOverwriteLiveItemAtEqualRevision() {
        fun userMsg(id: String, seq: Int, rev: Int, text: String) =
            """{"itemId":"$id","revision":$rev,"sequence":$seq,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"$text"}]}}"""

        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[
                            ${userMsg("u-10", 10, rev = 2, text = "Live equal")},
                            ${userMsg("u-11", 11, rev = 2, text = "Live older rev")}
                        ],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 10L,
                result = JSONObject(
                    """{
                        "ok":true,
                        "page":{
                            "epoch":"e1",
                            "hasOlder":false,
                            "window":{"oldest":{"epoch":"e1","sequence":9}},
                            "items":[
                                ${userMsg("u-10", 10, rev = 2, text = "Older equal")},
                                ${userMsg("u-11", 11, rev = 3, text = "Older higher rev")}
                            ],
                            "submissions":[]
                        }
                    }""",
                ),
            ),
        )
        assertEquals(
            listOf("Live equal", "Older higher rev"),
            state.lines("Bot", limit = 10).map { it.text },
        )
    }

    @Test
    fun batchEpochChangeClearsOldestCursorAndHasOlder() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[${row("m-10", 10, says("Hello"))}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals("e1", state.epoch)
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Same epoch or missing cursor.epoch preserves oldestCursor and hasOlder.
        state.apply(JSONObject("""{"type":"batch","batch":{"items":[],"submissions":[]}}"""))
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)
        assertTrue(state.hasOlder)
        state.apply(JSONObject("""{"type":"batch","batch":{"cursor":{"epoch":"e1","sequence":11},"items":[],"submissions":[]}}"""))
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Epoch change clears oldestCursor and hasOlder and updates epoch.
        state.apply(JSONObject("""{"type":"batch","batch":{"cursor":{"epoch":"e2","sequence":12},"items":[],"submissions":[]}}"""))
        assertEquals("e2", state.epoch)
        assertNull(state.oldestCursor)
        assertFalse(state.hasOlder)
    }

    @Test
    fun batchEpochChangeClearsOldestCursorWhenSnapshotEpochOmitted() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[${row("m-10", 10, says("Hello"))}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertNull(state.epoch)
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Matching cursor epoch preserves oldestCursor and hasOlder.
        state.apply(JSONObject("""{"type":"batch","batch":{"cursor":{"epoch":"e1","sequence":11},"items":[],"submissions":[]}}"""))
        assertEquals("e1", state.epoch)
        assertEquals(JournalCursor("e1", 10L), state.oldestCursor)
        assertTrue(state.hasOlder)

        // Fresh snapshot with omitted page.epoch followed by a different batch cursor epoch clears pagination state.
        val omitted = ChatState()
        omitted.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[${row("m-10", 10, says("Hello"))}],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertNull(omitted.epoch)
        assertEquals(JournalCursor("e1", 10L), omitted.oldestCursor)
        assertTrue(omitted.hasOlder)

        omitted.apply(JSONObject("""{"type":"batch","batch":{"cursor":{"epoch":"e2","sequence":12},"items":[],"submissions":[]}}"""))
        assertEquals("e2", omitted.epoch)
        assertNull(omitted.oldestCursor)
        assertFalse(omitted.hasOlder)
    }

    @Test
    fun queuedMoveErrorAcceptsMovedAndUnchangedOnly() {
        assertNull(queuedMoveError(JSONObject("""{"ok":true,"value":{"status":"moved"}}""")))
        assertNull(queuedMoveError(JSONObject("""{"ok":true,"value":{"status":"unchanged"}}""")))
        assertEquals("Queue changed. Try again.", queuedMoveError(JSONObject("""{"ok":true,"value":{"status":"stale"}}""")))
        assertEquals("Queue changed. Try again.", queuedMoveError(JSONObject("""{"ok":true,"value":{"status":"gone"}}""")))
        assertEquals("Queue changed. Try again.", queuedMoveError(JSONObject("""{"ok":true}""")))
    }

    @Test
    fun parsePromptItemParsesSubagentPromptWhenTurnIsAbsentFromChatState() {
        val subApproval = JSONObject(
            row("sub-p", 20, approval(yesNo), turn = "missing-sub-turn", extra = ""","agentId":"helper""""),
        )
        assertEquals(
            Prompt.Approve(Approval("sub-p", 2, "Run command", "rm file", "yes", "no")),
            parsePromptItem(subApproval),
        )

        val subQuestion = JSONObject(
            row(
                "sub-q",
                21,
                """{"kind":"question","question":"Continue?","options":[{"id":"y","label":"Yes"}],"resolution":{"state":"pending"}}""",
                turn = "missing-sub-turn",
                extra = ""","agentId":"helper"""",
            ),
        )
        assertEquals(
            Prompt.Question("sub-q", 2, listOf(Ask("Continue?", listOf(Ask.Option("Yes", id = "y")), multi = false, canSpeak = false, id = "q1"))),
            parsePromptItem(subQuestion),
        )

        // Legacy chat.prompt() still suppresses prompts for ended turns, while parsePromptItem does not.
        batch("${turn("ended-t", 11, "interrupted")},${row("sub-p", 20, approval(yesNo), turn = "ended-t", extra = ""","agentId":"helper"""")}")
        assertNull(chat.prompt())
        assertEquals(
            Prompt.Approve(Approval("sub-p", 2, "Run command", "rm file", "yes", "no")),
            parsePromptItem(JSONObject(row("sub-p", 20, approval(yesNo), turn = "ended-t", extra = ""","agentId":"helper""""))),
        )
    }

    @Test
    fun isRetainablePromptItemChecksShortenedKindSubjectAndPendingState() {
        val questionBody = """{"kind":"question","question":"Continue?","options":[{"id":"y","label":"Yes"}],"resolution":{"state":"pending"}}"""
        assertTrue(isRetainablePromptItem(JSONObject(row("q", 1, questionBody))))
        assertFalse(isRetainablePromptItem(JSONObject(row("q-short", 1, questionBody, extra = ""","shortened":true"""))))

        assertTrue(isRetainablePromptItem(JSONObject(row("a-none", 1, approval(yesNo)))))
        assertTrue(isRetainablePromptItem(JSONObject(row("a-null", 1, approval(yesNo, ""","subject":null""")))))
        assertTrue(isRetainablePromptItem(JSONObject(row("a-plan", 1, approval(yesNo, ""","subject":{"kind":"plan"}""")))))
        assertFalse(isRetainablePromptItem(JSONObject(row("a-cmd", 1, approval(yesNo, ""","subject":{"kind":"command"}""")))))
        assertFalse(isRetainablePromptItem(JSONObject(row("a-short", 1, approval(yesNo), extra = ""","shortened":true"""))))

        val resolved = """{"kind":"approval","title":"Run","options":$yesNo,"resolution":{"state":"resolved"}}"""
        assertFalse(isRetainablePromptItem(JSONObject(row("a-done", 1, resolved))))
        val noResolution = """{"kind":"question","question":"Continue?","options":[{"id":"y","label":"Yes"}]}"""
        assertFalse(isRetainablePromptItem(JSONObject(row("q-no-res", 1, noResolution))))
        val otherKind = """{"kind":"unknown","resolution":{"state":"pending"}}"""
        assertFalse(isRetainablePromptItem(JSONObject(row("other", 1, otherKind))))
        assertFalse(isRetainablePromptItem(JSONObject("""{"itemId":"no-body","revision":1,"sequence":1}""")))
    }

    @Test
    fun hasRetainablePendingPromptFollowsPendingSelectionAndRetainability() {
        assertFalse(chat.hasRetainablePendingPrompt())

        batch("${turn("t", 11, "running")},${row("p", 12, approval(yesNo))}")
        assertTrue(chat.hasRetainablePendingPrompt())

        batch(row("p", 12, approval(yesNo, ""","subject":{"kind":"plan"}""")))
        assertTrue(chat.hasRetainablePendingPrompt())

        batch(row("p", 12, approval(yesNo, ""","subject":{"kind":"command"}""")))
        assertFalse(chat.hasRetainablePendingPrompt())

        batch(row("p", 12, approval(yesNo), extra = ""","shortened":true"""))
        assertFalse(chat.hasRetainablePendingPrompt())

        batch(row("p", 12, """{"kind":"question","question":"Ok?","options":[{"id":"y","label":"Yes"}],"resolution":{"state":"pending"}}"""))
        assertTrue(chat.hasRetainablePendingPrompt())

        batch(turn("t", 11, "interrupted"))
        assertFalse(chat.hasRetainablePendingPrompt())
    }

    @Test
    fun isSubagentTreatsEmptyAgentIdAsSubagentAndNullOrAbsentAsRoot() {
        assertFalse(JSONObject("""{"itemId":"r1"}""").isSubagent())
        assertFalse(JSONObject("""{"itemId":"r2","agentId":null}""").isSubagent())
        assertTrue(JSONObject("""{"itemId":"s1","agentId":""}""").isSubagent())
        assertTrue(JSONObject("""{"itemId":"s2","agentId":"helper"}""").isSubagent())

        batch("${row("root", 12, says("Root"))},${row("empty-agent", 13, says("Sub"), extra = ",\"agentId\":\"\"")}")
        assertEquals(listOf(Line("Bot", "Root", itemId = "root")), chat.lines("Bot"))
    }

    @Test
    fun canonicalFloatMatchesDoubleConversion() {
        assertEquals(Mutations.canonical(0.1f.toDouble()), Mutations.canonical(0.1f))
        assertEquals(Mutations.canonical(3.0), Mutations.canonical(3.0f))
    }

    @Test
    fun linesPopulateImageRefPicturesAndKeepImageOnlyMessages() {
        val state = ChatState()
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put(
                    "page",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("itemId", "img-1")
                                        .put("sequence", 1)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "user")
                                                .put(
                                                    "blocks",
                                                    JSONArray()
                                                        .put(JSONObject().put("type", "image-ref").put("path", "/tmp/shot.png").put("alt", "Screenshot"))
                                                        .put(JSONObject().put("type", "image-ref").put("path", "/tmp/dir/chart.webp").put("name", "Chart"))
                                                        .put(JSONObject().put("type", "image-ref").put("path", "/tmp/raw.png"))
                                                        .put(JSONObject().put("type", "image-ref").put("path", "   "))
                                                        .put(JSONObject().put("type", "image-ref").put("url", "https://example.com/x.png")),
                                                ),
                                        ),
                                ),
                        )
                        .put("submissions", JSONArray()),
                ),
        )
        val lines = state.lines("Bot")
        assertEquals(1, lines.size)
        assertEquals("", lines[0].text)
        assertEquals(
            listOf(
                Picture("/tmp/shot.png", "Screenshot"),
                Picture("/tmp/dir/chart.webp", "Chart"),
                Picture("/tmp/raw.png", "raw.png"),
            ),
            lines[0].pictures,
        )
    }

    @Test
    fun linesExtractCommittedTextAttachmentsOutsideCodeAndStripTokens() {
        val dir = "/tmp/agent-session-attachments/0b0f1c2d-3e4f-4a5b-8c6d-7e8f9a0b1c2d"
        val notes = "$dir/notes.txt"
        val spaced = "$dir/my report.md"
        val paste = "$dir/orca-paste-1234.txt"
        val svg = "$dir/diagram.svg"
        val dotfile = "$dir/.gitignore"
        val part = "$dir/.upload.part"
        val png = "$dir/image.png"
        val pdf = "$dir/doc.pdf"
        val zip = "$dir/archive.zip"
        val bin = "$dir/tool.bin"
        val fenced = "$dir/in-fence.txt"
        val inline = "$dir/in-inline.txt"
        val doubleTick = "$dir/in-double.txt"

        val msg = listOf(
            "Check @$notes and @\"$spaced\" and @'$paste' plus @$svg @$dotfile",
            "Duplicates @$notes ignored; junk @$part @$png @$pdf @$zip @$bin stay inline.",
            "Inline `@$inline` and ``@$doubleTick`` stay untouched.",
            "```txt",
            "@$fenced",
            "```",
            "Unclosed @\" and @' safe.",
        ).joinToString("\n")

        val state = ChatState()
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put(
                    "page",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("itemId", "att-1")
                                        .put("sequence", 1)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "user")
                                                .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", msg))),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "att-only")
                                        .put("sequence", 2)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "assistant")
                                                .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", "@$notes"))),
                                        ),
                                ),
                        )
                        .put("submissions", JSONArray()),
                ),
        )

        val lines = state.lines("Bot")
        assertEquals(2, lines.size)

        val first = lines[0]
        assertEquals(
            listOf(
                TextAttachmentRef(notes, "notes.txt"),
                TextAttachmentRef(spaced, "my report.md"),
                TextAttachmentRef(paste, "Pasted text"),
                TextAttachmentRef(svg, "diagram.svg"),
                TextAttachmentRef(dotfile, ".gitignore"),
            ),
            first.textAttachments,
        )
        assertFalse(first.text.contains(notes))
        assertFalse(first.text.contains(spaced))
        assertTrue(first.text.contains("@$part"))
        assertTrue(first.text.contains("@$png"))
        assertTrue(first.text.contains("@$pdf"))
        assertTrue(first.text.contains("@$zip"))
        assertTrue(first.text.contains("@$bin"))
        assertTrue(first.text.contains("`@$inline`"))
        assertTrue(first.text.contains("``@$doubleTick``"))
        assertTrue(first.text.contains("@$fenced"))
        assertTrue(first.text.contains("Unclosed @\" and @' safe."))

        val only = lines[1]
        assertEquals("", only.text)
        assertEquals(listOf(TextAttachmentRef(notes, "notes.txt")), only.textAttachments)
    }

    @Test
    fun stalledAutomationRunsMarksSentAgainOnlyForLaterMatchingMessage() {
        val state = ChatState()
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put(
                    "page",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("itemId", "msg-before")
                                        .put("sequence", 1)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "user")
                                                .put("automationRun", JSONObject().put("runId", "run-early")),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "stalled-1")
                                        .put("sequence", 2)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "automation-run-not-started")
                                                .put(
                                                    "run",
                                                    JSONObject()
                                                        .put("runId", "run-early")
                                                        .put("automation", JSONObject().put("id", "a1").put("name", "Early")),
                                                )
                                                .put("error", "Offline")
                                                .put("text", "Check PRs")
                                                .put("at", 1000L),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "stalled-2")
                                        .put("sequence", 3)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "automation-run-not-started")
                                                .put(
                                                    "run",
                                                    JSONObject()
                                                        .put("runId", "run-retried")
                                                        .put("automation", JSONObject().put("id", "a2").put("name", "Daily")),
                                                )
                                                .put("error", "Busy")
                                                .put("text", "Run triage")
                                                .put("at", 2000L),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "stalled-sub")
                                        .put("sequence", 4)
                                        .put("agentId", "helper")
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "automation-run-not-started")
                                                .put("run", JSONObject().put("runId", "run-sub")),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "msg-after")
                                        .put("sequence", 5)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "user")
                                                .put("automationRun", JSONObject().put("runId", "run-retried")),
                                        ),
                                ),
                        )
                        .put("submissions", JSONArray()),
                ),
        )

        assertEquals(
            listOf(
                StalledAutomationRun(
                    itemId = "stalled-1",
                    runId = "run-early",
                    automationName = "Early",
                    error = "Offline",
                    text = "Check PRs",
                    at = 1000L,
                    sentAgain = false,
                ),
                StalledAutomationRun(
                    itemId = "stalled-2",
                    runId = "run-retried",
                    automationName = "Daily",
                    error = "Busy",
                    text = "Run triage",
                    at = 2000L,
                    sentAgain = true,
                ),
            ),
            state.stalledAutomationRuns(),
        )
    }

    @Test
    fun botOfferCardsAndBotRequestCardsParseAllPresentations() {
        val state = ChatState()
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put(
                    "page",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("itemId", "off-conn")
                                        .put("sequence", 1)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "status")
                                                .put("presentation", "connector-offer")
                                                .put("text", "Ops asks to connect GitHub (acme).")
                                                .put(
                                                    "connectorOffer",
                                                    JSONObject()
                                                        .put("botId", "bot-1")
                                                        .put("source", "github")
                                                        .put("workspace", "acme"),
                                                ),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "off-create")
                                        .put("sequence", 2)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "status")
                                                .put("presentation", "bot-create-offer")
                                                .put("text", "Fallback create text")
                                                .put(
                                                    "botCreateOfferWithAgent",
                                                    JSONObject()
                                                        .put("botId", "bot-2")
                                                        .put("offerId", "o-2")
                                                        .put(
                                                            "proposal",
                                                            JSONObject()
                                                                .put("name", "Triage")
                                                                .put("purpose", "Triages issues")
                                                                .put("agent", "codex"),
                                                        ),
                                                ),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "off-import")
                                        .put("sequence", 3)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "status")
                                                .put("presentation", "bot-import-plan")
                                                .put("text", "Import plan: Molty from OpenClaw")
                                                .put(
                                                    "botImportPlan",
                                                    JSONObject()
                                                        .put("botId", "bot-3")
                                                        .put("app", "OpenClaw")
                                                        .put("name", "Molty")
                                                        .put("items", JSONArray()),
                                                ),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "off-sub")
                                        .put("sequence", 4)
                                        .put("agentId", "helper")
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "status")
                                                .put("presentation", "bot-import-plan")
                                                .put("botImportPlan", JSONObject().put("botId", "b").put("app", "A").put("name", "N")),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "req-local")
                                        .put("sequence", 5)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "status")
                                                .put("presentation", "bot-request")
                                                .put("text", "Asked Ops: Status?")
                                                .put(
                                                    "botRequest",
                                                    JSONObject()
                                                        .put("toBotId", "bot-9")
                                                        .put("toBotName", "Ops")
                                                        .put("purpose", "question")
                                                        .put("subject", "Status?")
                                                        .put("messageId", "mail-1"),
                                                ),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "req-client")
                                        .put("sequence", 6)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "status")
                                                .put("presentation", "bot-request")
                                                .put("text", "Not sent to Desk on Laptop: Fix CI")
                                                .put(
                                                    "botRequest",
                                                    JSONObject()
                                                        .put("toBotId", "bot-10")
                                                        .put("toBotName", "Desk")
                                                        .put("purpose", "handoff")
                                                        .put("subject", "Fix CI")
                                                        .put("refusal", "offline")
                                                        .put("client", JSONObject().put("installationId", "inst-1").put("computer", "Laptop")),
                                                ),
                                        ),
                                ),
                        )
                        .put("submissions", JSONArray()),
                ),
        )

        assertEquals(
            listOf(
                BotOfferCard(
                    itemId = "off-conn",
                    presentation = "connector-offer",
                    botId = "bot-1",
                    title = "Connect GitHub (acme)",
                    summary = "Ops asks to connect GitHub (acme).",
                    canImportAccept = false,
                ),
                BotOfferCard(
                    itemId = "off-create",
                    presentation = "bot-create-offer",
                    botId = "bot-2",
                    title = "Create bot · Triage",
                    summary = "Triages issues",
                    canImportAccept = false,
                ),
                BotOfferCard(
                    itemId = "off-import",
                    presentation = "bot-import-plan",
                    botId = "bot-3",
                    title = "Import Molty from OpenClaw",
                    summary = "Import plan: Molty from OpenClaw",
                    canImportAccept = true,
                ),
            ),
            state.botOfferCards(),
        )

        assertEquals(
            listOf(
                BotRequestCard(
                    itemId = "req-local",
                    messageId = "mail-1",
                    toBotName = "Ops",
                    purpose = "question",
                    subject = "Status?",
                    text = "Asked Ops: Status?",
                    refusal = null,
                    onClient = false,
                ),
                BotRequestCard(
                    itemId = "req-client",
                    messageId = null,
                    toBotName = "Desk",
                    purpose = "handoff",
                    subject = "Fix CI",
                    text = "Not sent to Desk on Laptop: Fix CI",
                    refusal = "offline",
                    onClient = true,
                ),
            ),
            state.botRequestCards(),
        )
    }

    @Test
    fun handedOffIdsIgnoreDispatchStateRejectedWhileHidingAcceptedPendingAndUnknown() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":1,
                    "page":{
                        "items":[],
                        "submissions":[
                            {"clientMessageId":"c-d-rej","dispatchState":"rejected","queuedMessageId":"q1"},
                            {"clientMessageId":"c-s-rej","state":"rejected","queuedMessageId":"q-state-rej"},
                            {"clientMessageId":"c-acc","dispatchState":"accepted","queuedMessageId":"q-acc"},
                            {"clientMessageId":"c-pend","dispatchState":"pending","queuedMessageId":"q-pend"},
                            {"clientMessageId":"c-unk","dispatchState":"unknown","queuedMessageId":"q-unk"}
                        ],
                        "queuedMessages":[
                            {"messageId":"q1","position":0,"state":"waiting","body":{"blocks":[{"type":"text","text":"Retry me"}]}},
                            {"messageId":"q-state-rej","position":1,"state":"waiting","body":{"blocks":[{"type":"text","text":"Legacy rejected"}]}},
                            {"messageId":"q-acc","position":2,"state":"waiting","body":{"blocks":[{"type":"text","text":"Accepted"}]}},
                            {"messageId":"q-pend","position":3,"state":"waiting","body":{"blocks":[{"type":"text","text":"Pending"}]}},
                            {"messageId":"q-unk","position":4,"state":"waiting","body":{"blocks":[{"type":"text","text":"Unknown"}]}}
                        ]
                    }
                }""",
            ),
        )
        assertEquals(listOf("q1", "q-state-rej"), state.queuedMessages.map { it.messageId })
    }

    @Test
    fun progressOfHandlesNotAnsweredEvictedTurnStalePendingAndFreshAccepted() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":4,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[${row("m-10", 10, says("Recent"))}],
                        "submissions":[
                            {"clientMessageId":"stopped","dispatchState":"accepted","notAnswered":"stop","submittedSequence":10},
                            {"clientMessageId":"closed","dispatchState":"accepted","notAnswered":"close","submittedSequence":10},
                            {"clientMessageId":"answered-old","dispatchState":"accepted","submittedSequence":1,"answeredInTurn":{"turnItemId":"t-evicted"}},
                            {"clientMessageId":"stale-pending","dispatchState":"pending","fence":3},
                            {"clientMessageId":"handover-pending","dispatchState":"pending","fence":2,"handoverRecorded":true},
                            {"clientMessageId":"current-pending","dispatchState":"pending","fence":4},
                            {"clientMessageId":"fresh-accepted","dispatchState":"accepted","submittedSequence":20}
                        ]
                    }
                }""",
            ),
        )
        assertTrue(state.hasOlder)
        assertFalse(state.working)
        assertEquals(Progress.Failed("Stopped before replying"), state.progressOf("stopped"))
        assertEquals(Progress.Failed("Closed before replying"), state.progressOf("closed"))
        assertEquals(Progress.Done("Finished"), state.progressOf("answered-old"))
        assertEquals(
            Progress.Failed("Delivery not confirmed. Check Orca before trying again."),
            state.progressOf("stale-pending"),
        )
        assertEquals(Progress.Working, state.progressOf("handover-pending"))
        assertEquals(Progress.Working, state.progressOf("current-pending"))
        assertEquals(Progress.Working, state.progressOf("fresh-accepted"))
    }

    @Test
    fun runningAndPendingPromptPreferLiveItemsOverOlderPageItems() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":2,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "window":{"oldest":{"epoch":"e1","sequence":20}},
                        "items":[
                            {"itemId":"t-live","revision":1,"sequence":20,"body":{"kind":"turn","turnId":"live-turn","state":"running"}},
                            ${row("p-live", 21, approval(yesNo), turn = "t-live")}
                        ],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 20L,
                result = JSONObject(
                    """{
                        "ok":true,
                        "page":{
                            "epoch":"e1",
                            "hasOlder":false,
                            "window":{"oldest":{"epoch":"e1","sequence":5}},
                            "items":[
                                {"itemId":"t-old","revision":1,"sequence":5,"body":{"kind":"turn","turnId":"old-turn","state":"running"}},
                                ${row("p-old", 6, approval(yesNo), turn = "t-old")}
                            ],
                            "submissions":[]
                        }
                    }""",
                ),
            ),
        )
        assertEquals("live-turn", state.runningTurn)
        assertEquals("p-live", (state.prompt() as Prompt.Approve).approval.itemId)
    }

    @Test
    fun mergeApplyAndOlderPageRejectRegressionsAndClearOnBatchEpochChange() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":5,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":true,
                        "liveCursor":{"epoch":"e1","sequence":20},
                        "window":{"oldest":{"epoch":"e1","sequence":10}},
                        "items":[
                            ${row("m-10", 10, says("Old removable"))},
                            {"itemId":"m-15","revision":3,"sequence":15,"turnScope":{"kind":"turn","turnItemId":"t"},"body":${says("Live v3")}}
                        ],
                        "submissions":[
                            {"clientMessageId":"sub-e1","dispatchState":"accepted","submittedSequence":10}
                        ]
                    }
                }""",
            ),
        )

        // Lower-revision item, regressing sequence, and regressing fence are all ignored.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "fence":4,
                    "batch":{
                        "cursor":{"epoch":"e1","sequence":12},
                        "items":[
                            {"itemId":"m-15","revision":2,"sequence":15,"turnScope":{"kind":"turn","turnItemId":"t"},"body":${says("Stale v2")}}
                        ],
                        "submissions":[]
                    }
                }""",
            ),
        )
        assertEquals(5, state.fence)
        assertEquals(20L, state.sequence)
        assertEquals(listOf("Old removable", "Live v3"), state.lines("Bot").map { it.text })

        // Per Orca's structured-agent-session-reducer.ts, applyOlderPage removedItemIds applies across the matching epoch.
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 10L,
                result = JSONObject(
                    """{
                        "ok":true,
                        "page":{
                            "epoch":"e1",
                            "hasOlder":false,
                            "window":{"oldest":{"epoch":"e1","sequence":9}},
                            "items":[],
                            "removedItemIds":["m-10","m-15"],
                            "submissions":[]
                        }
                    }""",
                ),
            ),
        )
        assertEquals(emptyList<String>(), state.lines("Bot").map { it.text })

        // Epoch change in batch clears existing items and submissions.
        state.apply(
            JSONObject(
                """{
                    "type":"batch",
                    "fence":6,
                    "batch":{
                        "cursor":{"epoch":"e2","sequence":1},
                        "items":[${row("m-new", 1, says("New epoch"))}],
                        "submissions":[{"clientMessageId":"sub-e2","dispatchState":"accepted","submittedSequence":1}]
                    }
                }""",
            ),
        )
        assertEquals("e2", state.epoch)
        assertEquals(1L, state.sequence)
        assertFalse(state.knows("sub-e1"))
        assertTrue(state.knows("sub-e2"))
        assertEquals(listOf("New epoch"), state.lines("Bot").map { it.text })
    }

    @Test
    fun handlesMalformedPromptAndItemJsonSafely() {
        val state = ChatState()
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray()
                                .put(JSONObject().put("revision", 1).put("sequence", 1).put("body", JSONObject(says("No id"))))
                                .put(JSONObject(turn("t", 10, "running")))
                                .put(
                                    JSONObject()
                                        .put("itemId", "q-null-ft")
                                        .put("revision", 1)
                                        .put("sequence", 11)
                                        .put("turnScope", JSONObject().put("kind", "turn").put("turnItemId", "t"))
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "question")
                                                .put("question", "Say something?")
                                                .put("options", JSONArray())
                                                .put("freeTextQuestionId", JSONObject.NULL)
                                                .put("resolution", JSONObject().put("state", "pending")),
                                        ),
                                ),
                        )
                        .put(
                            "submissions",
                            JSONArray()
                                .put(JSONObject().put("dispatchState", "accepted").put("submittedSequence", 1)),
                        ),
                ),
        )
        assertTrue(state.lines("Bot").isEmpty())
        assertTrue(state.prompt() is Prompt.InOrca)

        // freeTextInput.typedValue = null keeps free-text question speakable.
        state.apply(
            JSONObject()
                .put("type", "batch")
                .put("fence", 2)
                .put(
                    "batch",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray().put(
                                JSONObject()
                                    .put("itemId", "q-null-typed")
                                    .put("revision", 1)
                                    .put("sequence", 12)
                                    .put("turnScope", JSONObject().put("kind", "turn").put("turnItemId", "t"))
                                    .put(
                                        "body",
                                        JSONObject()
                                            .put("kind", "question")
                                            .put("question", "Details?")
                                            .put("options", JSONArray())
                                            .put("freeTextQuestionId", "ft-1")
                                            .put("freeTextInput", JSONObject().put("typedValue", JSONObject.NULL))
                                            .put("resolution", JSONObject().put("state", "pending")),
                                    ),
                            ),
                        )
                        .put("submissions", JSONArray()),
                ),
        )
        val qPrompt = state.prompt() as Prompt.Question
        assertEquals("q-null-typed", qPrompt.itemId)
        assertTrue(qPrompt.asks.single().canSpeak)

        // Approval with explicit "subject": null parses normally as Prompt.Approve.
        val nullSubject = JSONObject(row("a-null-subj", 13, approval(yesNo, ""","subject":null"""), turn = "t"))
        assertTrue(parsePromptItem(nullSubject) is Prompt.Approve)

        // Approval missing itemId degrades to Prompt.InOrca without throwing.
        val missingId = JSONObject(
            """{"revision":1,"sequence":14,"body":${approval(yesNo)}}""",
        )
        assertTrue(parsePromptItem(missingId) is Prompt.InOrca)
    }

    @Test
    fun trimsRetainedItemsAndSubmissionsWhilePreservingActiveState() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":1,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":false,
                        "items":[
                            {"itemId":"u-active","revision":1,"sequence":0,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"Active"}]}},
                            {"itemId":"t-run","revision":1,"sequence":1,"body":{"kind":"turn","turnId":"keep-turn","state":"running"}},
                            ${row("p-keep", 2, approval(yesNo), turn = "t-run")}
                        ],
                        "submissions":[
                            {"clientMessageId":"sub-active","dispatchState":"accepted","submittedSequence":0,"providerItemId":"u-active"},
                            {"clientMessageId":"sub-pending","dispatchState":"pending","submittedSequence":1,"fence":1}
                        ]
                    }
                }""",
            ),
            activeMessageId = "sub-active",
        )

        var seq = 10
        var subIdx = 0
        for (batchNum in 0 until 8) {
            val itemsArr = JSONArray()
            for (i in 0 until 90) {
                itemsArr.put(JSONObject(row("m-${seq}", seq, says("Msg $seq"), turn = "t-done")))
                seq++
            }
            val subsArr = JSONArray()
            for (i in 0 until 35) {
                val stateField = if (subIdx % 2 == 0) {
                    JSONObject().put("clientMessageId", "settled-$subIdx").put("dispatchState", "rejected").put("submittedSequence", subIdx)
                } else {
                    JSONObject().put("clientMessageId", "settled-$subIdx").put("dispatchState", "accepted").put("notAnswered", "stop").put("submittedSequence", subIdx)
                }
                subsArr.put(stateField)
                subIdx++
            }
            state.apply(
                JSONObject()
                    .put("type", "batch")
                    .put("fence", 2 + batchNum)
                    .put("batch", JSONObject().put("items", itemsArr).put("removedItemIds", JSONArray()).put("submissions", subsArr)),
                activeMessageId = "sub-active",
            )
        }

        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        val subsMap = ChatState::class.java.getDeclaredField("submissions").apply { isAccessible = true }.get(state) as Map<*, *>
        assertTrue("items.size=${itemsMap.size} should be <= 600", itemsMap.size <= 600)
        assertTrue("submissions.size=${subsMap.size} should be <= 200", subsMap.size <= 200)
        assertTrue(itemsMap.containsKey("u-active"))
        assertEquals("keep-turn", state.runningTurn)
        assertEquals("p-keep", (state.prompt() as Prompt.Approve).approval.itemId)
        assertTrue(state.knows("sub-active"))
        assertTrue(state.knows("sub-pending"))
        assertTrue(state.hasOlder)
    }

    @Test
    fun wordsIgnoresNullTextAndNonNegLongRejectsFractionalDoublesAndTwoToThe63() {
        val state = ChatState()
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put(
                    "page",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("itemId", "w-null-only")
                                        .put("sequence", 1)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "assistant")
                                                .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", JSONObject.NULL))),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "w-mixed")
                                        .put("sequence", 2)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "assistant")
                                                .put(
                                                    "blocks",
                                                    JSONArray()
                                                        .put(JSONObject().put("type", "text").put("text", JSONObject.NULL))
                                                        .put(JSONObject().put("type", "text").put("text", "Hello")),
                                                ),
                                        ),
                                ),
                        )
                        .put("submissions", JSONArray()),
                ),
        )
        assertEquals(listOf(Line("Bot", "Hello", itemId = "w-mixed")), state.lines("Bot"))

        assertNull(ThreadGoal.parse(goalJson(tokensUsed = 1.5)))
        assertNull(ThreadGoal.parse(goalJson(tokensUsed = 9223372036854775808.0)))
        assertEquals(120L, ThreadGoal.parse(goalJson(tokensUsed = 120L))?.tokensUsed)
    }

    @Test
    fun evictedOlderItemsFlagDistinguishesMissingTurnFromTrueEviction() {
        val state = ChatState()
        val missingTurnSubmission =
            """{"clientMessageId":"m-missing","dispatchState":"accepted","submittedSequence":1,"answeredInTurn":{"turnItemId":"t-missing"}}"""

        // Snapshot with hasOlder=false and no evicted items keeps accepted submission with missing turn as Working.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":1,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":false,
                        "items":[],
                        "submissions":[$missingTurnSubmission]
                    }
                }""",
            ),
        )
        assertFalse(state.hasOlder)
        assertEquals(Progress.Working, state.progressOf("m-missing"))

        // Evicting older items while a root contextClear keeps hasOlder=false flips progress via evictedOlderItems.
        val items = JSONArray()
        for (seq in 1..605) {
            items.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-other")))
        }
        items.put(
            JSONObject(
                """{"itemId":"clr","revision":1,"sequence":999,"body":{"kind":"status","contextClear":{"operationId":"op-1","afterFence":1,"clearedAt":12345}}}""",
            ),
        )
        state.apply(
            JSONObject()
                .put("type", "batch")
                .put("fence", 2)
                .put("batch", JSONObject().put("items", items).put("removedItemIds", JSONArray()).put("submissions", JSONArray())),
        )
        assertFalse(state.hasOlder)
        assertEquals(Progress.Done("Finished"), state.progressOf("m-missing"))

        // A fresh snapshot with hasOlder=false resets evictedOlderItems back to false.
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":3,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":false,
                        "items":[],
                        "submissions":[$missingTurnSubmission]
                    }
                }""",
            ),
        )
        assertFalse(state.hasOlder)
        assertEquals(Progress.Working, state.progressOf("m-missing"))
    }

    @Test
    fun trimRetainedPreservesActiveSubmissionReferencedItemsAndProtectedItemIds() {
        val state = ChatState()
        val protectedIds = setOf("p-ext")
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "fence":1,
                    "page":{
                        "epoch":"e1",
                        "hasOlder":false,
                        "items":[
                            {"itemId":"u-active","revision":1,"sequence":0,"body":{"kind":"message","role":"user","blocks":[{"type":"text","text":"Active"}]}},
                            ${turn("t-active", 1, "completed")},
                            ${row("p-ext", 2, says("Protected"), turn = "t-active")}
                        ],
                        "submissions":[
                            {
                                "clientMessageId":"sub-active",
                                "dispatchState":"accepted",
                                "submittedSequence":0,
                                "providerItemId":"u-active",
                                "answeredInTurn":{"turnItemId":"t-active"}
                            }
                        ]
                    }
                }""",
            ),
            activeMessageId = "sub-active",
            protectedItemIds = protectedIds,
        )

        var seq = 10
        var subIdx = 0
        for (batchNum in 0 until 8) {
            val itemsArr = JSONArray()
            for (i in 0 until 90) {
                itemsArr.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-done")))
                seq++
            }
            val subsArr = JSONArray()
            for (i in 0 until 35) {
                val settled = if (subIdx % 2 == 0) {
                    JSONObject().put("clientMessageId", "settled-$subIdx").put("dispatchState", "rejected").put("submittedSequence", subIdx)
                } else {
                    JSONObject().put("clientMessageId", "settled-$subIdx").put("dispatchState", "accepted").put("notAnswered", "stop").put("submittedSequence", subIdx)
                }
                subsArr.put(settled)
                subIdx++
            }
            state.apply(
                JSONObject()
                    .put("type", "batch")
                    .put("fence", 2 + batchNum)
                    .put("batch", JSONObject().put("items", itemsArr).put("removedItemIds", JSONArray()).put("submissions", subsArr)),
                activeMessageId = "sub-active",
                protectedItemIds = protectedIds,
            )
        }

        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        val subsMap = ChatState::class.java.getDeclaredField("submissions").apply { isAccessible = true }.get(state) as Map<*, *>
        assertTrue("items.size=${itemsMap.size} should be <= 600", itemsMap.size <= 600)
        assertTrue("submissions.size=${subsMap.size} should be <= 200", subsMap.size <= 200)
        assertTrue(state.knows("sub-active"))
        assertTrue(itemsMap.containsKey("u-active"))
        assertTrue(itemsMap.containsKey("t-active"))
        assertTrue(itemsMap.containsKey("p-ext"))
        assertFalse(itemsMap.containsKey("m-10"))
    }

    @Test
    fun applyOlderPageAtMaxItemsPreservesHasOlderFalseAndOldestCursor() {
        val state = ChatState()
        val initialItems = JSONArray()
        for (seq in 100..699) {
            initialItems.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-1")))
        }
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 100)))
                        .put("items", initialItems)
                        .put("submissions", JSONArray()),
                ),
        )
        assertTrue(state.hasOlder)
        assertEquals(JournalCursor("e1", 100L), state.oldestCursor)

        val olderItems = JSONArray()
        for (seq in 50..99) {
            olderItems.put(JSONObject(row("m-$seq", seq, says("Old $seq"), turn = "t-0")))
        }
        val applied = state.applyOlderPage(
            requestedEpoch = "e1",
            requestedSeq = 100L,
            result = JSONObject()
                .put("ok", true)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", false)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 50)))
                        .put("items", olderItems)
                        .put("submissions", JSONArray()),
                ),
        )
        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        assertTrue(applied)
        assertEquals(650, itemsMap.size)
        assertFalse(state.hasOlder)
        assertEquals(JournalCursor("e1", 50L), state.oldestCursor)
        assertTrue(itemsMap.containsKey("m-50"))
    }

    @Test
    fun quietFilterShortCircuitsFiftyKbOfSpacesWithoutStalling() {
        val state = ChatState()
        val spaces = " ".repeat(50_000)
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put(
                            "items",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("itemId", "sp-only")
                                        .put("revision", 1)
                                        .put("sequence", 1)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "assistant")
                                                .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", spaces))),
                                        ),
                                )
                                .put(
                                    JSONObject()
                                        .put("itemId", "sp-word")
                                        .put("revision", 1)
                                        .put("sequence", 2)
                                        .put(
                                            "body",
                                            JSONObject()
                                                .put("kind", "message")
                                                .put("role", "assistant")
                                                .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", "${spaces}ok"))),
                                        ),
                                ),
                        )
                        .put("submissions", JSONArray()),
                ),
        )
        val startNs = System.nanoTime()
        val lines = state.lines("Bot")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("lines() with 50 KB of spaces took ${elapsedMs}ms (expected < 50ms)", elapsedMs < 50L)
        assertEquals(listOf(Line("Bot", "ok", itemId = "sp-word")), lines)
    }

    @Test
    fun applyOlderPageCapsRetainedItemsAtMaxLoadedOlderItemsAcrossManyPages() {
        val state = ChatState()
        val initialItems = JSONArray()
        for (seq in 1500..1549) {
            initialItems.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-live")))
        }
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 1500)))
                        .put("items", initialItems)
                        .put("submissions", JSONArray()),
                ),
        )

        val pageSize = 45
        for (pageIndex in 0 until 32) {
            val requestedSeq = checkNotNull(state.oldestCursor).sequence
            val nextOldestSeq = requestedSeq - pageSize
            val pageItems = JSONArray()
            for (seq in nextOldestSeq until requestedSeq) {
                pageItems.put(JSONObject(row("m-$seq", seq.toInt(), says("Old $seq"), turn = "t-$pageIndex")))
            }
            val applied = state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = requestedSeq,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e1")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", nextOldestSeq)))
                            .put("items", pageItems)
                            .put("submissions", JSONArray()),
                    ),
            )
            assertTrue("page $pageIndex should apply", applied)
        }

        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        val capField = ChatState::class.java.getDeclaredField("retainedItemCap").apply { isAccessible = true }
        assertTrue("items.size=${itemsMap.size} should be <= 1200", itemsMap.size <= 1_200)
        assertEquals(1_200, itemsMap.size)
        assertEquals(1_200, capField.getInt(state))
        assertFalse(state.hasOlder)
        assertEquals(JournalCursor("e1", 350L), state.oldestCursor)
        assertFalse(itemsMap.containsKey("m-305"))
        assertTrue(itemsMap.containsKey("m-350"))
    }

    @Test
    fun batchAfterOlderPagesPreservesExpandedRetainedItemCap() {
        val state = ChatState()
        val initialItems = JSONArray()
        for (seq in 900..949) {
            initialItems.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-live")))
        }
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 900)))
                        .put("items", initialItems)
                        .put("submissions", JSONArray()),
                ),
        )

        val olderItems = JSONArray()
        for (seq in 50..899) {
            olderItems.put(JSONObject(row("m-$seq", seq, says("Old $seq"), turn = "t-old")))
        }
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 900L,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e1")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 50)))
                            .put("items", olderItems)
                            .put("submissions", JSONArray()),
                    ),
            ),
        )

        val batchItems = JSONArray()
        for (seq in 950..959) {
            batchItems.put(JSONObject(row("m-$seq", seq, says("New $seq"), turn = "t-live")))
        }
        state.apply(
            JSONObject()
                .put("type", "batch")
                .put("fence", 2)
                .put(
                    "batch",
                    JSONObject()
                        .put("cursor", JSONObject().put("epoch", "e1").put("sequence", 959))
                        .put("items", batchItems)
                        .put("removedItemIds", JSONArray())
                        .put("submissions", JSONArray()),
                ),
        )

        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        val capField = ChatState::class.java.getDeclaredField("retainedItemCap").apply { isAccessible = true }
        assertEquals(900, capField.getInt(state))
        assertEquals(900, itemsMap.size)
        assertTrue(itemsMap.size > 600)
        assertEquals(JournalCursor("e1", 60L), state.oldestCursor)
        assertFalse(itemsMap.containsKey("m-59"))
        assertTrue(itemsMap.containsKey("m-60"))
        assertTrue(itemsMap.containsKey("m-959"))
    }

    @Test
    fun trimRetainedWithProtectedOldestItemAdvancesOldestCursorPastMaxEvictedSeq() {
        val state = ChatState()
        val protectedIds = setOf("p-101")
        val initialItems = JSONArray()
        initialItems.put(JSONObject(row("m-100", 100, says("Evict me"), turn = "t-old")))
        initialItems.put(JSONObject(row("p-101", 101, says("Protected oldest"), turn = "t-old")))
        for (seq in 102..749) {
            initialItems.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-live")))
        }
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("sequence", 1000)
                        .put("hasOlder", false)
                        .put("items", initialItems)
                        .put("submissions", JSONArray()),
                ),
            protectedItemIds = protectedIds,
        )

        state.apply(
            JSONObject()
                .put("type", "batch")
                .put("fence", 2)
                .put(
                    "batch",
                    JSONObject()
                        .put("cursor", JSONObject().put("epoch", "e1").put("sequence", 1000))
                        .put("items", JSONArray())
                        .put("removedItemIds", JSONArray())
                        .put("submissions", JSONArray()),
                ),
            protectedItemIds = protectedIds,
        )

        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        assertEquals(600, itemsMap.size)
        assertTrue(itemsMap.containsKey("p-101"))
        assertFalse(itemsMap.containsKey("m-100"))
        assertFalse(itemsMap.containsKey("m-150"))
        assertTrue(itemsMap.containsKey("m-151"))
        assertTrue(state.hasOlder)
        assertEquals(JournalCursor("e1", 151L), state.oldestCursor)
    }

    @Test
    fun reachedOlderCapStopsHasOlderUntilSnapshotResetOrEpochChange() {
        val state = ChatState()
        val initialItems = JSONArray()
        for (seq in 1500..1549) {
            initialItems.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-live")))
        }
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 1500)))
                        .put("items", initialItems)
                        .put("submissions", JSONArray()),
                ),
        )

        val pageSize = 45
        for (pageIndex in 0 until 25) {
            val requestedSeq = checkNotNull(state.oldestCursor).sequence
            val nextOldestSeq = requestedSeq - pageSize
            val pageItems = JSONArray()
            for (seq in nextOldestSeq until requestedSeq) {
                pageItems.put(JSONObject(row("m-$seq", seq.toInt(), says("Old $seq"), turn = "t-$pageIndex")))
            }
            assertTrue(
                state.applyOlderPage(
                    requestedEpoch = "e1",
                    requestedSeq = requestedSeq,
                    result = JSONObject()
                        .put("ok", true)
                        .put(
                            "page",
                            JSONObject()
                                .put("epoch", "e1")
                                .put("hasOlder", true)
                                .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", nextOldestSeq)))
                                .put("items", pageItems)
                                .put("submissions", JSONArray()),
                        ),
                ),
            )
            assertTrue("Expected hasOlder=true before cap eviction on page $pageIndex", state.hasOlder)
        }

        // 26th page pushes retained count from 1,175 to 1,220 -> forces eviction and flips hasOlder=false.
        val capReqSeq = checkNotNull(state.oldestCursor).sequence
        val capOldestSeq = capReqSeq - pageSize
        val capPageItems = JSONArray()
        for (seq in capOldestSeq until capReqSeq) {
            capPageItems.put(JSONObject(row("m-$seq", seq.toInt(), says("Cap $seq"), turn = "t-cap")))
        }
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = capReqSeq,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e1")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", capOldestSeq)))
                            .put("items", capPageItems)
                            .put("submissions", JSONArray()),
                    ),
            ),
        )
        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        val cursorAtCap = checkNotNull(state.oldestCursor)
        assertTrue(itemsMap.size <= 1_200)
        assertEquals(1_200, itemsMap.size)
        assertFalse(state.hasOlder)
        assertEquals(JournalCursor("e1", 350L), cursorAtCap)

        // Repeating applyOlderPage on the same range does not regress oldestCursor or re-enable hasOlder.
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = cursorAtCap.sequence,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e1")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", capOldestSeq)))
                            .put("items", capPageItems)
                            .put("submissions", JSONArray()),
                    ),
            ),
        )
        assertTrue(itemsMap.size <= 1_200)
        assertFalse(state.hasOlder)
        assertEquals(cursorAtCap, state.oldestCursor)

        // Live-delta batch trim advances oldestCursor and keeps hasOlder=false.
        val liveBatch = JSONArray()
        for (seq in 1550..1569) {
            liveBatch.put(JSONObject(row("m-$seq", seq, says("Live $seq"), turn = "t-live")))
        }
        state.apply(
            JSONObject()
                .put("type", "batch")
                .put("fence", 2)
                .put(
                    "batch",
                    JSONObject()
                        .put("cursor", JSONObject().put("epoch", "e1").put("sequence", 1569))
                        .put("items", liveBatch)
                        .put("removedItemIds", JSONArray())
                        .put("submissions", JSONArray()),
                ),
        )
        assertEquals(1_200, itemsMap.size)
        assertEquals(JournalCursor("e1", 370L), state.oldestCursor)
        assertFalse(state.hasOlder)

        // Direct applyOlderPage after cap still keeps hasOlder=false.
        val afterCapItems = JSONArray().put(JSONObject(row("m-360", 360, says("Retry 360"), turn = "t-retry")))
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 370L,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e1")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 360)))
                            .put("items", afterCapItems)
                            .put("submissions", JSONArray()),
                    ),
            ),
        )
        assertFalse(state.hasOlder)

        // Snapshot resets reachedOlderCap so hasOlder works again.
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 3)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 100)))
                        .put("items", JSONArray().put(JSONObject(row("m-100", 100, says("Fresh"), turn = "t-fresh"))))
                        .put("submissions", JSONArray()),
                ),
        )
        assertTrue(state.hasOlder)

        // Trigger cap again via single oversized older page, then verify reset clears reachedOlderCap.
        val bulkOlder = JSONArray()
        for (seq in 0..1205) {
            bulkOlder.put(JSONObject(row("b-$seq", seq, says("Bulk $seq"), turn = "t-bulk")))
        }
        // Snapshot at 1300 so older page seq 0..1205 is strictly below requestedSeq.
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 4)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 1300)))
                        .put("items", JSONArray().put(JSONObject(row("m-1300", 1300, says("Top"), turn = "t-top"))))
                        .put("submissions", JSONArray()),
                ),
        )
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 1300L,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e1")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 0)))
                            .put("items", bulkOlder)
                            .put("submissions", JSONArray()),
                    ),
            ),
        )
        assertFalse(state.hasOlder)

        state.apply(
            JSONObject()
                .put("type", "reset")
                .put("fence", 5)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 200)))
                        .put("items", JSONArray().put(JSONObject(row("m-200", 200, says("Reset"), turn = "t-reset"))))
                        .put("submissions", JSONArray()),
                ),
        )
        assertTrue(state.hasOlder)

        // Trigger cap once more, then verify an epoch change resets reachedOlderCap so applyOlderPage sets hasOlder=true.
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 6)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", true)
                        .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 1300)))
                        .put("items", JSONArray().put(JSONObject(row("m-1300b", 1300, says("Top2"), turn = "t-top2"))))
                        .put("submissions", JSONArray()),
                ),
        )
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e1",
                requestedSeq = 1300L,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e1")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e1").put("sequence", 0)))
                            .put("items", bulkOlder)
                            .put("submissions", JSONArray()),
                    ),
            ),
        )
        assertFalse(state.hasOlder)

        state.apply(
            JSONObject()
                .put("type", "batch")
                .put("fence", 7)
                .put(
                    "batch",
                    JSONObject()
                        .put("cursor", JSONObject().put("epoch", "e2").put("sequence", 100))
                        .put("items", JSONArray().put(JSONObject(row("e2-100", 100, says("New epoch"), turn = "t-e2"))))
                        .put("removedItemIds", JSONArray())
                        .put("submissions", JSONArray()),
                ),
        )
        assertEquals("e2", state.epoch)
        assertTrue(
            state.applyOlderPage(
                requestedEpoch = "e2",
                requestedSeq = 100L,
                result = JSONObject()
                    .put("ok", true)
                    .put(
                        "page",
                        JSONObject()
                            .put("epoch", "e2")
                            .put("hasOlder", true)
                            .put("window", JSONObject().put("oldest", JSONObject().put("epoch", "e2").put("sequence", 50)))
                            .put("items", JSONArray().put(JSONObject(row("e2-50", 50, says("Older e2"), turn = "t-e2"))))
                            .put("submissions", JSONArray()),
                    ),
            ),
        )
        assertTrue(state.hasOlder)
    }

    @Test
    fun normalLiveDeltaTrimPast600KeepsHasOlderTrue() {
        val state = ChatState()
        val initial = JSONArray()
        for (seq in 1..590) {
            initial.put(JSONObject(row("m-$seq", seq, says("Msg $seq"), turn = "t-1")))
        }
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("fence", 1)
                .put(
                    "page",
                    JSONObject()
                        .put("epoch", "e1")
                        .put("hasOlder", false)
                        .put("items", initial)
                        .put("submissions", JSONArray()),
                ),
        )
        assertFalse(state.hasOlder)

        val delta = JSONArray()
        for (seq in 591..620) {
            delta.put(JSONObject(row("m-$seq", seq, says("Delta $seq"), turn = "t-1")))
        }
        state.apply(
            JSONObject()
                .put("type", "batch")
                .put("fence", 2)
                .put(
                    "batch",
                    JSONObject()
                        .put("cursor", JSONObject().put("epoch", "e1").put("sequence", 620))
                        .put("items", delta)
                        .put("removedItemIds", JSONArray())
                        .put("submissions", JSONArray()),
                ),
        )
        val itemsMap = ChatState::class.java.getDeclaredField("items").apply { isAccessible = true }.get(state) as Map<*, *>
        assertEquals(600, itemsMap.size)
        assertTrue(state.hasOlder)
        assertEquals(JournalCursor("e1", 21L), state.oldestCursor)
    }
}
