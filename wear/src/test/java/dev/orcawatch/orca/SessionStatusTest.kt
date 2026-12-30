package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStatusTest {
    private fun withFeed(block: (SessionStatusFeed) -> Unit) = withCountingFeed { feed, _ ->
        block(feed)
    }

    private fun withCountingFeed(block: (SessionStatusFeed, () -> Int) -> Unit) {
        val client = OrcaClient(
            offer = PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 }),
            post = { it() },
            onFailure = {},
        )
        var changes = 0
        try {
            block(SessionStatusFeed(client, onChange = { changes++ })) { changes }
        } finally {
            client.close()
        }
    }

    private fun statusEvent(sessionId: String): JSONObject = JSONObject()
        .put("type", "status")
        .put("session", JSONObject().put("sessionId", sessionId))

    private fun limitJson(
        turnItemId: String = "turn-1",
        resetsAt: Long = 1_700_000_000_000L,
        continueAt: Long? = 1_700_000_060_000L,
        state: String = "scheduled",
        limitedAccount: String? = "work@example.com",
    ): JSONObject = JSONObject()
        .put("turnItemId", turnItemId)
        .put("resetsAt", resetsAt)
        .put("state", state)
        .apply {
            if (continueAt != null) put("continueAt", continueAt)
            if (limitedAccount != null) put("limitedAccount", limitedAccount)
        }

    @Test
    fun applyEventHandlesSnapshotStatusRemovedAndEnd() = withFeed { feed ->
        val hostId = "host-1"
        assertFalse(
            feed.applyEvent(hostId, JSONObject().put("type", "snapshot").put("sessions", JSONArray())),
        )

        val snapshot = JSONObject()
            .put("type", "snapshot")
            .put(
                "sessions",
                JSONArray()
                    .put(JSONObject().put("sessionId", "   "))
                    .put(
                        JSONObject()
                            .put("sessionId", "s-1")
                            .put("awaitsQuestion", JSONObject().put("itemId", "q-1").put("text", "Deploy now?")),
                    )
                    .put(
                        JSONObject()
                            .put("sessionId", "s-2")
                            .put("usageLimitContinue", limitJson()),
                    ),
            )
        assertTrue(feed.applyEvent(hostId, snapshot))
        assertFalse(feed.applyEvent(hostId, snapshot))
        assertEquals(AsyncQuestion("q-1", "Deploy now?"), feed.statusOf(hostId, "s-1")?.awaitsQuestion)
        assertEquals(1_700_000_060_000L, feed.statusOf(hostId, "s-2")?.usageLimitContinue?.continueAt)
        assertNull(feed.statusOf("other-host", "s-1"))

        val updated = JSONObject()
            .put("type", "status")
            .put(
                "session",
                JSONObject()
                    .put("sessionId", "s-1")
                    .put("awaitsQuestion", JSONObject().put("itemId", "q-2").put("text", "Keep going?")),
            )
        assertTrue(feed.applyEvent(hostId, updated))
        assertFalse(feed.applyEvent(hostId, updated))
        assertEquals(AsyncQuestion("q-2", "Keep going?"), feed.statusOf(hostId, "s-1")?.awaitsQuestion)

        // Snapshot replaces the previous map for that host.
        val replacement = JSONObject()
            .put("type", "snapshot")
            .put("sessions", JSONArray().put(JSONObject().put("sessionId", "s-3")))
        assertTrue(feed.applyEvent(hostId, replacement))
        assertNull(feed.statusOf(hostId, "s-1"))
        assertNull(feed.statusOf(hostId, "s-2"))
        assertEquals("s-3", feed.statusOf(hostId, "s-3")?.sessionId)

        assertFalse(
            feed.applyEvent(
                hostId,
                JSONObject().put("type", "removed").put("sessionIds", JSONArray().put("missing").put(JSONObject.NULL)),
            ),
        )
        assertTrue(
            feed.applyEvent(
                hostId,
                JSONObject().put("type", "removed").put("sessionIds", JSONArray().put("s-3")),
            ),
        )
        assertNull(feed.statusOf(hostId, "s-3"))

        // End clears remaining statuses for the host and returns false when already empty.
        assertFalse(feed.applyEvent(hostId, JSONObject().put("type", "end")))
        assertTrue(feed.applyEvent(hostId, updated))
        assertTrue(feed.applyEvent(hostId, JSONObject().put("type", "end")))
        assertNull(feed.statusOf(hostId, "s-1"))
    }

    @Test
    fun applyEventSkipsAwaitsQuestionWhenMatchingSkippedThrough() = withFeed { feed ->
        val skipped = JSONObject()
            .put("type", "status")
            .put(
                "session",
                JSONObject()
                    .put("sessionId", "s-1")
                    .put("asyncQuestionsSkippedThrough", "q-1")
                    .put("awaitsQuestion", JSONObject().put("itemId", "q-1").put("text", "Old question?")),
            )
        assertTrue(feed.applyEvent(null, skipped))
        val status = feed.statusOf(null, "s-1")
        assertNull(status?.awaitsQuestion)
        assertEquals("q-1", status?.asyncQuestionsSkippedThrough)

        val newer = JSONObject()
            .put("type", "status")
            .put(
                "session",
                JSONObject()
                    .put("sessionId", "s-1")
                    .put("asyncQuestionsSkippedThrough", "q-1")
                    .put("awaitsQuestion", JSONObject().put("itemId", "q-2").put("text", "New question?")),
            )
        assertTrue(feed.applyEvent(null, newer))
        assertEquals(AsyncQuestion("q-2", "New question?"), feed.statusOf(null, "s-1")?.awaitsQuestion)
    }

    @Test
    fun applyEventParsesAndClearsUsageLimitContinue() = withFeed { feed ->
        val withLimit = JSONObject()
            .put("type", "status")
            .put(
                "session",
                JSONObject()
                    .put("sessionId", "s-1")
                    .put(
                        "usageLimitContinue",
                        limitJson(
                            turnItemId = "turn-7",
                            resetsAt = 1_700_000_000_000L,
                            continueAt = 1_700_000_120_000L,
                            state = "scheduled",
                            limitedAccount = "acct-a",
                        ),
                    ),
            )
        assertTrue(feed.applyEvent("host-1", withLimit))
        assertEquals(
            UsageLimitContinue(
                turnItemId = "turn-7",
                resetsAt = 1_700_000_000_000L,
                continueAt = 1_700_000_120_000L,
                state = "scheduled",
                limitedAccount = "acct-a",
            ),
            feed.statusOf("host-1", "s-1")?.usageLimitContinue,
        )

        val cleared = JSONObject()
            .put("type", "status")
            .put(
                "session",
                JSONObject()
                    .put("sessionId", "s-1")
                    .put("usageLimitContinue", JSONObject.NULL),
            )
        assertTrue(feed.applyEvent("host-1", cleared))
        assertNull(feed.statusOf("host-1", "s-1")?.usageLimitContinue)
        assertFalse(feed.applyEvent("host-1", cleared))
    }

    @Test
    fun removeHostClearsOnlyTargetHostAndCountsOnChange() = withCountingFeed { feed, changes ->
        assertTrue(feed.applyEvent(null, statusEvent("s-local")))
        assertTrue(feed.applyEvent("host-1", statusEvent("s-1")))
        assertTrue(feed.applyEvent("host-2", statusEvent("s-2")))

        feed.removeHost("missing")
        assertEquals(0, changes())

        feed.removeHost("host-1")
        assertEquals(1, changes())
        assertNull(feed.statusOf("host-1", "s-1"))
        assertEquals("s-local", feed.statusOf(null, "s-local")?.sessionId)
        assertEquals("s-2", feed.statusOf("host-2", "s-2")?.sessionId)

        feed.removeHost("host-1")
        assertEquals(1, changes())

        feed.removeHost(null)
        assertEquals(2, changes())
        assertNull(feed.statusOf(null, "s-local"))
        assertEquals("s-2", feed.statusOf("host-2", "s-2")?.sessionId)
    }

    @Test
    fun retainHostsDropsMissingHostsAndCallsOnChangeAtMostOnce() = withCountingFeed { feed, changes ->
        assertTrue(feed.applyEvent(null, statusEvent("s-local")))
        assertTrue(feed.applyEvent("host-1", statusEvent("s-1")))
        assertTrue(feed.applyEvent("host-2", statusEvent("s-2")))

        feed.retainHosts(setOf(null, "host-1", "host-2"))
        assertEquals(0, changes())

        feed.retainHosts(setOf("host-2"))
        assertEquals(1, changes())
        assertNull(feed.statusOf(null, "s-local"))
        assertNull(feed.statusOf("host-1", "s-1"))
        assertEquals("s-2", feed.statusOf("host-2", "s-2")?.sessionId)

        feed.retainHosts(setOf("host-2"))
        assertEquals(1, changes())

        feed.retainHosts(emptySet())
        assertEquals(2, changes())
        assertNull(feed.statusOf("host-2", "s-2"))

        feed.retainHosts(emptySet())
        assertEquals(2, changes())
    }

    @Test
    fun startOnErrorClearsCallAndCachedHostStatus() {
        val pending = ArrayDeque<() -> Unit>()
        var changes = 0
        val client = OrcaClient(
            offer = PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 }),
            post = { pending.addLast(it) },
            onFailure = {},
        )
        try {
            val feed = SessionStatusFeed(client, onChange = { changes++ })
            assertTrue(feed.applyEvent("host-1", statusEvent("s-1")))
            assertTrue(feed.applyEvent("host-2", statusEvent("s-2")))

            val host = Host("host-1", "Host 1", setOf(SessionStatusFeed.STATUS_FEED))
            feed.start(host)
            feed.start(host)
            assertEquals(1, pending.size)

            pending.removeFirst()()
            assertEquals(1, changes)
            assertNull(feed.statusOf("host-1", "s-1"))
            assertEquals("s-2", feed.statusOf("host-2", "s-2")?.sessionId)

            // onError removed host-1 from calls, so a retry schedules a new call and does not re-notify when empty.
            feed.start(host)
            assertEquals(1, pending.size)
            pending.removeFirst()()
            assertEquals(1, changes)
        } finally {
            client.close()
        }
    }
}
