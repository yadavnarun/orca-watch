package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import org.json.JSONObject

// ---------------------------------------------------------------------------
// Capability constants (verified verbatim against ORCA_SRC)
// ---------------------------------------------------------------------------

internal const val FILES_EXPLORER_MUTATIONS_CAP = "files.mobile-explorer-mutations.v1"
internal const val MOBILE_PROJECT_ADMISSION_CAP = "mobile.project-admission.v1"
internal const val FILES_WRITE_IF_UNCHANGED_CAP = "files.mobile-write-if-unchanged.v1"
internal const val BROWSER_EXPECT_URL_CAP = "browser.expect-url.v1"
internal const val BROWSER_STOP_HARD_RELOAD_CAP = "browser.stop-hard-reload.v1"
internal const val BROWSER_MOBILE_STOP_CAP = "browser.mobile-stop.v1"

// ---------------------------------------------------------------------------
// Private limits & validation sets
// ---------------------------------------------------------------------------

private const val MAX_BROWSER_URL_LEN = 8_192
private const val MAX_BROWSER_VIEWPORT_DIMENSION = 16_384
private const val MIN_BROWSER_VIEWPORT_SCALE = 0.1
private const val MAX_BROWSER_VIEWPORT_SCALE = 5.0
private const val MAX_DISK_SIGNATURE_LEN = 64
private const val COMPOSIO_KEY_HINT_MAX_LEN = 4
private const val MIN_TERMINAL_WAIT_TIMEOUT_MS = 1_000L
private const val MAX_TERMINAL_WAIT_TIMEOUT_MS = 55_000L

internal val PARENT_PATH_SEGMENT_PATTERN = Regex("(?:^|[\\\\/])\\.\\.(?:$|[\\\\/])")
private val GIT_REMOTE_HELPER_PATTERN = Regex("^[a-zA-Z0-9+.-]+::")
private val WINDOWS_DRIVE_PREFIX_PATTERN = Regex("^[A-Za-z]:")
private val WINDOWS_ABS_PATH_PATTERN = Regex("^[A-Za-z]:[\\\\/]")
private val VALID_REPO_KINDS = setOf("git", "folder")
private val VALID_TERMINAL_WAIT_CONDITIONS = setOf("exit", "tui-idle")
private val VALID_DICTATION_MODES = setOf("toggle", "hold")

private val MIN_INT_BIG: BigInteger = BigInteger.valueOf(Int.MIN_VALUE.toLong())
private val MAX_INT_BIG: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())

// ---------------------------------------------------------------------------
// A. browser safe navigation bundle (8 RPCs)
// ---------------------------------------------------------------------------

internal val WEB_URL_SCHEMES = setOf("http", "https")
internal val ENDPOINT_URL_SCHEMES = setOf("http", "https", "ws", "wss")
internal val DIRECT_ENDPOINT_SCHEMES = setOf("ws", "wss")

/**
 * Validates and trims a URL against [allowedSchemes], requiring an absolute non-opaque URI
 * with a non-blank host, valid port, no embedded credentials, no control/format or internal
 * whitespace characters, and length at most [maxLen].
 */
internal fun normalizeSafeUrl(
    raw: String,
    allowedSchemes: Set<String>,
    maxLen: Int = MAX_BROWSER_URL_LEN,
): String? {
    if (raw.hasUnsafeControlOrFormat() || raw.any { it != ' ' && it.isWhitespace() }) return null
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > maxLen || trimmed.any { it.isWhitespace() }) return null
    val uri = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        return null
    }
    if (!uri.isAbsolute || uri.isOpaque) return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
    if (scheme !in allowedSchemes) return null
    if (uri.userInfo != null || uri.rawAuthority?.contains('@') == true) return null
    if (uri.host.isNullOrBlank()) return null
    if (uri.port != -1 && uri.port !in 1..65_535) return null
    return trimmed
}

/**
 * Validates and trims a browser navigation URL for safe remote use.
 *
 * Allows only `http`/`https` URLs with a non-blank host (and `about:blank` when requested).
 * Rejects control characters, whitespace-only input, embedded credentials, non-web schemes
 * (`file:`, `javascript:`, `data:`, `blob:`, `ftp:`, `chrome:`, `orca:`), relative paths,
 * invalid ports, and URLs longer than 8192 characters.
 */
fun normalizeSafeBrowserUrl(raw: String, allowAboutBlank: Boolean = false): String? {
    if (raw.hasUnsafeControlOrFormat() || raw.any { it != ' ' && it.isWhitespace() }) return null
    val trimmed = raw.trim()
    if (allowAboutBlank && trimmed.equals("about:blank", ignoreCase = true)) {
        return "about:blank"
    }
    return normalizeSafeUrl(trimmed, WEB_URL_SCHEMES, maxLen = MAX_BROWSER_URL_LEN)
}

/** Page snapshot returned by `browser.{back,forward,reload,stop,goto}`. */
data class BrowserPageResult(
    val url: String,
    val title: String,
) {
    companion object {
        fun parse(json: JSONObject): BrowserPageResult? {
            val rawUrl = (json.opt("url") as? String) ?: return null
            if (rawUrl.hasUnsafeControlOrFormat() || rawUrl.any { it != ' ' && it.isWhitespace() }) return null
            val trimmedUrl = rawUrl.trim()
            val url = if (trimmedUrl.isEmpty()) {
                ""
            } else {
                normalizeSafeBrowserUrl(trimmedUrl, allowAboutBlank = true) ?: return null
            }
            val title = (json.opt("title") as? String)?.trim().orEmpty()
            return BrowserPageResult(url = url, title = title)
        }
    }
}

/** Created page identity returned by `browser.tabCreate`. */
data class BrowserTabCreatedResult(
    val browserPageId: String,
    val frameSeq: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): BrowserTabCreatedResult? {
            val browserPageId = json.trimmedText("browserPageId") ?: return null
            return BrowserTabCreatedResult(
                browserPageId = browserPageId,
                frameSeq = json.optionalNonNegativeInt("frameSeq"),
            )
        }
    }
}

/** Dialog dismissal outcome returned by `browser.dialogDismiss`. */
data class BrowserDialogDismissResult(
    val accepted: Boolean,
    val browserPageId: String? = null,
    val checkedUrl: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): BrowserDialogDismissResult? {
            val accepted = json.optionalStrictBoolean("accepted") ?: return null
            return BrowserDialogDismissResult(
                accepted = accepted,
                browserPageId = json.trimmedText("browserPageId"),
                checkedUrl = (json.opt("checkedUrl") as? String)
                    ?.let { normalizeSafeBrowserUrl(it, allowAboutBlank = true) },
            )
        }
    }
}

/** Viewport state or reset acknowledgment returned by `browser.viewport`. */
data class BrowserViewportResult(
    val width: Int? = null,
    val height: Int? = null,
    val deviceScaleFactor: Double? = null,
    val mobile: Boolean? = null,
    val reset: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BrowserViewportResult? {
            if (json.optionalStrictBoolean("reset") == true) {
                return BrowserViewportResult(reset = true)
            }
            val width = json.optionalInt("width")?.takeIf { it > 0 } ?: return null
            val height = json.optionalInt("height")?.takeIf { it > 0 } ?: return null
            val deviceScaleFactor = json.optionalFiniteDouble("deviceScaleFactor")?.takeIf { it > 0.0 }
            val mobile = json.optionalStrictBoolean("mobile")
            return BrowserViewportResult(
                width = width,
                height = height,
                deviceScaleFactor = deviceScaleFactor,
                mobile = mobile,
                reset = false,
            )
        }
    }
}

fun buildBrowserTargetParams(
    worktree: String? = null,
    page: String? = null,
    expectUrl: String? = null,
): JSONObject? {
    val params = JSONObject()
    worktree?.trim()?.ifEmpty { null }?.let { params.put("worktree", it) }
    page?.trim()?.ifEmpty { null }?.let { params.put("page", it) }
    if (expectUrl != null) {
        val safeExpectUrl = normalizeSafeBrowserUrl(expectUrl, allowAboutBlank = true) ?: return null
        params.put("expectUrl", safeExpectUrl)
    }
    return params
}

fun buildBrowserReloadParams(
    worktree: String? = null,
    page: String? = null,
    expectUrl: String? = null,
    ignoreCache: Boolean = false,
): JSONObject? {
    val params = buildBrowserTargetParams(worktree = worktree, page = page, expectUrl = expectUrl)
        ?: return null
    if (ignoreCache) {
        params.put("ignoreCache", true)
    }
    return params
}

fun buildBrowserGotoParams(
    url: String,
    worktree: String? = null,
    page: String? = null,
    expectUrl: String? = null,
): JSONObject? {
    val safeUrl = normalizeSafeBrowserUrl(url, allowAboutBlank = false) ?: return null
    val params = buildBrowserTargetParams(worktree = worktree, page = page, expectUrl = expectUrl)
        ?: return null
    params.put("url", safeUrl)
    return params
}

fun buildBrowserTabCreateParams(
    url: String? = null,
    worktree: String? = null,
    profileId: String? = null,
    activate: Boolean = true,
): JSONObject? {
    val params = JSONObject()
    if (url != null) {
        val safeUrl = normalizeSafeBrowserUrl(url, allowAboutBlank = true) ?: return null
        params.put("url", safeUrl)
    }
    worktree?.trim()?.ifEmpty { null }?.let { params.put("worktree", it) }
    profileId?.trim()?.ifEmpty { null }?.let { params.put("profileId", it) }
    params.put("activate", activate)
    // Always keep tab activation scoped to the calling device.
    params.put("navigation", "caller")
    return params
}

fun buildBrowserViewportParams(
    worktree: String? = null,
    page: String? = null,
    width: Int? = null,
    height: Int? = null,
    deviceScaleFactor: Double? = null,
    mobile: Boolean? = null,
    reset: Boolean = false,
): JSONObject? {
    val params = buildBrowserTargetParams(worktree = worktree, page = page) ?: return null
    if (reset) {
        params.put("reset", true)
        return params
    }
    if (width == null || width !in 1..MAX_BROWSER_VIEWPORT_DIMENSION) return null
    if (height == null || height !in 1..MAX_BROWSER_VIEWPORT_DIMENSION) return null
    if (deviceScaleFactor != null) {
        if (
            !deviceScaleFactor.isFinite() ||
            deviceScaleFactor < MIN_BROWSER_VIEWPORT_SCALE ||
            deviceScaleFactor > MAX_BROWSER_VIEWPORT_SCALE
        ) {
            return null
        }
        params.put("deviceScaleFactor", deviceScaleFactor)
    }
    params.put("width", width)
    params.put("height", height)
    if (mobile != null) {
        params.put("mobile", mobile)
    }
    return params
}

// ---------------------------------------------------------------------------
// B. repo safe remaining (3 RPCs)
// ---------------------------------------------------------------------------

/** Result parsed from `repo.checkCloneTarget` (unwraps `target` envelope when present). */
data class CloneTargetCheckResult(
    val status: String,
    val folderName: String,
    val existingDirectory: Boolean = false,
    val reason: String? = null,
    val suggestedFolderName: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): CloneTargetCheckResult? {
            val target = json.optJSONObject("target") ?: json
            val status = target.trimmedText("status") ?: return null
            val folderName = target.trimmedText("folderName") ?: return null
            return CloneTargetCheckResult(
                status = status,
                folderName = folderName,
                existingDirectory = target.optionalStrictBoolean("existingDirectory") == true,
                reason = target.trimmedText("reason"),
                suggestedFolderName = target.trimmedText("suggestedFolderName"),
            )
        }
    }
}

fun buildCheckCloneTargetParams(
    url: String,
    destination: String,
    folderName: String? = null,
): JSONObject? {
    if (url.hasUnsafeControlOrFormat() || destination.hasUnsafeControlOrFormat()) return null
    val cleanUrl = url.trim()
    if (cleanUrl.isEmpty()) return null
    if (cleanUrl.startsWith('-') || GIT_REMOTE_HELPER_PATTERN.containsMatchIn(cleanUrl)) return null
    val lowerUrl = cleanUrl.lowercase(Locale.ROOT)
    if (lowerUrl.startsWith("file:")) return null
    val cleanDestination = destination.trim()
    if (
        cleanDestination.isEmpty() ||
        PARENT_PATH_SEGMENT_PATTERN.containsMatchIn(cleanDestination) ||
        (!cleanDestination.startsWith('/') && !WINDOWS_ABS_PATH_PATTERN.containsMatchIn(cleanDestination))
    ) {
        return null
    }
    val params = JSONObject()
        .put("url", cleanUrl)
        .put("destination", cleanDestination)
    if (folderName != null) {
        if (folderName.hasUnsafeControlOrFormat()) return null
        val cleanFolder = folderName.trim()
        if (cleanFolder.isNotEmpty()) {
            if (!isSafeSinglePathName(cleanFolder)) return null
            params.put("folderName", cleanFolder)
        }
    }
    return params
}

/** Result parsed from `repo.add` and `repo.create`, including `repo.create` data-returned errors. */
data class RepoAdmissionResult(
    val ok: Boolean,
    val repoId: String? = null,
    val displayName: String? = null,
    val path: String? = null,
    val error: String? = null,
    val errorCode: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): RepoAdmissionResult? {
            val error = json.trimmedText("error")
            val errorCode = json.trimmedText("errorCode")
            if (error != null || json.optionalStrictBoolean("ok") == false) {
                val detail = json.trimmedText("errorDetail")
                return RepoAdmissionResult(
                    ok = false,
                    error = error ?: detail ?: errorCode,
                    errorCode = errorCode,
                )
            }
            val repo = json.optJSONObject("repo") ?: json.takeIf { it.has("id") } ?: return null
            val repoId = repo.trimmedText("id") ?: return null
            return RepoAdmissionResult(
                ok = true,
                repoId = repoId,
                displayName = repo.trimmedText("displayName"),
                path = repo.trimmedText("path"),
            )
        }
    }
}

fun buildRepoAddParams(
    path: String,
    kind: String? = null,
    displayName: String? = null,
): JSONObject? {
    if (path.hasUnsafeControlOrFormat()) return null
    val cleanPath = path.trim()
    if (cleanPath.isEmpty() || PARENT_PATH_SEGMENT_PATTERN.containsMatchIn(cleanPath)) return null
    val params = JSONObject().put("path", cleanPath)
    if (kind != null) {
        val cleanKind = kind.trim().lowercase(Locale.ROOT)
        if (cleanKind !in VALID_REPO_KINDS) return null
        params.put("kind", cleanKind)
    }
    if (displayName != null) {
        if (displayName.hasUnsafeControlOrFormat()) return null
        displayName.trim().ifEmpty { null }?.let { params.put("displayName", it) }
    }
    return params
}

fun buildRepoCreateParams(
    parentPath: String,
    name: String,
    kind: String? = null,
): JSONObject? {
    if (parentPath.hasUnsafeControlOrFormat() || name.hasUnsafeControlOrFormat()) return null
    val cleanParent = parentPath.trim()
    if (cleanParent.isEmpty() || PARENT_PATH_SEGMENT_PATTERN.containsMatchIn(cleanParent)) return null
    val cleanName = name.trim()
    if (!isSafeSinglePathName(cleanName)) return null
    val params = JSONObject()
        .put("parentPath", cleanParent)
        .put("name", cleanName)
    if (kind != null) {
        val cleanKind = kind.trim().lowercase(Locale.ROOT)
        if (cleanKind !in VALID_REPO_KINDS) return null
        params.put("kind", cleanKind)
    }
    return params
}

// ---------------------------------------------------------------------------
// C. files.writeIfUnchanged (1 RPC)
// ---------------------------------------------------------------------------

/**
 * Dual 32-bit FNV-1a disk baseline signature over UTF-16 code units, matching
 * `ORCA_SRC/src/shared/file-write/disk-baseline-signature.ts` verbatim.
 */
fun diskBaselineSignature(content: String): String {
    var hashA = 2166136261u
    var hashB = 84696351u
    for (i in 0 until content.length) {
        val code = content[i].code.toUInt()
        hashA = (hashA xor code) * 16777619u
        hashB = (hashB xor code) * 1099511627u
    }
    return "${hashA.toString(16)}-${hashB.toString(16)}-${content.length.toString(16)}"
}

/** Result parsed from `files.writeIfUnchanged`, mirroring `parseFileWriteResult` in `ORCA_SRC`. */
data class FileWriteIfUnchangedResult(
    val ok: Boolean,
    val unchanged: Boolean = false,
    val diskConflict: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): FileWriteIfUnchangedResult {
            val ok = json.optionalStrictBoolean("ok")
            if (ok == false) {
                val rawConflict = json.trimmedText("diskConflict")
                val conflict = if (rawConflict == "missing" || rawConflict == "not-utf8") {
                    rawConflict
                } else {
                    "changed"
                }
                return FileWriteIfUnchangedResult(ok = false, unchanged = false, diskConflict = conflict)
            }
            val unchanged = ok == true && json.optionalStrictBoolean("unchanged") == true
            return FileWriteIfUnchangedResult(ok = true, unchanged = unchanged, diskConflict = null)
        }
    }
}

fun buildWriteIfUnchangedParams(
    worktree: String,
    relativePath: String,
    content: String,
    expectedSignature: String,
): JSONObject? {
    if (worktree.hasUnsafeControlOrFormat() || expectedSignature.hasUnsafeControlOrFormat()) return null
    val cleanWorktree = worktree.trim()
    if (cleanWorktree.isEmpty()) return null
    val cleanRelativePath = cleanSafeRelativePath(relativePath) ?: return null
    val cleanSignature = expectedSignature.trim()
    if (cleanSignature.isEmpty() || cleanSignature.length > MAX_DISK_SIGNATURE_LEN) {
        return null
    }
    val precondition = JSONObject()
        .put("expectedSignature", cleanSignature)
        .put("allowMissing", false)
        .put("requireLosslessUtf8", true)
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("relativePath", cleanRelativePath)
        .put("content", content)
        .put("diskPrecondition", precondition)
}

// ---------------------------------------------------------------------------
// D. Hidden safe trio: bots.composio.key, terminal.wait, speech.dictation.setup
// ---------------------------------------------------------------------------

/** Safe metadata parsed from `bots.composio.key`; never reads secret key values. */
data class BotComposioKeyInfo(
    val keyState: String,
    val hint: String? = null,
    val eventsProject: String? = null,
    val eventsHere: Boolean = false,
    val eventsElsewhere: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): BotComposioKeyInfo? {
            val keyState = json.trimmedText("key") ?: return null
            val hint = json.trimmedText("hint")?.takeLast(COMPOSIO_KEY_HINT_MAX_LEN)
            val events = json.optJSONObject("events")
            return BotComposioKeyInfo(
                keyState = keyState,
                hint = hint,
                eventsProject = events?.trimmedText("project"),
                eventsHere = events?.optionalStrictBoolean("here") == true,
                eventsElsewhere = events?.optionalStrictBoolean("elsewhere") == true,
            )
        }
    }
}

/** Result parsed from `terminal.wait` (unwraps `wait` envelope when present). */
data class TerminalWaitResult(
    val handle: String?,
    val condition: String?,
    val satisfied: Boolean,
    val status: String,
    val exitCode: Int? = null,
    val exitCause: String? = null,
    val blockedReason: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalWaitResult? {
            val target = json.optJSONObject("wait") ?: json
            val satisfied = target.optionalStrictBoolean("satisfied") ?: return null
            val status = target.trimmedText("status") ?: return null
            return TerminalWaitResult(
                handle = target.trimmedText("handle"),
                condition = target.trimmedText("condition"),
                satisfied = satisfied,
                status = status,
                exitCode = target.optionalInt("exitCode"),
                exitCause = parseExitCause(target.opt("exitCause")),
                blockedReason = target.trimmedText("blockedReason"),
            )
        }
    }
}

fun buildTerminalWaitParams(
    terminal: String,
    condition: String,
    timeoutMs: Long = 45_000L,
    expectedIncarnationId: String? = null,
): JSONObject? {
    if (terminal.hasUnsafeControlOrFormat() || (expectedIncarnationId != null && expectedIncarnationId.hasUnsafeControlOrFormat())) {
        return null
    }
    val cleanTerminal = terminal.trim()
    if (cleanTerminal.isEmpty()) return null
    val cleanCondition = condition.trim()
    if (cleanCondition !in VALID_TERMINAL_WAIT_CONDITIONS) return null
    val clampedTimeoutMs = timeoutMs.coerceIn(MIN_TERMINAL_WAIT_TIMEOUT_MS, MAX_TERMINAL_WAIT_TIMEOUT_MS)
    val params = JSONObject()
        .put("terminal", cleanTerminal)
        .put("for", cleanCondition)
        .put("timeoutMs", clampedTimeoutMs)
    expectedIncarnationId?.trim()?.ifEmpty { null }?.let {
        params.put("expectedIncarnationId", it)
    }
    return params
}

/** Builds params for `speech.dictation.setup`; returns `null` if no field is set or mode is invalid. */
fun buildSpeechDictationSetupParams(
    enabled: Boolean? = null,
    modelId: String? = null,
    dictationMode: String? = null,
    dictationHoldToRecord: Boolean? = null,
    locale: String? = null,
): JSONObject? {
    if ((modelId != null && modelId.hasUnsafeControlOrFormat()) || (locale != null && locale.hasUnsafeControlOrFormat())) {
        return null
    }
    val params = JSONObject()
    if (enabled != null) {
        params.put("enabled", enabled)
    }
    modelId?.trim()?.ifEmpty { null }?.let { params.put("modelId", it) }
    if (dictationMode != null) {
        val cleanMode = dictationMode.trim()
        if (cleanMode !in VALID_DICTATION_MODES) return null
        params.put("dictationMode", cleanMode)
    }
    if (dictationHoldToRecord != null) {
        params.put("dictationHoldToRecord", dictationHoldToRecord)
    }
    locale?.trim()?.ifEmpty { null }?.let { params.put("locale", it) }
    return if (params.length() == 0) null else params
}

// ---------------------------------------------------------------------------
// File-private JSON and validation helpers
// ---------------------------------------------------------------------------

internal fun Char.isUnsafeControlOrFormat(): Boolean =
    isISOControl() || Character.getType(this) == Character.FORMAT.toInt()

internal fun String.hasUnsafeControlOrFormat(): Boolean =
    any { it.isUnsafeControlOrFormat() }

private fun isSafeSinglePathName(name: String): Boolean =
    name.isNotEmpty() &&
        !name.hasUnsafeControlOrFormat() &&
        !name.contains('/') &&
        !name.contains('\\') &&
        name != "." &&
        name != ".."

internal fun cleanSafeRelativePath(path: String): String? {
    if (path.hasUnsafeControlOrFormat()) return null
    val clean = path.trim()
    if (
        clean.isEmpty() ||
        clean.startsWith('/') ||
        clean.startsWith('\\') ||
        WINDOWS_DRIVE_PREFIX_PATTERN.containsMatchIn(clean) ||
        PARENT_PATH_SEGMENT_PATTERN.containsMatchIn(clean)
    ) {
        return null
    }
    return clean
}

private fun parseExitCause(raw: Any?): String? = when (raw) {
    is String -> raw.trim().ifEmpty { null }
    is JSONObject -> {
        val kind = raw.trimmedText("kind") ?: return null
        raw.trimmedText("reason")?.let { "$kind:$it" } ?: kind
    }
    else -> null
}

private fun JSONObject.trimmedText(name: String): String? =
    (opt(name) as? String)?.trim()?.ifEmpty { null }

private fun JSONObject.optionalStrictBoolean(name: String): Boolean? =
    opt(name) as? Boolean

private fun JSONObject.optionalFiniteDouble(name: String): Double? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return raw.toDouble().takeIf { it.isFinite() }
}

private fun JSONObject.optionalInt(name: String): Int? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return exactIntOrNull(raw)
}

private fun JSONObject.optionalNonNegativeInt(name: String): Int? =
    optionalInt(name)?.takeIf { it >= 0 }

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
