package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round83ModelsTest {
    @Test
    fun gitUpstreamInfoParsesOptionalBooleansNullFalseAndTrue() {
        val absent = GitUpstreamInfo.parse(JSONObject().put("hasUpstream", true))
        assertTrue(absent.hasUpstream)
        assertNull(absent.upstreamName)
        assertEquals(0, absent.ahead)
        assertEquals(0, absent.behind)
        assertNull(absent.hasConfiguredPushTarget)
        assertNull(absent.behindCommitsArePatchEquivalent)
        assertNull(absent.hasPatchIdCollision)
        assertNull(absent.pullFastForwardOnly)
        assertNull(absent.pushesToUpstream)
        assertNull(absent.headOid)
        assertNull(absent.upstreamOid)

        val nulls = GitUpstreamInfo.parse(
            JSONObject()
                .put("hasUpstream", false)
                .put("upstreamName", "   ")
                .put("ahead", -2)
                .put("behind", -1)
                .put("hasConfiguredPushTarget", JSONObject.NULL)
                .put("behindCommitsArePatchEquivalent", JSONObject.NULL)
                .put("hasPatchIdCollision", JSONObject.NULL)
                .put("pullFastForwardOnly", JSONObject.NULL)
                .put("pushesToUpstream", JSONObject.NULL)
                .put("headOid", JSONObject.NULL)
                .put("upstreamOid", ""),
        )
        assertFalse(nulls.hasUpstream)
        assertNull(nulls.upstreamName)
        assertEquals(0, nulls.ahead)
        assertEquals(0, nulls.behind)
        assertNull(nulls.hasConfiguredPushTarget)
        assertNull(nulls.behindCommitsArePatchEquivalent)
        assertNull(nulls.hasPatchIdCollision)
        assertNull(nulls.pullFastForwardOnly)
        assertNull(nulls.pushesToUpstream)
        assertNull(nulls.headOid)
        assertNull(nulls.upstreamOid)

        val falses = GitUpstreamInfo.parse(
            JSONObject()
                .put("hasUpstream", true)
                .put("upstreamName", " origin/main ")
                .put("ahead", 1)
                .put("behind", 2)
                .put("hasConfiguredPushTarget", false)
                .put("behindCommitsArePatchEquivalent", false)
                .put("hasPatchIdCollision", false)
                .put("pullFastForwardOnly", false)
                .put("pushesToUpstream", false)
                .put("headOid", " abc123 ")
                .put("upstreamOid", " def456 "),
        )
        assertTrue(falses.hasUpstream)
        assertEquals("origin/main", falses.upstreamName)
        assertEquals(1, falses.ahead)
        assertEquals(2, falses.behind)
        assertEquals(false, falses.hasConfiguredPushTarget)
        assertEquals(false, falses.behindCommitsArePatchEquivalent)
        assertEquals(false, falses.hasPatchIdCollision)
        assertEquals(false, falses.pullFastForwardOnly)
        assertEquals(false, falses.pushesToUpstream)
        assertEquals("abc123", falses.headOid)
        assertEquals("def456", falses.upstreamOid)

        val trues = GitUpstreamInfo.parse(
            JSONObject()
                .put("hasUpstream", true)
                .put("hasConfiguredPushTarget", true)
                .put("behindCommitsArePatchEquivalent", true)
                .put("hasPatchIdCollision", true)
                .put("pullFastForwardOnly", true)
                .put("pushesToUpstream", true),
        )
        assertEquals(true, trues.hasConfiguredPushTarget)
        assertEquals(true, trues.behindCommitsArePatchEquivalent)
        assertEquals(true, trues.hasPatchIdCollision)
        assertEquals(true, trues.pullFastForwardOnly)
        assertEquals(true, trues.pushesToUpstream)

        val nonBooleans = GitUpstreamInfo.parse(
            JSONObject()
                .put("hasUpstream", true)
                .put("hasConfiguredPushTarget", "no")
                .put("behindCommitsArePatchEquivalent", 123)
                .put("hasPatchIdCollision", JSONObject())
                .put("pullFastForwardOnly", "true")
                .put("pushesToUpstream", JSONArray()),
        )
        assertNull(nonBooleans.hasConfiguredPushTarget)
        assertNull(nonBooleans.behindCommitsArePatchEquivalent)
        assertNull(nonBooleans.hasPatchIdCollision)
        assertNull(nonBooleans.pullFastForwardOnly)
        assertNull(nonBooleans.pushesToUpstream)
    }

    @Test
    fun gitUpstreamInfoWarningLabelRespectsPriority() {
        assertEquals(
            "Patch-id collision detected",
            GitUpstreamInfo(
                hasUpstream = true,
                behind = 2,
                hasPatchIdCollision = true,
                behindCommitsArePatchEquivalent = true,
                pullFastForwardOnly = false,
            ).warningLabel,
        )
        assertEquals(
            "Patch-id collision detected",
            GitUpstreamInfo(
                hasUpstream = true,
                behind = 0,
                hasPatchIdCollision = true,
            ).warningLabel,
        )
        assertEquals(
            "Behind commits already applied",
            GitUpstreamInfo(
                hasUpstream = true,
                behind = 2,
                hasPatchIdCollision = false,
                behindCommitsArePatchEquivalent = true,
                pullFastForwardOnly = false,
            ).warningLabel,
        )
        assertEquals(
            "Pull cannot fast-forward",
            GitUpstreamInfo(
                hasUpstream = true,
                behind = 1,
                hasPatchIdCollision = null,
                behindCommitsArePatchEquivalent = false,
                pullFastForwardOnly = false,
            ).warningLabel,
        )
        assertNull(
            GitUpstreamInfo(
                hasUpstream = true,
                behind = 0,
                hasPatchIdCollision = false,
                behindCommitsArePatchEquivalent = true,
                pullFastForwardOnly = false,
            ).warningLabel,
        )
        assertNull(
            GitUpstreamInfo(
                hasUpstream = true,
                behind = 2,
                hasPatchIdCollision = null,
                behindCommitsArePatchEquivalent = null,
                pullFastForwardOnly = null,
            ).warningLabel,
        )
        assertNull(
            GitUpstreamInfo(
                hasUpstream = true,
                behind = 2,
                pullFastForwardOnly = true,
            ).warningLabel,
        )
        assertNull(
            GitUpstreamInfo(
                hasUpstream = false,
                behind = 2,
                hasPatchIdCollision = true,
                behindCommitsArePatchEquivalent = true,
                pullFastForwardOnly = false,
            ).warningLabel,
        )
    }

    @Test
    fun gitUpstreamInfoSummaryLabelFormatsAllStates() {
        assertEquals(
            "No upstream",
            GitUpstreamInfo(hasUpstream = false, upstreamName = "origin/main", ahead = 3, behind = 1).summaryLabel,
        )
        assertEquals("Up to date", GitUpstreamInfo(hasUpstream = true).summaryLabel)
        assertEquals(
            "Up to date · origin/main",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "origin/main").summaryLabel,
        )
        assertEquals("↑3", GitUpstreamInfo(hasUpstream = true, ahead = 3).summaryLabel)
        assertEquals(
            "↑3 · origin/feat",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "origin/feat", ahead = 3).summaryLabel,
        )
        assertEquals("↓2", GitUpstreamInfo(hasUpstream = true, behind = 2).summaryLabel)
        assertEquals(
            "↓2 · origin/main",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "origin/main", behind = 2).summaryLabel,
        )
        assertEquals("↑3 ↓2", GitUpstreamInfo(hasUpstream = true, ahead = 3, behind = 2).summaryLabel)
        assertEquals(
            "↑3 ↓2 · origin/main",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "origin/main", ahead = 3, behind = 2).summaryLabel,
        )
        assertEquals(
            "↑1",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "   ", ahead = 1).summaryLabel,
        )
        assertEquals(
            "origin/main",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "origin/main", ahead = 3, behind = 2).summaryLabel(includeCounts = false),
        )
        assertEquals(
            "↑3 ↓2 · origin/main",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "origin/main", ahead = 3, behind = 2).summaryLabel(includeCounts = true),
        )
        assertEquals(
            "↑3",
            GitUpstreamInfo(hasUpstream = true, upstreamName = null, ahead = 3).summaryLabel(includeCounts = false),
        )
        assertEquals(
            "↑1",
            GitUpstreamInfo(hasUpstream = true, upstreamName = "   ", ahead = 1).summaryLabel(includeCounts = false),
        )
        assertEquals(
            "No upstream",
            GitUpstreamInfo(hasUpstream = false, upstreamName = "origin/main", ahead = 3).summaryLabel(includeCounts = false),
        )
    }

    @Test
    fun sshTargetSummaryParsesAndDropsBlankIdOrLabel() {
        assertNull(SshTargetSummary.parse(JSONObject().put("id", "").put("label", "Prod")))
        assertNull(SshTargetSummary.parse(JSONObject().put("id", "   ").put("label", "Prod")))
        assertNull(SshTargetSummary.parse(JSONObject().put("id", "ssh-1").put("label", "   ")))
        assertNull(SshTargetSummary.parse(JSONObject().put("label", "Prod")))
        assertNull(SshTargetSummary.parse(JSONObject().put("id", "ssh-1")))

        val parsed = SshTargetSummary.parse(
            JSONObject()
                .put("id", " ssh-1 ")
                .put("label", " Devbox ")
                .put("generation", 4)
                .put("connected", true)
                .put("connectionStatus", " connected ")
                .put("remotePlatform", " linux ")
                .put("managedServer", true),
        )!!
        assertEquals("ssh-1", parsed.id)
        assertEquals("Devbox", parsed.label)
        assertEquals(4, parsed.generation)
        assertTrue(parsed.connected)
        assertEquals("connected", parsed.connectionStatus)
        assertEquals("linux", parsed.remotePlatform)
        assertTrue(parsed.managedServer)

        val zeroGen = SshTargetSummary.parse(
            JSONObject().put("id", "ssh-0").put("label", "Zero").put("generation", 0),
        )!!
        assertEquals(0, zeroGen.generation)
        assertFalse(zeroGen.connected)
        assertNull(zeroGen.connectionStatus)
        assertNull(zeroGen.remotePlatform)
        assertFalse(zeroGen.managedServer)

        val badGen = SshTargetSummary.parse(
            JSONObject().put("id", "ssh-b").put("label", "BadGen").put("generation", "abc"),
        )!!
        assertNull(badGen.generation)

        val fracGen = SshTargetSummary.parse(
            JSONObject().put("id", "ssh-f").put("label", "FracGen").put("generation", 1.5),
        )!!
        assertNull(fracGen.generation)

        val list = SshTargetSummary.parseList(
            JSONObject().put(
                "targets",
                JSONArray()
                    .put(JSONObject().put("id", "ssh-1").put("label", "One"))
                    .put(JSONObject().put("id", "  ").put("label", "BlankId"))
                    .put(JSONObject().put("id", "ssh-2").put("label", ""))
                    .put("not-an-object")
                    .put(JSONObject().put("id", "ssh-3").put("label", "Three").put("managedServer", true)),
            ),
        )
        assertEquals(listOf("ssh-1", "ssh-3"), list.map { it.id })
        assertTrue(SshTargetSummary.parseList(JSONObject()).isEmpty())
        assertTrue(SshTargetSummary.parseList(JSONObject().put("targets", JSONObject.NULL)).isEmpty())
    }

    @Test
    fun sshTargetSummaryStatusLabelAndSubtitle() {
        assertEquals(
            "Connected",
            SshTargetSummary(id = "1", label = "A", connected = true, connectionStatus = "error").statusLabel,
        )
        assertEquals(
            "Connected",
            SshTargetSummary(id = "1", label = "A", connected = false, connectionStatus = "connected").statusLabel,
        )
        assertEquals(
            "Connected",
            SshTargetSummary(id = "1", label = "A", connected = false, connectionStatus = "CONNECTED").statusLabel,
        )
        assertEquals(
            "Connecting…",
            SshTargetSummary(id = "1", label = "A", connectionStatus = "connecting").statusLabel,
        )
        assertEquals(
            "Error",
            SshTargetSummary(id = "1", label = "A", connectionStatus = "error").statusLabel,
        )
        assertEquals(
            "Failed",
            SshTargetSummary(id = "1", label = "A", connectionStatus = "failed").statusLabel,
        )
        assertEquals(
            "Disconnected",
            SshTargetSummary(id = "1", label = "A", connectionStatus = "disconnected").statusLabel,
        )
        assertEquals(
            "Disconnected",
            SshTargetSummary(id = "1", label = "A", connectionStatus = null).statusLabel,
        )
        assertEquals(
            "Disconnected",
            SshTargetSummary(id = "1", label = "A", connectionStatus = "idle").statusLabel,
        )

        assertEquals(
            "Connected · linux · Managed",
            SshTargetSummary(
                id = "1",
                label = "A",
                connected = true,
                remotePlatform = "linux",
                managedServer = true,
            ).subtitle,
        )
        assertEquals(
            "Connecting… · darwin",
            SshTargetSummary(
                id = "1",
                label = "A",
                connectionStatus = "connecting",
                remotePlatform = "darwin",
                managedServer = false,
            ).subtitle,
        )
        assertEquals(
            "Failed · Managed",
            SshTargetSummary(
                id = "1",
                label = "A",
                connectionStatus = "failed",
                remotePlatform = "   ",
                managedServer = true,
            ).subtitle,
        )
        assertEquals(
            "Disconnected",
            SshTargetSummary(id = "1", label = "A").subtitle,
        )

        val connectedErr = SshTargetSummary(id = "1", label = "A", connected = true, connectionStatus = "error")
        assertTrue(connectedErr.isConnected)
        assertFalse(connectedErr.isConnecting)
        assertFalse(connectedErr.isFailed)

        val connecting = SshTargetSummary(id = "1", label = "A", connectionStatus = "CONNECTING")
        assertFalse(connecting.isConnected)
        assertTrue(connecting.isConnecting)
        assertFalse(connecting.isFailed)

        val errored = SshTargetSummary(id = "1", label = "A", connectionStatus = "error")
        assertFalse(errored.isConnected)
        assertFalse(errored.isConnecting)
        assertTrue(errored.isFailed)

        val failed = SshTargetSummary(id = "1", label = "A", connectionStatus = "failed")
        assertFalse(failed.isConnected)
        assertFalse(failed.isConnecting)
        assertTrue(failed.isFailed)

        val idle = SshTargetSummary(id = "1", label = "A", connectionStatus = "idle")
        assertFalse(idle.isConnected)
        assertFalse(idle.isConnecting)
        assertFalse(idle.isFailed)
    }
}
