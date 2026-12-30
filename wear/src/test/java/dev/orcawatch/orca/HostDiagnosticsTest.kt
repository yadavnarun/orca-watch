package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostDiagnosticsTest {
    @Test
    fun hostPlatformInfoMapsKnownPlatformsAndRejectsBlankOrMissing() {
        assertEquals(
            HostPlatformInfo(platform = "darwin", isWindows = false, displayLabel = "macOS"),
            HostPlatformInfo.parse(JSONObject().put("platform", "darwin")),
        )
        assertEquals(
            HostPlatformInfo(platform = "win32", isWindows = true, displayLabel = "Windows"),
            HostPlatformInfo.parse(JSONObject().put("platform", "win32")),
        )
        assertEquals(
            HostPlatformInfo(platform = "linux", isWindows = false, displayLabel = "Linux"),
            HostPlatformInfo.parse(JSONObject().put("platform", "linux")),
        )
        assertEquals(
            HostPlatformInfo(platform = "freebsd", isWindows = false, displayLabel = "freebsd"),
            HostPlatformInfo.parse(JSONObject().put("platform", " freebsd ")),
        )
        assertNull(HostPlatformInfo.parse(JSONObject()))
        assertNull(HostPlatformInfo.parse(JSONObject().put("platform", "   ")))
        assertNull(HostPlatformInfo.parse(JSONObject().put("platform", JSONObject.NULL)))
    }

    @Test
    fun hostShellAvailabilityFormatsWindowsAndPosixSummaries() {
        assertEquals(
            "WSL: On (Ubuntu) · pwsh ✓ · Git Bash —",
            HostShellAvailability(
                wslAvailable = true,
                wslDistros = listOf("Ubuntu"),
                pwshAvailable = true,
                gitBashAvailable = false,
            ).summaryLine,
        )
        assertEquals(
            "WSL: On (Ubuntu, Debian) · pwsh — · Git Bash ✓",
            HostShellAvailability(
                wslAvailable = true,
                wslDistros = listOf("Ubuntu", "Debian"),
                pwshAvailable = false,
                gitBashAvailable = true,
            ).summaryLine,
        )
        assertEquals(
            "WSL: Off · pwsh — · Git Bash —",
            HostShellAvailability(
                wslAvailable = false,
                pwshAvailable = false,
                gitBashAvailable = false,
            ).summaryLine,
        )
        assertEquals(
            "WSL: On",
            HostShellAvailability(wslAvailable = true).summaryLine,
        )
        assertEquals(
            "WSL: Off (Arch)",
            HostShellAvailability(wslAvailable = false, wslDistros = listOf("Arch")).summaryLine,
        )
        assertEquals(
            "WSL: Ubuntu",
            HostShellAvailability(wslDistros = listOf("Ubuntu")).summaryLine,
        )
        assertEquals("POSIX shells", HostShellAvailability().summaryLine)
        assertEquals("POSIX shells", HostShellAvailability(wslAvailable = false).summaryLine)
    }

    @Test
    fun hostShellAvailabilitySummaryLineForHonorsPlatform() {
        val mac = HostPlatformInfo(platform = "darwin", isWindows = false, displayLabel = "macOS")
        val linux = HostPlatformInfo(platform = "linux", isWindows = false, displayLabel = "Linux")
        val windows = HostPlatformInfo(platform = "win32", isWindows = true, displayLabel = "Windows")

        val noWsl = HostShellAvailability(
            wslAvailable = false,
            pwshAvailable = false,
            gitBashAvailable = false,
        )
        assertEquals("POSIX shells", noWsl.summaryLineFor(mac))
        assertEquals("POSIX shells", noWsl.summaryLineFor(linux))
        assertEquals("WSL: Off · pwsh — · Git Bash —", noWsl.summaryLineFor(windows))
        assertNull(noWsl.summaryLineFor(null))
        assertNull(HostShellAvailability().summaryLineFor(null))

        val posixWithPwsh = HostShellAvailability(
            wslAvailable = false,
            pwshAvailable = true,
            gitBashAvailable = false,
        )
        assertEquals("POSIX shells · pwsh ✓", posixWithPwsh.summaryLineFor(mac))
        assertEquals("POSIX shells · pwsh ✓", posixWithPwsh.summaryLineFor(linux))
        assertEquals("WSL: Off · pwsh ✓ · Git Bash —", posixWithPwsh.summaryLineFor(windows))
        assertEquals("WSL: Off · pwsh ✓ · Git Bash —", posixWithPwsh.summaryLineFor(null))

        val onlyGitBash = HostShellAvailability(gitBashAvailable = true)
        assertEquals("Git Bash ✓", onlyGitBash.summaryLineFor(null))
        assertEquals("POSIX shells", onlyGitBash.summaryLineFor(mac))

        val withWslAvailable = HostShellAvailability(wslAvailable = true)
        assertEquals(withWslAvailable.summaryLine, withWslAvailable.summaryLineFor(mac))
        assertEquals(withWslAvailable.summaryLine, withWslAvailable.summaryLineFor(linux))
        assertEquals(withWslAvailable.summaryLine, withWslAvailable.summaryLineFor(windows))
        assertEquals(withWslAvailable.summaryLine, withWslAvailable.summaryLineFor(null))

        val withWslDistros = HostShellAvailability(
            wslAvailable = false,
            wslDistros = listOf("Ubuntu"),
            pwshAvailable = true,
        )
        assertEquals("WSL: Off (Ubuntu) · pwsh ✓", withWslDistros.summaryLineFor(linux))
        assertEquals("WSL: Off (Ubuntu) · pwsh ✓", withWslDistros.summaryLineFor(mac))
        assertEquals("WSL: Off (Ubuntu) · pwsh ✓", withWslDistros.summaryLineFor(windows))
        assertEquals("WSL: Off (Ubuntu) · pwsh ✓", withWslDistros.summaryLineFor(null))
    }

    @Test
    fun cliToolStatusParsesInstalledConfiguredAndStrictBooleans() {
        assertNull(CliToolStatus.parse(null))
        assertNull(CliToolStatus.parse(JSONObject()))
        assertNull(CliToolStatus.parse(JSONObject().put("installed", "true")))

        assertEquals(
            CliToolStatus(installed = true, authenticated = null, authTimedOut = false),
            CliToolStatus.parse(JSONObject().put("installed", true)),
        )
        assertEquals(
            CliToolStatus(installed = true, authenticated = false, authTimedOut = true),
            CliToolStatus.parse(
                JSONObject()
                    .put("installed", true)
                    .put("authenticated", false)
                    .put("authTimedOut", true),
            ),
        )
        assertEquals(
            CliToolStatus(installed = true, authenticated = true, authTimedOut = false),
            CliToolStatus.parse(
                JSONObject()
                    .put("configured", true)
                    .put("authenticated", true)
                    .put("authTimedOut", "true"),
            ),
        )
        assertEquals(
            CliToolStatus(installed = false, authenticated = false, authTimedOut = false),
            CliToolStatus.parse(
                JSONObject()
                    .put("configured", false)
                    .put("authenticated", false),
            ),
        )
    }

    @Test
    fun preflightCheckStatusParsesAllProvidersAndFormatsSummary() {
        val status = PreflightCheckStatus.parse(
            JSONObject()
                .put("git", JSONObject().put("installed", true))
                .put("gh", JSONObject().put("installed", true).put("authenticated", true))
                .put("glab", JSONObject().put("installed", true).put("authenticated", false))
                .put("bitbucket", JSONObject().put("configured", false).put("authenticated", false))
                .put("azureDevOps", JSONObject().put("configured", false).put("authenticated", false))
                .put("gitea", JSONObject().put("configured", false).put("authenticated", false)),
        )
        assertTrue(status.git?.installed == true)
        assertNull(status.git?.authenticated)
        assertEquals("git ✓ · gh ✓ · glab !", status.summaryLine)

        val allConfigured = PreflightCheckStatus.parse(
            JSONObject()
                .put("git", JSONObject().put("installed", true))
                .put("gh", JSONObject().put("installed", true).put("authenticated", false).put("authTimedOut", true))
                .put("glab", JSONObject().put("installed", false).put("authenticated", false))
                .put("bitbucket", JSONObject().put("configured", true).put("authenticated", true))
                .put("azureDevOps", JSONObject().put("configured", true).put("authenticated", false))
                .put("gitea", JSONObject().put("configured", true).put("authenticated", true)),
        )
        assertEquals("git ✓ · gh ! · bb ✓ · azdo ! · gitea ✓", allConfigured.summaryLine)

        val missingCore = PreflightCheckStatus.parse(
            JSONObject()
                .put("git", JSONObject().put("installed", false))
                .put("gh", JSONObject().put("installed", false).put("authenticated", false)),
        )
        assertEquals("git — · gh —", missingCore.summaryLine)

        val empty = PreflightCheckStatus.parse(JSONObject())
        assertEquals("—", empty.summaryLine)
    }

    @Test
    fun agentDetectionResultParsesWrappedItemsAndAgentsObjects() {
        val wrapped = AgentDetectionResult.parseList(
            JSONObject().put(
                "items",
                JSONArray().put("claude").put("  ").put(42).put("codex").put("claude"),
            ),
        )
        assertEquals(listOf("claude", "codex"), wrapped.agents)

        val projectContext = AgentDetectionResult.parseList(
            JSONObject()
                .put("agents", JSONArray().put(" codex ").put("opencode"))
                .put("workspaceKind", "git-worktree"),
        )
        assertEquals(listOf("codex", "opencode"), projectContext.agents)

        assertEquals(emptyList<String>(), AgentDetectionResult.parseList(JSONObject()).agents)
    }

    @Test
    fun agentRefreshResultParsesAllFieldsStrictly() {
        val ok = AgentRefreshResult.parse(
            JSONObject()
                .put("agents", JSONArray().put("claude").put("codex").put("claude"))
                .put("addedPathSegments", JSONArray().put("/opt/homebrew/bin").put(" "))
                .put("shellHydrationOk", true)
                .put("pathSource", "shell_hydrate")
                .put("pathFailureReason", "none"),
        )
        assertEquals(
            AgentRefreshResult(
                agents = listOf("claude", "codex"),
                addedPathSegments = listOf("/opt/homebrew/bin"),
                shellHydrationOk = true,
                pathSource = "shell_hydrate",
                pathFailureReason = "none",
            ),
            ok,
        )

        val fallback = AgentRefreshResult.parse(
            JSONObject()
                .put("shellHydrationOk", "true")
                .put("pathSource", "  ")
                .put("pathFailureReason", JSONObject.NULL),
        )
        assertEquals(emptyList<String>(), fallback.agents)
        assertEquals(emptyList<String>(), fallback.addedPathSegments)
        assertFalse(fallback.shellHydrationOk)
        assertNull(fallback.pathSource)
        assertNull(fallback.pathFailureReason)
    }
}
