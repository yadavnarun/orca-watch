package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// Cluster A: bots.* safe read & routing-toggle (18 RPCs)
// ---------------------------------------------------------------------------

private const val MAX_BOT_ID_LEN = 256
private const val MAX_DIRECTORY_QUERY_LEN = 200
private const val MAX_COMPOSIO_TEXT_LEN = 200
private const val MAX_COMPOSIO_SEARCH_LEN = 100
private const val MAX_COMPOSIO_CURSOR_LEN = 200
private const val MAX_BOT_SHARE_PART_LEN = 300
private const val MAX_BOT_SHARE_REVIEW_FILE_TEXT_LEN = 4_000
private const val MAX_MCP_PASTE_SOURCE_LEN = 65_536
private const val MAX_MCP_IMPORT_KEY_LEN = 512
private const val MAX_SPARSE_PRESET_NAME_LEN = 80
private const val MAX_TERMINAL_ARTIFACT_CHUNK_BYTES = 524_288
private const val TERMINAL_VIEWPORT_MIN_COLS = 20
private const val TERMINAL_VIEWPORT_MAX_COLS = 1024
private const val TERMINAL_VIEWPORT_MIN_ROWS = 8
private const val TERMINAL_VIEWPORT_MAX_ROWS = 500

private val GITHUB_USER_ID_PATTERN = Regex("^[1-9][0-9]{0,19}$")
private val COMPOSIO_APP_SLUG_PATTERN = Regex("^[a-z0-9][a-z0-9_-]{0,99}$")
private val COMPOSIO_TRIGGER_SLUG_PATTERN = Regex("^[A-Z0-9_]{1,120}$")
private val BOT_SHARE_ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,128}$")
private val REPO_BADGE_COLOR_PATTERN = Regex("^#?([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")

private val VALID_TERMINAL_NAVIGATION = setOf("caller", "host")
private val VALID_TERMINAL_DISPLAY_MODES = setOf("auto", "desktop")
private val VALID_REPO_ISSUE_SOURCE_PREFS = setOf("auto", "upstream", "origin")
private val VALID_REPO_FORK_SYNC_MODES = setOf("ask", "safe-auto", "off")
private val VALID_REPO_WORKTREE_VISIBILITY = setOf("hide", "show")

// 1. bots.chats.unseen

/** Unseen bot chat counts parsed from `bots.chats.unseen`. */
data class BotUnseenChats(
    val counts: Map<String, Int>,
) {
    companion object {
        fun parse(json: JSONObject): BotUnseenChats {
            val raw = json.optJSONObject("unseen") ?: json.optJSONObject("counts")
            val counts = LinkedHashMap<String, Int>()
            if (raw != null) {
                val keys = raw.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cleanKey = key.trim().ifEmpty { continue }
                    val value = raw.optionalNonNegativeInt(key) ?: continue
                    counts[cleanKey] = value
                }
            }
            return BotUnseenChats(counts = counts)
        }
    }
}

// 2. bots.github.state (strictly omits/ignores installUrl)

/** One GitHub app installation parsed from `bots.github.state`. */
data class BotGitHubInstallation(
    val installationId: String,
    val accountLogin: String,
    val repositories: List<String>? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotGitHubInstallation? {
            val installationId = json.trimmedText("installationId") ?: return null
            val accountLogin = json.trimmedText("accountLogin") ?: return null
            val rawRepos = json.optJSONArray("repositories")
            val repositories: List<String>? = if (rawRepos == null) {
                null
            } else {
                buildList<String> {
                    for (i in 0 until rawRepos.length()) {
                        when (val entry = rawRepos.opt(i)) {
                            is JSONObject -> entry.trimmedText("fullName")?.let(::add)
                            is String -> entry.trim().ifEmpty { null }?.let(::add)
                        }
                    }
                }
            }
            return BotGitHubInstallation(
                installationId = installationId,
                accountLogin = accountLogin,
                repositories = repositories,
            )
        }
    }
}

/** GitHub connector status parsed from `bots.github.state` (strictly drops `installUrl`). */
data class BotGitHubState(
    val ok: Boolean,
    val account: String? = null,
    val ghStatus: String? = null,
    val defaultBotId: String? = null,
    val installations: List<BotGitHubInstallation> = emptyList(),
    val ipAllowListBlocked: Boolean = false,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotGitHubState {
            if (json.has("ok") && json.opt("ok") != true) {
                return BotGitHubState(
                    ok = false,
                    error = parseErrorText(json.opt("error")),
                )
            }
            val value = json.optJSONObject("value") ?: json
            val account = value.optJSONObject("account")?.trimmedText("login")
                ?: value.trimmedText("account")
            return BotGitHubState(
                ok = true,
                account = account,
                ghStatus = value.trimmedText("gh") ?: value.trimmedText("ghStatus"),
                defaultBotId = value.trimmedText("defaultBotId"),
                installations = value.optJSONArray("installations")
                    .objects()
                    .mapNotNull(BotGitHubInstallation::parse),
                ipAllowListBlocked = value.opt("ipAllowListBlocked") == true,
                error = null,
            )
        }
    }
}

// 3. bots.github.users, 6. bots.linear.members, 9. bots.slack.members

/** Member entry shared by `bots.github.users`, `bots.linear.members`, and `bots.slack.members`. */
data class BotDirectoryMember(
    val id: String,
    val name: String,
    val handle: String? = null,
    val isApp: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BotDirectoryMember? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            return BotDirectoryMember(
                id = id,
                name = name,
                handle = json.trimmedText("handle"),
                isApp = json.opt("app") == true || json.opt("isApp") == true,
            )
        }
    }
}

/** Directory lookup reply shared by GitHub, Linear, and Slack member search RPCs. */
data class BotDirectoryMembersResult(
    val ok: Boolean,
    val members: List<BotDirectoryMember> = emptyList(),
    val complete: Boolean = false,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotDirectoryMembersResult {
            if (json.has("ok") && json.opt("ok") != true) {
                return BotDirectoryMembersResult(
                    ok = false,
                    error = parseErrorText(json.opt("error")),
                )
            }
            val value = json.optJSONObject("value") ?: json
            return BotDirectoryMembersResult(
                ok = true,
                members = value.optJSONArray("members")
                    .objects()
                    .mapNotNull(BotDirectoryMember::parse),
                complete = value.opt("complete") == true,
                error = null,
            )
        }
    }
}

/** Simple ok/error/detail reply parsed from connector routing toggles. */
data class BotSimpleResult(
    val ok: Boolean,
    val error: String? = null,
    val detail: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotSimpleResult = BotSimpleResult(
            ok = json.opt("ok") == true,
            error = parseErrorText(json.opt("error")),
            detail = json.trimmedText("detail"),
        )
    }
}

/** Builds strict params matching `BotGitHubUsers` for `bots.github.users`. */
fun buildBotGitHubUsersParams(query: String): JSONObject? {
    val cleanQuery = query.trim()
    if (cleanQuery.length > MAX_DIRECTORY_QUERY_LEN) return null
    return JSONObject().put("query", cleanQuery)
}

// 4. bots.github.setDefaultBot

/**
 * Builds strict params matching `BotGitHubDefaultBot` for `bots.github.setDefaultBot`.
 *
 * Emits `"botId": null` when [botId] is `null` to clear the default bot. Rejects blank non-null
 * [botId], [botId] longer than 256 chars, and non-null [userId] failing `^[1-9][0-9]{0,19}$`.
 */
fun buildBotGitHubSetDefaultParams(
    botId: String?,
    userId: String? = null,
): JSONObject? {
    val cleanBotId = if (botId == null) {
        null
    } else {
        val trimmed = botId.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_BOT_ID_LEN) return null
        trimmed
    }
    val cleanUserId = if (userId == null) {
        null
    } else {
        val trimmed = userId.trim()
        if (!GITHUB_USER_ID_PATTERN.matches(trimmed)) return null
        trimmed
    }
    return JSONObject()
        .put("botId", cleanBotId ?: JSONObject.NULL)
        .apply {
            if (cleanUserId != null) put("userId", cleanUserId)
        }
}

// 5. bots.linear.state (strictly omits/ignores installUrl)

/** One linked Linear workspace parsed from `bots.linear.state`. */
data class BotLinearWorkspace(
    val workspaceId: String,
    val name: String,
    val urlKey: String? = null,
    val installed: Boolean = false,
    val userId: String? = null,
    val userName: String? = null,
    val defaultBotId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotLinearWorkspace? {
            val workspaceId = json.trimmedText("workspaceId") ?: return null
            val name = json.trimmedText("name") ?: workspaceId
            return BotLinearWorkspace(
                workspaceId = workspaceId,
                name = name,
                urlKey = json.trimmedText("urlKey"),
                installed = json.opt("installed") == true,
                userId = json.trimmedText("userId"),
                userName = json.trimmedText("userName"),
                defaultBotId = json.trimmedText("defaultBotId"),
            )
        }
    }
}

/** Linear connector status parsed from `bots.linear.state` (strictly drops `installUrl`). */
data class BotLinearState(
    val ok: Boolean,
    val workspaces: List<BotLinearWorkspace> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotLinearState {
            if (json.has("ok") && json.opt("ok") != true) {
                return BotLinearState(
                    ok = false,
                    error = parseErrorText(json.opt("error")),
                )
            }
            val value = json.optJSONObject("value") ?: json
            return BotLinearState(
                ok = true,
                workspaces = value.optJSONArray("workspaces")
                    .objects()
                    .mapNotNull(BotLinearWorkspace::parse),
                error = null,
            )
        }
    }
}

// 6. bots.linear.members

/** Builds strict params matching `BotLinearMembers` for `bots.linear.members`. */
fun buildBotLinearMembersParams(workspaceId: String, query: String): JSONObject? {
    val cleanWorkspaceId = cleanBoundedText(workspaceId, MAX_BOT_ID_LEN) ?: return null
    val cleanQuery = query.trim()
    if (cleanQuery.length > MAX_DIRECTORY_QUERY_LEN) return null
    return JSONObject()
        .put("workspaceId", cleanWorkspaceId)
        .put("query", cleanQuery)
}

// 7. bots.linear.setDefaultBot

/** Builds strict params matching `BotLinearDefaultBot` for `bots.linear.setDefaultBot`. */
fun buildBotLinearSetDefaultParams(workspaceId: String, botId: String?): JSONObject? {
    val cleanWorkspaceId = cleanBoundedText(workspaceId, MAX_BOT_ID_LEN) ?: return null
    val cleanBotId = if (botId == null) {
        null
    } else {
        cleanBoundedText(botId, MAX_BOT_ID_LEN) ?: return null
    }
    return JSONObject()
        .put("workspaceId", cleanWorkspaceId)
        .put("botId", cleanBotId ?: JSONObject.NULL)
}

// 8. bots.slack.state

/** Slack bot app status parsed from `bots.slack.state`. */
data class BotSlackState(
    val ok: Boolean,
    val state: String? = null,
    val teamId: String? = null,
    val teamName: String? = null,
    val teamCount: Int = 0,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotSlackState {
            if (json.has("ok") && json.opt("ok") != true) {
                return BotSlackState(
                    ok = false,
                    error = parseErrorText(json.opt("error")),
                )
            }
            val value = json.optJSONObject("value") ?: json
            val teamId = value.trimmedText("teamId")
            val teamCount = value.optJSONArray("teams")?.length()
                ?: value.optionalNonNegativeInt("teamCount")
                ?: if (teamId != null) 1 else 0
            return BotSlackState(
                ok = true,
                state = value.trimmedText("state"),
                teamId = teamId,
                teamName = value.trimmedText("teamName"),
                teamCount = teamCount,
                error = null,
            )
        }
    }
}

/** Builds strict params matching `BotSlackBot` for `bots.slack.state`. */
fun buildBotSlackStateParams(botId: String, teamId: String? = null): JSONObject? {
    val cleanBotId = cleanBoundedText(botId, MAX_BOT_ID_LEN) ?: return null
    val cleanTeamId = cleanOptionalBoundedText(teamId, MAX_BOT_ID_LEN) { return null }
    return JSONObject()
        .put("botId", cleanBotId)
        .apply {
            if (cleanTeamId != null) put("teamId", cleanTeamId)
        }
}

// 9. bots.slack.members

/** Builds strict params matching `BotSlackMembers` for `bots.slack.members`. */
fun buildBotSlackMembersParams(
    botId: String,
    query: String,
    teamId: String? = null,
): JSONObject? {
    val cleanBotId = cleanBoundedText(botId, MAX_BOT_ID_LEN) ?: return null
    val cleanQuery = query.trim()
    if (cleanQuery.length > MAX_DIRECTORY_QUERY_LEN) return null
    val cleanTeamId = cleanOptionalBoundedText(teamId, MAX_BOT_ID_LEN) { return null }
    return JSONObject()
        .put("botId", cleanBotId)
        .put("query", cleanQuery)
        .apply {
            if (cleanTeamId != null) put("teamId", cleanTeamId)
        }
}

// 10. bots.composio.status

/** Composio status parsed from `bots.composio.status`. */
data class BotComposioStatus(
    val keyState: String,
    val retryAt: Long? = null,
    val added: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BotComposioStatus? {
            val keyState = json.trimmedText("key") ?: json.trimmedText("keyState") ?: return null
            val retryAt = json.optJSONObject("limit")?.optionalNonNegativeEpochMs("retryAt")
                ?: json.optionalNonNegativeEpochMs("retryAt")
            return BotComposioStatus(
                keyState = keyState,
                retryAt = retryAt,
                added = json.opt("added") == true,
            )
        }
    }
}

/** Builds strict params matching `ComposioBot` for `bots.composio.{status,connections}`. */
fun buildBotComposioBotParams(botId: String): JSONObject? {
    val cleanBotId = cleanBoundedText(botId, MAX_COMPOSIO_TEXT_LEN) ?: return null
    return JSONObject().put("botId", cleanBotId)
}

// 11. bots.composio.apps & 12. bots.composio.app

/** Composio app summary parsed from `bots.composio.apps` and `bots.composio.app`. */
data class BotComposioApp(
    val slug: String,
    val name: String,
    val description: String? = null,
    val signIn: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotComposioApp? {
            val slug = json.trimmedText("slug") ?: return null
            val name = json.trimmedText("name") ?: return null
            return BotComposioApp(
                slug = slug,
                name = name,
                description = json.trimmedText("description"),
                signIn = json.trimmedText("signIn"),
            )
        }
    }
}

/** Composio app page parsed from `bots.composio.apps`. */
data class BotComposioAppsResult(
    val apps: List<BotComposioApp> = emptyList(),
    val nextCursor: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotComposioAppsResult = BotComposioAppsResult(
            apps = json.optJSONArray("apps").objects().mapNotNull(BotComposioApp::parse),
            nextCursor = json.trimmedText("nextCursor"),
        )
    }
}

/** Builds strict params matching `ComposioApps` for `bots.composio.apps`. */
fun buildBotComposioAppsParams(
    botId: String,
    search: String? = null,
    cursor: String? = null,
): JSONObject? {
    val cleanBotId = cleanBoundedText(botId, MAX_COMPOSIO_TEXT_LEN) ?: return null
    val cleanSearch = cleanOptionalBoundedText(search, MAX_COMPOSIO_SEARCH_LEN) { return null }
    val cleanCursor = if (cursor == null) {
        null
    } else {
        if (cursor.length > MAX_COMPOSIO_CURSOR_LEN) return null
        cursor.ifEmpty { null }
    }
    return JSONObject()
        .put("botId", cleanBotId)
        .apply {
            if (cleanSearch != null) put("search", cleanSearch)
            if (cleanCursor != null) put("cursor", cleanCursor)
        }
}

/** Builds strict params matching `ComposioApp` for `bots.composio.app`. */
fun buildBotComposioAppParams(botId: String, app: String): JSONObject? {
    val cleanBotId = cleanBoundedText(botId, MAX_COMPOSIO_TEXT_LEN) ?: return null
    val cleanApp = app.trim()
    if (!COMPOSIO_APP_SLUG_PATTERN.matches(cleanApp)) return null
    return JSONObject()
        .put("botId", cleanBotId)
        .put("app", cleanApp)
}

// 13. bots.composio.connections (strictly omits/ignores pending[].url)

/** One active/expired bot app sign-in parsed from `bots.composio.connections`. */
data class BotComposioConnection(
    val id: String,
    val app: String,
    val name: String,
    val status: String,
    val label: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotComposioConnection? {
            val id = json.trimmedText("id") ?: return null
            val app = json.trimmedText("app") ?: return null
            val status = json.trimmedText("status") ?: return null
            return BotComposioConnection(
                id = id,
                app = app,
                name = json.trimmedText("name") ?: app,
                status = status,
                label = json.trimmedText("label"),
            )
        }
    }
}

/** Connections summary parsed from `bots.composio.connections` (strictly drops `pending[].url`). */
data class BotComposioConnectionsResult(
    val connections: List<BotComposioConnection> = emptyList(),
    val pendingApps: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotComposioConnectionsResult = BotComposioConnectionsResult(
            connections = json.optJSONArray("connections")
                .objects()
                .mapNotNull(BotComposioConnection::parse),
            pendingApps = json.optJSONArray("pending")
                .objects()
                .mapNotNull { it.trimmedText("app") },
        )
    }
}

// 14. bots.composio.eventsStatus

/** Composio trigger event routing status parsed from `bots.composio.eventsStatus`. */
data class BotComposioEventsStatus(
    val target: String,
    val on: Boolean,
    val signed: Boolean? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotComposioEventsStatus? {
            val target = json.trimmedText("target") ?: return null
            val signed = json.optJSONObject("ingress")?.optionalStrictBoolean("signed")
                ?: json.optionalStrictBoolean("signed")
            return BotComposioEventsStatus(
                target = target,
                on = json.opt("on") == true,
                signed = signed,
            )
        }
    }
}

/** Builds strict params matching `ComposioEventsStatus` for `bots.composio.eventsStatus`. */
fun buildBotComposioEventsStatusParams(
    botId: String,
    hookId: String,
    trigger: String,
): JSONObject? {
    val cleanBotId = cleanBoundedText(botId, MAX_COMPOSIO_TEXT_LEN) ?: return null
    val cleanHookId = cleanBoundedText(hookId, MAX_COMPOSIO_TEXT_LEN) ?: return null
    val cleanTrigger = trigger.trim()
    if (!COMPOSIO_TRIGGER_SLUG_PATTERN.matches(cleanTrigger)) return null
    return JSONObject()
        .put("botId", cleanBotId)
        .put("hookId", cleanHookId)
        .put("trigger", cleanTrigger)
}

// 15. bots.composio.checkLimit

/** Rate-limit check reply parsed from `bots.composio.checkLimit`. */
data class BotComposioLimitCheck(
    val limited: Boolean,
) {
    companion object {
        fun parse(json: JSONObject): BotComposioLimitCheck = BotComposioLimitCheck(
            limited = json.opt("limited") == true,
        )
    }
}

// 16. bots.googleSetup.read

/** Bot Google setup progress summary parsed from `bots.googleSetup.read`. */
data class BotGoogleSetupState(
    val hasRun: Boolean,
    val status: String? = null,
    val blocker: String? = null,
    val keyMissing: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BotGoogleSetupState {
            val run = json.optJSONObject("run")
            val blocker = json.optJSONObject("blocker")?.trimmedText("kind")
                ?: json.trimmedText("blocker")
            return BotGoogleSetupState(
                hasRun = run != null,
                status = run?.trimmedText("state") ?: json.trimmedText("status"),
                blocker = blocker,
                keyMissing = json.opt("keyMissing") == true,
            )
        }
    }
}

/** Builds strict owner-side params (`{ botId }` only) for `bots.googleSetup.read`. */
fun buildBotGoogleSetupReadParams(botId: String): JSONObject? {
    val cleanBotId = cleanBoundedText(botId, MAX_COMPOSIO_TEXT_LEN) ?: return null
    return JSONObject().put("botId", cleanBotId)
}

// 17. bots.share.view

/** One file of a share candidate part parsed from `bots.share.view`. */
data class BotSharePartFile(
    val path: String,
    val homePath: String? = null,
    val text: String? = null,
    val flagCount: Int = 0,
) {
    companion object {
        fun parse(json: JSONObject): BotSharePartFile? {
            val path = json.trimmedText("path") ?: return null
            val flagCount = json.optJSONArray("flags")?.length()
                ?: json.optionalNonNegativeInt("flagCount")
                ?: 0
            return BotSharePartFile(
                path = path,
                homePath = json.trimmedText("homePath"),
                text = json.opt("text") as? String,
                flagCount = flagCount,
            )
        }

        fun parseList(json: JSONObject): List<BotSharePartFile> =
            json.optJSONArray("files").objects().mapNotNull(::parse)
    }
}

/** Builds strict params matching `BotSharePartView` for `bots.share.view`. */
fun buildBotShareViewParams(
    botId: String,
    candidateId: String,
    part: String,
): JSONObject? {
    if (botId.hasUnsafeControlOrFormat() || candidateId.hasUnsafeControlOrFormat() || part.hasUnsafeControlOrFormat()) {
        return null
    }
    val cleanBotId = cleanBoundedText(botId, MAX_BOT_ID_LEN) ?: return null
    val cleanCandidateId = cleanBoundedText(candidateId, MAX_BOT_ID_LEN) ?: return null
    val cleanPart = cleanBoundedText(part, MAX_BOT_SHARE_PART_LEN) ?: return null
    if (cleanPart.contains('/') || cleanPart.contains('\\') || PARENT_PATH_SEGMENT_PATTERN.containsMatchIn(cleanPart)) {
        return null
    }
    return JSONObject()
        .put("botId", cleanBotId)
        .put("candidateId", cleanCandidateId)
        .put("part", cleanPart)
}

// 18. bots.share.review

/** Summary parsed from `bots.share.review` (`{ review: BotShareReview | null }`), strictly dropping `avatarDataUrl`. */
data class BotShareReviewResult(
    val shareId: String,
    val versionId: String? = null,
    val publisher: String? = null,
    val botName: String? = null,
    val fileCount: Int = 0,
    val flagCount: Int = 0,
    val leftOutCount: Int = 0,
    val reviewId: String? = null,
    val publishedAt: String? = null,
    val files: List<BotSharePartFile> = emptyList(),
    val leftOut: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotShareReviewResult? {
            val target = if (json.has("review")) {
                json.optJSONObject("review") ?: return null
            } else {
                json
            }
            val shareId = target.trimmedText("shareId") ?: return null
            val rawFiles = target.optJSONArray("files")
            val files = rawFiles.objects()
                .mapNotNull(BotSharePartFile::parse)
                .map { file ->
                    val text = file.text
                    if (text != null && text.length > MAX_BOT_SHARE_REVIEW_FILE_TEXT_LEN) {
                        file.copy(text = text.take(MAX_BOT_SHARE_REVIEW_FILE_TEXT_LEN))
                    } else {
                        file
                    }
                }
            val fileCount = rawFiles?.length()
                ?: target.optionalNonNegativeInt("fileCount")
                ?: 0
            val flagCount = target.optJSONArray("flags")?.length()
                ?: target.optionalNonNegativeInt("flagCount")
                ?: 0
            val rawLeftOut = target.optJSONArray("leftOut")
            val leftOut = buildList {
                if (rawLeftOut != null) {
                    for (i in 0 until rawLeftOut.length()) {
                        when (val entry = rawLeftOut.opt(i)) {
                            is String -> entry.trim().ifEmpty { null }?.let(::add)
                            is JSONObject -> (
                                entry.trimmedText("what")
                                    ?: entry.trimmedText("path")
                                    ?: entry.trimmedText("name")
                                )?.let(::add)
                        }
                    }
                }
            }
            val leftOutCount = rawLeftOut?.length()
                ?: target.optionalNonNegativeInt("leftOutCount")
                ?: 0
            return BotShareReviewResult(
                shareId = shareId,
                versionId = target.trimmedText("versionId"),
                publisher = target.trimmedText("publisher"),
                botName = target.optJSONObject("bot")?.trimmedText("name")
                    ?: target.trimmedText("botName"),
                fileCount = fileCount,
                flagCount = flagCount,
                leftOutCount = leftOutCount,
                reviewId = target.trimmedText("reviewId"),
                publishedAt = target.trimmedText("publishedAt"),
                files = files,
                leftOut = leftOut,
            )
        }
    }
}

/** Builds strict params matching `BotShareReviewParams` for `bots.share.review`. */
fun buildBotShareReviewParams(
    shareId: String,
    versionId: String? = null,
): JSONObject? {
    val cleanShareId = shareId.trim()
    if (!BOT_SHARE_ID_PATTERN.matches(cleanShareId)) return null
    val cleanVersionId = if (versionId == null) {
        null
    } else {
        val trimmed = versionId.trim()
        if (!BOT_SHARE_ID_PATTERN.matches(trimmed)) return null
        trimmed
    }
    return JSONObject()
        .put("shareId", cleanShareId)
        .apply {
            if (cleanVersionId != null) put("versionId", cleanVersionId)
        }
}

// ---------------------------------------------------------------------------
// Cluster B: files.* read-only artifacts + no-clobber ops (10 RPCs)
// ---------------------------------------------------------------------------

// 19. files.browseServerDir

/** One directory row parsed from `files.browseServerDir`. */
data class ServerDirEntry(
    val name: String,
    val isDirectory: Boolean,
    val isGitRepo: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): ServerDirEntry? {
            val name = json.trimmedText("name") ?: return null
            return ServerDirEntry(
                name = name,
                isDirectory = json.opt("isDirectory") == true,
                isGitRepo = json.opt("isGitRepo") == true,
            )
        }
    }
}

/** Server directory listing parsed from `files.browseServerDir`. */
data class ServerDirBrowseResult(
    val resolvedPath: String,
    val entries: List<ServerDirEntry> = emptyList(),
    val pathFlavor: String? = null,
    val isGitRepo: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): ServerDirBrowseResult? {
            val resolvedPath = json.trimmedText("resolvedPath") ?: return null
            return ServerDirBrowseResult(
                resolvedPath = resolvedPath,
                entries = json.optJSONArray("entries")
                    .objects()
                    .mapNotNull(ServerDirEntry::parse),
                pathFlavor = json.trimmedText("pathFlavor"),
                isGitRepo = json.opt("isGitRepo") == true,
            )
        }
    }
}

/** Builds params matching `ServerDirectoryBrowse` for `files.browseServerDir`, or `null` when invalid. */
fun buildBrowseServerDirParams(
    path: String,
    markGitRepos: Boolean = true,
): JSONObject? {
    if (path.hasUnsafeControlOrFormat()) return null
    val cleanPath = path.trim()
    if (cleanPath.isEmpty() || PARENT_PATH_SEGMENT_PATTERN.containsMatchIn(cleanPath)) return null
    return JSONObject()
        .put("path", cleanPath)
        .put("markGitRepos", markGitRepos)
}

// 20. files.resolveTerminalPath

/** Terminal path lookup reply parsed from `files.resolveTerminalPath`. */
data class TerminalPathResolution(
    val worktree: String? = null,
    val relativePath: String? = null,
    val absolutePath: String? = null,
    val exists: Boolean = false,
    val isDirectory: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): TerminalPathResolution = TerminalPathResolution(
            worktree = json.trimmedText("worktree"),
            relativePath = (json.opt("relativePath") as? String)?.trim(),
            absolutePath = json.trimmedText("absolutePath"),
            exists = json.opt("exists") == true,
            isDirectory = json.opt("isDirectory") == true,
        )
    }
}

/** Builds params matching `ResolveTerminalPath` for `files.resolveTerminalPath`. */
fun buildResolveTerminalPathParams(
    worktree: String,
    pathText: String,
    terminal: String? = null,
    cwd: String? = null,
    existenceOnly: Boolean = false,
): JSONObject? {
    if (
        worktree.hasUnsafeControlOrFormat() ||
        pathText.hasUnsafeControlOrFormat() ||
        (terminal != null && terminal.hasUnsafeControlOrFormat()) ||
        (cwd != null && cwd.hasUnsafeControlOrFormat())
    ) {
        return null
    }
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanPathText = pathText.trim().ifEmpty { return null }
    val cleanTerminal = terminal?.trim()?.ifEmpty { null }
    val cleanCwd = cwd?.trim()?.ifEmpty { null }
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("pathText", cleanPathText)
        .apply {
            if (cleanTerminal != null) put("terminal", cleanTerminal)
            if (cleanCwd != null) put("cwd", cleanCwd)
            if (existenceOnly) put("existenceOnly", true)
        }
}

// 21. files.statTerminalArtifact

/** Metadata reply parsed from `files.statTerminalArtifact`. */
data class TerminalArtifactStat(
    val size: Long,
    val isDirectory: Boolean,
    val mtime: Long? = null,
    val ctime: Long? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalArtifactStat? {
            val size = json.optionalNonNegativeLong("size") ?: return null
            return TerminalArtifactStat(
                size = size,
                isDirectory = json.opt("isDirectory") == true,
                mtime = json.optionalNonNegativeEpochMs("mtime"),
                ctime = json.optionalNonNegativeEpochMs("ctime"),
            )
        }
    }
}

/** Builds params matching `TerminalArtifactFile` for `files.{stat,read,readPreview}TerminalArtifact`. */
fun buildTerminalArtifactParams(
    worktree: String,
    grantId: String,
    absolutePath: String,
): JSONObject? {
    if (worktree.hasUnsafeControlOrFormat() || grantId.hasUnsafeControlOrFormat() || absolutePath.hasUnsafeControlOrFormat()) {
        return null
    }
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanGrantId = grantId.trim().ifEmpty { return null }
    val cleanAbsolutePath = absolutePath.trim().ifEmpty { return null }
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("grantId", cleanGrantId)
        .put("absolutePath", cleanAbsolutePath)
}

// 22. files.readTerminalArtifact

/** Text reply parsed from `files.readTerminalArtifact`. */
data class TerminalArtifactText(
    val relativePath: String? = null,
    val content: String,
    val truncated: Boolean = false,
    val byteLength: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalArtifactText? {
            val content = json.opt("content") as? String ?: return null
            return TerminalArtifactText(
                relativePath = json.trimmedText("relativePath"),
                content = content,
                truncated = json.opt("truncated") == true,
                byteLength = json.optionalNonNegativeInt("byteLength"),
            )
        }
    }
}

// 23. files.readTerminalArtifactPreview

/**
 * Preview reply parsed from `files.readTerminalArtifactPreview`.
 *
 * Reads Orca's `"content"` field (falling back to `"text"`) and drops it when `isBinary` is `true`
 * so raw base64 payloads never surface as text.
 */
data class TerminalArtifactPreview(
    val text: String? = null,
    val truncated: Boolean = false,
    val isBinary: Boolean = false,
    val byteLength: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalArtifactPreview {
            val isBinary = json.opt("isBinary") == true
            val text = if (isBinary) {
                null
            } else {
                (json.opt("content") as? String) ?: (json.opt("text") as? String)
            }
            return TerminalArtifactPreview(
                text = text,
                truncated = json.opt("truncated") == true,
                isBinary = isBinary,
                byteLength = json.optionalNonNegativeInt("byteLength"),
            )
        }
    }
}

// 24. files.readTerminalArtifactChunk

/** Paged chunk reply parsed from `files.readTerminalArtifactChunk`. */
data class TerminalArtifactChunk(
    val contentBase64: String,
    val offset: Int,
    val bytesRead: Int,
    val eof: Boolean,
) {
    companion object {
        fun parse(json: JSONObject, fallbackOffset: Int = 0): TerminalArtifactChunk? {
            val contentBase64 = json.opt("contentBase64") as? String ?: return null
            val bytesRead = json.optionalNonNegativeInt("bytesRead") ?: return null
            val eof = json.opt("eof") as? Boolean ?: return null
            val offset = json.optionalNonNegativeInt("offset") ?: fallbackOffset.coerceAtLeast(0)
            return TerminalArtifactChunk(
                contentBase64 = contentBase64,
                offset = offset,
                bytesRead = bytesRead,
                eof = eof,
            )
        }
    }
}

/** Builds params matching `TerminalArtifactFileChunk` for `files.readTerminalArtifactChunk`. */
fun buildTerminalArtifactChunkParams(
    worktree: String,
    grantId: String,
    absolutePath: String,
    offset: Int,
    length: Int = 32_768,
): JSONObject? {
    val base = buildTerminalArtifactParams(worktree, grantId, absolutePath) ?: return null
    if (offset < 0 || length !in 1..MAX_TERMINAL_ARTIFACT_CHUNK_BYTES) return null
    return base
        .put("offset", offset)
        .put("length", length)
}

// 25. files.createDir & 26. files.createFile

/** Builds params matching `FileMutationOpen` for `files.createDir` and `files.createFile`. */
fun buildFileCreateParams(worktree: String, relativePath: String): JSONObject? {
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanPath = cleanSafeRelativePath(relativePath) ?: return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("relativePath", cleanPath)
}

// 27. files.rename

/** Builds params matching `FileRename` for `files.rename`. */
fun buildFileRenameParams(
    worktree: String,
    oldRelativePath: String,
    newRelativePath: String,
): JSONObject? {
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanOld = cleanSafeRelativePath(oldRelativePath) ?: return null
    val cleanNew = cleanSafeRelativePath(newRelativePath) ?: return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("oldRelativePath", cleanOld)
        .put("newRelativePath", cleanNew)
}

// 28. files.copy

/** Builds params matching `FileCopy` for `files.copy`. */
fun buildFileCopyParams(
    worktree: String,
    sourceRelativePath: String,
    destinationRelativePath: String,
): JSONObject? {
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanSource = cleanSafeRelativePath(sourceRelativePath) ?: return null
    val cleanDest = cleanSafeRelativePath(destinationRelativePath) ?: return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("sourceRelativePath", cleanSource)
        .put("destinationRelativePath", cleanDest)
}

// ---------------------------------------------------------------------------
// Cluster C: mcpServers.* non-destructive (2 RPCs)
// ---------------------------------------------------------------------------

// 29. mcpServers.previewPaste

/** One parsed server preview entry returned by `mcpServers.previewPaste`. */
data class McpPastePreviewServer(
    val name: String,
    val transport: String,
    val detail: String,
) {
    companion object {
        fun parse(json: JSONObject): McpPastePreviewServer? {
            val name = json.trimmedText("name") ?: return null
            val transport = json.trimmedText("transport") ?: return null
            return McpPastePreviewServer(
                name = name,
                transport = transport,
                detail = json.trimmedText("detail").orEmpty(),
            )
        }

        fun parseList(json: JSONObject): List<McpPastePreviewServer> =
            json.optJSONArray("servers").objects().mapNotNull(::parse)
    }
}

/** Builds strict params matching `McpServerPreviewPaste` for `mcpServers.previewPaste`. */
fun buildMcpPreviewPasteParams(source: String): JSONObject? {
    val cleanSource = cleanBoundedText(source, MAX_MCP_PASTE_SOURCE_LEN) ?: return null
    return JSONObject().put("source", cleanSource)
}

// 30. mcpServers.copy

/** Builds strict params matching `McpServerImport` for `mcpServers.copy`. */
fun buildMcpCopyParams(key: String): JSONObject? {
    val cleanKey = cleanBoundedText(key, MAX_MCP_IMPORT_KEY_LEN) ?: return null
    return JSONObject().put("key", cleanKey)
}

// ---------------------------------------------------------------------------
// Cluster D: terminal.* safe view/layout (3 RPCs)
// ---------------------------------------------------------------------------

// 31. terminal.focus

/** Focus result parsed from `terminal.focus` (unwraps `"focus"` when present). */
data class TerminalFocusResult(
    val handle: String? = null,
    val tabId: String? = null,
    val worktreeId: String? = null,
    val navigated: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): TerminalFocusResult {
            val target = json.optJSONObject("focus") ?: json
            return TerminalFocusResult(
                handle = target.trimmedText("handle"),
                tabId = target.trimmedText("tabId"),
                worktreeId = target.trimmedText("worktreeId"),
                navigated = target.opt("navigated") == true,
            )
        }
    }
}

/** Builds strict params matching `TerminalFocus` for `terminal.focus`. */
fun buildTerminalFocusParams(
    terminal: String,
    navigation: String = "caller",
): JSONObject? {
    val cleanTerminal = terminal.trim().ifEmpty { return null }
    val cleanNavigation = navigation.trim()
    if (cleanNavigation !in VALID_TERMINAL_NAVIGATION) return null
    return JSONObject()
        .put("terminal", cleanTerminal)
        .put("navigation", cleanNavigation)
}

// 32. terminal.setDisplayMode

/** Reply parsed from `terminal.setDisplayMode`. */
data class TerminalDisplayModeResult(
    val mode: String,
    val seq: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalDisplayModeResult? {
            val mode = json.trimmedText("mode") ?: return null
            return TerminalDisplayModeResult(
                mode = mode,
                seq = json.optionalNonNegativeInt("seq"),
            )
        }
    }
}

/** Builds strict params matching `TerminalSetDisplayMode` for `terminal.setDisplayMode`. */
fun buildTerminalDisplayModeParams(
    terminal: String,
    mode: String,
    clientId: String? = null,
    cols: Int? = null,
    rows: Int? = null,
): JSONObject? {
    val cleanTerminal = terminal.trim().ifEmpty { return null }
    val cleanMode = mode.trim()
    if (cleanMode !in VALID_TERMINAL_DISPLAY_MODES) return null
    if ((cols == null) != (rows == null)) return null
    if (cols != null && (cols <= 0 || rows!! <= 0)) return null
    val cleanClientId = clientId?.trim()?.ifEmpty { null }
    return JSONObject()
        .put("terminal", cleanTerminal)
        .put("mode", cleanMode)
        .apply {
            if (cleanClientId != null) {
                put("client", JSONObject().put("id", cleanClientId).put("type", "mobile"))
            }
            if (cols != null && rows != null) {
                put("viewport", JSONObject().put("cols", cols).put("rows", rows))
            }
        }
}

// 33. terminal.updateViewport

/** Reply parsed from `terminal.updateViewport`. */
data class TerminalViewportUpdateResult(
    val updated: Boolean,
    val applied: Boolean,
    val seq: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalViewportUpdateResult = TerminalViewportUpdateResult(
            updated = json.opt("updated") == true,
            applied = json.opt("applied") == true,
            seq = json.optionalNonNegativeInt("seq"),
        )
    }
}

/** Builds strict params matching `TerminalUpdateViewport` for `terminal.updateViewport`. */
fun buildTerminalViewportParams(
    terminal: String,
    clientId: String,
    cols: Int,
    rows: Int,
    claim: Boolean = false,
): JSONObject? {
    val cleanTerminal = terminal.trim().ifEmpty { return null }
    val cleanClientId = clientId.trim().ifEmpty { return null }
    if (cols !in TERMINAL_VIEWPORT_MIN_COLS..TERMINAL_VIEWPORT_MAX_COLS) return null
    if (rows !in TERMINAL_VIEWPORT_MIN_ROWS..TERMINAL_VIEWPORT_MAX_ROWS) return null
    return JSONObject()
        .put("terminal", cleanTerminal)
        .put("client", JSONObject().put("id", cleanClientId).put("type", "mobile"))
        .put("viewport", JSONObject().put("cols", cols).put("rows", rows))
        .apply {
            if (claim) put("claim", true)
        }
}

// ---------------------------------------------------------------------------
// Cluster E: repo.* safe config + folderWorkspace.create (3 RPCs)
// ---------------------------------------------------------------------------

// 34. repo.saveSparsePreset

/** Saved sparse-checkout preset reply parsed from `repo.saveSparsePreset`. */
data class SavedSparsePresetResult(
    val id: String,
    val repoId: String,
    val name: String,
    val directories: List<String>,
) {
    companion object {
        fun parse(json: JSONObject): SavedSparsePresetResult? {
            val target = json.optJSONObject("preset") ?: json
            val id = target.trimmedText("id") ?: return null
            val repoId = target.trimmedText("repoId") ?: return null
            val name = target.trimmedText("name") ?: return null
            return SavedSparsePresetResult(
                id = id,
                repoId = repoId,
                name = name,
                directories = target.optJSONArray("directories").strings(),
            )
        }
    }
}

/** Builds strict params matching `RepoSparsePresetSave` (`"repo"` selector) for `repo.saveSparsePreset`. */
fun buildSaveSparsePresetParams(
    repoId: String,
    name: String,
    directories: List<String>,
    id: String? = null,
): JSONObject? {
    if (repoId.hasUnsafeControlOrFormat() || name.hasUnsafeControlOrFormat() || (id != null && id.hasUnsafeControlOrFormat())) {
        return null
    }
    val cleanRepoId = repoId.trim().ifEmpty { return null }
    val cleanName = cleanBoundedText(name, MAX_SPARSE_PRESET_NAME_LEN) ?: return null
    val cleanDirs = ArrayList<String>(directories.size)
    for (rawDir in directories) {
        if (rawDir.isBlank()) continue
        val safeDir = cleanSafeRelativePath(rawDir) ?: return null
        cleanDirs.add(safeDir)
    }
    if (cleanDirs.isEmpty()) return null
    val cleanId = id?.trim()?.ifEmpty { null }
    return JSONObject()
        .put("repo", cleanRepoId)
        .put("name", cleanName)
        .put("directories", JSONArray(cleanDirs))
        .apply {
            if (cleanId != null) put("id", cleanId)
        }
}

// 35. repo.update (strict safe subset only)

/** Strictly allowlisted safe fields for `repo.update`. */
data class RepoSafeUpdates(
    val displayName: String? = null,
    val badgeColor: String? = null,
    val worktreeBaseRef: String? = null,
    val issueSourcePreference: String? = null,
    val forkSyncMode: String? = null,
    val externalWorktreeVisibility: String? = null,
    val agentWorktreeVisibility: String? = null,
)

/**
 * Builds strict safe-subset params for `repo.update`.
 *
 * Uses Orca's `"repo"` selector key and never emits `hookSettings`, `editorFormatter`,
 * `symlinkPaths`, `ghAccount`, or `workspaceCleanupPolicy`. Returns `null` if [repoId] is blank,
 * any supplied enum/color is invalid, or no field is set.
 */
fun buildRepoSafeUpdateParams(
    repoId: String,
    updates: RepoSafeUpdates,
): JSONObject? {
    val cleanRepoId = repoId.trim().ifEmpty { return null }
    val updatesJson = JSONObject()
    updates.displayName?.trim()?.ifEmpty { null }?.let { updatesJson.put("displayName", it) }
    if (updates.badgeColor != null) {
        val normalized = normalizeBadgeColor(updates.badgeColor) ?: return null
        updatesJson.put("badgeColor", normalized)
    }
    updates.worktreeBaseRef?.trim()?.ifEmpty { null }?.let { updatesJson.put("worktreeBaseRef", it) }
    if (updates.issueSourcePreference != null) {
        val cleanPref = updates.issueSourcePreference.trim()
        if (cleanPref !in VALID_REPO_ISSUE_SOURCE_PREFS) return null
        updatesJson.put("issueSourcePreference", cleanPref)
    }
    if (updates.forkSyncMode != null) {
        val cleanMode = updates.forkSyncMode.trim()
        if (cleanMode !in VALID_REPO_FORK_SYNC_MODES) return null
        updatesJson.put("forkSyncMode", cleanMode)
    }
    if (updates.externalWorktreeVisibility != null) {
        val cleanVis = updates.externalWorktreeVisibility.trim()
        if (cleanVis !in VALID_REPO_WORKTREE_VISIBILITY) return null
        updatesJson.put("externalWorktreeVisibility", cleanVis)
    }
    if (updates.agentWorktreeVisibility != null) {
        val cleanVis = updates.agentWorktreeVisibility.trim()
        if (cleanVis !in VALID_REPO_WORKTREE_VISIBILITY) return null
        updatesJson.put("agentWorktreeVisibility", cleanVis)
    }
    if (updatesJson.length() == 0) return null
    return JSONObject()
        .put("repo", cleanRepoId)
        .put("updates", updatesJson)
}

// 36. folderWorkspace.create (strict metadata-only: setupDecision="skip", runHooks=false)

/** Created folder workspace summary parsed from `folderWorkspace.create`. */
data class FolderWorkspaceCreateResult(
    val id: String? = null,
    val name: String? = null,
    val folderPath: String? = null,
    val warning: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): FolderWorkspaceCreateResult {
            val target = json.optJSONObject("folderWorkspace") ?: json
            return FolderWorkspaceCreateResult(
                id = target.trimmedText("id"),
                name = target.trimmedText("name"),
                folderPath = target.trimmedText("folderPath"),
                warning = json.trimmedText("warning"),
            )
        }
    }
}

/**
 * Builds strict metadata-only params for `folderWorkspace.create`.
 *
 * Always emits `setupDecision = "skip"` and `runHooks = false`, and never emits startup command,
 * environment, agent, prompt, or approved setup hash fields.
 */
fun buildFolderWorkspaceCreateParams(
    projectGroupId: String,
    name: String? = null,
    folderPath: String? = null,
    connectionId: String? = null,
): JSONObject? {
    if (
        projectGroupId.hasUnsafeControlOrFormat() ||
        (name != null && name.hasUnsafeControlOrFormat()) ||
        (folderPath != null && folderPath.hasUnsafeControlOrFormat()) ||
        (connectionId != null && connectionId.hasUnsafeControlOrFormat())
    ) {
        return null
    }
    val cleanGroupId = projectGroupId.trim().ifEmpty { return null }
    val cleanName = name?.trim()?.ifEmpty { null }
    val cleanFolderPath = folderPath?.trim()?.ifEmpty { null }
    val cleanConnectionId = connectionId?.trim()?.ifEmpty { null }
    return JSONObject()
        .put("projectGroupId", cleanGroupId)
        .put("setupDecision", "skip")
        .put("runHooks", false)
        .apply {
            if (cleanName != null) put("name", cleanName)
            if (cleanFolderPath != null) put("folderPath", cleanFolderPath)
            if (cleanConnectionId != null) put("connectionId", cleanConnectionId)
        }
}

// ---------------------------------------------------------------------------
// File-private helpers (never duplicate internal helpers from ChatState.kt)
// ---------------------------------------------------------------------------

private fun cleanBoundedText(value: String, maxLen: Int): String? {
    val clean = value.trim()
    return clean.takeIf { it.isNotEmpty() && it.length <= maxLen }
}

private inline fun cleanOptionalBoundedText(
    value: String?,
    maxLen: Int,
    onTooLong: () -> Nothing,
): String? {
    val clean = value?.trim()?.ifEmpty { null } ?: return null
    if (clean.length > maxLen) onTooLong()
    return clean
}

private fun normalizeBadgeColor(raw: String): String? {
    val match = REPO_BADGE_COLOR_PATTERN.matchEntire(raw.trim()) ?: return null
    val hex = match.groupValues[1].lowercase(Locale.ROOT)
    val expanded = if (hex.length == 3) {
        "${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}"
    } else {
        hex
    }
    return "#$expanded"
}

private fun parseErrorText(raw: Any?): String? = when (raw) {
    is String -> raw.trim().ifEmpty { null }
    is JSONObject -> raw.trimmedText("message")
        ?: raw.trimmedText("reason")
        ?: raw.trimmedText("code")
        ?: raw.trimmedText("type")
    else -> null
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

/**
 * Parses a non-negative epoch millisecond value.
 *
 * Intentionally truncates finite fractional values because Orca emits Node.js `stats.mtimeMs` /
 * `stats.ctimeMs` for `files.statTerminalArtifact` and `Date.now() + Number(retryAfter) * 1000`
 * for `bots.composio.status` (`retryAt`), both of which can be fractional IEEE-754 numbers.
 * Rejects negative values, NaN/Infinity, and values `>= 2^63` (`9223372036854775808.0`).
 */
private fun JSONObject.optionalNonNegativeEpochMs(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return when (raw) {
        is Long -> raw.takeIf { it >= 0L }
        is Int -> raw.takeIf { it >= 0 }?.toLong()
        is Short -> raw.takeIf { it >= 0 }?.toLong()
        is Byte -> raw.takeIf { it >= 0 }?.toLong()
        is BigInteger -> raw.takeIf { it >= BigInteger.ZERO && it <= MAX_LONG_BIG }?.toLong()
        is BigDecimal -> {
            if (raw.signum() < 0 || raw >= MAX_LONG_EXCLUSIVE_DECIMAL) return null
            if (raw < BigDecimal.ONE) 0L else if (raw.scale() <= 100) raw.toLong() else null
        }
        else -> {
            val d = raw.toDouble()
            if (d.isFinite() && d >= 0.0 && d < 9223372036854775808.0) d.toLong() else null
        }
    }
}

private fun exactIntOrNull(raw: Number): Int? = when (raw) {
    is Int -> raw
    is Short -> raw.toInt()
    is Byte -> raw.toInt()
    is Long -> raw.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
    is BigInteger -> raw.takeIf { it in MIN_INT_BIG..MAX_INT_BIG }?.toInt()
    is BigDecimal -> runCatching { raw.intValueExact() }.getOrNull()
    else -> {
        val d = raw.toDouble()
        if (d.isFinite() && d % 1.0 == 0.0 && d >= Int.MIN_VALUE.toDouble() && d <= Int.MAX_VALUE.toDouble()) {
            d.toInt()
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
    is BigInteger -> raw.takeIf { it >= BigInteger.ZERO && it <= MAX_LONG_BIG }?.toLong()
    is BigDecimal -> runCatching { raw.longValueExact() }.getOrNull()?.takeIf { it >= 0L }
    else -> {
        val d = raw.toDouble()
        if (d.isFinite() && d % 1.0 == 0.0 && d >= 0.0 && d < 9223372036854775808.0) {
            d.toLong()
        } else {
            null
        }
    }
}

private val MIN_INT_BIG: BigInteger = BigInteger.valueOf(Int.MIN_VALUE.toLong())
private val MAX_INT_BIG: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())
private val MAX_LONG_BIG: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
private val MAX_LONG_EXCLUSIVE_DECIMAL: BigDecimal = BigDecimal("9223372036854775808")
