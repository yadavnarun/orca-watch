package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round71ModelsTest {
    @Test
    fun restartResumeResultHasRefusalOnlyFlag() {
        val refusalOnly = RestartResumeResult.parse(
            JSONObject()
                .put("resumed", JSONArray().put(JSONObject().put("outcome", "refused")))
                .put("continued", JSONArray().put(JSONObject().put("outcome", "refused"))),
        )
        assertTrue(refusalOnly.hasRefusalOnly)

        val withResumed = RestartResumeResult.parse(
            JSONObject()
                .put(
                    "resumed",
                    JSONArray()
                        .put(JSONObject().put("outcome", "resumed"))
                        .put(JSONObject().put("outcome", "refused")),
                ),
        )
        assertFalse(withResumed.hasRefusalOnly)

        val withContinued = RestartResumeResult.parse(
            JSONObject()
                .put("resumed", JSONArray().put(JSONObject().put("outcome", "refused")))
                .put("continued", JSONArray().put(JSONObject().put("outcome", "pending"))),
        )
        assertFalse(withContinued.hasRefusalOnly)

        val withDismissed = RestartResumeResult.parse(
            JSONObject()
                .put("dismissed", 1)
                .put("resumed", JSONArray().put(JSONObject().put("outcome", "refused"))),
        )
        assertFalse(withDismissed.hasRefusalOnly)

        assertFalse(RestartResumeResult.parse(JSONObject()).hasRefusalOnly)
    }

    @Test
    fun parsesHostMemorySnapshotWithAndWithoutAgentProcessesAndWorktreeCap() {
        val gb = 1024L * 1024L * 1024L
        val mb = 1024L * 1024L
        val withAgents = HostMemorySnapshot.parse(
            JSONObject()
                .put("app", JSONObject().put("memory", 512L * mb))
                .put("totalCpu", 24.5)
                .put("totalMemory", 2L * gb)
                .put("agentProcesses", JSONObject().put("memory", 768L * mb))
                .put("processMemoryMetric", "rss")
                .put("collectedAt", 1_700_000_000_123L)
                .put(
                    "host",
                    JSONObject()
                        .put("totalMemory", 16L * gb)
                        .put("usedMemory", 10L * gb)
                        .put("availableMemory", 6L * gb)
                        .put("memoryUsagePercent", 62.4)
                        .put("cpuCoreCount", 8)
                        .put("loadAverage", JSONArray().put(1.4).put(1.1).put(0.9)),
                )
                .put(
                    "worktrees",
                    JSONArray()
                        .put(JSONObject().put("worktreeName", "wt-1").put("memory", 10L * mb))
                        .put(JSONObject().put("worktreeName", "   ").put("memory", 999L * mb))
                        .put("not-an-object")
                        .put(JSONObject().put("worktreeName", "wt-2").put("memory", 50L * mb))
                        .put(JSONObject().put("worktreeName", "wt-3").put("memory", 20L * mb))
                        .put(JSONObject().put("worktreeName", "wt-4").put("memory", 40L * mb))
                        .put(JSONObject().put("worktreeName", "wt-5").put("memory", 30L * mb))
                        .put(JSONObject().put("worktreeName", " wt-6 ").put("memory", 60L * mb)),
                ),
        )
        assertNotNull(withAgents)
        withAgents!!
        assertEquals(512L * mb, withAgents.appMemoryBytes)
        assertEquals(24.5, withAgents.totalCpu, 0.0001)
        assertEquals(2L * gb, withAgents.totalMemoryBytes)
        assertEquals(16L * gb, withAgents.hostTotalBytes)
        assertEquals(10L * gb, withAgents.hostUsedBytes)
        assertEquals(6L * gb, withAgents.hostAvailableBytes)
        assertEquals(62.4, withAgents.memoryUsagePercent, 0.0001)
        assertEquals(8, withAgents.cpuCoreCount)
        assertEquals(1.4, withAgents.loadAverage1m, 0.0001)
        assertEquals(768L * mb, withAgents.agentMemoryBytes)
        assertEquals("rss", withAgents.processMemoryMetric)
        assertEquals(1_700_000_000_123L, withAgents.collectedAt)
        assertEquals("RAM 62% · Load 1.4/8", withAgents.summaryLine)
        assertEquals(
            listOf(
                "wt-6" to 60L * mb,
                "wt-2" to 50L * mb,
                "wt-4" to 40L * mb,
                "wt-5" to 30L * mb,
                "wt-3" to 20L * mb,
            ),
            withAgents.topWorktrees,
        )

        val withoutAgents = HostMemorySnapshot.parse(
            JSONObject()
                .put("agentProcesses", JSONObject.NULL)
                .put(
                    "host",
                    JSONObject()
                        .put("totalMemory", 8L * gb)
                        .put("usedMemory", 4L * gb)
                        .put("loadAverage1m", 2.0),
                )
                .put("worktrees", "bad"),
        )!!
        assertNull(withoutAgents.agentMemoryBytes)
        assertEquals(50.0, withoutAgents.memoryUsagePercent, 0.0001)
        assertEquals(2.0, withoutAgents.loadAverage1m, 0.0001)
        assertEquals(0, withoutAgents.cpuCoreCount)
        assertEquals("RAM 50% · Load 2.0", withoutAgents.summaryLine)
        assertTrue(withoutAgents.topWorktrees.isEmpty())
    }

    @Test
    fun hostMemorySnapshotRejectsInvalidHostAndGuardsNonFiniteNumbersAndFormatBytes() {
        assertNull(HostMemorySnapshot.parse(JSONObject()))
        assertNull(HostMemorySnapshot.parse(JSONObject().put("host", "invalid")))
        assertNull(HostMemorySnapshot.parse(JSONObject().put("host", JSONObject())))
        assertNull(HostMemorySnapshot.parse(JSONObject().put("host", JSONObject().put("totalMemory", 0))))
        assertNull(HostMemorySnapshot.parse(JSONObject().put("host", JSONObject().put("totalMemory", -512))))

        val parsedNonFinite = HostMemorySnapshot.parse(
            JSONObject()
                .put("totalCpu", "NaN")
                .put("agentProcesses", JSONObject().put("memory", "bad"))
                .put(
                    "host",
                    JSONObject()
                        .put("totalMemory", 1000L)
                        .put("usedMemory", -10L)
                        .put("memoryUsagePercent", "Infinity")
                        .put("loadAverage", JSONArray().put("NaN")),
                ),
        )!!
        assertEquals(0.0, parsedNonFinite.totalCpu, 0.0)
        assertEquals(0L, parsedNonFinite.hostUsedBytes)
        assertEquals(0.0, parsedNonFinite.memoryUsagePercent, 0.0)
        assertEquals(0.0, parsedNonFinite.loadAverage1m, 0.0)
        assertNull(parsedNonFinite.agentMemoryBytes)

        val bothNonFinite = parsedNonFinite.copy(
            memoryUsagePercent = Double.NaN,
            loadAverage1m = Double.POSITIVE_INFINITY,
            cpuCoreCount = 4,
        )
        assertEquals("RAM —", bothNonFinite.summaryLine)
        assertEquals("Load 1.3/4", parsedNonFinite.copy(memoryUsagePercent = Double.NaN, loadAverage1m = 1.26, cpuCoreCount = 4).summaryLine)
        assertEquals("RAM 75%", parsedNonFinite.copy(memoryUsagePercent = 75.0, loadAverage1m = Double.NEGATIVE_INFINITY).summaryLine)

        assertEquals("0 B", HostMemorySnapshot.formatBytes(-1024L))
        assertEquals("0 B", HostMemorySnapshot.formatBytes(0L))
        assertEquals("512 B", HostMemorySnapshot.formatBytes(512L))
        assertEquals("1 KB", HostMemorySnapshot.formatBytes(1024L))
        assertEquals("512 MB", HostMemorySnapshot.formatBytes(512L * 1024L * 1024L))
        assertEquals("12.4 GB", HostMemorySnapshot.formatBytes((12.4 * 1024 * 1024 * 1024).toLong()))
        assertEquals("2.0 TB", HostMemorySnapshot.formatBytes(2L * 1024L * 1024L * 1024L * 1024L))
    }

    @Test
    fun parsesHostStatsSummaryAndFormatsDuration() {
        assertNull(HostStatsSummary.parse(JSONObject()))
        assertNull(HostStatsSummary.parse(JSONObject().put("firstEventAt", 1_700_000_000_000L)))
        assertNull(
            HostStatsSummary.parse(
                JSONObject()
                    .put("totalAgentsSpawned", JSONObject.NULL)
                    .put("totalPRsCreated", JSONObject.NULL)
                    .put("totalAgentTimeMs", JSONObject.NULL),
            ),
        )

        val full = HostStatsSummary.parse(
            JSONObject()
                .put("totalAgentsSpawned", 42)
                .put("totalPRsCreated", 7)
                .put("totalAgentTimeMs", (4L * 60L + 5L) * 60_000L)
                .put("firstEventAt", 1_700_000_000_000L),
        )!!
        assertEquals(42, full.totalAgentsSpawned)
        assertEquals(7, full.totalPRsCreated)
        assertEquals((4L * 60L + 5L) * 60_000L, full.totalAgentTimeMs)
        assertEquals(1_700_000_000_000L, full.firstEventAt)
        assertEquals("4h 5m", full.agentTimeLabel)

        val partial = HostStatsSummary.parse(
            JSONObject()
                .put("totalAgentsSpawned", -3)
                .put("firstEventAt", 0L),
        )!!
        assertEquals(0, partial.totalAgentsSpawned)
        assertEquals(0, partial.totalPRsCreated)
        assertEquals(0L, partial.totalAgentTimeMs)
        assertNull(partial.firstEventAt)
        assertEquals("0m", partial.agentTimeLabel)

        assertEquals("0m", HostStatsSummary.formatDuration(-5_000L))
        assertEquals("0m", HostStatsSummary.formatDuration(0L))
        assertEquals("<1m", HostStatsSummary.formatDuration(1L))
        assertEquals("<1m", HostStatsSummary.formatDuration(59_999L))
        assertEquals("1m", HostStatsSummary.formatDuration(60_000L))
        assertEquals("32m", HostStatsSummary.formatDuration(32L * 60_000L))
        assertEquals("2h", HostStatsSummary.formatDuration(2L * 3_600_000L))
        assertEquals("4h 5m", HostStatsSummary.formatDuration((4L * 60L + 5L) * 60_000L))
    }

    @Test
    fun parsesHostUpdateStatusStatesLabelsAndSupportReasons() {
        assertNull(HostUpdateStatus.parse(JSONObject()))
        assertNull(HostUpdateStatus.parse(JSONObject().put("appVersion", "   ")))

        val downloaded = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "0.9.4")
                .put("runtimeId", "rt-1")
                .put("automatic", true)
                .put("installMode", "auto")
                .put("supportReason", "supported")
                .put("installing", false)
                .put("delayedUpdate", true)
                .put("pinnedVersion", "0.9.5")
                .put(
                    "status",
                    JSONObject()
                        .put("state", "downloaded")
                        .put("version", "0.9.5"),
                ),
        )!!
        assertEquals("0.9.4", downloaded.appVersion)
        assertEquals("rt-1", downloaded.runtimeId)
        assertTrue(downloaded.automatic)
        assertTrue(downloaded.delayedUpdate)
        assertEquals("0.9.5", downloaded.pinnedVersion)
        assertTrue(downloaded.isDownloaded)
        assertTrue(downloaded.hasUpdate)
        assertEquals("Ready: 0.9.5", downloaded.stateLabel)
        assertEquals("Automatic", downloaded.supportLabel)

        val downloading = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "0.9.4")
                .put("supportReason", "manual")
                .put(
                    "status",
                    JSONObject()
                        .put("state", "downloading")
                        .put("version", "0.9.5")
                        .put("percent", 45.2),
                ),
        )!!
        assertFalse(downloading.isDownloaded)
        assertTrue(downloading.hasUpdate)
        assertEquals("Downloading 45%", downloading.stateLabel)
        assertEquals("Manual update required", downloading.supportLabel)

        val installing = downloading.copy(installing = true)
        assertEquals("Installing…", installing.stateLabel)

        val available = HostUpdateStatus.parse(
            JSONObject().put(
                "status",
                JSONObject()
                    .put("state", "available")
                    .put("version", "0.9.5"),
            ),
        )!!
        assertTrue(available.hasUpdate)
        assertFalse(available.isDownloaded)
        assertEquals("", available.appVersion)
        assertEquals("Update 0.9.5", available.stateLabel)

        val upToDate = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "0.9.4")
                .put("supportReason", "unpackaged")
                .put("status", JSONObject().put("state", "not-available")),
        )!!
        assertFalse(upToDate.hasUpdate)
        assertEquals("Up to date", upToDate.stateLabel)
        assertEquals("Unpackaged build", upToDate.supportLabel)

        val checking = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "0.9.4")
                .put("supportReason", "disabled")
                .put("status", JSONObject().put("state", "checking")),
        )!!
        assertEquals("Checking…", checking.stateLabel)
        assertEquals("Updates disabled", checking.supportLabel)

        val error = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "0.9.4")
                .put("status", JSONObject().put("state", "error").put("message", "Network down")),
        )!!
        assertEquals("Update error", error.stateLabel)
        assertEquals("Network down", error.message)
        assertNull(error.supportLabel)

        val unknownState = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "0.9.4")
                .put("installMode", "manual")
                .put("status", JSONObject().put("state", "future-state").put("percent", "NaN")),
        )!!
        assertEquals("idle", unknownState.state)
        assertNull(unknownState.percent)
        assertEquals("Idle", unknownState.stateLabel)
        assertEquals("Manual update required", unknownState.supportLabel)

        val nested = HostUpdateStatus.parse(
            JSONObject()
                .put("appVersion", "0.9.4")
                .put(
                    "support",
                    JSONObject()
                        .put("installMode", "interactive")
                        .put("automatic", true)
                        .put("reason", "available"),
                )
                .put(
                    "status",
                    JSONObject()
                        .put("state", "downloaded")
                        .put("version", "0.9.5")
                        .put("installing", true)
                        .put("delayedUpdate", true),
                ),
        )!!
        assertTrue(nested.automatic)
        assertEquals("Automatic", nested.supportLabel)
        assertTrue(nested.installing)
        assertTrue(nested.delayedUpdate)
        assertEquals("Installing…", nested.stateLabel)

        val reasons = listOf(
            "manual-service-update-required" to "Manual update required",
            "unpackaged-build" to "Unpackaged build",
            "updater-unavailable" to "Updater unavailable",
            "pinned-update-unsupported" to "Pinned version",
            "updates-disabled-by-policy" to "Updates disabled",
            "disabled-by-host-policy" to "Updates disabled",
        )
        for ((reason, expected) in reasons) {
            val parsed = HostUpdateStatus.parse(
                JSONObject()
                    .put("appVersion", "0.9.4")
                    .put("support", JSONObject().put("installMode", "interactive").put("automatic", false).put("reason", reason)),
            )!!
            assertEquals(expected, parsed.supportLabel)
        }
    }

    @Test
    fun parsesUpdateRestartImpactCountsTitlesAndSummaries() {
        val empty = UpdateRestartImpact.parse(JSONObject())
        assertTrue(empty.isEmpty)
        assertEquals("No active sessions", empty.summaryLine)
        assertTrue(empty.chatTitles.isEmpty())

        val single = UpdateRestartImpact.parse(
            JSONObject()
                .put("chatCount", 1)
                .put("terminalCount", 1)
                .put("plainSshCount", 0)
                .put(
                    "chatTitles",
                    JSONArray()
                        .put("Fix bug")
                        .put("   ")
                        .put(123)
                        .put("Review PR")
                        .put("Ship release")
                        .put("Update docs")
                        .put("Cleanup")
                        .put("Dropped sixth"),
                ),
        )
        assertFalse(single.isEmpty)
        assertEquals("1 chat · 1 terminal", single.summaryLine)
        assertEquals(
            listOf("Fix bug", "Review PR", "Ship release", "Update docs", "Cleanup"),
            single.chatTitles,
        )

        val plural = UpdateRestartImpact.parse(
            JSONObject()
                .put("chatCount", 2)
                .put("terminalCount", 3)
                .put("plainSshCount", 1),
        )
        assertEquals("2 chats · 3 terminals · 1 SSH", plural.summaryLine)

        val negative = UpdateRestartImpact.parse(
            JSONObject()
                .put("chatCount", -2)
                .put("terminalCount", -1)
                .put("plainSshCount", -5),
        )
        assertTrue(negative.isEmpty)
        assertEquals("No active sessions", negative.summaryLine)

        val orcaShape = UpdateRestartImpact.parse(
            JSONObject()
                .put(
                    "chats",
                    JSONArray()
                        .put(JSONObject().put("sessionId", "s-1").put("title", "Checkout tests"))
                        .put(JSONObject().put("sessionId", "s-2").put("title", JSONObject.NULL))
                        .put(JSONObject().put("sessionId", "s-3").put("title", "Deploy prep")),
                )
                .put("terminalPtyIds", JSONArray().put("pty-1").put("pty-2"))
                .put("plainSshTerminals", JSONArray().put(JSONObject().put("targetId", "ssh-1").put("label", "prod"))),
        )
        assertFalse(orcaShape.isEmpty)
        assertEquals(3, orcaShape.chatCount)
        assertEquals(2, orcaShape.terminalCount)
        assertEquals(1, orcaShape.plainSshCount)
        assertEquals("3 chats · 2 terminals · 1 SSH", orcaShape.summaryLine)
        assertEquals(listOf("Checkout tests", "Deploy prep"), orcaShape.chatTitles)
    }

    @Test
    fun parsesPairedServerSummaryAndLabels() {
        assertNull(PairedServerSummary.parse(JSONObject()))
        assertNull(PairedServerSummary.parse(JSONObject().put("environmentId", "env-1")))
        assertNull(PairedServerSummary.parse(JSONObject().put("serverName", "Mac Studio")))
        assertNull(PairedServerSummary.parse(JSONObject().put("environmentId", "  ").put("serverName", "Mac Studio")))

        val mac = PairedServerSummary.parse(
            JSONObject()
                .put("environmentId", "env-1")
                .put("serverName", "Mac Studio")
                .put("serverKey", "srv-key-1")
                .put("platform", "darwin")
                .put("access", "allowed")
                .put("supported", true)
                .put("sharedAgentName", "Scout"),
        )!!
        assertEquals("env-1", mac.environmentId)
        assertEquals("Mac Studio", mac.serverName)
        assertEquals("srv-key-1", mac.serverKey)
        assertEquals("macOS", mac.platformLabel)
        assertEquals("Allowed", mac.accessLabel)
        assertEquals("Supports asks", mac.supportLabel)
        assertEquals("Scout", mac.sharedAgentName)

        val linux = PairedServerSummary.parse(
            JSONObject()
                .put("environmentId", "env-2")
                .put("serverName", "Dev Box")
                .put("platform", "linux")
                .put("access", "dismissed")
                .put("supported", false),
        )!!
        assertEquals("Linux", linux.platformLabel)
        assertEquals("Dismissed", linux.accessLabel)
        assertEquals("No asks", linux.supportLabel)

        val windows = PairedServerSummary.parse(
            JSONObject()
                .put("environmentId", "env-3")
                .put("serverName", "PC")
                .put("platform", "win32")
                .put("access", "prompt")
                .put("supported", "invalid"),
        )!!
        assertEquals("Windows", windows.platformLabel)
        assertEquals("Ask first", windows.accessLabel)
        assertEquals("Checking…", windows.supportLabel)

        val custom = PairedServerSummary.parse(
            JSONObject()
                .put("environmentId", "env-4")
                .put("serverName", "BSD")
                .put("platform", "freebsd"),
        )!!
        assertEquals("freebsd", custom.platformLabel)
        assertEquals("Ask first", custom.accessLabel)
        assertEquals("Checking…", custom.supportLabel)
    }
}
