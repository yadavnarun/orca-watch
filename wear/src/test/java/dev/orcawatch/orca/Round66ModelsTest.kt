package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round66ModelsTest {
    @Test
    fun parsesCurrentAndLegacyPairedServerAsks() {
        val current = PairedServerAsk.parse(
            JSONObject()
                .put("kind", "server_access")
                .put("messageId", "mail-1")
                .put("waitingMessageIds", JSONArray().put("mail-1").put("mail-2"))
                .put("environmentId", "env-1")
                .put("serverName", "Build Box")
                .put("botId", "busy-bot")
                .put("botName", "Busy bot")
                .put("from", JSONObject().put("label", "Build Box")),
        )!!
        assertEquals("mail-1", current.messageId)
        assertEquals("Build Box", current.serverName)
        assertEquals("Busy bot", current.botName)
        assertTrue(current.isServerAccess)
        assertEquals(2, current.waitingCount)
        assertNull(current.subject)

        val legacy = PairedServerAsk.parse(
            JSONObject()
                .put("messageId", "mail-old")
                .put("botId", "watch-bot")
                .put("subject", "Can I read PRs?")
                .put("body", "Checking repo status")
                .put("from", JSONObject().put("label", "Laptop").put("sender", JSONObject().put("computer", "laptop"))),
        )!!
        assertFalse(legacy.isServerAccess)
        assertEquals("Laptop", legacy.serverName)
        assertEquals("Can I read PRs?", legacy.subject)
        assertEquals(1, legacy.waitingCount)

        assertNull(PairedServerAsk.parse(JSONObject().put("botId", "x")))
        assertNull(PairedServerAsk.parse(JSONObject().put("messageId", "m").put("botId", "x")))
    }

    @Test
    fun parsesAtRiskLocalFilesWarningsAndCleanState() {
        val risky = AtRiskLocalFiles.parse(
            JSONObject()
                .put("count", 2)
                .put("samplePaths", JSONArray().put("apps/web/.env.local").put(".env"))
                .put("complete", true),
        )
        assertTrue(risky.hasRisk)
        assertEquals("2 local files at risk (.env.local, .env)", risky.warningLabel)

        val single = AtRiskLocalFiles.parse(
            JSONObject().put("count", 1).put("samplePaths", JSONArray().put(".env.local")).put("complete", true),
        )
        assertEquals("1 local file at risk (.env.local)", single.warningLabel)

        val incomplete = AtRiskLocalFiles.parse(JSONObject().put("count", 0).put("complete", false))
        assertTrue(incomplete.hasRisk)
        assertEquals("Couldn't finish checking local files", incomplete.warningLabel)

        val clean = AtRiskLocalFiles.parse(JSONObject().put("count", 0).put("samplePaths", JSONArray()).put("complete", true))
        assertFalse(clean.hasRisk)
        assertNull(clean.warningLabel)
    }
}
