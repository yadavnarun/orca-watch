package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round67ModelsTest {
    @Test
    fun validatesOrcaSessionIds() {
        assertTrue(isOrcaSessionId("a1b2c3d4-e5f6-7890-abcd-ef1234567890"))
        assertTrue(isOrcaSessionId("session_1-abc"))
        assertTrue(isOrcaSessionId("12345678"))
        assertTrue(isOrcaSessionId("a".repeat(128)))

        assertFalse(isOrcaSessionId(null))
        assertFalse(isOrcaSessionId(""))
        assertFalse(isOrcaSessionId("quiet"))
        assertFalse(isOrcaSessionId("term_1"))
        assertFalse(isOrcaSessionId("term_12345678"))
        assertFalse(isOrcaSessionId("bad session"))
        assertFalse(isOrcaSessionId("orca:12345678"))
        assertFalse(isOrcaSessionId("a".repeat(129)))
    }

    @Test
    fun identitiesOverrideStaleRowStateChangedAtAndSettlement() {
        val snapshot = JSONObject()
            .put(
                "identities",
                JSONArray().put(
                    JSONObject()
                        .put("id", "w1")
                        .put("state", "failed")
                        .put("changedAt", 500L)
                        .put("settlement", "failed"),
                ),
            )
            .put(
                "rows",
                JSONArray().put(
                    JSONObject()
                        .put("id", "w1")
                        .put("kind", "worker")
                        .put("dispatchId", "d1")
                        .put("name", "worker-1")
                        .put("title", "Fix tests")
                        .put("agent", "claude")
                        .put("model", "opus")
                        .put("state", "running")
                        .put("changedAt", 100L)
                        .put("reason", "Exit code 1")
                        .put("progressNote", "Running suite"),
                ),
            )

        val entries = WorkerDockEntry.parseSnapshot(snapshot)
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("failed", entry.state)
        assertEquals(500L, entry.changedAt)
        assertEquals("failed", entry.settlement)
        assertEquals("Fix tests", entry.displayTitle)
        assertTrue(entry.needsAttention)
        assertFalse(entry.isActive)
        assertEquals("Failed", entry.statusLabel)
        assertEquals("Exit code 1", entry.detailLine)
    }

    @Test
    fun skipsNonWorkerRowsWithoutDispatchIdAndKeepsRowsWithDispatchId() {
        val snapshot = JSONObject().put(
            "rows",
            JSONArray()
                .put(JSONObject().put("id", "coord").put("kind", "coordinator").put("name", "Coord"))
                .put(JSONObject().put("id", "w-kind").put("kind", "worker").put("name", "Worker only"))
                .put(JSONObject().put("id", "w-disp").put("kind", "helper").put("dispatchId", "d2").put("name", "Dispatched")),
        )

        val entries = WorkerDockEntry.parseSnapshot(snapshot)
        assertEquals(setOf("w-kind", "w-disp"), entries.map { it.id }.toSet())
    }

    @Test
    fun elevatesLiveApprovalToNeedsYouUnlessSettledOrStopping() {
        val snapshot = JSONObject()
            .put(
                "identities",
                JSONArray()
                    .put(JSONObject().put("id", "w-open").put("state", "running").put("changedAt", 10L))
                    .put(JSONObject().put("id", "w-note").put("state", "running").put("changedAt", 20L))
                    .put(JSONObject().put("id", "w-settled").put("state", "running").put("changedAt", 30L).put("settlement", "done"))
                    .put(JSONObject().put("id", "w-stopping").put("state", "stopping").put("changedAt", 40L)),
            )
            .put(
                "rows",
                JSONArray()
                    .put(JSONObject().put("id", "w-open").put("kind", "worker").put("dispatchId", "d-open").put("name", "Open"))
                    .put(
                        JSONObject().put("id", "w-note").put("kind", "worker").put("dispatchId", "d-note")
                            .put("name", "Noted").put("progressNote", "Waiting on rm"),
                    )
                    .put(JSONObject().put("id", "w-settled").put("kind", "worker").put("dispatchId", "d-settled").put("name", "Settled"))
                    .put(JSONObject().put("id", "w-stopping").put("kind", "worker").put("dispatchId", "d-stopping").put("name", "Stopping")),
            )

        val approvals = listOf(
            WorkerApproval("a1", "d-open", "Open", "Allow bash?", "", canAllow = true, canDeny = true),
            WorkerApproval("a2", "d-note", "Noted", "Allow rm?", "", canAllow = true, canDeny = true),
            WorkerApproval("a3", "d-settled", "Settled", "Ignore me", "", canAllow = true, canDeny = true),
            WorkerApproval("a4", "d-stopping", "Stopping", "Ignore me too", "", canAllow = true, canDeny = true),
        )

        val byId = WorkerDockEntry.parseSnapshot(snapshot, approvals).associateBy { it.id }
        assertEquals("needs-you", byId.getValue("w-open").state)
        assertEquals("Allow bash?", byId.getValue("w-open").progressNote)
        assertEquals("needs-you", byId.getValue("w-note").state)
        assertEquals("Waiting on rm", byId.getValue("w-note").progressNote)
        assertEquals("running", byId.getValue("w-settled").state)
        assertEquals("stopping", byId.getValue("w-stopping").state)
    }

    @Test
    fun ordersByAttentionPriorityThenNewestChangedAt() {
        val snapshot = JSONObject().put(
            "rows",
            JSONArray()
                .put(JSONObject().put("id", "idle-old").put("kind", "worker").put("dispatchId", "d1").put("state", "idle").put("changedAt", 10L))
                .put(JSONObject().put("id", "idle-new").put("kind", "worker").put("dispatchId", "d2").put("state", "unavailable").put("changedAt", 900L))
                .put(JSONObject().put("id", "active-old").put("kind", "worker").put("dispatchId", "d3").put("state", "running").put("changedAt", 50L))
                .put(JSONObject().put("id", "active-new").put("kind", "worker").put("dispatchId", "d4").put("state", "waiting").put("changedAt", 300L))
                .put(JSONObject().put("id", "fail-old").put("kind", "worker").put("dispatchId", "d5").put("state", "failed").put("changedAt", 100L))
                .put(JSONObject().put("id", "fail-new").put("kind", "worker").put("dispatchId", "d6").put("state", "unexpected").put("changedAt", 200L))
                .put(JSONObject().put("id", "ask-old").put("kind", "worker").put("dispatchId", "d7").put("state", "needs-you").put("changedAt", 20L))
                .put(JSONObject().put("id", "ask-new").put("kind", "worker").put("dispatchId", "d8").put("state", "needs-you").put("changedAt", 80L)),
        )

        val ordered = WorkerDockEntry.parseSnapshot(snapshot).map { it.id }
        assertEquals(
            listOf("ask-new", "ask-old", "fail-new", "fail-old", "active-new", "active-old", "idle-new", "idle-old"),
            ordered,
        )
    }

    @Test
    fun formatsDetailLineStatusLabelAndDisplayTitle() {
        val failed = WorkerDockEntry("1", "d1", "w1", "", null, null, "failed", 1L, "Boom", "Ignored", null)
        assertEquals("w1", failed.displayTitle)
        assertEquals("Failed", failed.statusLabel)
        assertEquals("Boom", failed.detailLine)

        val unexpectedFallback = WorkerDockEntry("2", "d2", "w2", "Job", null, null, "unexpected", 1L, " ", "Ignored", null)
        assertEquals("Job", unexpectedFallback.displayTitle)
        assertEquals("Stopped unexpectedly", unexpectedFallback.statusLabel)
        assertEquals("Stopped unexpectedly", unexpectedFallback.detailLine)

        val running = WorkerDockEntry("3", "d3", "w3", "Build", null, null, "running", 1L, "Err", "Compiling", null)
        assertEquals("Working", running.statusLabel)
        assertEquals("Compiling", running.detailLine)
        assertTrue(running.isActive)
        assertFalse(running.needsAttention)

        val idle = WorkerDockEntry("4", "d4", "w4", "Idle", null, null, "idle", 1L, null, null, null)
        assertEquals("Idle", idle.statusLabel)
        assertEquals("Idle", idle.detailLine)
        assertFalse(idle.isActive)

        val custom = WorkerDockEntry("5", "d5", "w5", "Other", null, null, "on_hold-now", 1L, null, null, null)
        assertEquals("On hold now", custom.statusLabel)
    }

    @Test
    fun formatsWorkerDockSummary() {
        assertEquals("", WorkerDockEntry.summary(emptyList()))

        val single = WorkerDockEntry("1", "d1", "w1", "Build", null, null, "running", 1L, null, "Running gradle", null)
        assertEquals("Running gradle", WorkerDockEntry.summary(listOf(single)))

        val mixed = listOf(
            WorkerDockEntry("1", "d1", "w1", "", null, null, "needs-you", 1L, null, null, null),
            WorkerDockEntry("2", "d2", "w2", "", null, null, "unexpected", 1L, null, null, null),
            WorkerDockEntry("3", "d3", "w3", "", null, null, "running", 1L, null, null, null),
            WorkerDockEntry("4", "d4", "w4", "", null, null, "starting", 1L, null, null, null),
            WorkerDockEntry("5", "d5", "w5", "", null, null, "waiting", 1L, null, null, null),
        )
        assertEquals("1 needs you · 1 failed · 2 working · 1 waiting", WorkerDockEntry.summary(mixed))

        val idleOnly = listOf(
            WorkerDockEntry("1", "d1", "w1", "", null, null, "idle", 1L, null, null, null),
            WorkerDockEntry("2", "d2", "w2", "", null, null, "unavailable", 1L, null, null, null),
        )
        assertEquals("2 workers", WorkerDockEntry.summary(idleOnly))
    }

    @Test
    fun parsesAllPartyLocationVariants() {
        val chat = PartyLocation.parse(
            JSONObject().put("location", JSONObject().put("kind", "chat").put("sessionId", "sess-1234").put("worktreeId", "wt-1")),
        ) as PartyLocation.Chat
        assertEquals("sess-1234", chat.sessionId)
        assertEquals("wt-1", chat.worktreeId)

        val chatNoWt = PartyLocation.parse(
            JSONObject().put("location", JSONObject().put("kind", "chat").put("sessionId", "sess-5678")),
        ) as PartyLocation.Chat
        assertEquals("sess-5678", chatNoWt.sessionId)
        assertNull(chatNoWt.worktreeId)

        val localTerm = PartyLocation.parse(
            JSONObject().put("location", JSONObject().put("kind", "terminal").put("handle", "term_1")),
        ) as PartyLocation.Terminal
        assertEquals("term_1", localTerm.handle)
        assertFalse(localTerm.remote)

        val remoteTerm = PartyLocation.parse(
            JSONObject().put(
                "location",
                JSONObject().put("kind", "terminal").put("handle", "term_2").put("environmentId", "env-1"),
            ),
        ) as PartyLocation.Terminal
        assertEquals("term_2", remoteTerm.handle)
        assertTrue(remoteTerm.remote)

        val remote = PartyLocation.parse(JSONObject().put("pairedServer", "Build Box")) as PartyLocation.Remote
        assertEquals("Build Box", remote.server)

        val missing = PartyLocation.parse(JSONObject().put("lost", "closed")) as PartyLocation.Missing
        assertEquals("closed", missing.lost)

        val incompleteChat = PartyLocation.parse(
            JSONObject().put("location", JSONObject().put("kind", "chat")).put("lost", "gone"),
        ) as PartyLocation.Missing
        assertEquals("gone", incompleteChat.lost)

        val incompleteTerm = PartyLocation.parse(
            JSONObject().put("location", JSONObject().put("kind", "terminal")),
        ) as PartyLocation.Missing
        assertNull(incompleteTerm.lost)
    }
}
