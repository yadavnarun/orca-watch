package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.time.OffsetDateTime
import java.util.Base64
import java.util.BitSet
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// 1. Round 98 capability constants
// ---------------------------------------------------------------------------

const val BOTS_OFFER_ANSWER_CAP = "bots.offer-answer.v1"
const val FILES_READ_DOC_PREVIEW_CAP = "files.readDocPreview"
const val FILES_PATHS_EXIST_CAP = "files.pathsExist"
const val STAGED_TARGET_SELECTION_CAP = "agent-session.staged-target-selection.v1"
const val TEXT_ATTACHMENT_READ_CAP = "native-chat.text-attachment-read.v1"
const val LIVE_TEXT_VIEWER_CAP = "agent-session.live-text-viewer.v1"
const val BOT_OFFER_DISMISS_ANSWER = "Dismiss"
const val BOT_IMPORT_ACCEPT_ANSWER = "Import all of it."

// ---------------------------------------------------------------------------
// 2. Cluster A: bots.* (7 RPCs)
// ---------------------------------------------------------------------------

/** One reader-owned side chat row parsed from `bots.chats.own`. */
data class BotOwnSideChat(
    val paneKey: String,
    val title: String,
) {
    companion object {
        fun parse(json: JSONObject): BotOwnSideChat? {
            val paneKey = json.trimmedText("paneKey") ?: return null
            val title = json.trimmedText("title") ?: ""
            return BotOwnSideChat(paneKey = paneKey, title = title)
        }
    }
}

/** Counts of another person's work under a bot, parsed from `bots.chats.own`. */
data class BotOthersWorkSummary(
    val chatCount: Int,
    val paneCount: Int,
    val dispatchCount: Int,
    val workspaceCount: Int,
    val automationCount: Int,
) {
    companion object {
        fun parse(json: JSONObject): BotOthersWorkSummary = BotOthersWorkSummary(
            chatCount = json.arraySizeOrCount("chatIds", "chatCount"),
            paneCount = json.arraySizeOrCount("paneKeys", "paneCount"),
            dispatchCount = json.arraySizeOrCount("dispatchIds", "dispatchCount"),
            workspaceCount = json.arraySizeOrCount("workspaces", "workspaceCount"),
            automationCount = json.arraySizeOrCount("automationIds", "automationCount"),
        )
    }
}

/** Own-chat and others'-work map parsed from `bots.chats.own`. */
data class BotOwnWorkResult(
    val chatsByBot: Map<String, List<BotOwnSideChat>> = emptyMap(),
    val othersWorkByBot: Map<String, BotOthersWorkSummary> = emptyMap(),
) {
    companion object {
        fun parse(json: JSONObject): BotOwnWorkResult {
            val chatsByBot = LinkedHashMap<String, List<BotOwnSideChat>>()
            val rawChats = json.optJSONObject("chats")
            if (rawChats != null) {
                val keys = rawChats.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cleanKey = key.trim().ifEmpty { continue }
                    val rows = rawChats.optJSONArray(key).objects().mapNotNull(BotOwnSideChat::parse)
                    if (rows.isNotEmpty()) {
                        chatsByBot[cleanKey] = rows
                    }
                }
            }
            val othersWorkByBot = LinkedHashMap<String, BotOthersWorkSummary>()
            val rawOthers = json.optJSONObject("othersWork")
            if (rawOthers != null) {
                val keys = rawOthers.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cleanKey = key.trim().ifEmpty { continue }
                    val entry = rawOthers.optJSONObject(key) ?: continue
                    othersWorkByBot[cleanKey] = BotOthersWorkSummary.parse(entry)
                }
            }
            return BotOwnWorkResult(
                chatsByBot = chatsByBot,
                othersWorkByBot = othersWorkByBot,
            )
        }
    }
}

/** Avatar PNG reply parsed from `bots.avatar.read`. */
data class BotAvatarReadResult(
    val pngBase64: String? = null,
    val hasAvatar: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BotAvatarReadResult {
            val png = json.trimmedText("png")
            return BotAvatarReadResult(
                pngBase64 = png,
                hasAvatar = png != null,
            )
        }
    }
}

/** One live shared bot link parsed from `bots.share.status`. */
data class BotOwnedShare(
    val id: String,
    val url: String,
    val name: String,
    val canonical: Boolean = false,
    val createdAt: Long? = null,
    val pinnedPublishedAt: Long? = null,
    val packageId: String? = null,
    val pinnedVersionId: String? = null,
    val displayName: String? = null,
    val pinnedDigest: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotOwnedShare? {
            val id = json.trimmedText("id") ?: return null
            val url = json.trimmedText("url")?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) } ?: return null
            val name = json.trimmedText("name") ?: return null
            return BotOwnedShare(
                id = id,
                url = url,
                name = name,
                canonical = json.opt("canonical") == true,
                createdAt = json.optionalTimestampMillis("createdAt"),
                pinnedPublishedAt = json.optionalTimestampMillis("pinnedPublishedAt"),
                packageId = json.trimmedText("packageId"),
                pinnedVersionId = json.trimmedText("pinnedVersionId"),
                displayName = json.trimmedText("displayName"),
                pinnedDigest = json.trimmedText("pinnedDigest"),
            )
        }
    }
}

/** Cloud share listing reply (`SkillCloudOperation<BotOwnedShare[]>`) parsed from `bots.share.status`. */
data class BotShareStatusResult(
    val status: String,
    val shares: List<BotOwnedShare> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotShareStatusResult = BotShareStatusResult(
            status = json.trimmedText("status") ?: "unknown",
            shares = (json.optJSONArray("value") ?: json.optJSONArray("shares"))
                .objects()
                .mapNotNull(BotOwnedShare::parse),
            error = parseMessageError(json.opt("message")) ?: parseMessageError(json.opt("error")),
        )
    }
}

/** Request card reading parsed from `bots.request.outcome`. */
data class BotRequestOutcomeResult(
    val outcome: String? = null,
    val answer: String? = null,
    val mailIds: List<String> = emptyList(),
    val chatId: String? = null,
    val botName: String? = null,
    val delivered: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BotRequestOutcomeResult = BotRequestOutcomeResult(
            outcome = json.trimmedText("outcome"),
            answer = json.trimmedText("answer"),
            mailIds = json.optJSONArray("mailIds").strings(),
            chatId = json.trimmedText("chatId"),
            botName = json.trimmedText("botName"),
            delivered = json.opt("delivered") == true,
        )
    }
}

/** Importable external bot entry parsed from `bots.import.sources` (omits `absolutePath`). */
data class BotImportableAgent(
    val agent: String,
    val name: String,
    val path: String,
    val importedAsName: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BotImportableAgent? {
            val agent = json.trimmedText("agent") ?: return null
            val name = json.trimmedText("name") ?: return null
            val path = json.trimmedText("path") ?: return null
            val importedAsName = json.optJSONObject("importedAs")?.trimmedText("name")
                ?: json.trimmedText("importedAsName")
            return BotImportableAgent(
                agent = agent,
                name = name,
                path = path,
                importedAsName = importedAsName,
            )
        }
    }
}

/** One source application group parsed from `bots.import.sources`. */
data class BotImportSourceGroup(
    val app: String,
    val home: String,
    val bots: List<BotImportableAgent> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotImportSourceGroup? {
            val app = json.trimmedText("app") ?: return null
            val home = json.trimmedText("home") ?: return null
            return BotImportSourceGroup(
                app = app,
                home = home,
                bots = json.optJSONArray("bots").objects().mapNotNull(BotImportableAgent::parse),
            )
        }
    }
}

/** Import sources reply parsed from `bots.import.sources`. */
data class BotImportSourcesResult(
    val sources: List<BotImportSourceGroup> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): BotImportSourcesResult = BotImportSourcesResult(
            sources = json.optJSONArray("sources").objects().mapNotNull(BotImportSourceGroup::parse),
        )
    }
}

/** Re-send confirmation parsed from `bots.sendRunAgain`. */
data class BotSendRunAgainResult(
    val sessionId: String,
) {
    companion object {
        fun parse(json: JSONObject): BotSendRunAgainResult? {
            val sessionId = json.trimmedText("sessionId") ?: return null
            return BotSendRunAgainResult(sessionId = sessionId)
        }
    }
}

/** Offer card answer reply parsed from `bots.offer.answer`. */
data class BotOfferAnswerResult(
    val sent: Boolean,
) {
    companion object {
        fun parse(json: JSONObject): BotOfferAnswerResult = BotOfferAnswerResult(
            sent = json.opt("sent") == true,
        )
    }
}

// ---------------------------------------------------------------------------
// 3. Cluster B: github.* (5 RPCs)
// ---------------------------------------------------------------------------

/** Repository issue type option parsed from `github.project.listIssueTypesBySlug`. */
data class GitHubIssueTypeOption(
    val id: String,
    val name: String,
    val color: String? = null,
    val description: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubIssueTypeOption? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            return GitHubIssueTypeOption(
                id = id,
                name = name,
                color = json.trimmedText("color"),
                description = json.trimmedText("description"),
            )
        }
    }
}

/** Issue types reply parsed from `github.project.listIssueTypesBySlug`. */
data class GitHubIssueTypesResult(
    val ok: Boolean,
    val types: List<GitHubIssueTypeOption> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubIssueTypesResult = GitHubIssueTypesResult(
            ok = json.opt("ok") == true,
            types = json.optJSONArray("types").objects().mapNotNull(GitHubIssueTypeOption::parse),
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Generic ok/error reply parsed from GitHub PR and issue-type mutations. */
data class GitHubPrMutationResult(
    val ok: Boolean,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubPrMutationResult = GitHubPrMutationResult(
            ok = json.opt("ok") == true,
            error = parseMessageError(json.opt("error")),
        )
    }
}

/** Reply parsed from `github.addPRReviewComment` and `github.addPRReviewCommentReply`. */
data class GitHubPrReviewCommentResult(
    val ok: Boolean,
    val commentId: String? = null,
    val author: String? = null,
    val body: String? = null,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubPrReviewCommentResult {
            val comment = json.optJSONObject("comment")
            val commentId = comment?.trimmedText("id")
                ?: comment?.optionalNonNegativeLong("id")?.toString()
                ?: json.trimmedText("commentId")
                ?: json.optionalNonNegativeLong("commentId")?.toString()
            val author = comment?.trimmedText("author")
                ?: comment?.optJSONObject("author")?.trimmedText("login")
                ?: json.trimmedText("author")
            val body = comment?.trimmedText("body") ?: json.trimmedText("body")
            return GitHubPrReviewCommentResult(
                ok = json.opt("ok") == true,
                commentId = commentId,
                author = author,
                body = body,
                error = parseMessageError(json.opt("error")),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 4. Cluster C: files.* (8 RPCs)
// ---------------------------------------------------------------------------

/** One workspace file entry parsed from `files.list`. */
data class WorkspaceFileListEntry(
    val relativePath: String,
    val basename: String,
    val kind: String,
) {
    companion object {
        fun parse(json: JSONObject): WorkspaceFileListEntry? {
            val relativePath = json.trimmedText("relativePath") ?: return null
            val basename = json.trimmedText("basename") ?: relativePath.substringAfterLast('/')
            val kind = json.trimmedText("kind") ?: "text"
            return WorkspaceFileListEntry(
                relativePath = relativePath,
                basename = basename,
                kind = kind,
            )
        }
    }
}

/** Workspace file listing reply parsed from `files.list`. */
data class WorkspaceFileListResult(
    val worktree: String,
    val rootPath: String? = null,
    val files: List<WorkspaceFileListEntry> = emptyList(),
    val totalCount: Int = files.size,
    val truncated: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): WorkspaceFileListResult {
            val files = json.optJSONArray("files").objects().mapNotNull(WorkspaceFileListEntry::parse)
            return WorkspaceFileListResult(
                worktree = json.trimmedText("worktree") ?: "",
                rootPath = json.trimmedText("rootPath"),
                files = files,
                totalCount = json.optionalNonNegativeInt("totalCount") ?: files.size,
                truncated = json.opt("truncated") == true,
            )
        }
    }
}

/** Text file content reply parsed from `files.read`. */
data class WorkspaceFileReadResult(
    val worktree: String,
    val relativePath: String,
    val content: String,
    val truncated: Boolean = false,
    val byteLength: Int = 0,
) {
    companion object {
        fun parse(json: JSONObject): WorkspaceFileReadResult? {
            val worktree = json.trimmedText("worktree") ?: return null
            val relativePath = json.trimmedText("relativePath") ?: return null
            val content = json.opt("content") as? String ?: return null
            return WorkspaceFileReadResult(
                worktree = worktree,
                relativePath = relativePath,
                content = content,
                truncated = json.opt("truncated") == true,
                byteLength = json.optionalNonNegativeInt("byteLength") ?: 0,
            )
        }
    }
}

/** Ranged file chunk reply parsed from `files.readChunk` / `files.readDocPreviewChunk`. */
data class WorkspaceFileChunkResult(
    val contentBase64: String,
    val bytesRead: Int,
    val eof: Boolean,
    val size: Long? = null,
    val mtime: Long? = null,
    val ctime: Long? = null,
) {
    fun decodeUtf8Text(): String = decodeBase64Utf8(contentBase64).orEmpty()

    companion object {
        fun parse(json: JSONObject): WorkspaceFileChunkResult? {
            val contentBase64 = json.opt("contentBase64") as? String ?: return null
            val bytesRead = json.optionalNonNegativeInt("bytesRead") ?: return null
            val eof = json.opt("eof") as? Boolean ?: return null
            return WorkspaceFileChunkResult(
                contentBase64 = contentBase64,
                bytesRead = bytesRead,
                eof = eof,
                size = json.optionalNonNegativeLong("size"),
                mtime = json.optionalNonNegativeEpochMs("mtime") ?: json.optionalNonNegativeEpochMs("mtimeMs"),
                ctime = json.optionalNonNegativeEpochMs("ctime") ?: json.optionalNonNegativeEpochMs("ctimeMs"),
            )
        }
    }
}

/** Document preview reply parsed from `files.readDocPreview`. */
data class DocPreviewFileResult(
    val content: String,
    val isBinary: Boolean = false,
    val mimeType: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): DocPreviewFileResult? {
            val content = json.opt("content") as? String ?: return null
            return DocPreviewFileResult(
                content = content,
                isBinary = json.opt("isBinary") == true,
                mimeType = json.trimmedText("mimeType"),
            )
        }
    }
}

/** Per-path existence check row parsed from `files.pathsExist` (`{"items": [...]}`). */
data class PathExistenceItem(
    val path: String,
    val exists: Boolean,
    val error: String? = null,
) {
    companion object {
        fun parseList(paths: List<String>, json: JSONObject): List<PathExistenceItem> {
            val items = json.optJSONArray("items") ?: return emptyList()
            val count = minOf(paths.size, items.length())
            return buildList(count) {
                for (i in 0 until count) {
                    val obj = items.optJSONObject(i)
                    if (obj == null) {
                        add(PathExistenceItem(path = paths[i], exists = false, error = null))
                    } else {
                        val error = parseMessageError(obj.opt("error"))
                        val exists = error == null && obj.opt("exists") == true
                        add(PathExistenceItem(path = paths[i], exists = exists, error = error))
                    }
                }
            }
        }
    }
}

/** Host chat image reply parsed from `files.readChatImage`. */
data class ChatImageReadResult(
    val base64: String,
    val mimeType: String,
    val width: Int? = null,
    val height: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): ChatImageReadResult? {
            if (json.has("isBinary") && json.opt("isBinary") != true) return null
            if (json.has("isImage") && json.opt("isImage") != true) return null
            val base64 = json.trimmedText("content") ?: json.trimmedText("base64") ?: return null
            val mimeType = json.trimmedText("mimeType") ?: return null
            val dimensions = json.optJSONObject("imageDimensions")
            return ChatImageReadResult(
                base64 = base64,
                mimeType = mimeType,
                width = dimensions?.optionalPositiveInt("width") ?: json.optionalPositiveInt("width"),
                height = dimensions?.optionalPositiveInt("height") ?: json.optionalPositiveInt("height"),
            )
        }
    }
}

/** File open reply parsed from `files.open`. */
data class FileOpenResult(
    val worktree: String,
    val relativePath: String,
    val kind: String,
    val opened: Boolean,
) {
    companion object {
        fun parse(json: JSONObject): FileOpenResult? {
            val worktree = json.trimmedText("worktree") ?: return null
            val relativePath = json.trimmedText("relativePath") ?: return null
            return FileOpenResult(
                worktree = worktree,
                relativePath = relativePath,
                kind = json.trimmedText("kind") ?: "text",
                opened = json.opt("opened") == true,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 5. Cluster D: agentSession.* & agentSessionAttachment.* (4 RPCs + visual helpers)
// ---------------------------------------------------------------------------

/** Visual image page reply parsed from `agentSession.readVisualImage`. */
data class AgentSessionVisualImageResult(
    val ok: Boolean,
    val revision: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Int? = null,
    val offset: Int = 0,
    val base64: String? = null,
    val unchanged: Boolean = false,
    val error: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AgentSessionVisualImageResult = AgentSessionVisualImageResult(
            ok = json.opt("ok") == true,
            revision = json.trimmedText("revision"),
            mimeType = json.trimmedText("mimeType"),
            sizeBytes = json.optionalNonNegativeInt("sizeBytes"),
            offset = json.optionalNonNegativeInt("offset") ?: 0,
            base64 = json.opt("base64") as? String,
            unchanged = json.opt("unchanged") == true,
            error = parseMessageError(json.opt("error")),
        )
    }
}

/**
 * Builds strict `ReadVisualImageParams` for `agentSession.readVisualImage`.
 *
 * Validates [sessionId] against `^[A-Za-z0-9_-]{8,128}$`, [src] against Orca's local visual image
 * source rules, optional [knownRevision] against `^[0-9a-f]{16,64}$`, and [offset]/[maxBytes]
 * within `0..8_388_608`.
 */
fun readVisualImageParams(
    sessionId: String,
    src: String,
    knownRevision: String? = null,
    offset: Int = 0,
    maxBytes: Int = 4 * 1024 * 1024,
): JSONObject {
    val cleanSessionId = requireNonBlank(sessionId, "sessionId")
    if (!SESSION_ID_REGEX.matches(cleanSessionId)) {
        throw IllegalArgumentException("Invalid sessionId: $sessionId")
    }
    val cleanSrc = requireNonBlank(src, "src")
    if (!isValidVisualImageSrc(cleanSrc)) {
        throw IllegalArgumentException("Invalid visual image src: $src")
    }
    if (offset !in 0..VISUAL_IMAGE_MAX_BYTES) {
        throw IllegalArgumentException("Invalid offset: $offset")
    }
    if (maxBytes !in 0..VISUAL_IMAGE_MAX_BYTES) {
        throw IllegalArgumentException("Invalid maxBytes: $maxBytes")
    }
    val cleanRevision = knownRevision?.trim()?.ifEmpty { null }
    if (cleanRevision != null && !REVISION_REGEX.matches(cleanRevision)) {
        throw IllegalArgumentException("Invalid knownRevision: $knownRevision")
    }
    return JSONObject()
        .put("sessionId", cleanSessionId)
        .put("src", cleanSrc)
        .apply {
            if (cleanRevision != null) put("knownRevision", cleanRevision)
            if (offset > 0) put("offset", offset)
            put("maxBytes", maxBytes)
        }
}

/** Staged target selection mutation reply parsed from `agentSession.setTargetSelection`. */
data class AgentSessionTargetSelectionResult(
    val ok: Boolean,
    val stagedAgent: String? = null,
    val refusal: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AgentSessionTargetSelectionResult {
            val stagedAgent = json.optJSONObject("value")
                ?.optJSONObject("stagedTargetSelection")
                ?.trimmedText("agent")
                ?: json.optJSONObject("stagedTargetSelection")?.trimmedText("agent")
                ?: json.trimmedText("stagedAgent")
            return AgentSessionTargetSelectionResult(
                ok = json.opt("ok") == true,
                stagedAgent = stagedAgent,
                refusal = parseMessageError(json.opt("refusal")) ?: parseMessageError(json.opt("error")),
            )
        }
    }
}

/** Paged text attachment chunk reply parsed from `agentSessionAttachment.readTextChunk`. */
data class TextAttachmentChunkResult(
    val snapshot: String,
    val size: Long,
    val contentBase64: String,
    val bytesRead: Int,
    val eof: Boolean,
) {
    fun decodeUtf8Text(): String = decodeBase64Utf8(contentBase64).orEmpty()

    companion object {
        fun parse(json: JSONObject): TextAttachmentChunkResult? {
            val snapshot = (json.opt("snapshot") as? String)?.takeIf(SHA256_HEX_REGEX::matches) ?: return null
            val size = json.optionalNonNegativeLong("size") ?: return null
            val contentBase64 = json.opt("contentBase64") as? String ?: return null
            if (contentBase64.length > ((MAX_FILE_RANGE_BYTES + 2) / 3) * 4) return null
            val bytesRead = json.optionalNonNegativeInt("bytesRead") ?: return null
            if (bytesRead > MAX_FILE_RANGE_BYTES) return null
            val eof = json.opt("eof") as? Boolean ?: return null
            return TextAttachmentChunkResult(
                snapshot = snapshot,
                size = size,
                contentBase64 = contentBase64,
                bytesRead = bytesRead,
                eof = eof,
            )
        }
    }
}

/**
 * Builds strict `AttachmentTextReadParams` for `agentSessionAttachment.readTextChunk`.
 *
 * Validates [path] length (`1..4096`) and absence of `..` segments, [offset] (`>= 0`),
 * [length] (`1..262_144`), and optional [expectedSnapshot] as lowercase 64-hex SHA-256.
 */
fun textAttachmentChunkParams(
    path: String,
    offset: Int = 0,
    length: Int = 32_768,
    expectedSnapshot: String? = null,
): JSONObject {
    if (
        path.isBlank() ||
        path.length > MAX_ATTACHMENT_PATH_LENGTH ||
        path.hasUnsafeControlOrFormat() ||
        hasParentSegment(path)
    ) {
        throw IllegalArgumentException("Invalid attachment path: $path")
    }
    if (offset < 0) {
        throw IllegalArgumentException("Invalid attachment offset: $offset")
    }
    if (length !in 1..MAX_FILE_RANGE_BYTES) {
        throw IllegalArgumentException("Invalid attachment length: $length")
    }
    val cleanSnapshot = expectedSnapshot?.trim()?.ifEmpty { null }
    if (cleanSnapshot != null && !SHA256_HEX_REGEX.matches(cleanSnapshot)) {
        throw IllegalArgumentException("Invalid expectedSnapshot: $expectedSnapshot")
    }
    return JSONObject()
        .put("path", path)
        .put("offset", offset)
        .put("length", length)
        .apply {
            if (cleanSnapshot != null) put("expectedSnapshot", cleanSnapshot)
        }
}

/** Validated visual directive extracted from `::orca-visual{file="..." title="..."}` lines. */
data class VisualDirectiveRef(
    val file: String,
    val title: String? = null,
)

/**
 * Parses standalone `::orca-visual{file="..." title="..."}` directive lines from assistant text,
 * enforcing Orca's bare `.html` filename grammar and deduplicating by filename.
 */
fun extractVisualFileRefs(text: String): List<VisualDirectiveRef> {
    if (!text.contains(VISUAL_DIRECTIVE_MARKER)) return emptyList()
    val seen = HashSet<String>()
    return buildList {
        for (rawLine in text.lineSequence()) {
            if (size >= MAX_VISUALS_PER_MESSAGE) break
            val ref = parseVisualDirectiveLine(rawLine) ?: continue
            if (seen.add(ref.file)) {
                add(ref)
            }
        }
    }
}

/**
 * Extracts distinct relative `<img src="...">` paths safe for `agentSession.readVisualImage`,
 * ignoring comments and text-element bodies and rejecting external URLs, protocol-relative URLs,
 * absolute paths, Windows drives, and `..` traversal.
 */
fun extractVisualImageSrcs(html: String, limit: Int = 6): List<String> {
    if (limit <= 0 || !html.contains("<img", ignoreCase = true)) return emptyList()
    val sanitized = stripHtmlIgnoredBlocks(html)
    val seen = LinkedHashSet<String>()
    val len = sanitized.length
    var i = 0
    while (i < len && seen.size < limit) {
        val lt = sanitized.indexOf('<', i)
        if (lt == -1 || lt + 4 >= len) break
        if (sanitized.regionMatches(lt + 1, "img", 0, 3, ignoreCase = true)) {
            val next = sanitized[lt + 4]
            if (next.isWhitespace() || next == '/' || next == '>') {
                var pos = lt + 4
                var quote = '\u0000'
                var close = -1
                while (pos < len) {
                    val ch = sanitized[pos]
                    if (quote != '\u0000') {
                        if (ch == quote) quote = '\u0000'
                    } else if (ch == '"' || ch == '\'') {
                        quote = ch
                    } else if (ch == '>') {
                        close = pos
                        break
                    }
                    pos++
                }
                if (close == -1) break
                val attrs = sanitized.substring(lt + 4, close)
                val srcMatch = SRC_ATTR_REGEX.find(attrs)
                if (srcMatch != null) {
                    val raw = (srcMatch.groupValues[1].ifEmpty { srcMatch.groupValues[2].ifEmpty { srcMatch.groupValues[3] } }).trim()
                    val normalized = normalizeRelativeVisualImageSrc(raw)
                    if (normalized != null) seen.add(normalized)
                }
                i = close + 1
                continue
            }
        }
        i = lt + 1
    }
    return seen.toList()
}

// ---------------------------------------------------------------------------
// 6. Cluster E: session.*, aiVault.*, orchestration.*, repo.*, terminal.* (6 RPCs)
// ---------------------------------------------------------------------------

/** Builds strict `MoveTab` reorder params (`kind = "reorder"`) for `session.tabs.move`. */
fun moveSessionTabReorderParams(
    worktree: String,
    tabId: String,
    targetGroupId: String,
    tabOrder: List<String>,
): JSONObject {
    val cleanWorktree = requireNonBlank(worktree, "worktree")
    val cleanTabId = requireNonBlank(tabId, "tabId")
    val cleanTargetGroupId = requireNonBlank(targetGroupId, "targetGroupId")
    if (tabOrder.isEmpty()) {
        throw IllegalArgumentException("Missing tabOrder")
    }
    val cleanOrder = JSONArray()
    for (entry in tabOrder) {
        cleanOrder.put(requireNonBlank(entry, "tabOrder entry"))
    }
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("tabId", cleanTabId)
        .put("targetGroupId", cleanTargetGroupId)
        .put("kind", "reorder")
        .put("tabOrder", cleanOrder)
}

/** Resume preparation reply parsed from `aiVault.prepareSessionResume`. */
data class AiVaultPrepareResumeResult(
    val useRealCodexHome: Boolean,
    val substituteCodexHome: String? = null,
    val forkedSessionId: String? = null,
    val forkedAgent: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AiVaultPrepareResumeResult {
            val forked = json.optJSONObject("forkedSession")
            return AiVaultPrepareResumeResult(
                useRealCodexHome = json.opt("useRealCodexHome") == true,
                substituteCodexHome = json.trimmedText("substituteCodexHome"),
                forkedSessionId = forked?.trimmedText("sessionId"),
                forkedAgent = forked?.trimmedText("agent"),
            )
        }
    }
}

/**
 * Builds strict `AiVaultPrepareSessionResumeParams` for row resume/fork.
 *
 * Always emits `"codexHome"` (`codexHome` string or `JSONObject.NULL`), omits optional fields when
 * null/blank, and omits `"fork"` unless `true`.
 */
fun prepareVaultResumeParams(
    agent: String,
    filePath: String,
    codexHome: String? = null,
    sessionId: String? = null,
    executionHostId: String? = null,
    fork: Boolean = false,
): JSONObject {
    val cleanAgent = requireNonBlank(agent, "agent")
    val cleanFilePath = requireNonBlank(filePath, "filePath")
    if (cleanFilePath.length > MAX_ATTACHMENT_PATH_LENGTH) {
        throw IllegalArgumentException("filePath exceeds $MAX_ATTACHMENT_PATH_LENGTH chars")
    }
    val cleanCodexHome = codexHome?.trim()?.ifEmpty { null }
    if (cleanCodexHome != null && cleanCodexHome.length > MAX_ATTACHMENT_PATH_LENGTH) {
        throw IllegalArgumentException("codexHome exceeds $MAX_ATTACHMENT_PATH_LENGTH chars")
    }
    val cleanSessionId = sessionId?.trim()?.ifEmpty { null }
    if (cleanSessionId != null && cleanSessionId.length > MAX_VAULT_RESUME_SESSION_ID_LENGTH) {
        throw IllegalArgumentException("sessionId exceeds $MAX_VAULT_RESUME_SESSION_ID_LENGTH chars")
    }
    val cleanExecutionHostId = executionHostId?.trim()?.ifEmpty { null }
    return JSONObject()
        .put("agent", cleanAgent)
        .put("filePath", cleanFilePath)
        .put("codexHome", cleanCodexHome ?: JSONObject.NULL)
        .apply {
            if (cleanSessionId != null) put("sessionId", cleanSessionId)
            if (cleanExecutionHostId != null) put("executionHostId", cleanExecutionHostId)
            if (fork) put("fork", true)
        }
}

/** Party open reply parsed from `orchestration.partyOpen` (`OrchestrationPartyLocationResult`). */
data class OrchestrationPartyOpenResult(
    val opened: Boolean,
    val worktreeId: String? = null,
    val paneKey: String? = null,
    val tabId: String? = null,
    val reason: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): OrchestrationPartyOpenResult {
            if (json.has("location")) {
                val location = json.optJSONObject("location")
                if (location != null) {
                    val paneKey = location.trimmedText("paneKey")
                        ?: location.trimmedText("sessionId")
                        ?: location.trimmedText("handle")
                    return OrchestrationPartyOpenResult(
                        opened = true,
                        worktreeId = location.trimmedText("worktreeId"),
                        paneKey = paneKey,
                        tabId = location.trimmedText("tabId"),
                        reason = null,
                    )
                }
                val reason = json.trimmedText("reason")
                    ?: json.trimmedText("lost")
                    ?: json.trimmedText("pairedServer")?.let { "paired_server:$it" }
                return OrchestrationPartyOpenResult(
                    opened = false,
                    worktreeId = null,
                    paneKey = null,
                    tabId = null,
                    reason = reason,
                )
            }
            return OrchestrationPartyOpenResult(
                opened = json.opt("opened") == true,
                worktreeId = json.trimmedText("worktreeId"),
                paneKey = json.trimmedText("paneKey"),
                tabId = json.trimmedText("tabId"),
                reason = json.trimmedText("reason"),
            )
        }
    }
}

/** Reference search reply parsed from `repo.searchRefs`. */
data class RepoRefSearchResult(
    val refs: List<String> = emptyList(),
    val truncated: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): RepoRefSearchResult = RepoRefSearchResult(
            refs = json.optJSONArray("refs").strings(),
            truncated = json.opt("truncated") == true,
        )
    }
}

/** Rename reply parsed from `terminal.rename` (unwraps `"rename"` when present). */
data class TerminalRenameResult(
    val handle: String,
    val tabId: String? = null,
    val title: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalRenameResult? {
            val target = json.optJSONObject("rename") ?: json
            val handle = target.trimmedText("handle") ?: return null
            return TerminalRenameResult(
                handle = handle,
                tabId = target.trimmedText("tabId"),
                title = target.trimmedText("title"),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// File-private constants, visual validators, and JSON helpers
// ---------------------------------------------------------------------------

private const val VISUAL_IMAGE_MAX_BYTES = 8 * 1024 * 1024
private const val MAX_FILE_RANGE_BYTES = 256 * 1024
private const val MAX_ATTACHMENT_PATH_LENGTH = 4096
private const val MAX_VAULT_RESUME_SESSION_ID_LENGTH = 512
private const val VISUAL_SRC_MAX_LENGTH = 1024
private const val VISUAL_DIRECTIVE_MARKER = "::orca-visual{"
private const val VISUAL_DIRECTIVE_MAX_LINE_LENGTH = 512
private const val VISUAL_FILE_MAX_LENGTH = 128
private const val VISUAL_TITLE_MAX_LENGTH = 120
private const val MAX_VISUALS_PER_MESSAGE = 8

private val SESSION_ID_REGEX = Regex("""^[A-Za-z0-9_-]{8,128}$""")
private val REVISION_REGEX = Regex("""^[0-9a-f]{16,64}$""")
private val SHA256_HEX_REGEX = Regex("""^[0-9a-f]{64}$""")
private val VISUAL_FILE_REGEX = Regex("""^[\p{L}\p{N}][\p{L}\p{M}\p{N}._-]*\.html$""")
private val WIN_DEVICE_BASE_REGEX = Regex(
    """^(?:con|prn|aux|nul|com[0-9\u00B9\u00B2\u00B3]|lpt[0-9\u00B9\u00B2\u00B3]|conin\$|conout\$)$""",
    RegexOption.IGNORE_CASE,
)
private val DIRECTIVE_ATTR_REGEX = Regex("""^([a-z]+)="([^"]*)"""")
private val LEADING_SPACE_REGEX = Regex("""^[ \t]*""")
private val IMAGE_EXT_REGEX = Regex("""\.(?:png|jpe?g|gif|webp|avif|bmp|svg)$""", RegexOption.IGNORE_CASE)
private val RELATIVE_VISUAL_IMAGE_REGEX = Regex("""^(?:\./)?[^\s./\\:#?][^/\\:?]*(?:/[^\s./\\:?][^/\\:?]*)*$""")
private val ABSOLUTE_LOCAL_IMAGE_REGEX = Regex("""^(?:file://|[A-Za-z]:[\\/]|/(?!/)).*$""", RegexOption.IGNORE_CASE)
private val PARENT_SEGMENT_REGEX = Regex("""(?:^|[\\/])\.\.(?:$|[\\/])""")
private val IGNORED_HTML_TAGS = arrayOf("script", "style", "textarea", "title", "xmp", "noembed", "noframes", "iframe", "template")
internal const val MAX_DECODE_BASE64_CHARS = 2 * 1024 * 1024
private val SRC_ATTR_REGEX = Regex(
    """(?:^|[\s/])src\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""",
    RegexOption.IGNORE_CASE,
)

private val MIN_INT_BIG: BigInteger = BigInteger.valueOf(Int.MIN_VALUE.toLong())
private val MAX_INT_BIG: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())
private val MAX_LONG_BIG: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
private val MAX_LONG_EXCLUSIVE_DECIMAL: BigDecimal = BigDecimal("9223372036854775808")

private fun requireNonBlank(value: String, name: String): String =
    value.trim().ifEmpty { throw IllegalArgumentException("Missing $name") }

private fun hasParentSegment(path: String): Boolean = PARENT_SEGMENT_REGEX.containsMatchIn(path)

internal fun decodeBase64Utf8(contentBase64: String): String? {
    if (contentBase64.isEmpty()) return ""
    if (contentBase64.length > MAX_DECODE_BASE64_CHARS) return null
    val bytes = try {
        Base64.getDecoder().decode(contentBase64)
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: OutOfMemoryError) {
        return null
    }
    return try {
        String(bytes, Charsets.UTF_8)
    } catch (_: OutOfMemoryError) {
        null
    }
}

private class HtmlTagScanCache {
    var failedStates: BitSet? = null
    private var cachedLastGt = -2

    fun lastGt(html: String): Int {
        if (cachedLastGt == -2) cachedLastGt = html.lastIndexOf('>')
        return cachedLastGt
    }
}

internal fun stripHtmlIgnoredBlocks(html: String): String {
    val len = html.length
    if (len == 0) return html
    var out: StringBuilder? = null
    var copyFrom = 0
    var i = 0
    var noMoreGt = false
    val scanCache = HtmlTagScanCache()
    while (i < len) {
        val lt = if (noMoreGt) html.indexOf("<!--", i) else html.indexOf('<', i)
        if (lt == -1) break
        if (html.startsWith("<!--", lt)) {
            if (out == null) out = StringBuilder(len)
            out.append(html, copyFrom, lt).append(' ')
            val end = when {
                html.startsWith("<!-->", lt) -> lt + 5
                html.startsWith("<!--->", lt) -> lt + 6
                else -> {
                    val close = html.indexOf("-->", lt + 4)
                    if (close == -1) -1 else close + 3
                }
            }
            if (end == -1) {
                copyFrom = len
                break
            }
            i = end
            copyFrom = i
            continue
        }
        val tag = matchIgnoredHtmlTag(html, lt + 1)
        if (tag != null) {
            val nameEnd = lt + 1 + tag.length
            val gt = findHtmlTagEnd(html, nameEnd, scanCache.failedStates)
            if (gt == -1) {
                noMoreGt = true
                i = lt + 1
                continue
            }
            if (gt == -2) {
                if (scanCache.lastGt(html) < nameEnd) {
                    noMoreGt = true
                } else {
                    val states = scanCache.failedStates ?: BitSet().also { scanCache.failedStates = it }
                    markFailedHtmlTagStates(html, nameEnd, states)
                }
                i = lt + 1
                continue
            }
            if (out == null) out = StringBuilder(len)
            out.append(html, copyFrom, lt).append(' ')
            val closeEnd = findHtmlClosingTagEnd(html, gt + 1, tag, scanCache)
            if (closeEnd == -1) {
                copyFrom = len
                break
            }
            i = closeEnd
            copyFrom = i
            continue
        }
        i = lt + 1
    }
    if (out == null) return html
    if (copyFrom < len) out.append(html, copyFrom, len)
    return out.toString()
}

private fun matchIgnoredHtmlTag(html: String, start: Int): String? {
    val len = html.length
    if (start >= len) return null
    for (tag in IGNORED_HTML_TAGS) {
        val end = start + tag.length
        if (end <= len && html.regionMatches(start, tag, 0, tag.length, ignoreCase = true)) {
            if (end == len || html[end].isWhitespace() || html[end] == '/' || html[end] == '>') return tag
        }
    }
    return null
}

private fun findHtmlTagEnd(html: String, from: Int, failedStates: BitSet?): Int {
    val len = html.length
    var quote = '\u0000'
    var pos = from
    while (pos < len) {
        val state = when (quote) {
            '"' -> 1
            '\'' -> 2
            else -> 0
        }
        if (failedStates != null && failedStates.get(pos * 3 + state)) return -2
        val ch = html[pos]
        if (quote == '\u0000') {
            if (ch == '>') return pos
            if (ch == '"' || ch == '\'') quote = ch
        } else if (ch == quote) {
            quote = '\u0000'
        }
        pos++
    }
    return if (quote == '\u0000') -1 else -2
}

private fun markFailedHtmlTagStates(html: String, from: Int, failedStates: BitSet) {
    val len = html.length
    var quote = '\u0000'
    var pos = from
    while (pos < len) {
        val state = when (quote) {
            '"' -> 1
            '\'' -> 2
            else -> 0
        }
        val bit = pos * 3 + state
        if (failedStates.get(bit)) return
        failedStates.set(bit)
        val ch = html[pos]
        if (quote == '\u0000') {
            if (ch == '"' || ch == '\'') quote = ch
        } else if (ch == quote) {
            quote = '\u0000'
        }
        pos++
    }
}

private fun findHtmlClosingTagEnd(html: String, from: Int, tag: String, scanCache: HtmlTagScanCache): Int {
    val len = html.length
    var pos = from
    while (pos < len) {
        val closeLt = html.indexOf("</", pos)
        if (closeLt == -1) return -1
        val nameStart = closeLt + 2
        val nameEnd = nameStart + tag.length
        if (nameEnd <= len && html.regionMatches(nameStart, tag, 0, tag.length, ignoreCase = true)) {
            if (nameEnd < len) {
                val next = html[nameEnd]
                if (next == '>') return nameEnd + 1
                if (next.isWhitespace() || next == '/') {
                    val closeGt = findHtmlTagEnd(html, nameEnd + 1, scanCache.failedStates)
                    return if (closeGt >= 0) closeGt + 1 else -1
                }
            }
        }
        pos = closeLt + 2
    }
    return -1
}

private fun isValidVisualFileName(name: String): Boolean {
    if (
        name.isEmpty() ||
        name.length > VISUAL_FILE_MAX_LENGTH ||
        !VISUAL_FILE_REGEX.matches(name) ||
        name.contains("..")
    ) {
        return false
    }
    val baseName = name.substringBefore('.')
    return !WIN_DEVICE_BASE_REGEX.matches(baseName)
}

private fun isPlainDirectiveValue(value: String): Boolean {
    for (ch in value) {
        if (ch.isUnsafeControlOrFormat() || ch == '\\') {
            return false
        }
    }
    return true
}

private fun parseVisualDirectiveLine(rawLine: String): VisualDirectiveRef? {
    val line = rawLine.removeSuffix("\r")
    if (line.length > VISUAL_DIRECTIVE_MAX_LINE_LENGTH) return null
    var indent = 0
    while (indent < line.length && line[indent] == ' ') indent += 1
    if (indent > 3 || !line.startsWith(VISUAL_DIRECTIVE_MARKER, indent)) return null
    val trimmedEnd = line.trimEnd(' ', '\t')
    if (!trimmedEnd.endsWith('}')) return null
    val body = trimmedEnd.substring(indent + VISUAL_DIRECTIVE_MARKER.length, trimmedEnd.length - 1)
    val attrs = HashMap<String, String>()
    var rest = LEADING_SPACE_REGEX.replace(body, "")
    while (rest.isNotEmpty()) {
        val match = DIRECTIVE_ATTR_REGEX.find(rest) ?: return null
        val key = match.groupValues[1]
        val value = match.groupValues[2]
        if (attrs.containsKey(key) || !isPlainDirectiveValue(value)) return null
        attrs[key] = value
        rest = rest.substring(match.value.length)
        val sep = LEADING_SPACE_REGEX.find(rest)?.value.orEmpty()
        if (rest.isNotEmpty() && sep.isEmpty()) return null
        rest = rest.substring(sep.length)
    }
    val file = attrs["file"] ?: return null
    if (!isValidVisualFileName(file)) return null
    val title = attrs["title"]?.trim().orEmpty()
    if (title.length > VISUAL_TITLE_MAX_LENGTH) return null
    return VisualDirectiveRef(file = file, title = title.ifEmpty { null })
}

private fun isLocalVisualImagePath(path: String): Boolean {
    if (
        path.isEmpty() ||
        path.hasUnsafeControlOrFormat() ||
        path.contains('?') ||
        hasParentSegment(path) ||
        !IMAGE_EXT_REGEX.containsMatchIn(path)
    ) {
        return false
    }
    return ABSOLUTE_LOCAL_IMAGE_REGEX.matches(path) || RELATIVE_VISUAL_IMAGE_REGEX.matches(path)
}

private fun stripVisualImageQuery(src: String, validator: (String) -> Boolean): String {
    val q = src.indexOf('?')
    val base = if (q == -1) src else src.substring(0, q)
    if (base != src && validator(base)) {
        return base
    }
    var cut = base.lastIndexOf('#')
    while (cut > 0) {
        val candidate = base.substring(0, cut)
        if (validator(candidate)) {
            return candidate
        }
        cut = base.lastIndexOf('#', cut - 1)
    }
    return base
}

private fun isValidVisualImageSrc(src: String): Boolean {
    if (src.isEmpty() || src.length > VISUAL_SRC_MAX_LENGTH) return false
    return isLocalVisualImagePath(src) ||
        isLocalVisualImagePath(stripVisualImageQuery(src, ::isLocalVisualImagePath))
}

private fun isRelativeVisualImagePath(path: String): Boolean {
    if (
        path.isEmpty() ||
        path.hasUnsafeControlOrFormat() ||
        path.contains('?') ||
        hasParentSegment(path) ||
        !IMAGE_EXT_REGEX.containsMatchIn(path)
    ) {
        return false
    }
    return RELATIVE_VISUAL_IMAGE_REGEX.matches(path)
}

private fun normalizeRelativeVisualImageSrc(raw: String): String? {
    if (raw.isEmpty() || raw.length > VISUAL_SRC_MAX_LENGTH) return null
    if (isRelativeVisualImagePath(raw)) return raw
    val stripped = stripVisualImageQuery(raw, ::isRelativeVisualImagePath)
    return stripped.takeIf(::isRelativeVisualImagePath)
}

private fun parseMessageError(raw: Any?): String? = when (raw) {
    is String -> raw.trim().ifEmpty { null }
    is JSONObject -> raw.trimmedText("message")
        ?: raw.trimmedText("reason")
        ?: raw.trimmedText("type")
        ?: raw.trimmedText("code")
    else -> null
}

private fun JSONObject.trimmedText(name: String): String? =
    (opt(name) as? String)?.trim()?.ifEmpty { null }

private fun JSONObject.arraySizeOrCount(arrayKey: String, countKey: String): Int {
    val arr = optJSONArray(arrayKey)
    if (arr != null) return arr.length()
    return optionalNonNegativeInt(countKey) ?: 0
}

private fun JSONObject.optionalInt(name: String): Int? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return exactIntValueOrNull(raw)
}

private fun JSONObject.optionalNonNegativeInt(name: String): Int? =
    optionalInt(name)?.takeIf { it >= 0 }

private fun JSONObject.optionalPositiveInt(name: String): Int? =
    optionalInt(name)?.takeIf { it > 0 }

private fun JSONObject.optionalNonNegativeLong(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return exactNonNegativeLongValueOrNull(raw)
}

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

private fun JSONObject.optionalTimestampMillis(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Number -> exactNonNegativeLongValueOrNull(raw)
        is String -> raw.trim().ifEmpty { null }?.let { text ->
            runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()?.takeIf { it >= 0L }
        }
        else -> null
    }
}

private fun exactIntValueOrNull(raw: Number): Int? = when (raw) {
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

private fun exactNonNegativeLongValueOrNull(raw: Number): Long? = when (raw) {
    is Long -> raw.takeIf { it >= 0L }
    is Int -> raw.takeIf { it >= 0 }?.toLong()
    is Short -> raw.takeIf { it >= 0 }?.toLong()
    is Byte -> raw.takeIf { it >= 0 }?.toLong()
    is BigInteger -> raw.takeIf { it >= BigInteger.ZERO && it <= MAX_LONG_BIG }?.toLong()
    is BigDecimal -> runCatching { raw.longValueExact() }.getOrNull()?.takeIf { it >= 0L }
    is Double -> raw.takeIf {
        it.isFinite() && it >= 0.0 && Math.rint(it) == it && it <= 9_007_199_254_740_991.0
    }?.toLong()
    is Float -> raw.takeIf {
        it.isFinite() && it >= 0f && Math.rint(it.toDouble()) == it.toDouble() && it <= 16_777_216f
    }?.toLong()
    else -> raw.toDouble().takeIf {
        it.isFinite() && it >= 0.0 && Math.rint(it) == it && it <= 9_007_199_254_740_991.0
    }?.toLong()
}
