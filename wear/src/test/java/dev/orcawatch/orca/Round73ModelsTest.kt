package dev.orcawatch.orca

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round73ModelsTest {
    private val host = Host("h1", "Mac Mini")

    @Test
    fun lineUsesExpectedDefaultsAndPreservesItemIdAndShortened() {
        val defaultLine = Line("Claude", "Hello")
        assertEquals("Claude", defaultLine.who)
        assertEquals("Hello", defaultLine.text)
        assertTrue(defaultLine.pictures.isEmpty())
        assertNull(defaultLine.itemId)
        assertFalse(defaultLine.shortened)

        val picture = Picture("/tmp/shot.png", "shot.png")
        val detailedLine = Line(
            who = "You",
            text = "Preview text",
            pictures = listOf(picture),
            itemId = "item-123",
            shortened = true,
        )
        assertEquals("You", detailedLine.who)
        assertEquals("Preview text", detailedLine.text)
        assertEquals(listOf(picture), detailedLine.pictures)
        assertEquals("item-123", detailedLine.itemId)
        assertTrue(detailedLine.shortened)
    }

    @Test
    fun coderParseReadsPaneKeyAndActivityFields() {
        val coder = Coder.parse(
            json = JSONObject()
                .put("address", "orca_session_id:sess-42")
                .put("agentType", "claude")
                .put("state", "waiting")
                .put("conversationName", "Fix watch sync")
                .put("updatedAt", 1_700_000_000_000L)
                .put("stateStartedAt", 1_700_000_005_000L)
                .put("paneKey", "pane-main:2")
                .put(
                    "activity",
                    JSONObject()
                        .put("unread", true)
                        .put("sortAt", 1_700_000_099_000L),
                ),
            workspace = "demo-app",
            host = host,
        )!!

        assertEquals("pane-main:2", coder.paneKey)
        assertTrue(coder.unread)
        assertEquals(1_700_000_099_000L, coder.sortAt)
        assertEquals(1_700_000_000_000L, coder.updatedAt)
    }

    @Test
    fun coderParseFallsBackSortAtToUpdatedAtWithoutValidActivity() {
        val noActivity = Coder.parse(
            json = JSONObject()
                .put("address", "orca_session_id:sess-1")
                .put("agentType", "codex")
                .put("state", "working")
                .put("updatedAt", 1_700_000_123_000L),
            workspace = "demo-app",
            host = host,
        )!!
        assertNull(noActivity.paneKey)
        assertFalse(noActivity.unread)
        assertEquals(1_700_000_123_000L, noActivity.sortAt)

        val nullActivity = Coder.parse(
            json = JSONObject()
                .put("address", "orca_session_id:sess-2")
                .put("agentType", "codex")
                .put("state", "idle")
                .put("updatedAt", 1_700_000_200_000L)
                .put("paneKey", "   ")
                .put("activity", JSONObject.NULL),
            workspace = "demo-app",
            host = host,
        )!!
        assertNull(nullActivity.paneKey)
        assertFalse(nullActivity.unread)
        assertEquals(1_700_000_200_000L, nullActivity.sortAt)

        val zeroSortAt = Coder.parse(
            json = JSONObject()
                .put("address", "orca_session_id:sess-3")
                .put("agentType", "codex")
                .put("state", "idle")
                .put("updatedAt", 1_700_000_300_000L)
                .put(
                    "activity",
                    JSONObject()
                        .put("unread", false)
                        .put("sortAt", 0L),
                ),
            workspace = "demo-app",
            host = host,
        )!!
        assertFalse(zeroSortAt.unread)
        assertEquals(1_700_000_300_000L, zeroSortAt.sortAt)

        val negativeSortAt = Coder.parse(
            json = JSONObject()
                .put("address", "orca_session_id:sess-4")
                .put("agentType", "codex")
                .put("state", "idle")
                .put("updatedAt", 1_700_000_400_000L)
                .put(
                    "activity",
                    JSONObject()
                        .put("unread", true)
                        .put("sortAt", -10L),
                ),
            workspace = "demo-app",
            host = host,
        )!!
        assertTrue(negativeSortAt.unread)
        assertEquals(1_700_000_400_000L, negativeSortAt.sortAt)
    }

    @Test
    fun asyncQuestionHoldsItemIdAndText() {
        val question = AsyncQuestion(itemId = "turn-7", text = "Ship this now?")
        assertEquals("turn-7", question.itemId)
        assertEquals("Ship this now?", question.text)
        assertEquals(AsyncQuestion("turn-7", "Ship this now?"), question)
    }

    @Test
    fun usageLimitContinueParseRejectsMissingOrInvalidRequiredFields() {
        assertNull(UsageLimitContinue.parse(null))
        assertNull(UsageLimitContinue.parse(JSONObject()))
        assertNull(
            UsageLimitContinue.parse(
                JSONObject()
                    .put("turnItemId", "   ")
                    .put("resetsAt", 1_700_000_000_000L),
            ),
        )
        assertNull(
            UsageLimitContinue.parse(
                JSONObject()
                    .put("turnItemId", "turn-1"),
            ),
        )
        assertNull(
            UsageLimitContinue.parse(
                JSONObject()
                    .put("turnItemId", "turn-1")
                    .put("resetsAt", 0L),
            ),
        )
        assertNull(
            UsageLimitContinue.parse(
                JSONObject()
                    .put("turnItemId", "turn-1")
                    .put("resetsAt", -5_000L),
            ),
        )
    }

    @Test
    fun usageLimitContinueParseHandlesContinueAtStatesAndLimitedAccount() {
        val scheduled = UsageLimitContinue.parse(
            JSONObject()
                .put("turnItemId", "turn-10")
                .put("resetsAt", 1_700_000_100_000L)
                .put("continueAt", 1_700_000_250_000L)
                .put("state", "scheduled")
                .put("limitedAccount", "alice@work.com"),
        )!!
        assertEquals("turn-10", scheduled.turnItemId)
        assertEquals(1_700_000_100_000L, scheduled.resetsAt)
        assertEquals(1_700_000_250_000L, scheduled.continueAt)
        assertEquals(1_700_000_250_000L, scheduled.effectiveResetAt)
        assertEquals("scheduled", scheduled.state)
        assertTrue(scheduled.isScheduled)
        assertFalse(scheduled.isCancelled)
        assertEquals("alice@work.com", scheduled.limitedAccount)

        val cancelled = UsageLimitContinue.parse(
            JSONObject()
                .put("turnItemId", "turn-11")
                .put("resetsAt", 1_700_000_100_000L)
                .put("continueAt", 0L)
                .put("state", "cancelled")
                .put("limitedAccount", "  "),
        )!!
        assertNull(cancelled.continueAt)
        assertEquals(1_700_000_100_000L, cancelled.effectiveResetAt)
        assertEquals("cancelled", cancelled.state)
        assertFalse(cancelled.isScheduled)
        assertTrue(cancelled.isCancelled)
        assertNull(cancelled.limitedAccount)

        val failed = UsageLimitContinue.parse(
            JSONObject()
                .put("turnItemId", "turn-12")
                .put("resetsAt", 1_700_000_100_000L)
                .put("continueAt", -1L)
                .put("state", "failed"),
        )!!
        assertNull(failed.continueAt)
        assertEquals(1_700_000_100_000L, failed.effectiveResetAt)
        assertEquals("failed", failed.state)
        assertFalse(failed.isScheduled)
        assertFalse(failed.isCancelled)
        assertNull(failed.limitedAccount)

        val defaultedOff = UsageLimitContinue.parse(
            JSONObject()
                .put("turnItemId", "turn-13")
                .put("resetsAt", 1_700_000_100_000L),
        )!!
        assertEquals("off", defaultedOff.state)
        assertFalse(defaultedOff.isScheduled)
        assertFalse(defaultedOff.isCancelled)
        assertNull(defaultedOff.continueAt)
        assertEquals(1_700_000_100_000L, defaultedOff.effectiveResetAt)
        assertNull(defaultedOff.limitedAccount)

        val explicitOff = UsageLimitContinue.parse(
            JSONObject()
                .put("turnItemId", "turn-14")
                .put("resetsAt", 1_700_000_100_000L)
                .put("state", "off")
                .put("limitedAccount", "backup@work.com"),
        )!!
        assertEquals("off", explicitOff.state)
        assertFalse(explicitOff.isScheduled)
        assertFalse(explicitOff.isCancelled)
        assertEquals("backup@work.com", explicitOff.limitedAccount)
    }
}
