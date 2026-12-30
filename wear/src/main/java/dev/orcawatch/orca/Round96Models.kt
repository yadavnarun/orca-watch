package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// 1. linkPreview.image
// ---------------------------------------------------------------------------

private const val MAX_MARKDOWN_IMAGE_URL_LENGTH = 2048
private const val HTTPS_SCHEME = "https://"
private val HTTPS_IMAGE_SCHEMES = setOf("https")

private class MarkdownImageScanState {
    var nextCloseParen = -2
    var nextCloseAngle = -2
    var lastTrimmedCloseAngle = -1
    var lastTrimmedDestEnd = -1
    var nextWsOrCloseParen = -2
    var nextDoubleQuote = -2
    var nextSingleQuote = -2
}

/** Markdown image link (`![alt](url)`) extracted safely from untrusted markdown. */
data class MarkdownImageLink(
    val alt: String,
    val url: String,
)

/**
 * Extracts unique `https://` markdown image links (`![alt](url)`) in document order, up to [limit].
 *
 * Strictly rejects non-HTTPS schemes (`http:`, `javascript:`, `data:`, `ftp:`, etc.), relative paths,
 * protocol-relative URLs, embedded credentials, blank/whitespace-bearing/control-char/format-char URLs,
 * malformed URIs, and URLs exceeding [MAX_MARKDOWN_IMAGE_URL_LENGTH] characters.
 */
fun extractMarkdownHttpsImages(markdown: String, limit: Int = 8): List<MarkdownImageLink> {
    if (limit <= 0 || markdown.isBlank()) return emptyList()
    val results = ArrayList<MarkdownImageLink>(minOf(limit, 8))
    val seenUrls = LinkedHashSet<String>()
    val scanState = MarkdownImageScanState()
    var index = 0
    val len = markdown.length
    while (index < len && results.size < limit) {
        val start = markdown.indexOf("![", index)
        if (start < 0) break
        val altStart = start + 2
        val altEnd = findClosingBracket(markdown, altStart)
        if (altEnd < 0) break
        if (altEnd + 1 >= len || markdown[altEnd + 1] != '(') {
            index = altEnd + 1
            continue
        }
        val destStart = altEnd + 2
        if (nextCloseParenFrom(markdown, destStart, scanState) < 0) break
        val parsed = parseMarkdownImageDestination(markdown, destStart, scanState)
        if (parsed == null) {
            index = destStart
            continue
        }
        val (url, nextIndex) = parsed
        if (isAllowedHttpsImageUrl(url) && seenUrls.add(url)) {
            results.add(MarkdownImageLink(alt = markdown.substring(altStart, altEnd).trim(), url = url))
        }
        index = nextIndex
    }
    return results
}

private fun findClosingBracket(text: String, startIndex: Int): Int {
    var i = startIndex
    while (i < text.length) {
        val ch = text[i]
        if (ch == '\\' && i + 1 < text.length) {
            i += 2
            continue
        }
        if (ch == ']') return i
        i++
    }
    return -1
}

private fun nextCloseParenFrom(text: String, fromIndex: Int, state: MarkdownImageScanState): Int {
    if (state.nextCloseParen != -1 && state.nextCloseParen < fromIndex) {
        state.nextCloseParen = text.indexOf(')', fromIndex)
    }
    return state.nextCloseParen
}

private fun nextCloseAngleFrom(text: String, fromIndex: Int, state: MarkdownImageScanState): Int {
    if (state.nextCloseAngle != -1 && state.nextCloseAngle < fromIndex) {
        state.nextCloseAngle = text.indexOf('>', fromIndex)
    }
    return state.nextCloseAngle
}

private fun trimmedAngleEnd(text: String, closeAngle: Int, state: MarkdownImageScanState): Int {
    if (state.lastTrimmedCloseAngle != closeAngle) {
        var end = closeAngle
        while (end > 0 && text[end - 1] == ' ') end--
        state.lastTrimmedCloseAngle = closeAngle
        state.lastTrimmedDestEnd = end
    }
    return state.lastTrimmedDestEnd
}

private fun nextWsOrCloseParenFrom(text: String, fromIndex: Int, state: MarkdownImageScanState): Int {
    if (state.nextWsOrCloseParen != -1 && state.nextWsOrCloseParen < fromIndex) {
        var k = fromIndex
        while (k < text.length && !text[k].isWhitespace() && text[k] != ')') k++
        state.nextWsOrCloseParen = if (k < text.length) k else -1
    }
    return state.nextWsOrCloseParen
}

private fun nextUnescapedQuoteFrom(
    text: String,
    fromIndex: Int,
    quote: Char,
    state: MarkdownImageScanState,
): Int {
    var cached = if (quote == '"') state.nextDoubleQuote else state.nextSingleQuote
    if (cached != -1 && cached < fromIndex) {
        var k = fromIndex
        cached = -1
        while (k < text.length) {
            val ch = text[k]
            if (ch == '\\' && k + 1 < text.length) {
                k += 2
                continue
            }
            if (ch == quote) {
                cached = k
                break
            }
            k++
        }
        if (quote == '"') state.nextDoubleQuote = cached else state.nextSingleQuote = cached
    }
    return cached
}

private fun parseMarkdownImageDestination(
    text: String,
    startIndex: Int,
    state: MarkdownImageScanState,
): Pair<String, Int>? {
    val len = text.length
    var i = startIndex
    while (i < len && text[i].isWhitespace()) i++
    if (i >= len) return null

    val urlStart: Int
    val urlEnd: Int
    if (text[i] == '<') {
        val closeAngle = nextCloseAngleFrom(text, i + 1, state)
        if (closeAngle < 0) return null
        var trimmedStart = i + 1
        val trimmedEnd = trimmedAngleEnd(text, closeAngle, state)
        while (trimmedStart < trimmedEnd && text[trimmedStart] == ' ') trimmedStart++
        urlStart = trimmedStart
        urlEnd = trimmedEnd
        i = closeAngle + 1
    } else {
        urlStart = i
        if (!text.regionMatches(urlStart, HTTPS_SCHEME, 0, HTTPS_SCHEME.length, ignoreCase = true)) {
            return null
        }
        val boundary = nextWsOrCloseParenFrom(text, urlStart, state)
        if (boundary < 0 || boundary - urlStart > MAX_MARKDOWN_IMAGE_URL_LENGTH) return null
        var parenDepth = 0
        while (i < len) {
            val ch = text[i]
            when {
                ch.isWhitespace() -> break
                ch == '(' -> {
                    parenDepth++
                    i++
                }
                ch == ')' -> {
                    if (parenDepth == 0) break
                    parenDepth--
                    i++
                }
                else -> i++
            }
            if (i - urlStart > MAX_MARKDOWN_IMAGE_URL_LENGTH) return null
        }
        if (parenDepth != 0) return null
        urlEnd = i
    }

    val urlLen = urlEnd - urlStart
    if (urlLen <= HTTPS_SCHEME.length || urlLen > MAX_MARKDOWN_IMAGE_URL_LENGTH) return null
    if (!text.regionMatches(urlStart, HTTPS_SCHEME, 0, HTTPS_SCHEME.length, ignoreCase = true)) {
        return null
    }

    while (i < len && text[i].isWhitespace()) i++
    if (i < len && (text[i] == '"' || text[i] == '\'')) {
        val quote = text[i]
        val closeQuote = nextUnescapedQuoteFrom(text, i + 1, quote, state)
        if (closeQuote < 0) return null
        i = closeQuote + 1
        while (i < len && text[i].isWhitespace()) i++
    }

    if (i >= len || text[i] != ')') return null
    return text.substring(urlStart, urlEnd) to (i + 1)
}

private fun isAllowedHttpsImageUrl(url: String): Boolean =
    normalizeSafeUrl(url, HTTPS_IMAGE_SCHEMES, maxLen = MAX_MARKDOWN_IMAGE_URL_LENGTH) != null

/** Image data URI reply parsed from `linkPreview.image`. */
data class LinkPreviewImageResult(
    val dataUri: String?,
    val isSafeRaster: Boolean = dataUri != null && isRasterDataUrl(dataUri),
) {
    companion object {
        fun parse(json: JSONObject): LinkPreviewImageResult {
            val dataUri = json.trimmedText("dataUri")
            return LinkPreviewImageResult(dataUri = dataUri)
        }
    }
}

// ---------------------------------------------------------------------------
// 2. linear.mcpListIssues & linear.createProject
// ---------------------------------------------------------------------------

private const val LINEAR_MCP_LIMIT_MIN = 1
private const val LINEAR_MCP_LIMIT_MAX = 250
private val VALID_LINEAR_MCP_ORDER_BY = setOf("createdAt", "updatedAt")

/** Issue list reply parsed from `linear.mcpListIssues`, reusing [LinearIssue]. */
data class LinearMcpListResult(
    val issues: List<LinearIssue>,
    val truncated: Boolean = false,
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
    val partial: Boolean = false,
    val workspaceErrors: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): LinearMcpListResult {
            val rawIssues = json.optJSONArray("issues") ?: json.optJSONArray("items")
            val issues = rawIssues.objects().mapNotNull { obj ->
                val parsed = LinearIssue.parse(obj) ?: return@mapNotNull null
                val nestedWorkspaceId = obj.optJSONObject("workspace")?.trimmedText("id")
                if (parsed.workspaceId == null && nestedWorkspaceId != null) {
                    parsed.copy(workspaceId = nestedWorkspaceId)
                } else {
                    parsed
                }
            }
            val meta = json.optJSONObject("meta")
            val hasMore = meta?.opt("hasMore") == true || json.opt("hasMore") == true
            val truncated = json.optionalStrictBoolean("truncated") ?: hasMore
            val nextCursor = meta?.trimmedText("nextCursor") ?: json.trimmedText("nextCursor")
            val partial = meta?.opt("partial") == true || json.opt("partial") == true
            val rawErrors = meta?.optJSONArray("workspaceErrors") ?: json.optJSONArray("workspaceErrors")
            return LinearMcpListResult(
                issues = issues,
                truncated = truncated,
                hasMore = hasMore,
                nextCursor = nextCursor,
                partial = partial,
                workspaceErrors = parseWorkspaceErrors(rawErrors),
            )
        }
    }
}

/**
 * Builds STRICT params matching `McpListIssues` (`.strict()`) for `linear.mcpListIssues`.
 *
 * Clamps [limit] to `1..250`, emits [priority] only when in `0..4`, emits [orderBy] only for
 * `"createdAt"` or `"updatedAt"`, trims strings, omits blanks, and never emits unknown keys.
 */
fun linearMcpListIssuesParams(
    query: String? = null,
    priority: Int? = null,
    orderBy: String? = null,
    cursor: String? = null,
    workspaceId: String? = null,
    limit: Int = 25,
): JSONObject {
    val params = JSONObject().put("limit", limit.coerceIn(LINEAR_MCP_LIMIT_MIN, LINEAR_MCP_LIMIT_MAX))
    query?.trim()?.ifEmpty { null }?.let { params.put("query", it) }
    priority?.takeIf { it in 0..4 }?.let { params.put("priority", it) }
    orderBy?.trim()?.takeIf { it in VALID_LINEAR_MCP_ORDER_BY }?.let { params.put("orderBy", it) }
    cursor?.trim()?.ifEmpty { null }?.let { params.put("cursor", it) }
    workspaceId?.trim()?.ifEmpty { null }?.let { params.put("workspaceId", it) }
    return params
}

/** Project creation reply parsed from `linear.createProject`, reusing [LinearProjectSummary]. */
data class LinearCreateProjectResult(
    val ok: Boolean,
    val project: LinearProjectSummary? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): LinearCreateProjectResult = LinearCreateProjectResult(
            ok = json.opt("ok") == true,
            project = json.optJSONObject("project")?.let(LinearProjectSummary::parse),
            error = parseMessageError(json.opt("error")),
        )
    }
}

// ---------------------------------------------------------------------------
// 3. settings.get
// ---------------------------------------------------------------------------

/** Host push notification switches parsed from `settings.get` (`hostNotifications`). */
data class HostNotificationSettings(
    val enabled: Boolean = true,
    val agentTaskComplete: Boolean = true,
    val agentNeedsInput: Boolean = true,
    val terminalBell: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): HostNotificationSettings = HostNotificationSettings(
            enabled = json.optionalStrictBoolean("enabled") ?: true,
            agentTaskComplete = json.optionalStrictBoolean("agentTaskComplete") ?: true,
            agentNeedsInput = json.optionalStrictBoolean("agentNeedsInput") ?: true,
            terminalBell = json.optionalStrictBoolean("terminalBell") ?: false,
        )
    }
}

/** Compact global host settings summary parsed from `settings.get`. */
data class GlobalSettingsSummary(
    val defaultAgent: String? = null,
    val botsEnabled: Boolean? = null,
    val botsBlockedByTeam: Boolean = false,
    val theme: String? = null,
    val notificationsEnabled: Boolean? = null,
    val autoUpdate: Boolean? = null,
    val compactWorktreeCards: Boolean = false,
    val nativeChatResumeWorkOnRestart: Boolean = true,
    val botFollowUps: String? = null,
    val prAutoRefresh: String? = null,
    val hostNotifications: HostNotificationSettings? = null,
) {
    companion object {
        fun parse(json: JSONObject): GlobalSettingsSummary {
            val body = json.optJSONObject("settings") ?: json
            val hostNotificationsObj = body.optJSONObject("hostNotifications")
            val hostNotifications = hostNotificationsObj?.let(HostNotificationSettings::parse)
            val notificationsEnabled = hostNotificationsObj?.optionalStrictBoolean("enabled")
                ?: body.optJSONObject("notifications")?.optionalStrictBoolean("enabled")
                ?: body.optionalStrictBoolean("notificationsEnabled")
            return GlobalSettingsSummary(
                defaultAgent = body.trimmedText("defaultTuiAgent") ?: body.trimmedText("defaultAgent"),
                botsEnabled = body.optionalStrictBoolean("botsEnabled"),
                botsBlockedByTeam = json.opt("botsBlockedByTeam") == true || body.opt("botsBlockedByTeam") == true,
                theme = body.trimmedText("theme") ?: body.trimmedText("terminalThemeDark"),
                notificationsEnabled = notificationsEnabled,
                autoUpdate = body.optionalStrictBoolean("autoUpdate") ?: json.optionalStrictBoolean("autoUpdate"),
                compactWorktreeCards = body.optionalStrictBoolean("compactWorktreeCards") ?: false,
                nativeChatResumeWorkOnRestart = body.optionalStrictBoolean("nativeChatResumeWorkOnRestart") ?: true,
                botFollowUps = body.trimmedText("botFollowUps"),
                prAutoRefresh = body.trimmedText("prAutoRefresh"),
                hostNotifications = hostNotifications,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 4. ui.setJiraQuickFilters & ui.mutateJiraSavedFilters
// ---------------------------------------------------------------------------

private const val MAX_JIRA_STATUS_FILTERS = 50
private const val MAX_JIRA_STATUS_NAME_LENGTH = 128

/**
 * Builds STRICT params matching `JiraQuickFilterStateParam` for `ui.setJiraQuickFilters`.
 *
 * Trims entries, drops blanks and names longer than [MAX_JIRA_STATUS_NAME_LENGTH], deduplicates
 * in order, caps at [MAX_JIRA_STATUS_FILTERS], and emits only the `"statuses"` key.
 */
fun jiraQuickFiltersParams(statuses: List<String>): JSONObject {
    val deduped = LinkedHashSet<String>()
    for (raw in statuses) {
        val status = raw.trim()
        if (status.isEmpty() || status.length > MAX_JIRA_STATUS_NAME_LENGTH) continue
        deduped.add(status)
        if (deduped.size >= MAX_JIRA_STATUS_FILTERS) break
    }
    val array = JSONArray()
    for (status in deduped) {
        array.put(status)
    }
    return JSONObject().put("statuses", array)
}

/**
 * Builds STRICT `"select"` params matching `JiraSavedFilterMutationParam` for `ui.mutateJiraSavedFilters`.
 *
 * Never emits `"delete"` or `"save"`; blank/null [id] emits `JSONObject.NULL` to clear selection.
 */
fun jiraSelectSavedFilterParams(id: String?): JSONObject {
    val cleanId = id?.trim()?.ifEmpty { null }
    return JSONObject()
        .put("kind", "select")
        .put("id", cleanId ?: JSONObject.NULL)
}

// ---------------------------------------------------------------------------
// 5. webhooks.sample
// ---------------------------------------------------------------------------

/** Sample trigger reply parsed from `webhooks.sample`. */
data class WebhookSampleResult(
    val callId: String,
) {
    companion object {
        fun parse(json: JSONObject): WebhookSampleResult? {
            val callId = json.trimmedText("callId") ?: return null
            return WebhookSampleResult(callId = callId)
        }
    }
}

// ---------------------------------------------------------------------------
// 6. github.prFileContents & github.project.*
// ---------------------------------------------------------------------------

private const val MAX_LCS_CELL_COUNT = 40_000

/** Raw before/after file content reply parsed from `github.prFileContents`. */
data class PrFileContentsResult(
    val original: String,
    val modified: String,
    val originalIsBinary: Boolean = false,
    val modifiedIsBinary: Boolean = false,
    val originalTooLarge: Boolean = false,
    val modifiedTooLarge: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): PrFileContentsResult? {
            val original = json.opt("original") as? String ?: return null
            val modified = json.opt("modified") as? String ?: return null
            return PrFileContentsResult(
                original = original,
                modified = modified,
                originalIsBinary = json.opt("originalIsBinary") == true,
                modifiedIsBinary = json.opt("modifiedIsBinary") == true,
                originalTooLarge = json.opt("originalTooLarge") == true,
                modifiedTooLarge = json.opt("modifiedTooLarge") == true,
            )
        }
    }
}

/**
 * Produces watch-safe compact diff lines (`-`/`+`/` ` context and `…` summary lines) capped at [maxLines].
 *
 * Uses bounded LCS on small changed hunks and degrades to delete-then-add when the changed region is large.
 */
fun buildCompactFileDiffLines(original: String, modified: String, maxLines: Int = 80): List<String> {
    if (maxLines <= 0 || original == modified) return emptyList()
    val origLines = splitDiffLines(original)
    val modLines = splitDiffLines(modified)

    var prefixLen = 0
    val minLen = minOf(origLines.size, modLines.size)
    while (prefixLen < minLen && origLines[prefixLen] == modLines[prefixLen]) {
        prefixLen++
    }
    var suffixLen = 0
    while (
        suffixLen < minLen - prefixLen &&
        origLines[origLines.size - 1 - suffixLen] == modLines[modLines.size - 1 - suffixLen]
    ) {
        suffixLen++
    }

    val origMid = origLines.subList(prefixLen, origLines.size - suffixLen)
    val modMid = modLines.subList(prefixLen, modLines.size - suffixLen)
    if (origMid.isEmpty() && modMid.isEmpty()) return emptyList()

    val lines = ArrayList<String>()
    if (prefixLen > 1) {
        lines.add("… ${prefixLen - 1} unchanged")
    }
    if (prefixLen > 0) {
        lines.add(" ${origLines[prefixLen - 1]}")
    }

    if (origMid.size.toLong() * modMid.size.toLong() <= MAX_LCS_CELL_COUNT.toLong()) {
        appendLcsDiffLines(origMid, modMid, lines)
    } else {
        for (line in origMid) lines.add("-$line")
        for (line in modMid) lines.add("+$line")
    }

    if (suffixLen > 0) {
        lines.add(" ${origLines[origLines.size - suffixLen]}")
    }
    if (suffixLen > 1) {
        lines.add("… ${suffixLen - 1} unchanged")
    }

    if (lines.size <= maxLines) return lines
    if (maxLines == 1) return listOf(lines[0])
    val kept = lines.subList(0, maxLines - 1).toMutableList()
    val remaining = lines.size - kept.size
    kept.add("… (+$remaining lines)")
    return kept
}

private fun splitDiffLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val trimmed = if (normalized.endsWith('\n')) normalized.dropLast(1) else normalized
    return trimmed.split('\n')
}

private fun appendLcsDiffLines(orig: List<String>, mod: List<String>, out: MutableList<String>) {
    val n = orig.size
    val m = mod.size
    val dp = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            dp[i][j] = if (orig[i] == mod[j]) {
                dp[i + 1][j + 1] + 1
            } else {
                maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
    }
    val raw = ArrayList<Pair<Char, String>>(n + m)
    var i = 0
    var j = 0
    while (i < n && j < m) {
        when {
            orig[i] == mod[j] -> {
                raw.add(' ' to orig[i])
                i++
                j++
            }
            dp[i + 1][j] >= dp[i][j + 1] -> {
                raw.add('-' to orig[i])
                i++
            }
            else -> {
                raw.add('+' to mod[j])
                j++
            }
        }
    }
    while (i < n) {
        raw.add('-' to orig[i])
        i++
    }
    while (j < m) {
        raw.add('+' to mod[j])
        j++
    }

    var idx = 0
    while (idx < raw.size) {
        if (raw[idx].first != ' ') {
            out.add("${raw[idx].first}${raw[idx].second}")
            idx++
            continue
        }
        val runStart = idx
        while (idx < raw.size && raw[idx].first == ' ') idx++
        val runLen = idx - runStart
        if (runLen <= 2) {
            for (k in runStart until idx) out.add(" ${raw[k].second}")
        } else {
            out.add(" ${raw[runStart].second}")
            out.add("… ${runLen - 2} unchanged")
            out.add(" ${raw[idx - 1].second}")
        }
    }
}

/** Accessible GitHub Project summary parsed from `github.project.listAccessible`. */
data class GitHubProjectSummary(
    val id: String,
    val owner: String,
    val ownerType: String,
    val host: String? = null,
    val number: Int,
    val title: String,
    val shortDescription: String? = null,
    val closed: Boolean = false,
    val itemCount: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectSummary? {
            val id = json.trimmedText("id") ?: return null
            val owner = json.trimmedText("owner") ?: return null
            val ownerType = json.trimmedText("ownerType") ?: return null
            val number = json.optionalInt("number")?.takeIf { it > 0 } ?: return null
            val title = json.trimmedText("title") ?: return null
            return GitHubProjectSummary(
                id = id,
                owner = owner,
                ownerType = ownerType,
                host = json.trimmedText("host"),
                number = number,
                title = title,
                shortDescription = json.trimmedText("shortDescription"),
                closed = json.opt("closed") == true,
                itemCount = json.optionalNonNegativeInt("itemCount"),
            )
        }
    }
}

/** Accessible GitHub Projects reply parsed from `github.project.listAccessible`. */
data class GitHubProjectsResult(
    val ok: Boolean,
    val projects: List<GitHubProjectSummary> = emptyList(),
    val partialFailures: List<String> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectsResult = GitHubProjectsResult(
            ok = json.opt("ok") == true,
            projects = json.optJSONArray("projects").objects().mapNotNull(GitHubProjectSummary::parse),
            partialFailures = parseGitHubProjectPartialFailures(json.optJSONArray("partialFailures")),
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Project view summary parsed from `github.project.listViews`. */
data class GitHubProjectViewSummary(
    val id: String,
    val number: Int? = null,
    val name: String,
    val layout: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectViewSummary? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            return GitHubProjectViewSummary(
                id = id,
                number = json.optionalNonNegativeInt("number"),
                name = name,
                layout = json.trimmedText("layout"),
            )
        }
    }
}

/** Project views reply parsed from `github.project.listViews`. */
data class GitHubProjectViewsResult(
    val ok: Boolean,
    val views: List<GitHubProjectViewSummary> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectViewsResult = GitHubProjectViewsResult(
            ok = json.opt("ok") == true,
            views = json.optJSONArray("views").objects().mapNotNull(GitHubProjectViewSummary::parse),
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Option or iteration choice for an editable GitHub Project field. */
data class GitHubProjectFieldOption(
    val id: String,
    val name: String,
)

/** Editable single-select or iteration field parsed from `github.project.viewTable`. */
data class GitHubProjectEditableField(
    val id: String,
    val name: String,
    val kind: String,
    val options: List<GitHubProjectFieldOption> = emptyList(),
)

/** Compact project item row parsed from `github.project.viewTable`. */
data class GitHubProjectItemRow(
    val id: String,
    val title: String,
    val number: Int? = null,
    val type: String? = null,
    val state: String? = null,
    val draft: Boolean = false,
    val statusLabel: String? = null,
    val owner: String? = null,
    val repo: String? = null,
    val host: String? = null,
    val labels: List<String> = emptyList(),
    val fieldValues: Map<String, String> = emptyMap(),
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectItemRow? = parseRow(json, defaultHost = null)

        internal fun parseRow(
            json: JSONObject,
            defaultHost: String?,
            statusFieldId: String? = null,
        ): GitHubProjectItemRow? {
            val id = json.trimmedText("id") ?: return null
            val content = json.optJSONObject("content")
            val title = json.trimmedText("title") ?: content?.trimmedText("title") ?: return null
            val number = json.optionalInt("number")?.takeIf { it > 0 }
                ?: content?.optionalInt("number")?.takeIf { it > 0 }
            val state = json.trimmedText("state") ?: content?.trimmedText("state")
            val draft = json.opt("draft") == true ||
                json.opt("isDraft") == true ||
                content?.opt("isDraft") == true ||
                content?.opt("draft") == true ||
                state.equals("draft", ignoreCase = true)
            val repoParts = content?.trimmedText("repository")
                ?.split('/')
                ?.map(String::trim)
                ?.filter(String::isNotEmpty)
                ?.takeIf { it.size == 2 }
            val rawFieldValues = json.optJSONObject("fieldValuesByFieldId")
            val statusLabel = json.trimmedText("statusLabel")
                ?: content?.trimmedText("statusLabel")
                ?: extractStatusFieldLabel(rawFieldValues, statusFieldId)
            return GitHubProjectItemRow(
                id = id,
                title = title,
                number = number,
                type = json.trimmedText("itemType") ?: json.trimmedText("type") ?: content?.trimmedText("type"),
                state = state,
                draft = draft,
                statusLabel = statusLabel,
                owner = json.trimmedText("owner") ?: content?.trimmedText("owner") ?: repoParts?.get(0),
                repo = json.trimmedText("repo") ?: content?.trimmedText("repo") ?: repoParts?.get(1),
                host = json.trimmedText("host") ?: content?.trimmedText("host") ?: defaultHost,
                labels = parseGitHubProjectLabels(content?.optJSONArray("labels") ?: json.optJSONArray("labels")),
                fieldValues = parseGitHubProjectFieldValues(rawFieldValues),
            )
        }
    }
}

/** Project view table reply parsed from `github.project.viewTable`. */
data class GitHubProjectTableResult(
    val ok: Boolean,
    val items: List<GitHubProjectItemRow> = emptyList(),
    val totalCount: Int? = null,
    val error: String? = null,
    val projectId: String? = null,
    val editableFields: List<GitHubProjectEditableField> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectTableResult {
            val data = json.optJSONObject("data")
            val project = data?.optJSONObject("project")
            val defaultHost = project?.trimmedText("host")
            val projectId = project?.trimmedText("id")
            val selectedViewFields = data?.optJSONObject("selectedView")?.optJSONArray("fields")
            val statusFieldId = selectedViewFields.objects().firstNotNullOfOrNull { field ->
                if (field.trimmedText("name").equals("status", ignoreCase = true)) {
                    field.trimmedText("id")
                } else {
                    null
                }
            }
            val rawItems = data?.optJSONArray("rows") ?: json.optJSONArray("rows") ?: json.optJSONArray("items")
            return GitHubProjectTableResult(
                ok = json.opt("ok") == true,
                items = rawItems.objects().mapNotNull {
                    GitHubProjectItemRow.parseRow(it, defaultHost, statusFieldId)
                },
                totalCount = data?.optionalNonNegativeInt("totalCount") ?: json.optionalNonNegativeInt("totalCount"),
                error = parseMessageError(json.opt("error")),
                projectId = projectId,
                editableFields = parseGitHubProjectEditableFields(selectedViewFields),
            )
        }
    }
}

/** Comment entry parsed from `github.project.workItemDetailsBySlug` `"comments"` array. */
data class GitHubProjectComment(
    val id: Long,
    val author: String,
    val body: String,
    val createdAt: String? = null,
    val isBot: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectComment? {
            val id = json.optionalNonNegativeLong("id")?.takeIf { it > 0L } ?: return null
            val body = json.trimmedText("body") ?: return null
            val authorObj = json.optJSONObject("author")
            val author = json.trimmedText("author")
                ?: authorObj?.trimmedText("login")
                ?: ""
            val isBot = json.opt("isBot") == true || authorObj?.trimmedText("__typename") == "Bot"
            return GitHubProjectComment(
                id = id,
                author = author,
                body = body,
                createdAt = json.trimmedText("createdAt"),
                isBot = isBot,
            )
        }
    }
}

/** Work item details parsed from `github.project.workItemDetailsBySlug`. */
data class GitHubProjectWorkItemDetail(
    val number: Int,
    val type: String,
    val title: String,
    val state: String? = null,
    val body: String? = null,
    val author: String? = null,
    val draft: Boolean = false,
    val labels: List<String> = emptyList(),
    val assignees: List<String> = emptyList(),
    val commentCount: Int? = null,
    val url: String? = null,
    val comments: List<GitHubProjectComment> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectWorkItemDetail? {
            val itemObj = json.optJSONObject("item") ?: json
            val number = itemObj.optionalInt("number")?.takeIf { it > 0 } ?: return null
            val type = itemObj.trimmedText("type") ?: return null
            val title = itemObj.trimmedText("title") ?: return null
            val state = itemObj.trimmedText("state")
            val author = itemObj.trimmedText("author")
                ?: itemObj.optJSONObject("author")?.trimmedText("login")
            val draft = itemObj.opt("draft") == true ||
                itemObj.opt("isDraft") == true ||
                state.equals("draft", ignoreCase = true)
            val rawComments = json.optJSONArray("comments")
            val comments = rawComments.objects().mapNotNull(GitHubProjectComment::parse)
            val commentCount = json.optionalNonNegativeInt("commentCount")
                ?: itemObj.optionalNonNegativeInt("commentCount")
                ?: rawComments?.length()
                ?: comments.size
            return GitHubProjectWorkItemDetail(
                number = number,
                type = type,
                title = title,
                state = state,
                body = json.trimmedText("body") ?: itemObj.trimmedText("body"),
                author = author,
                draft = draft,
                labels = parseGitHubProjectLabels(itemObj.optJSONArray("labels") ?: json.optJSONArray("labels")),
                assignees = parseGitHubProjectUsers(json.optJSONArray("assignees") ?: itemObj.optJSONArray("assignees")),
                commentCount = commentCount,
                url = (itemObj.opt("url") as? String)?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) }
                    ?: (json.opt("url") as? String)?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) },
                comments = comments,
            )
        }
    }
}

/** Work item details reply parsed from `github.project.workItemDetailsBySlug`. */
data class GitHubProjectWorkItemDetailResult(
    val ok: Boolean,
    val details: GitHubProjectWorkItemDetail? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubProjectWorkItemDetailResult = GitHubProjectWorkItemDetailResult(
            ok = json.opt("ok") == true,
            details = json.optJSONObject("details")?.let(GitHubProjectWorkItemDetail::parse),
            error = parseMessageError(json.opt("error")),
        )
    }
}

// ---------------------------------------------------------------------------
// 7. repo.{baseRefDefault,sparsePresets}
// ---------------------------------------------------------------------------

/** Default base ref info parsed from `repo.baseRefDefault`. */
data class RepoBaseRefDefault(
    val defaultBaseRef: String? = null,
    val remoteCount: Int = 0,
    val refusedWslDistro: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): RepoBaseRefDefault = RepoBaseRefDefault(
            defaultBaseRef = json.trimmedText("defaultBaseRef"),
            remoteCount = json.optionalNonNegativeInt("remoteCount") ?: 0,
            refusedWslDistro = json.trimmedText("refusedWslDistro"),
        )
    }
}

/** Saved sparse-checkout preset parsed from `repo.sparsePresets`. */
data class RepoSparsePreset(
    val id: String,
    val repoId: String,
    val name: String,
    val directories: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): RepoSparsePreset? {
            val id = json.trimmedText("id") ?: return null
            val repoId = json.trimmedText("repoId") ?: return null
            val name = json.trimmedText("name") ?: return null
            return RepoSparsePreset(
                id = id,
                repoId = repoId,
                name = name,
                directories = json.optJSONArray("directories").strings(),
            )
        }

        fun parseList(json: JSONObject): List<RepoSparsePreset> =
            json.optJSONArray("presets").objects().mapNotNull(::parse)
    }
}

// ---------------------------------------------------------------------------
// 8. worktree.{resolvePrBase,resolveMrBase}
// ---------------------------------------------------------------------------

/** Resolved PR or MR start point parsed from `worktree.resolvePrBase` or `worktree.resolveMrBase`. */
data class WorktreeResolvedBase(
    val baseBranch: String? = null,
    val compareBaseRef: String? = null,
    val pushTarget: String? = null,
    val headSha: String? = null,
    val branchNameOverride: String? = null,
    val maintainerCanModify: Boolean? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): WorktreeResolvedBase {
            val pushTarget = when (val rawTarget = json.opt("pushTarget")) {
                is String -> rawTarget.trim().ifEmpty { null }
                is JSONObject -> {
                    val remote = rawTarget.trimmedText("remoteName")
                    val branch = rawTarget.trimmedText("branchName")
                    when {
                        remote != null && branch != null -> "$remote/$branch"
                        else -> branch ?: remote
                    }
                }
                else -> null
            }
            return WorktreeResolvedBase(
                baseBranch = json.trimmedText("baseBranch"),
                compareBaseRef = json.trimmedText("compareBaseRef"),
                pushTarget = pushTarget,
                headSha = json.trimmedText("headSha"),
                branchNameOverride = json.trimmedText("branchNameOverride"),
                maintainerCanModify = json.optionalStrictBoolean("maintainerCanModify"),
                error = parseMessageError(json.opt("error")),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 9. mcpServers.{list,details,sessions.stale}
// ---------------------------------------------------------------------------

/** Workspace scoping rule for a host MCP server, matching `McpServerWorkspaces`. */
data class McpServerWorkspaces(
    val later: Boolean = true,
    val on: List<String> = emptyList(),
    val off: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("later", later)
        .put("on", JSONArray(on))
        .put("off", JSONArray(off))

    companion object {
        fun parse(json: JSONObject?): McpServerWorkspaces? {
            if (json == null) return null
            val later = json.optionalStrictBoolean("later") ?: return null
            return McpServerWorkspaces(
                later = later,
                on = json.optJSONArray("on").strings(),
                off = json.optJSONArray("off").strings(),
            )
        }
    }
}

/** Host MCP server row parsed from `mcpServers.list`. */
data class McpServerRow(
    val id: String,
    val name: String,
    val transport: String,
    val remote: Boolean = false,
    val keyMissing: Boolean = false,
    val needsSignIn: Boolean = false,
    val agentsOffCount: Int = 0,
    val scope: String? = null,
    val agentsOff: List<String> = emptyList(),
    val sharedProcess: Boolean = false,
    val workspaces: McpServerWorkspaces? = null,
) {
    companion object {
        fun parse(json: JSONObject): McpServerRow? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            val transport = json.trimmedText("transport") ?: return null
            val keyMissing = json.opt("keyMissing") == true
            val signInState = json.optJSONObject("signIn")?.trimmedText("state")
            // Check keyMissing before signIn.state == "lost" per Orca's McpServer contract.
            val needsSignIn = json.opt("needsSignIn") == true ||
                (!keyMissing && (signInState == "signed-out" || signInState == "lost"))
            val rawAgentsOff = json.optJSONArray("agentsOff")
            val agentsOff = rawAgentsOff.strings()
            val agentsOffCount = if (rawAgentsOff != null) {
                agentsOff.size
            } else {
                json.optionalNonNegativeInt("agentsOffCount") ?: 0
            }
            val workspaces = McpServerWorkspaces.parse(json.optJSONObject("workspaces"))
            val scope = json.trimmedText("scope") ?: workspaces?.let(::summarizeMcpWorkspaces)
            return McpServerRow(
                id = id,
                name = name,
                transport = transport,
                remote = json.opt("remote") == true,
                keyMissing = keyMissing,
                needsSignIn = needsSignIn,
                agentsOffCount = agentsOffCount,
                scope = scope,
                agentsOff = agentsOff,
                sharedProcess = json.opt("sharedProcess") == true,
                workspaces = workspaces,
            )
        }
    }
}

/** Host MCP server inventory parsed from `mcpServers.list`. */
data class McpServersListResult(
    val servers: List<McpServerRow> = emptyList(),
    val agentProblemCount: Int = 0,
    val agentFiles: Map<String, Boolean> = emptyMap(),
) {
    companion object {
        fun parse(json: JSONObject): McpServersListResult = McpServersListResult(
            servers = json.optJSONArray("servers").objects().mapNotNull(McpServerRow::parse),
            agentProblemCount = json.optJSONObject("agentProblems")?.length()
                ?: json.optionalNonNegativeInt("agentProblemCount")
                ?: 0,
            agentFiles = parseBooleanMap(json.optJSONObject("agentFiles")),
        )
    }
}

/** Masked header or environment entry parsed from `mcpServers.details` (never exposes secret values). */
data class McpMaskedEntry(
    val key: String,
    val configured: Boolean,
) {
    companion object {
        fun parse(json: JSONObject): McpMaskedEntry? {
            val key = json.trimmedText("key") ?: return null
            return McpMaskedEntry(
                key = key,
                configured = json.opt("configured") == true,
            )
        }
    }
}

/** Masked MCP server details parsed from `mcpServers.details`. */
data class McpServerDetails(
    val id: String,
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
        fun parse(json: JSONObject): McpServerDetails? {
            val id = json.trimmedText("id") ?: return null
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
            return McpServerDetails(
                id = id,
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

/** Stale MCP session counts parsed from `mcpServers.sessions.stale`. */
data class McpStaleSessionsSummary(
    val count: Int = 0,
    val restartable: Int = 0,
    val busy: Int = 0,
) {
    companion object {
        fun parse(json: JSONObject): McpStaleSessionsSummary = McpStaleSessionsSummary(
            count = json.optionalNonNegativeInt("count") ?: 0,
            restartable = json.optionalNonNegativeInt("restartable") ?: 0,
            busy = json.optionalNonNegativeInt("busy") ?: 0,
        )
    }
}

// ---------------------------------------------------------------------------
// 10. Add-on A: terminal.list, browser.profileList, speech.models.list
// ---------------------------------------------------------------------------

/** Compact terminal row parsed from `terminal.list`. */
data class TerminalListRow(
    val handle: String,
    val worktreeId: String? = null,
    val title: String? = null,
    val cwd: String? = null,
    val isRunningAgent: Boolean = false,
    val status: String? = null,
    val incarnationId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalListRow? {
            val handle = json.trimmedText("handle") ?: return null
            val isRunningAgent = json.opt("isRunningAgent") == true ||
                json.trimmedText("agentIdentity") != null ||
                json.optJSONObject("agentIdentity") != null
            val status = json.trimmedText("status")
                ?: json.trimmedText("verdict")
                ?: when {
                    json.opt("orphaned") == true -> "orphaned"
                    json.optionalStrictBoolean("connected") == true -> "connected"
                    json.optionalStrictBoolean("connected") == false -> "disconnected"
                    else -> null
                }
            return TerminalListRow(
                handle = handle,
                worktreeId = json.trimmedText("worktreeId"),
                title = json.trimmedText("paneTitle") ?: json.trimmedText("title"),
                cwd = json.trimmedText("cwd") ?: json.trimmedText("worktreePath"),
                isRunningAgent = isRunningAgent,
                status = status,
                incarnationId = json.trimmedText("incarnationId"),
            )
        }
    }
}

/** Terminal inventory reply parsed from `terminal.list`. */
data class TerminalListResult(
    val terminals: List<TerminalListRow> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): TerminalListResult = TerminalListResult(
            terminals = json.optJSONArray("terminals").objects().mapNotNull(TerminalListRow::parse),
        )
    }
}

/** Browser profile entry parsed from `browser.profileList`. */
data class BrowserProfileRow(
    val id: String,
    val name: String,
    val isDefault: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BrowserProfileRow? = parseWithDefault(json, defaultProfileId = null)

        internal fun parseWithDefault(json: JSONObject, defaultProfileId: String?): BrowserProfileRow? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("label") ?: json.trimmedText("name") ?: return null
            val isDefault = json.opt("isDefault") == true || (defaultProfileId != null && id == defaultProfileId)
            return BrowserProfileRow(id = id, name = name, isDefault = isDefault)
        }
    }
}

/** Browser profiles reply parsed from `browser.profileList`. */
data class BrowserProfileListResult(
    val profiles: List<BrowserProfileRow> = emptyList(),
    val defaultProfileId: String? = null,
    val executorRuntimeId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BrowserProfileListResult {
            val defaultProfileId = json.trimmedText("defaultProfileId")
            val parsed = json.optJSONArray("profiles").objects().mapNotNull {
                BrowserProfileRow.parseWithDefault(it, defaultProfileId)
            }
            val profiles = if (defaultProfileId == null && parsed.none { it.isDefault }) {
                parsed.map { if (it.id == "default") it.copy(isDefault = true) else it }
            } else {
                parsed
            }
            return BrowserProfileListResult(
                profiles = profiles,
                defaultProfileId = defaultProfileId,
                executorRuntimeId = json.trimmedText("executorRuntimeId"),
            )
        }
    }
}

/** Speech model entry parsed from `speech.models.list`. */
data class SpeechModelRow(
    val id: String,
    val name: String,
    val installed: Boolean = false,
    val sizeLabel: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SpeechModelRow? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("label") ?: json.trimmedText("name") ?: return null
            val installed = json.opt("installed") == true || json.trimmedText("status") == "ready"
            val sizeLabel = json.trimmedText("sizeLabel")
                ?: json.optionalNonNegativeLong("sizeBytes")?.let(::formatByteSize)
            return SpeechModelRow(
                id = id,
                name = name,
                installed = installed,
                sizeLabel = sizeLabel,
            )
        }
    }
}

/** Speech models inventory parsed from `speech.models.list`. */
data class SpeechModelsListResult(
    val models: List<SpeechModelRow> = emptyList(),
    val ready: Boolean = false,
    val enabled: Boolean? = null,
    val dictationMode: String? = null,
    val selectedModelId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SpeechModelsListResult {
            val models = json.optJSONArray("models").objects().mapNotNull(SpeechModelRow::parse)
            val explicitReady = json.optionalStrictBoolean("ready")
            val enabled = json.optionalStrictBoolean("enabled")
            val dictationMode = json.trimmedText("dictationMode")
            val selectedModelId = json.trimmedText("selectedModelId")
            val ready = explicitReady ?: if (enabled != null) {
                enabled && if (selectedModelId != null) {
                    models.any { it.id == selectedModelId && it.installed }
                } else {
                    models.any { it.installed }
                }
            } else {
                models.any { it.installed }
            }
            return SpeechModelsListResult(
                models = models,
                ready = ready,
                enabled = enabled,
                dictationMode = dictationMode,
                selectedModelId = selectedModelId,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// File-private JSON and formatting helpers
// ---------------------------------------------------------------------------

private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L
private const val BYTES_PER_GB = 1024L * 1024L * 1024L

private fun formatByteSize(bytes: Long): String = when {
    bytes < BYTES_PER_KB -> "$bytes B"
    bytes < BYTES_PER_MB -> String.format(Locale.US, "%.1f KB", bytes / BYTES_PER_KB.toDouble())
    bytes < BYTES_PER_GB -> String.format(Locale.US, "%.1f MB", bytes / BYTES_PER_MB.toDouble())
    else -> String.format(Locale.US, "%.1f GB", bytes / BYTES_PER_GB.toDouble())
}

private fun parseMessageError(raw: Any?): String? = when (raw) {
    is String -> raw.trim().ifEmpty { null }
    is JSONObject -> raw.trimmedText("message") ?: raw.trimmedText("reason") ?: raw.trimmedText("type")
    else -> null
}

private fun parseWorkspaceErrors(rawErrors: JSONArray?): List<String> {
    if (rawErrors == null) return emptyList()
    return buildList {
        for (i in 0 until rawErrors.length()) {
            when (val item = rawErrors.opt(i)) {
                is String -> item.trim().ifEmpty { null }?.let(::add)
                is JSONObject -> {
                    val message = item.trimmedText("message") ?: continue
                    val workspaceName = item.optJSONObject("workspace")?.trimmedText("name")
                        ?: item.trimmedText("workspaceName")
                    add(if (workspaceName != null) "$workspaceName: $message" else message)
                }
            }
        }
    }
}

private fun parseGitHubProjectPartialFailures(rawFailures: JSONArray?): List<String> {
    if (rawFailures == null) return emptyList()
    return buildList {
        for (i in 0 until rawFailures.length()) {
            when (val item = rawFailures.opt(i)) {
                is String -> item.trim().ifEmpty { null }?.let(::add)
                is JSONObject -> {
                    val message = item.trimmedText("message") ?: continue
                    val owner = item.trimmedText("owner")?.takeIf { it != "*" }
                    add(if (owner != null) "$owner: $message" else message)
                }
            }
        }
    }
}

private fun parseGitHubProjectLabels(raw: JSONArray?): List<String> {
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

private fun parseGitHubProjectUsers(raw: JSONArray?): List<String> {
    if (raw == null) return emptyList()
    return buildList {
        for (i in 0 until raw.length()) {
            when (val item = raw.opt(i)) {
                is String -> item.trim().ifEmpty { null }?.let(::add)
                is JSONObject -> item.trimmedText("login")?.let(::add)
            }
        }
    }
}

private fun parseGitHubProjectEditableFields(rawFields: JSONArray?): List<GitHubProjectEditableField> {
    if (rawFields == null) return emptyList()
    return rawFields.objects().mapNotNull { field ->
        val id = field.trimmedText("id") ?: return@mapNotNull null
        val name = field.trimmedText("name") ?: return@mapNotNull null
        val rawKind = field.trimmedText("kind")
        val rawDataType = field.trimmedText("dataType")
        val kind = when {
            rawKind.equals("single-select", ignoreCase = true) ||
                rawDataType.equals("SINGLE_SELECT", ignoreCase = true) -> "single-select"
            rawKind.equals("iteration", ignoreCase = true) ||
                rawDataType.equals("ITERATION", ignoreCase = true) -> "iteration"
            else -> return@mapNotNull null
        }
        val rawChoices = if (kind == "single-select") {
            field.optJSONArray("options")
        } else {
            field.optJSONArray("iterations") ?: field.optJSONArray("options")
        } ?: return@mapNotNull null
        val options = rawChoices.objects().mapNotNull { choice ->
            val optionId = choice.trimmedText("id") ?: return@mapNotNull null
            val optionName = choice.trimmedText("name") ?: choice.trimmedText("title") ?: return@mapNotNull null
            GitHubProjectFieldOption(id = optionId, name = optionName)
        }
        GitHubProjectEditableField(
            id = id,
            name = name,
            kind = kind,
            options = options,
        )
    }
}

private fun parseGitHubProjectFieldValues(fieldValues: JSONObject?): Map<String, String> {
    if (fieldValues == null) return emptyMap()
    return buildMap {
        val keys = fieldValues.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val key = rawKey.trim()
            if (key.isEmpty()) continue
            val entry = fieldValues.optJSONObject(rawKey) ?: continue
            val value = entry.trimmedText("optionId")
                ?: entry.trimmedText("iterationId")
                ?: entry.trimmedText("name")
                ?: entry.trimmedText("title")
                ?: entry.trimmedText("text")
                ?: entry.trimmedText("date")
                ?: (entry.opt("number") as? Number)?.let { exactIntOrNull(it)?.toString() ?: it.toString() }
                ?: parseGitHubProjectLabels(entry.optJSONArray("labels")).joinToString(", ").ifEmpty { null }
                ?: parseGitHubProjectUsers(entry.optJSONArray("users")).joinToString(", ").ifEmpty { null }
            if (value != null) {
                put(key, value)
            }
        }
    }
}

private fun extractStatusFieldLabel(fieldValues: JSONObject?, statusFieldId: String? = null): String? {
    if (fieldValues == null) return null
    if (statusFieldId != null) {
        val entry = fieldValues.optJSONObject(statusFieldId)
        val value = entry?.trimmedText("name") ?: entry?.trimmedText("text") ?: entry?.trimmedText("title")
        if (value != null) return value
    }
    val keys = fieldValues.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val entry = fieldValues.optJSONObject(key) ?: continue
        val isStatusKey = key.equals("status", ignoreCase = true) ||
            entry.trimmedText("fieldName").equals("status", ignoreCase = true)
        if (!isStatusKey) continue
        val value = entry.trimmedText("name") ?: entry.trimmedText("text")
        if (value != null) return value
    }
    return null
}

private fun parseBooleanMap(obj: JSONObject?): Map<String, Boolean> {
    if (obj == null) return emptyMap()
    return buildMap {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val key = rawKey.trim()
            if (key.isEmpty()) continue
            val value = obj.opt(rawKey) as? Boolean ?: continue
            put(key, value)
        }
    }
}

private fun summarizeMcpWorkspaces(workspaces: McpServerWorkspaces): String = when {
    workspaces.later && workspaces.off.isEmpty() -> "All workspaces"
    workspaces.later -> "All except ${workspaces.off.size}"
    workspaces.on.isEmpty() -> "No workspaces"
    workspaces.on.size == 1 -> "1 workspace"
    else -> "${workspaces.on.size} workspaces"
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
