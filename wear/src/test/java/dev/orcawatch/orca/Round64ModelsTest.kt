package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round64ModelsTest {
    private val local = Host(null, "")

    @Test
    fun stripAnsiRemovesOscCsiEscControlsAndSpinnerOverwrites() {
        assertEquals("hello", TerminalOutput.stripAnsi("\u001b]0;Window Title\u0007hello"))
        assertEquals("link", TerminalOutput.stripAnsi("\u001b]8;;https://example.com\u001b\\link\u001b]8;;\u001b\\"))
        assertEquals("ok", TerminalOutput.stripAnsi("\u001b]0;Title\u009cok"))
        assertEquals("PASS", TerminalOutput.stripAnsi("\u001b[32mPASS\u001b[0m"))
        assertEquals("warn", TerminalOutput.stripAnsi("\u001b[38;2;255;100;0mwarn\u001b[m"))
        assertEquals("saved", TerminalOutput.stripAnsi("\u001b7saved\u001b8"))
        assertEquals("text", TerminalOutput.stripAnsi("\u001b(Btext"))
        assertEquals("clean", TerminalOutput.stripAnsi("cl\u0000e\u0007a\u0008n\u007f"))
        assertEquals("Done", TerminalOutput.stripAnsi("⠋ 10%\r⠙ 50%\rDone   "))
    }

    @Test
    fun terminalOutputCollapsesBlanksStripsDraftAndMapsStatus() {
        val raw = JSONObject().put(
            "terminal",
            JSONObject()
                .put("handle", "term_9")
                .put("status", "running")
                .put("source", "pty")
                .put("draft", "\u001b[36mgit status\u001b[0m   ")
                .put(
                    "tail",
                    JSONArray()
                        .put("\u001b[32mfirst\u001b[0m")
                        .put("")
                        .put("   ")
                        .put(JSONObject.NULL)
                        .put(42)
                        .put("second\rFINAL")
                        .put("")
                        .put(""),
                ),
        )
        val out = TerminalOutput.parse(raw)
        assertEquals("term_9", out.handle)
        assertTrue(out.isRunning)
        assertEquals("Running", out.statusLabel)
        assertEquals("pty", out.source)
        assertEquals(listOf("first", "", "FINAL"), out.lines)
        assertEquals("git status", out.draft)
        assertFalse(out.truncated)

        val exited = TerminalOutput.parse(
            JSONObject()
                .put("handle", "term_9")
                .put("status", "exited")
                .put("draft", "\u001b[0m   ")
                .put("truncated", true),
        )
        assertFalse(exited.isRunning)
        assertEquals("Exited", exited.statusLabel)
        assertNull(exited.draft)
        assertTrue(exited.lines.isEmpty())
        assertTrue(exited.truncated)

        val unknown = TerminalOutput.parse(JSONObject().put("status", "weird"))
        assertFalse(unknown.isRunning)
        assertEquals("Terminal", unknown.statusLabel)
    }

    @Test
    fun terminalOutputEnforcesLineCountLineLengthAndTotalBudget() {
        val manyLines = JSONArray()
        for (i in 1..40) manyLines.put("line $i")
        val cappedCount = TerminalOutput.parse(JSONObject().put("tail", manyLines))
        assertEquals(30, cappedCount.lines.size)
        assertEquals("line 11", cappedCount.lines.first())
        assertEquals("line 40", cappedCount.lines.last())
        assertTrue(cappedCount.truncated)

        val longLine = "a".repeat(250)
        val cappedLine = TerminalOutput.parse(JSONObject().put("tail", JSONArray().put(longLine)))
        assertEquals(180, cappedLine.lines.single().length)
        assertFalse(cappedLine.truncated)

        val wideLines = JSONArray()
        for (i in 1..30) wideLines.put(i.toString().padStart(2, '0') + ":" + "x".repeat(220))
        val cappedBudget = TerminalOutput.parse(JSONObject().put("tail", wideLines))
        assertEquals(22, cappedBudget.lines.size)
        assertTrue(cappedBudget.lines.all { it.length == 180 })
        assertEquals("09:", cappedBudget.lines.first().take(3))
        assertEquals("30:", cappedBudget.lines.last().take(3))
        assertTrue(cappedBudget.lines.joinToString("\n").length <= 4_000)
        assertTrue(cappedBudget.truncated)
    }

    @Test
    fun coderParseHandlesStructuredTerminalAndUnknownAddresses() {
        val chat = Coder.parse(
            JSONObject()
                .put("address", "orca_session_id:sess-42")
                .put("agentType", "codex")
                .put("state", "working")
                .put("workingMode", "monitoring")
                .put("conversationName", "Ship watch tests")
                .put("updatedAt", 1_000L)
                .put("stateStartedAt", 900L),
            workspace = "dartfish",
            host = local,
        )!!
        assertEquals("sess-42", chat.sessionId)
        assertFalse(chat.isTerminal)
        assertNull(chat.terminalHandle)
        assertEquals(Coder.Status.WORKING, chat.status)
        assertEquals("Monitoring", chat.doing)
        assertEquals("Ship watch tests", chat.title)
        assertEquals(900L, chat.since)

        val terminal = Coder.parse(
            JSONObject()
                .put("address", "term_1")
                .put("agentType", "claude")
                .put("state", "blocked")
                .put("taskTitle", "Fix build")
                .put("updatedAt", 2_000L)
                .put("stateStartedAt", 1_500L),
            workspace = "dartfish",
            host = local,
        )!!
        assertEquals("term_1", terminal.sessionId)
        assertTrue(terminal.isTerminal)
        assertEquals("term_1", terminal.terminalHandle)
        assertEquals(Coder.Status.NEEDS_YOU, terminal.status)
        assertTrue(terminal.needsYou)
        assertNull(terminal.doing)

        assertNull(Coder.parse(JSONObject().put("address", "shell_1"), "dartfish", local))
        assertNull(Coder.parse(JSONObject().put("address", "unknown:abc"), "dartfish", local))
        assertNull(Coder.parse(JSONObject(), "dartfish", local))
    }

    @Test
    fun prCreationEligibilityMapsAllBlockerLabelsAndDraftSupport() {
        val canCreate = PrCreationEligibility.parse(
            JSONObject()
                .put("provider", "github")
                .put("canCreate", true)
                .put("reviewLookupOutcome", "ok")
                .put("defaultBaseRef", "main"),
        )
        assertTrue(canCreate.supportsDraft)
        assertNull(canCreate.blockerLabel)
        assertEquals("main", canCreate.defaultBaseRef)

        val bitbucket = PrCreationEligibility.parse(
            JSONObject()
                .put("provider", "bitbucket")
                .put("canCreate", false)
                .put("reviewLookupOutcome", "unavailable")
                .put("blockedReason", "dirty"),
        )
        assertFalse(bitbucket.supportsDraft)
        assertEquals("Can't verify existing PR", bitbucket.blockerLabel)

        val cases = listOf(
            "dirty" to "Commit or discard changes first",
            "detached_head" to "Switch to a branch first",
            "default_branch" to "Create a feature branch first",
            "no_upstream" to "Publish branch in Orca first",
            "needs_push" to "Push your commits first",
            "needs_sync" to "Pull latest commits first",
            "auth_required" to "Sign in on your computer first",
            "fork_head_unsupported" to "Create fork PR in Orca",
            "unsupported_provider" to "Provider not supported yet",
            "existing_review" to "A PR already exists",
            "base_not_on_remote" to "Base branch isn't on remote",
            "something_else" to "Can't create PR yet",
        )
        for ((reason, expected) in cases) {
            val parsed = PrCreationEligibility.parse(
                JSONObject()
                    .put("provider", "github")
                    .put("canCreate", false)
                    .put("reviewLookupOutcome", "ok")
                    .put("blockedReason", reason),
            )
            assertEquals("reason=$reason", expected, parsed.blockerLabel)
        }

        val existingWithNumber = PrCreationEligibility.parse(
            JSONObject()
                .put("provider", "gitlab")
                .put("canCreate", false)
                .put("reviewLookupOutcome", "ok")
                .put("blockedReason", "existing_review")
                .put("review", JSONObject().put("number", 77)),
        )
        assertTrue(existingWithNumber.supportsDraft)
        assertEquals(77, existingWithNumber.existingNumber)
        assertEquals("PR #77 already exists", existingWithNumber.blockerLabel)
    }

    @Test
    fun generatedPrFieldsParseValidAndRejectFailedOrIncomplete() {
        assertNull(GeneratedPrFields.parse(JSONObject().put("success", false)))
        assertNull(GeneratedPrFields.parse(JSONObject().put("success", true)))
        assertNull(
            GeneratedPrFields.parse(
                JSONObject()
                    .put("success", true)
                    .put("fields", JSONObject().put("base", "main").put("body", "Details")),
            ),
        )

        val valid = GeneratedPrFields.parse(
            JSONObject()
                .put("success", true)
                .put(
                    "fields",
                    JSONObject()
                        .put("base", "develop")
                        .put("title", "Add unit tests")
                        .put("body", "Covers Round 64 models.")
                        .put("draft", true),
                ),
        )
        assertNotNull(valid)
        assertEquals("develop", valid!!.base)
        assertEquals("Add unit tests", valid.title)
        assertEquals("Covers Round 64 models.", valid.body)
        assertTrue(valid.draft)

        val defaultBase = GeneratedPrFields.parse(
            JSONObject()
                .put("success", true)
                .put("fields", JSONObject().put("title", "Quick fix")),
        )!!
        assertEquals("main", defaultBase.base)
        assertEquals("", defaultBase.body)
        assertFalse(defaultBase.draft)
    }
}
