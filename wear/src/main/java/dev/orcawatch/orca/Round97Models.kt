package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// 1. git.{remoteCommitUrl, discoverCommitMessageModels, forkSync}
// ---------------------------------------------------------------------------

/** Parses the remote commit URL returned by `git.remoteCommitUrl` (wrapped under `"value"`). */
fun parseRemoteCommitUrl(json: JSONObject): String? =
    (json.opt("value") as? String)?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) }

/** Commit-message model option parsed from `git.discoverCommitMessageModels`. */
data class GitCommitMessageModel(
    val id: String,
    val label: String,
    val isDefault: Boolean = false,
    val defaultThinkingLevel: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitCommitMessageModel? {
            val id = json.trimmedText("id") ?: return null
            val label = json.trimmedText("label") ?: return null
            return GitCommitMessageModel(
                id = id,
                label = label,
                isDefault = json.opt("isDefault") == true,
                defaultThinkingLevel = json.trimmedText("defaultThinkingLevel"),
            )
        }
    }
}

/** Discovery reply parsed from `git.discoverCommitMessageModels`. */
data class GitCommitMessageModelsResult(
    val success: Boolean,
    val models: List<GitCommitMessageModel> = emptyList(),
    val defaultModelId: String? = null,
    val catalogOrigin: String? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitCommitMessageModelsResult = GitCommitMessageModelsResult(
            success = json.opt("success") == true,
            models = json.optJSONArray("models").objects().mapNotNull(GitCommitMessageModel::parse),
            defaultModelId = json.trimmedText("defaultModelId"),
            catalogOrigin = json.trimmedText("catalogOrigin"),
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Fork default-branch sync reply parsed from `git.forkSync`. */
data class GitForkSyncResult(
    val status: String,
    val reason: String? = null,
    val originRemote: String? = null,
    val upstreamRemote: String? = null,
    val branchName: String? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
) {
    companion object {
        fun parse(json: JSONObject): GitForkSyncResult = GitForkSyncResult(
            status = json.trimmedText("status") ?: "blocked",
            reason = json.trimmedText("reason"),
            originRemote = json.trimmedText("originRemote"),
            upstreamRemote = json.trimmedText("upstreamRemote"),
            branchName = json.trimmedText("branchName"),
            ahead = json.optionalNonNegativeInt("ahead") ?: 0,
            behind = json.optionalNonNegativeInt("behind") ?: 0,
        )
    }
}

// ---------------------------------------------------------------------------
// 2. bots.{roster, chats, agentChoices, skillProjects.scan, tools.*, groups.*}
// ---------------------------------------------------------------------------

/** One bot row parsed from `bots.roster`. */
data class BotRosterEntry(
    val id: String,
    val name: String,
    val agent: String? = null,
    val paused: Boolean = false,
    val specialty: String? = null,
    val linked: List<String> = emptyList(),
    val chatCount: Int? = null,
    val serverName: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotRosterEntry? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            val chatCount = json.optJSONObject("chats")?.optionalNonNegativeInt("count")
                ?: json.optionalNonNegativeInt("chatCount")
            val serverName = json.optJSONObject("server")?.trimmedText("name")
                ?: json.trimmedText("serverName")
            return BotRosterEntry(
                id = id,
                name = name,
                agent = json.trimmedText("agent"),
                paused = json.opt("paused") == true,
                specialty = json.trimmedText("specialty"),
                linked = json.optJSONArray("linked").strings(),
                chatCount = chatCount,
                serverName = serverName,
            )
        }
    }
}

/** Roster reply parsed from `bots.roster`. */
data class BotRosterResult(
    val bots: List<BotRosterEntry> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotRosterResult = BotRosterResult(
            bots = json.optJSONArray("bots").objects().mapNotNull(BotRosterEntry::parse),
        )
    }
}

/** Reachable or closed bot chat row parsed from `bots.chats`. */
data class BotChatRow(
    val id: String,
    val title: String? = null,
    val lastActivityAt: Long? = null,
    val lastAsked: String? = null,
    val lastSaid: String? = null,
    val home: Boolean = false,
    val closed: Boolean = false,
    val reason: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotChatRow? {
            val id = json.trimmedText("id") ?: return null
            return BotChatRow(
                id = id,
                title = json.trimmedText("title"),
                lastActivityAt = json.optionalNonNegativeLong("lastActivityAt"),
                lastAsked = json.trimmedText("lastAsked"),
                lastSaid = json.trimmedText("lastSaid"),
                home = json.opt("home") == true,
                closed = json.opt("closed") == true,
                reason = json.trimmedText("reason"),
            )
        }
    }
}

/** Chat list reply parsed from `bots.chats`. */
data class BotChatsListResult(
    val bot: String? = null,
    val chats: List<BotChatRow> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotChatsListResult = BotChatsListResult(
            bot = json.trimmedText("bot"),
            chats = json.optJSONArray("chats").objects().mapNotNull(BotChatRow::parse),
        )
    }
}

/** Available bot agents reply parsed from `bots.agentChoices`. */
data class BotAgentChoicesResult(
    val agents: List<String> = emptyList(),
    val defaultAgent: String? = null,
    val unavailable: Map<String, String> = emptyMap(),
    val botsEnabled: Boolean? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotAgentChoicesResult {
            val unavailable = LinkedHashMap<String, String>()
            val rawUnavailable = json.optJSONObject("unavailable")
            if (rawUnavailable != null) {
                val keys = rawUnavailable.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cleanKey = key.trim().ifEmpty { continue }
                    val reason = rawUnavailable.trimmedText(key) ?: continue
                    unavailable[cleanKey] = reason
                }
            }
            val botsEnabled = json.optJSONObject("offer")?.optionalStrictBoolean("botsEnabled")
                ?: json.optionalStrictBoolean("botsEnabled")
            return BotAgentChoicesResult(
                agents = json.optJSONArray("agents").strings(),
                defaultAgent = json.trimmedText("defaultAgent"),
                unavailable = unavailable,
                botsEnabled = botsEnabled,
            )
        }
    }
}

/** Linked project skill scan row parsed from `bots.skillProjects.scan`. */
data class BotSkillProjectEntry(
    val repoId: String,
    val name: String,
    val status: String,
    val skillsDir: String? = null,
    val skills: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotSkillProjectEntry? {
            val repoId = json.trimmedText("repoId") ?: return null
            val name = json.trimmedText("name") ?: repoId
            val status = json.trimmedText("status") ?: "unknown"
            return BotSkillProjectEntry(
                repoId = repoId,
                name = name,
                status = status,
                skillsDir = json.trimmedText("skillsDir"),
                skills = parseSkillNames(json.optJSONArray("skills")),
            )
        }
    }
}

/** Skill projects scan reply parsed from `bots.skillProjects.scan`. */
data class BotSkillProjectsScanResult(
    val projects: List<BotSkillProjectEntry> = emptyList(),
    val ownSkills: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotSkillProjectsScanResult {
            val ownObj = json.optJSONObject("own")
            val ownSkills = if (ownObj != null) {
                parseSkillNames(ownObj.optJSONArray("skills")) +
                    parseSkillNames(ownObj.optJSONArray("agentOnly"))
            } else {
                parseSkillNames(json.optJSONArray("ownSkills") ?: json.optJSONArray("own"))
            }
            return BotSkillProjectsScanResult(
                projects = json.optJSONArray("projects").objects().mapNotNull(BotSkillProjectEntry::parse),
                ownSkills = ownSkills,
            )
        }
    }
}

/** Masked bot tool details parsed from `bots.tools.details` (never exposes secret values). */
data class BotToolDetails(
    val version: String? = null,
    val name: String,
    val transport: String,
    val url: String? = null,
    val command: String? = null,
    val args: List<String> = emptyList(),
    val headers: List<McpMaskedEntry> = emptyList(),
    val env: List<McpMaskedEntry> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotToolDetails? {
            val serverObj = json.optJSONObject("server") ?: json
            val name = serverObj.trimmedText("name") ?: return null
            val url = (serverObj.opt("url") as? String)?.let { normalizeSafeUrl(it, ENDPOINT_URL_SCHEMES) }
            val command = serverObj.trimmedText("command")
            val transport = serverObj.trimmedText("transport")
                ?: when {
                    command != null -> "command"
                    url != null -> "http"
                    else -> return null
                }
            return BotToolDetails(
                version = json.trimmedText("version") ?: serverObj.trimmedText("version"),
                name = name,
                transport = transport,
                url = url,
                command = command,
                args = serverObj.optJSONArray("args").strings(),
                headers = serverObj.optJSONArray("headers").objects().mapNotNull(McpMaskedEntry::parse),
                env = serverObj.optJSONArray("env").objects().mapNotNull(McpMaskedEntry::parse),
            )
        }
    }
}

/** Bot tool execution context parsed from `bots.tools.context`. */
data class BotToolsContext(
    val folder: String? = null,
    val platform: String? = null,
    val agent: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotToolsContext = BotToolsContext(
            folder = json.trimmedText("folder"),
            platform = json.trimmedText("platform"),
            agent = json.trimmedText("agent"),
        )
    }
}

/** Bot tool sign-in status parsed from `bots.tools.signInStatus` (never exposes URLs or tokens). */
data class BotToolSignInStatus(
    val status: String,
    val stateLabel: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotToolSignInStatus {
            val status = json.trimmedText("status") ?: "none"
            val progress = json.optJSONObject("progress")
            val progressState = progress?.trimmedText("state")
            val failureCode = progress?.trimmedText("code")
            val stateLabel = json.trimmedText("stateLabel") ?: when (progressState) {
                "waiting" -> "Waiting in browser"
                "done" -> "Signed in"
                "failed" -> failureCode?.let { "Failed · $it" } ?: "Failed"
                "idle" -> "Not started"
                null -> when (status) {
                    "pending" -> "Pending"
                    "done" -> "Signed in"
                    "failed" -> "Failed"
                    "none" -> null
                    else -> status
                }
                else -> progressState
            }
            return BotToolSignInStatus(status = status, stateLabel = stateLabel)
        }
    }
}

/** Compact journal row summary parsed from `bots.groups.turnRows`. */
data class BotGroupTurnRow(
    val kind: String,
    val role: String? = null,
    val text: String? = null,
    val toolName: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotGroupTurnRow? {
            val body = json.optJSONObject("body") ?: json
            val kind = body.trimmedText("kind") ?: return null
            val text = body.trimmedText("text")
                ?: extractJournalBlocksText(body.optJSONArray("blocks"))
                ?: when (kind) {
                    "question" -> body.trimmedText("question")
                    "approval" -> body.trimmedText("title")
                    "diff" -> body.trimmedText("path")
                    else -> null
                }
            val toolName = body.trimmedText("toolName")
                ?: if (kind == "tool-call") body.trimmedText("name") else null
            return BotGroupTurnRow(
                kind = kind,
                role = body.trimmedText("role"),
                text = text,
                toolName = toolName,
            )
        }
    }
}

/** Turn rows reply parsed from `bots.groups.turnRows`. */
data class BotGroupTurnRowsResult(
    val items: List<BotGroupTurnRow> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotGroupTurnRowsResult = BotGroupTurnRowsResult(
            items = json.optJSONArray("items").objects().mapNotNull(BotGroupTurnRow::parse),
        )
    }
}

// ---------------------------------------------------------------------------
// 3. mcpServers.{problems, cancelProblems, set*, discover, sessions.restart, agentFiles.allow}
// ---------------------------------------------------------------------------

/** One host MCP server health problem parsed from `mcpServers.problems`. */
data class McpServerProblemEntry(
    val id: String,
    val summary: String,
    val kind: String? = null,
) {
    companion object {
        fun parse(id: String, json: JSONObject): McpServerProblemEntry? {
            val cleanId = id.trim().ifEmpty { return null }
            val kind = json.trimmedText("kind")
            val summary = when {
                json.trimmedText("reason") == "lost-login" -> "Saved sign-in or key is missing"
                json.trimmedText("summary") != null -> json.trimmedText("summary")!!
                json.trimmedText("detail") != null -> json.trimmedText("detail")!!
                json.trimmedText("message") != null -> json.trimmedText("message")!!
                kind == "sign-in" -> "Needs sign-in in Orca"
                kind == "unconfirmed" -> "Unconfirmed"
                else -> "Unavailable"
            }
            return McpServerProblemEntry(
                id = cleanId,
                summary = summary,
                kind = kind,
            )
        }
    }
}

/** Health problems map parsed from `mcpServers.problems`. */
data class McpServerProblemsResult(
    val problems: Map<String, McpServerProblemEntry> = emptyMap(),
) {
    companion object {
        fun parse(json: JSONObject): McpServerProblemsResult {
            val problems = LinkedHashMap<String, McpServerProblemEntry>()
            val rawProblems = json.optJSONObject("problems")
            if (rawProblems != null) {
                val keys = rawProblems.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = rawProblems.optJSONObject(key) ?: continue
                    val entry = McpServerProblemEntry.parse(key, obj) ?: continue
                    problems[entry.id] = entry
                }
            }
            return McpServerProblemsResult(problems = problems)
        }
    }
}

/** Discovered MCP server row parsed from `mcpServers.discover` (omits host config paths). */
data class McpDiscoveredServerRow(
    val key: String,
    val name: String,
    val detail: String? = null,
    val transport: String,
    val agents: List<String> = emptyList(),
    val projectNames: List<String> = emptyList(),
    val movable: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): McpDiscoveredServerRow? {
            val key = json.trimmedText("key") ?: return null
            val name = json.trimmedText("name") ?: return null
            val transport = json.trimmedText("transport") ?: return null
            return McpDiscoveredServerRow(
                key = key,
                name = name,
                detail = json.trimmedText("detail"),
                transport = transport,
                agents = json.optJSONArray("agents").strings(),
                projectNames = json.optJSONArray("projectNames").strings(),
                movable = json.opt("movable") == true,
            )
        }
    }
}

/** Discovery reply parsed from `mcpServers.discover`. */
data class McpDiscoverResult(
    val servers: List<McpDiscoveredServerRow> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): McpDiscoverResult = McpDiscoverResult(
            servers = json.optJSONArray("servers").objects().mapNotNull(McpDiscoveredServerRow::parse),
        )
    }
}

/** Restart summary parsed from `mcpServers.sessions.restart`. */
data class McpSessionsRestartResult(
    val restarted: Int = 0,
    val skipped: Int = 0,
) {
    companion object {
        fun parse(json: JSONObject): McpSessionsRestartResult = McpSessionsRestartResult(
            restarted = json.optionalNonNegativeInt("restarted") ?: 0,
            skipped = json.optionalNonNegativeInt("skipped") ?: 0,
        )
    }
}

/** Agent file allow-list reply parsed from `mcpServers.agentFiles.allow`. */
data class McpAgentFilesResult(
    val agentFiles: Map<String, Boolean> = emptyMap(),
) {
    companion object {
        fun parse(json: JSONObject): McpAgentFilesResult {
            val result = LinkedHashMap<String, Boolean>()
            val rawAgentFiles = json.optJSONObject("agentFiles")
            if (rawAgentFiles != null) {
                val keys = rawAgentFiles.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cleanKey = key.trim().ifEmpty { continue }
                    val allowed = rawAgentFiles.opt(key) as? Boolean ?: continue
                    result[cleanKey] = allowed
                }
            }
            return McpAgentFilesResult(agentFiles = result)
        }
    }
}

// ---------------------------------------------------------------------------
// 4. github.project.{resolveRef, listLabelsBySlug, listAssignableUsersBySlug, *BySlug, *ItemField}
// ---------------------------------------------------------------------------

/** Resolved project reference reply parsed from `github.project.resolveRef`. */
data class GitHubProjectRefResult(
    val ok: Boolean,
    val owner: String? = null,
    val ownerType: String? = null,
    val number: Int? = null,
    val title: String? = null,
    val host: String? = null,
    val viewNumber: Int? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectRefResult = GitHubProjectRefResult(
            ok = json.opt("ok") == true,
            owner = json.trimmedText("owner"),
            ownerType = json.trimmedText("ownerType"),
            number = json.optionalInt("number")?.takeIf { it > 0 },
            title = json.trimmedText("title"),
            host = json.trimmedText("host"),
            viewNumber = json.optionalInt("viewNumber")?.takeIf { it > 0 },
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Repository labels reply parsed from `github.project.listLabelsBySlug`. */
data class GitHubSlugLabelsResult(
    val ok: Boolean,
    val labels: List<String> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubSlugLabelsResult = GitHubSlugLabelsResult(
            ok = json.opt("ok") == true,
            labels = parseLabelNames(json.optJSONArray("labels")),
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Assignable GitHub user parsed from `github.project.listAssignableUsersBySlug`. */
data class GitHubAssignableUser(
    val login: String,
    val name: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubAssignableUser? {
            val login = json.trimmedText("login") ?: return null
            return GitHubAssignableUser(
                login = login,
                name = json.trimmedText("name"),
            )
        }
    }
}

/** Assignable users reply parsed from `github.project.listAssignableUsersBySlug`. */
data class GitHubAssignableUsersResult(
    val ok: Boolean,
    val users: List<GitHubAssignableUser> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubAssignableUsersResult = GitHubAssignableUsersResult(
            ok = json.opt("ok") == true,
            users = json.optJSONArray("users").objects().mapNotNull(GitHubAssignableUser::parse),
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Generic ok/error reply parsed from `github.project.{updateItemField,clearItemField,updateIssueBySlug,updatePullRequestBySlug}`. */
data class GitHubProjectMutationResult(
    val ok: Boolean,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectMutationResult = GitHubProjectMutationResult(
            ok = json.opt("ok") == true,
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Comment creation reply parsed from `github.project.addIssueCommentBySlug`. */
data class GitHubProjectCommentResult(
    val ok: Boolean,
    val commentId: String? = null,
    val author: String? = null,
    val body: String? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectCommentResult {
            val comment = json.optJSONObject("comment")
            val commentId = comment?.trimmedText("id")
                ?: comment?.optionalNonNegativeLong("id")?.toString()
                ?: json.trimmedText("commentId")
                ?: json.optionalNonNegativeLong("commentId")?.toString()
            val author = comment?.trimmedText("author")
                ?: comment?.optJSONObject("author")?.trimmedText("login")
                ?: json.trimmedText("author")
            val body = comment?.trimmedText("body") ?: json.trimmedText("body")
            return GitHubProjectCommentResult(
                ok = json.opt("ok") == true,
                commentId = commentId,
                author = author,
                body = body,
                error = parseMessageError(json.opt("error")),
            )
        }
    }
}

/**
 * Builds params matching `ProjectItemField` for `github.project.updateItemField`.
 *
 * Supports `"single-select"`, `"iteration"`, `"text"`, `"number"`, and `"date"`.
 * Throws [IllegalArgumentException] on blank identifiers, unsupported [valueKind], or invalid numbers.
 */
fun projectItemFieldUpdateParams(
    projectId: String,
    itemId: String,
    fieldId: String,
    valueKind: String,
    value: String,
    hostName: String? = null,
): JSONObject {
    val cleanProjectId = requireNonBlank(projectId, "projectId")
    val cleanItemId = requireNonBlank(itemId, "itemId")
    val cleanFieldId = requireNonBlank(fieldId, "fieldId")
    val fieldValue = when (val kind = valueKind.trim()) {
        "single-select" -> JSONObject()
            .put("kind", kind)
            .put("optionId", requireNonBlank(value, "optionId"))
        "iteration" -> JSONObject()
            .put("kind", kind)
            .put("iterationId", requireNonBlank(value, "iterationId"))
        "text" -> JSONObject()
            .put("kind", kind)
            .put("text", value)
        "number" -> {
            val raw = requireNonBlank(value, "number")
            val parsedNumber: Number = raw.toIntOrNull()
                ?: raw.toLongOrNull()
                ?: raw.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw IllegalArgumentException("Invalid number value: $value")
            JSONObject()
                .put("kind", kind)
                .put("number", parsedNumber)
        }
        "date" -> JSONObject()
            .put("kind", kind)
            .put("date", requireNonBlank(value, "date"))
        else -> throw IllegalArgumentException("Unsupported project field value kind: $valueKind")
    }
    return JSONObject()
        .put("projectId", cleanProjectId)
        .put("itemId", cleanItemId)
        .put("fieldId", cleanFieldId)
        .put("value", fieldValue)
        .apply {
            hostName?.trim()?.ifEmpty { null }?.let { put("host", it) }
        }
}

// ---------------------------------------------------------------------------
// 5. session.tabs.reopenClosed
// ---------------------------------------------------------------------------

/** Reply parsed from `session.tabs.reopenClosed`. */
data class SessionTabReopenResult(
    val reopened: Boolean,
    val tabId: String? = null,
    val clientReopen: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): SessionTabReopenResult = when (json.opt("reopened")) {
            true -> SessionTabReopenResult(
                reopened = true,
                tabId = json.trimmedText("tabId"),
                clientReopen = false,
            )
            "client" -> SessionTabReopenResult(
                reopened = false,
                tabId = null,
                clientReopen = true,
            )
            else -> SessionTabReopenResult(
                reopened = false,
                tabId = null,
                clientReopen = false,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 6. Add-on: agentSession.{reveal, readVisual}, terminal.{getAutoRestoreFit, setAutoRestoreFit}
// ---------------------------------------------------------------------------

/** Reply parsed from `agentSession.reveal`. */
data class AgentSessionRevealResult(
    val ok: Boolean,
    val sessionId: String? = null,
    val workspaceId: String? = null,
    val agent: String? = null,
    val readable: Boolean = false,
    val refusal: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AgentSessionRevealResult = AgentSessionRevealResult(
            ok = json.opt("ok") == true,
            sessionId = json.trimmedText("sessionId"),
            workspaceId = json.trimmedText("workspaceId"),
            agent = json.trimmedText("agent"),
            readable = json.opt("readable") == true,
            refusal = parseMessageError(json.opt("refusal")) ?: parseMessageError(json.opt("error")),
        )
    }
}

val AGENT_SESSION_ID_PATTERN = Regex("^[A-Za-z0-9_-]{8,128}$")
val VISUAL_REVISION_PATTERN = Regex("^[0-9a-f]{16,64}$")

/** Builds STRICT `RevealParams` (`{ sessionId, navigation: "caller" }`) for `agentSession.reveal`. */
fun revealSessionParams(sessionId: String): JSONObject {
    val cleanSessionId = requireNonBlank(sessionId, "sessionId")
    if (!AGENT_SESSION_ID_PATTERN.matches(cleanSessionId)) {
        throw IllegalArgumentException("Invalid sessionId: $sessionId")
    }
    return JSONObject()
        .put("sessionId", cleanSessionId)
        .put("navigation", "caller")
}

/** Reply parsed from `agentSession.readVisual`. */
data class AgentSessionVisualResult(
    val ok: Boolean,
    val revision: String? = null,
    val sizeBytes: Int? = null,
    val html: String? = null,
    val unchanged: Boolean = false,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AgentSessionVisualResult = AgentSessionVisualResult(
            ok = json.opt("ok") == true,
            revision = json.trimmedText("revision"),
            sizeBytes = json.optionalNonNegativeInt("sizeBytes"),
            html = json.opt("html") as? String,
            unchanged = json.opt("unchanged") == true,
            error = parseMessageError(json.opt("error")),
        )
    }
}

private const val MAX_VISUAL_FILE_NAME_LENGTH = 128
private val VISUAL_FILE_NAME_PATTERN = Regex("""^[\p{L}\p{N}][\p{L}\p{M}\p{N}._-]*\.html$""")
private val WINDOWS_DEVICE_BASE_NAME = Regex(
    """^(?:con|prn|aux|nul|com[0-9\u00B9\u00B2\u00B3]|lpt[0-9\u00B9\u00B2\u00B3]|conin\$|conout\$)$""",
    RegexOption.IGNORE_CASE,
)

/**
 * Builds STRICT `ReadVisualParams` for `agentSession.readVisual`.
 *
 * Validates session IDs against [AGENT_SESSION_ID_PATTERN], bare `.html` visual filenames matching
 * Orca's `isNativeChatVisualFileName`, and non-blank `knownRevision` against [VISUAL_REVISION_PATTERN],
 * omitting `"knownRevision"` when null or blank.
 */
fun readVisualParams(
    sessionId: String,
    file: String,
    knownRevision: String? = null,
): JSONObject {
    val cleanSessionId = requireNonBlank(sessionId, "sessionId")
    if (!AGENT_SESSION_ID_PATTERN.matches(cleanSessionId)) {
        throw IllegalArgumentException("Invalid sessionId: $sessionId")
    }
    val cleanFile = requireNonBlank(file, "file")
    val baseName = cleanFile.substringBefore('.')
    if (
        cleanFile.length > MAX_VISUAL_FILE_NAME_LENGTH ||
        cleanFile.contains("..") ||
        !VISUAL_FILE_NAME_PATTERN.matches(cleanFile) ||
        WINDOWS_DEVICE_BASE_NAME.matches(baseName)
    ) {
        throw IllegalArgumentException("Invalid visual file name: $file")
    }
    val cleanRevision = knownRevision?.trim()?.ifEmpty { null }
    if (cleanRevision != null && !VISUAL_REVISION_PATTERN.matches(cleanRevision)) {
        throw IllegalArgumentException("Invalid visual revision: $knownRevision")
    }
    return JSONObject()
        .put("sessionId", cleanSessionId)
        .put("file", cleanFile)
        .apply {
            cleanRevision?.let { put("knownRevision", it) }
        }
}

/** Auto-restore fit delay parsed from `terminal.getAutoRestoreFit` / `terminal.setAutoRestoreFit`. */
data class TerminalAutoRestoreFit(
    val ms: Long?,
) {
    companion object {
        fun parse(json: JSONObject): TerminalAutoRestoreFit = TerminalAutoRestoreFit(
            ms = json.optionalNonNegativeLong("ms"),
        )
    }
}

// ---------------------------------------------------------------------------
// File-private JSON and validation helpers
// ---------------------------------------------------------------------------

private fun requireNonBlank(value: String, name: String): String =
    value.trim().ifEmpty { throw IllegalArgumentException("Missing $name") }

private fun parseMessageError(raw: Any?): String? = when (raw) {
    is String -> raw.trim().ifEmpty { null }
    is JSONObject -> raw.trimmedText("message")
        ?: raw.trimmedText("reason")
        ?: raw.trimmedText("type")
        ?: raw.trimmedText("code")
    else -> null
}

private fun parseSkillNames(raw: JSONArray?): List<String> {
    if (raw == null) return emptyList()
    return buildList {
        for (i in 0 until raw.length()) {
            when (val item = raw.opt(i)) {
                is String -> item.trim().ifEmpty { null }?.let(::add)
                is JSONObject -> item.trimmedText("name")?.let(::add)
            }
        }
    }
}

private fun parseLabelNames(raw: JSONArray?): List<String> {
    if (raw == null) return emptyList()
    return buildList {
        for (i in 0 until raw.length()) {
            when (val item = raw.opt(i)) {
                is String -> item.trim().ifEmpty { null }?.let(::add)
                is JSONObject -> item.trimmedText("name")?.let(::add)
            }
        }
    }
}

private fun extractJournalBlocksText(blocks: JSONArray?): String? {
    if (blocks == null) return null
    val parts = buildList {
        for (i in 0 until blocks.length()) {
            val block = blocks.optJSONObject(i) ?: continue
            val type = block.trimmedText("type")
            if (type != null && type != "text") continue
            block.trimmedText("text")?.let(::add)
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

private fun JSONObject.trimmedText(name: String): String? =
    (opt(name) as? String)?.trim()?.ifEmpty { null }

private fun JSONObject.optionalStrictBoolean(name: String): Boolean? =
    opt(name) as? Boolean

private fun JSONObject.optionalInt(name: String): Int? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return exactIntOrNull(raw)
}

private fun JSONObject.optionalNonNegativeInt(name: String): Int? =
    optionalInt(name)?.takeIf { it >= 0 }

private fun JSONObject.optionalNonNegativeLong(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return exactNonNegativeLongOrNull(raw)
}

private fun exactIntOrNull(raw: Number): Int? = when (raw) {
    is Int -> raw
    is Short -> raw.toInt()
    is Byte -> raw.toInt()
    is Long -> raw.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
    is BigInteger -> raw.takeIf { it in MIN_INT_BIG_INT..MAX_INT_BIG_INT }?.toInt()
    is BigDecimal -> runCatching { raw.intValueExact() }.getOrNull()
    else -> {
        val doubleValue = raw.toDouble()
        if (
            doubleValue.isFinite() &&
            doubleValue % 1.0 == 0.0 &&
            doubleValue >= Int.MIN_VALUE.toDouble() &&
            doubleValue <= Int.MAX_VALUE.toDouble()
        ) {
            doubleValue.toInt()
        } else {
            null
        }
    }
}

private fun exactNonNegativeLongOrNull(raw: Number): Long? = when (raw) {
    is Long -> raw.takeIf { it >= 0L }
    is Int -> raw.takeIf { it >= 0 }?.toLong()
    is Short -> raw.takeIf { it >= 0 }?.toLong()
    is Byte -> raw.takeIf { it >= 0 }?.toLong()
    is BigInteger -> raw.takeIf { it >= BigInteger.ZERO && it <= MAX_LONG_BIG_INT }?.toLong()
    is BigDecimal -> runCatching { raw.longValueExact() }.getOrNull()?.takeIf { it >= 0L }
    else -> {
        val doubleValue = raw.toDouble()
        if (
            doubleValue.isFinite() &&
            doubleValue % 1.0 == 0.0 &&
            doubleValue >= 0.0 &&
            doubleValue < 9223372036854775808.0
        ) {
            doubleValue.toLong()
        } else {
            null
        }
    }
}

private val MIN_INT_BIG_INT: BigInteger = BigInteger.valueOf(Int.MIN_VALUE.toLong())
private val MAX_INT_BIG_INT: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())
private val MAX_LONG_BIG_INT: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
