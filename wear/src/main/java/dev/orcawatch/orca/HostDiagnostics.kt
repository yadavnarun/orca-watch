package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject

/** Host OS details from `host.platform`. */
data class HostPlatformInfo(
    val platform: String,
    val isWindows: Boolean,
    val displayLabel: String,
) {
    companion object {
        fun parse(json: JSONObject): HostPlatformInfo? {
            val platform = json.text("platform")?.trim() ?: return null
            val displayLabel = when (platform) {
                "darwin" -> "macOS"
                "win32" -> "Windows"
                "linux" -> "Linux"
                else -> platform
            }
            return HostPlatformInfo(
                platform = platform,
                isWindows = platform == "win32",
                displayLabel = displayLabel,
            )
        }
    }
}

/** Shell availability probes from `host.wsl.*`, `host.pwsh.isAvailable`, and `host.gitBash.isAvailable`. */
data class HostShellAvailability(
    val wslAvailable: Boolean? = null,
    val wslDistros: List<String> = emptyList(),
    val pwshAvailable: Boolean? = null,
    val gitBashAvailable: Boolean? = null,
) {
    val summaryLine: String
        get() {
            val parts = mutableListOf<String>()
            when {
                wslAvailable == true && wslDistros.isNotEmpty() ->
                    parts.add("WSL: On (${wslDistros.joinToString(", ")})")
                wslAvailable == true ->
                    parts.add("WSL: On")
                wslAvailable == false && wslDistros.isNotEmpty() ->
                    parts.add("WSL: Off (${wslDistros.joinToString(", ")})")
                wslAvailable == false && (pwshAvailable != null || gitBashAvailable != null) ->
                    parts.add("WSL: Off")
                wslDistros.isNotEmpty() ->
                    parts.add("WSL: ${wslDistros.joinToString(", ")}")
            }
            pwshAvailable?.let { parts.add(if (it) "pwsh ✓" else "pwsh —") }
            gitBashAvailable?.let { parts.add(if (it) "Git Bash ✓" else "Git Bash —") }
            return if (parts.isEmpty()) "POSIX shells" else parts.joinToString(" · ")
        }

    fun summaryLineFor(platform: HostPlatformInfo?): String? = when {
        platform?.isWindows == false && wslDistros.isEmpty() && wslAvailable != true ->
            if (pwshAvailable == true) "POSIX shells · pwsh ✓" else "POSIX shells"
        platform == null &&
            wslDistros.isEmpty() &&
            wslAvailable != true &&
            pwshAvailable != true &&
            gitBashAvailable != true -> null
        else -> summaryLine
    }
}

/** Availability and auth state for one CLI or hosted provider in `preflight.check`. */
data class CliToolStatus(
    val installed: Boolean,
    val authenticated: Boolean? = null,
    val authTimedOut: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject?): CliToolStatus? {
            if (json == null) return null
            val installed = (json.opt("installed") as? Boolean)
                ?: (json.opt("configured") as? Boolean)
                ?: return null
            return CliToolStatus(
                installed = installed,
                authenticated = json.opt("authenticated") as? Boolean,
                authTimedOut = (json.opt("authTimedOut") as? Boolean) == true,
            )
        }
    }
}

/** Summary of CLI and provider checks returned by `preflight.check`. */
data class PreflightCheckStatus(
    val git: CliToolStatus?,
    val gh: CliToolStatus?,
    val glab: CliToolStatus?,
    val bitbucket: CliToolStatus?,
    val azureDevOps: CliToolStatus?,
    val gitea: CliToolStatus?,
) {
    val summaryLine: String
        get() {
            val parts = mutableListOf<String>()
            appendTool(parts, "git", git, showMissing = true)
            appendTool(parts, "gh", gh, showMissing = true)
            appendTool(parts, "glab", glab, showMissing = false)
            appendTool(parts, "bb", bitbucket, showMissing = false)
            appendTool(parts, "azdo", azureDevOps, showMissing = false)
            appendTool(parts, "gitea", gitea, showMissing = false)
            return if (parts.isEmpty()) "—" else parts.joinToString(" · ")
        }

    companion object {
        fun parse(json: JSONObject): PreflightCheckStatus = PreflightCheckStatus(
            git = CliToolStatus.parse(json.optJSONObject("git")),
            gh = CliToolStatus.parse(json.optJSONObject("gh")),
            glab = CliToolStatus.parse(json.optJSONObject("glab")),
            bitbucket = CliToolStatus.parse(json.optJSONObject("bitbucket")),
            azureDevOps = CliToolStatus.parse(json.optJSONObject("azureDevOps")),
            gitea = CliToolStatus.parse(json.optJSONObject("gitea")),
        )

        private fun appendTool(
            parts: MutableList<String>,
            label: String,
            status: CliToolStatus?,
            showMissing: Boolean,
        ) {
            if (status == null) return
            val glyph = when {
                !status.installed -> if (showMissing) "—" else return
                status.authTimedOut || status.authenticated == false -> "!"
                else -> "✓"
            }
            parts.add("$label $glyph")
        }
    }
}

/** Agent list from `preflight.detectAgents` or `preflight.detectRemoteAgents`. */
data class AgentDetectionResult(
    val agents: List<String>,
) {
    companion object {
        fun parseList(json: JSONObject): AgentDetectionResult {
            val array = json.optJSONArray("agents") ?: json.optJSONArray("items")
            return AgentDetectionResult(agents = parseStringList(array))
        }
    }
}

/** Shell PATH hydration and agent refresh details from `preflight.refreshAgents`. */
data class AgentRefreshResult(
    val agents: List<String>,
    val addedPathSegments: List<String>,
    val shellHydrationOk: Boolean,
    val pathSource: String?,
    val pathFailureReason: String?,
) {
    companion object {
        fun parse(json: JSONObject): AgentRefreshResult = AgentRefreshResult(
            agents = parseStringList(json.optJSONArray("agents")),
            addedPathSegments = parseStringList(json.optJSONArray("addedPathSegments")),
            shellHydrationOk = (json.opt("shellHydrationOk") as? Boolean) == true,
            pathSource = json.text("pathSource")?.trim(),
            pathFailureReason = json.text("pathFailureReason")?.trim(),
        )
    }
}

private fun parseStringList(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    val result = mutableListOf<String>()
    val seen = HashSet<String>()
    for (i in 0 until array.length()) {
        val value = (array.opt(i) as? String)?.trim()?.takeIf(String::isNotEmpty) ?: continue
        if (seen.add(value)) result.add(value)
    }
    return result
}
