package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentAvailabilityTest {
    private fun withFeed(block: (AgentAvailabilityFeed, () -> Int) -> Unit) {
        val client = OrcaClient(
            offer = PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 }),
            post = { it() },
            onFailure = {},
        )
        var changes = 0
        try {
            block(AgentAvailabilityFeed(client, onChange = { changes++ })) { changes }
        } finally {
            client.close()
        }
    }

    @Test
    fun registeredAgentInfoParseListReadsCapabilitiesManagedRuntimeAndDropsBadRows() {
        val json = JSONObject().put(
            "agents",
            JSONArray()
                .put(JSONObject().put("agent", "   ").put("capabilities", JSONObject()))
                .put(JSONObject().put("agent", "no-caps"))
                .put(
                    JSONObject()
                        .put("agent", "claude")
                        .put(
                            "capabilities",
                            JSONObject()
                                .put("rewind", true)
                                .put("compact", true)
                                .put("threadGoal", false)
                                .put("mcpServers", true)
                                .put("contextUsage", true)
                                .put("imagePrompts", true)
                                .put("steering", "inject")
                                .put("approvalEnforcement", "provider"),
                        )
                        .put("managedRuntime", true),
                )
                .put(
                    JSONObject()
                        .put("agent", "claude")
                        .put("capabilities", JSONObject()),
                )
                .put(
                    JSONObject()
                        .put("agent", "codex")
                        .put(
                            "capabilities",
                            JSONObject()
                                .put("rewind", "true")
                                .put("mcpServers", "true")
                                .put("steering", "  ")
                                .put("approvalEnforcement", "orca"),
                        )
                        .put("managedRuntime", "true"),
                ),
        )

        val parsed = RegisteredAgentInfo.parseList(json)
        assertEquals(
            listOf(
                RegisteredAgentInfo(
                    agent = "claude",
                    capabilities = RegisteredAgentCapabilities(
                        rewind = true,
                        compact = true,
                        threadGoal = false,
                        mcpServers = true,
                        contextUsage = true,
                        imagePrompts = true,
                        steering = "inject",
                        approvalEnforcement = "provider",
                    ),
                    managedRuntime = true,
                ),
                RegisteredAgentInfo(
                    agent = "codex",
                    capabilities = RegisteredAgentCapabilities(
                        rewind = false,
                        compact = false,
                        threadGoal = false,
                        mcpServers = false,
                        contextUsage = false,
                        imagePrompts = false,
                        steering = "queue",
                        approvalEnforcement = "orca",
                    ),
                    managedRuntime = false,
                ),
            ),
            parsed,
        )
        assertEquals(emptyList<RegisteredAgentInfo>(), RegisteredAgentInfo.parseList(JSONObject()))
    }

    @Test
    fun applyFrameHandlesAvailabilitySnapshotNoOpReplacementAndEnd() = withFeed { feed, _ ->
        val hostId = "host-1"
        assertEquals(emptyList<AgentAvailabilityEntry>(), feed.entriesOf(hostId))

        assertFalse(
            feed.applyFrame(hostId, JSONObject().put("type", "availability").put("agents", JSONArray())),
        )
        assertFalse(feed.applyFrame(hostId, JSONObject().put("type", "availability")))
        assertFalse(feed.applyFrame(hostId, JSONObject().put("type", "other")))

        val snapshot = JSONObject()
            .put("type", "availability")
            .put(
                "agents",
                JSONArray()
                    .put(JSONObject().put("agent", " ").put("state", "available"))
                    .put(JSONObject().put("agent", "missing-state"))
                    .put(
                        JSONObject()
                            .put("agent", "claude")
                            .put("state", "available")
                            .put("reason", "ignored-when-available")
                            .put("chatProgram", "available"),
                    )
                    .put(
                        JSONObject()
                            .put("agent", "claude")
                            .put("state", "refused")
                            .put("reason", "duplicate-dropped"),
                    )
                    .put(
                        JSONObject()
                            .put("agent", "codex")
                            .put("state", "refused")
                            .put("reason", "too-old")
                            .put("chatProgram", "installable"),
                    )
                    .put(
                        JSONObject()
                            .put("agent", "pi")
                            .put("state", "future-state")
                            .put("chatProgram", "future-program"),
                    ),
            )
        assertTrue(feed.applyFrame(hostId, snapshot))
        assertFalse(feed.applyFrame(hostId, snapshot))
        assertEquals(
            listOf(
                AgentAvailabilityEntry("claude", "available", reason = null, chatProgram = "available"),
                AgentAvailabilityEntry("codex", "refused", reason = "too-old", chatProgram = "installable"),
                AgentAvailabilityEntry("pi", "unknown", reason = null, chatProgram = "unknown"),
            ),
            feed.entriesOf(hostId),
        )
        assertEquals(emptyList<AgentAvailabilityEntry>(), feed.entriesOf("other-host"))

        val replacement = JSONObject()
            .put("type", "availability")
            .put(
                "agents",
                JSONArray().put(
                    JSONObject()
                        .put("agent", "opencode")
                        .put("state", "refused")
                        .put("reason", "x".repeat(80))
                        .put("chatProgram", "missing"),
                ),
            )
        assertTrue(feed.applyFrame(hostId, replacement))
        assertEquals(
            listOf(
                AgentAvailabilityEntry("opencode", "refused", reason = "x".repeat(64), chatProgram = "missing"),
            ),
            feed.entriesOf(hostId),
        )

        assertTrue(feed.applyFrame(hostId, JSONObject().put("type", "end")))
        assertEquals(emptyList<AgentAvailabilityEntry>(), feed.entriesOf(hostId))
        assertFalse(feed.applyFrame(hostId, JSONObject().put("type", "end")))
    }

    @Test
    fun startGatesOnCapabilityAndRemoveRetainStopManageHosts() {
        val pending = ArrayDeque<() -> Unit>()
        var changes = 0
        val client = OrcaClient(
            offer = PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 }),
            post = { pending.addLast(it) },
            onFailure = {},
        )
        try {
            val feed = AgentAvailabilityFeed(client, onChange = { changes++ })
            val unsupported = Host("host-old", "Old Host", emptySet())
            feed.start(unsupported)
            assertEquals(0, pending.size)

            val supported = Host("host-1", "Host 1", setOf(AGENT_AVAILABILITY_PHONE_CAP))
            val frame = JSONObject()
                .put("type", "availability")
                .put("agents", JSONArray().put(JSONObject().put("agent", "claude").put("state", "available")))
            assertTrue(feed.applyFrame("host-1", frame))
            assertTrue(feed.applyFrame("host-2", frame))
            assertTrue(feed.applyFrame(null, frame))

            feed.start(supported)
            feed.start(supported)
            assertEquals(1, pending.size)

            // onError removes host-1 call and clears cached entries for host-1 only.
            pending.removeFirst()()
            assertEquals(1, changes)
            assertEquals(emptyList<AgentAvailabilityEntry>(), feed.entriesOf("host-1"))
            assertEquals(1, feed.entriesOf("host-2").size)

            // Retry after onError issues a fresh call and does not re-notify when host map is empty.
            feed.start(supported)
            assertEquals(1, pending.size)
            pending.removeFirst()()
            assertEquals(1, changes)

            feed.removeHost("missing")
            assertEquals(1, changes)
            feed.removeHost("host-2")
            assertEquals(2, changes)
            assertEquals(emptyList<AgentAvailabilityEntry>(), feed.entriesOf("host-2"))

            feed.retainHosts(setOf(null))
            assertEquals(2, changes)
            assertEquals(1, feed.entriesOf(null).size)

            feed.retainHosts(emptySet())
            assertEquals(3, changes)
            assertEquals(emptyList<AgentAvailabilityEntry>(), feed.entriesOf(null))

            assertTrue(feed.applyFrame("host-3", frame))
            feed.stop()
            assertEquals(emptyList<AgentAvailabilityEntry>(), feed.entriesOf("host-3"))
        } finally {
            client.close()
        }
    }
}
