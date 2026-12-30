package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// 1. Round 99 capability, limit, regex, and feature interaction constants
// ---------------------------------------------------------------------------

internal const val SESSION_TERMINAL_SCROLLBACK_CAP = "session.terminal-scrollback-read.v1"
internal const val SESSION_TAB_CLOSE_FORCE_CAP = "session-tabs.close-force.v1"
internal const val HOST_NOTIFICATION_SETTINGS_CAP = "settings.host-notification-settings.v1"
internal const val GOOGLE_CONNECT_CAP = "google.connect.v1"
internal const val GOOGLE_BOT_ACCOUNTS_CAP = "google.botAccounts.v1"
internal const val MOBILE_MARKDOWN_EDIT_MAX_BYTES = 262_144
internal val SCROLLBACK_REF_PATTERN = Regex("^v1-[0-9a-f]{32}$")
internal const val FEATURE_INTERACTION_TERMINAL_TABS = "terminal-tabs"
internal const val FEATURE_INTERACTION_QUICK_COMMANDS = "quick-commands"
internal const val FEATURE_INTERACTION_USAGE_TRACKING = "usage-tracking"
internal const val FEATURE_INTERACTION_WORKSPACE_AGENT_SESSIONS = "workspace-agent-sessions"
internal const val FEATURE_INTERACTION_MOBILE_PAIRING = "mobile-pairing"

// ---------------------------------------------------------------------------
// 2. markdown.saveTab
// ---------------------------------------------------------------------------

/** Save reply parsed from `markdown.saveTab`. */
data class MarkdownSaveTabResult(
    val tabId: String,
    val version: String,
    val isDirty: Boolean,
    val content: String,
) {
    companion object {
        fun parse(json: JSONObject): MarkdownSaveTabResult? {
            val tabId = json.trimmedText("tabId") ?: return null
            val version = json.trimmedText("version")
                ?: json.opt("version")?.takeIf {
                    it is Number && (
                        it is Byte || it is Short || it is Int || it is Long ||
                            it is BigInteger || it is BigDecimal || it.toDouble().isFinite()
                        )
                }?.toString()
                ?: return null
            val content = json.opt("content") as? String ?: return null
            return MarkdownSaveTabResult(
                tabId = tabId,
                version = version,
                isDirty = json.opt("isDirty") == true,
                content = content,
            )
        }
    }
}

/**
 * Builds strict params matching `SaveMarkdownTab` for `markdown.saveTab`.
 *
 * Returns `null` if [worktree], [tabId], or [baseVersion] is blank, or if [content] exceeds
 * [MOBILE_MARKDOWN_EDIT_MAX_BYTES] UTF-8 bytes.
 */
fun buildMarkdownSaveTabParams(
    worktree: String,
    tabId: String,
    baseVersion: String,
    content: String,
): JSONObject? {
    if (worktree.hasUnsafeControlOrFormat() || tabId.hasUnsafeControlOrFormat() || baseVersion.hasUnsafeControlOrFormat()) {
        return null
    }
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanTabId = tabId.trim().ifEmpty { return null }
    val cleanBaseVersion = baseVersion.trim().ifEmpty { return null }
    if (cleanWorktree.length > MAX_WORKTREE_PATH_LEN || cleanTabId.length > MAX_TAB_ID_LEN || cleanBaseVersion.length > MAX_VERSION_LEN) {
        return null
    }
    if (!isWithinUtf8ByteLimit(content, MOBILE_MARKDOWN_EDIT_MAX_BYTES)) return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("tabId", cleanTabId)
        .put("baseVersion", cleanBaseVersion)
        .put("content", content)
}

// ---------------------------------------------------------------------------
// 3. orchestration.workerChatTouch / workerTerminalUserInput
// ---------------------------------------------------------------------------

/** Reply parsed from `orchestration.workerChatTouch` and `orchestration.workerTerminalUserInput`. */
data class WorkerTouchResult(
    val changed: Int,
) {
    companion object {
        fun parse(json: JSONObject): WorkerTouchResult? {
            val changed = json.optionalNonNegativeInt("changed") ?: return null
            return WorkerTouchResult(changed = changed)
        }
    }
}

/**
 * Builds params matching `OrchestrationWorkerSubjectParams`.
 *
 * Requires at least one non-blank identifier among [paneKey], [sessionId], and [terminal].
 */
fun buildWorkerSubjectParams(
    paneKey: String? = null,
    sessionId: String? = null,
    terminal: String? = null,
): JSONObject? {
    val cleanPaneKey = paneKey?.trim()?.ifEmpty { null }
    val cleanSessionId = sessionId?.trim()?.ifEmpty { null }
    val cleanTerminal = terminal?.trim()?.ifEmpty { null }
    if (cleanPaneKey == null && cleanSessionId == null && cleanTerminal == null) return null
    return JSONObject().apply {
        if (cleanPaneKey != null) put("paneKey", cleanPaneKey)
        if (cleanSessionId != null) put("sessionId", cleanSessionId)
        if (cleanTerminal != null) put("terminal", cleanTerminal)
    }
}

// ---------------------------------------------------------------------------
// 4. nativeChat.{readSession,subscribe}
// ---------------------------------------------------------------------------

private const val MOBILE_NATIVE_CHAT_MAX_WINDOW = 2000

/** Compact transcript row parsed from `nativeChat.readSession` and `nativeChat.subscribe`. */
data class NativeChatTranscriptMessage(
    val id: String,
    val role: String,
    val text: String,
    val toolNames: List<String> = emptyList(),
    val timestamp: Long? = null,
    val transcriptOrder: Long? = null,
) {
    companion object {
        fun parse(json: JSONObject): NativeChatTranscriptMessage? {
            val id = json.trimmedText("id") ?: return null
            val role = json.trimmedText("role") ?: return null
            val blocks = json.optJSONArray("blocks").objects()
            val textParts = ArrayList<String>()
            val toolNames = ArrayList<String>()
            for (block in blocks) {
                when (block.trimmedText("type")) {
                    "text" -> {
                        val value = (block.opt("text") as? String)?.trim()?.ifEmpty { null }
                        if (value != null) textParts.add(value)
                    }
                    "tool-call" -> {
                        val name = block.trimmedText("name")
                        if (name != null) toolNames.add(name)
                    }
                }
            }
            val text = if (textParts.isNotEmpty()) {
                textParts.joinToString("\n")
            } else {
                json.trimmedText("text").orEmpty()
            }
            return NativeChatTranscriptMessage(
                id = id,
                role = role,
                text = text,
                toolNames = toolNames,
                timestamp = json.optionalNonNegativeLong("timestamp"),
                transcriptOrder = json.optionalNonNegativeLong("transcriptOrder"),
            )
        }
    }
}

/** One page of transcript history parsed from `nativeChat.readSession` or stream frames. */
data class NativeChatTranscriptPage(
    val messages: List<NativeChatTranscriptMessage>,
    val hasMore: Boolean,
    val beforeOffset: Int,
    val lifecycleState: String? = null,
    val lifecycleTurnId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): NativeChatTranscriptPage? {
            val rawMessages = json.optJSONArray("messages") ?: return null
            val lifecycle = json.optJSONObject("lifecycle")
            return NativeChatTranscriptPage(
                messages = rawMessages.objects().mapNotNull(NativeChatTranscriptMessage::parse),
                hasMore = json.opt("hasMore") == true,
                beforeOffset = json.optionalNonNegativeInt("beforeOffset") ?: 0,
                lifecycleState = lifecycle?.trimmedText("state"),
                lifecycleTurnId = lifecycle?.trimmedText("turnId"),
            )
        }
    }
}

/** Stream frame emitted by `nativeChat.subscribe`. */
sealed class NativeChatTranscriptEvent {
    data class Snapshot(
        val page: NativeChatTranscriptPage,
        val pending: Boolean = false,
        val resumed: Boolean = false,
        val error: String? = null,
    ) : NativeChatTranscriptEvent()

    data class Replacement(
        val page: NativeChatTranscriptPage,
    ) : NativeChatTranscriptEvent()

    data class Appended(
        val messages: List<NativeChatTranscriptMessage>,
        val lifecycleState: String? = null,
        val lifecycleTurnId: String? = null,
    ) : NativeChatTranscriptEvent()

    data object End : NativeChatTranscriptEvent()

    companion object {
        fun parse(json: JSONObject): NativeChatTranscriptEvent? = when (json.trimmedText("type")) {
            "snapshot" -> {
                val lifecycle = json.optJSONObject("lifecycle")
                val page = NativeChatTranscriptPage.parse(json) ?: NativeChatTranscriptPage(
                    messages = emptyList(),
                    hasMore = false,
                    beforeOffset = 0,
                    lifecycleState = lifecycle?.trimmedText("state"),
                    lifecycleTurnId = lifecycle?.trimmedText("turnId"),
                )
                Snapshot(
                    page = page,
                    pending = json.opt("pending") == true,
                    resumed = json.opt("resumed") == true,
                    error = json.trimmedText("error"),
                )
            }
            "replacement" -> NativeChatTranscriptPage.parse(json)?.let(::Replacement)
            "appended" -> {
                val lifecycle = json.optJSONObject("lifecycle")
                Appended(
                    messages = json.optJSONArray("messages")
                        .objects()
                        .mapNotNull(NativeChatTranscriptMessage::parse),
                    lifecycleState = lifecycle?.trimmedText("state"),
                    lifecycleTurnId = lifecycle?.trimmedText("turnId"),
                )
            }
            "end" -> End
            else -> null
        }
    }
}

/** Builds params matching `NativeChatSession` for `nativeChat.readSession` / `subscribe`. */
fun buildNativeChatSessionParams(
    agent: String,
    sessionId: String,
    limit: Int = 40,
    transcriptPath: String? = null,
    beforeOffset: Int? = null,
): JSONObject? {
    if (agent.hasUnsafeControlOrFormat() || sessionId.hasUnsafeControlOrFormat()) return null
    if (transcriptPath != null && transcriptPath.hasUnsafeControlOrFormat()) return null
    val cleanAgent = agent.trim().ifEmpty { return null }
    val cleanSessionId = sessionId.trim().ifEmpty { return null }
    if (cleanAgent.length > MAX_AGENT_NAME_LEN || cleanSessionId.length > MAX_SESSION_ID_LEN) return null
    if (beforeOffset != null && beforeOffset < 0) return null
    val clampedLimit = limit.coerceIn(1, MOBILE_NATIVE_CHAT_MAX_WINDOW)
    val cleanTranscriptPath = transcriptPath?.trim()?.ifEmpty { null }
    if (cleanTranscriptPath != null && cleanTranscriptPath.length > MAX_WORKTREE_PATH_LEN) return null
    return JSONObject()
        .put("agent", cleanAgent)
        .put("sessionId", cleanSessionId)
        .put("limit", clampedLimit)
        .apply {
            if (cleanTranscriptPath != null) put("transcriptPath", cleanTranscriptPath)
            if (beforeOffset != null) put("beforeOffset", beforeOffset)
        }
}

// ---------------------------------------------------------------------------
// 5. settings.*
// ---------------------------------------------------------------------------

private val VALID_BOT_FOLLOW_UPS = setOf("queue", "steer")
private val VALID_PR_AUTO_REFRESH_CADENCES = setOf("default", "reduced", "minimal", "off")
private const val MAX_WORKTREE_PATH_LEN = 4096
private const val MAX_TAB_ID_LEN = 512
private const val MAX_VERSION_LEN = 512
private const val MAX_AGENT_NAME_LEN = 256
private const val MAX_SESSION_ID_LEN = 512
private const val MAX_SHELL_LEN = 256
private const val MAX_REPO_ID_LEN = 256
private const val MAX_QUICK_COMMAND_ID_LEN = 80
private const val MAX_QUICK_COMMAND_LABEL_LEN = 80
private const val MAX_QUICK_COMMAND_TEXT_LEN = 4000
private const val MAX_QUICK_COMMAND_REPO_ID_LEN = 200
private const val MAX_NATIVE_CHAT_OPTION_PICKS = 8
private const val MAX_NATIVE_CHAT_OPTION_VALUE_LEN = 512
private val STRING_NATIVE_CHAT_OPTION_IDS = setOf("model", "effort", "serviceTier")
private val BOOLEAN_NATIVE_CHAT_OPTION_IDS = setOf("fastMode", "thinking")

/** Safe subset of `HostNotificationSettingsUpdate` for `settings.update`. */
data class HostNotificationSettingsPatch(
    val enabled: Boolean? = null,
    val agentTaskComplete: Boolean? = null,
    val agentNeedsInput: Boolean? = null,
    val terminalBell: Boolean? = null,
)

/** Strictly allowlisted patch for `settings.update`. */
data class SettingsUpdatePatch(
    val botsEnabled: Boolean? = null,
    val compactWorktreeCards: Boolean? = null,
    val nativeChatResumeWorkOnRestart: Boolean? = null,
    val botFollowUps: String? = null,
    val prAutoRefresh: String? = null,
    val hostNotifications: HostNotificationSettingsPatch? = null,
) {
    /**
     * Serializes only safe keys permitted for watch/mobile writes.
     *
     * Omits `hostNotifications` unless [allowHostNotifications] is `true` and at least one flag is set.
     */
    fun toJson(allowHostNotifications: Boolean): JSONObject {
        val json = JSONObject()
        botsEnabled?.let { json.put("botsEnabled", it) }
        compactWorktreeCards?.let { json.put("compactWorktreeCards", it) }
        nativeChatResumeWorkOnRestart?.let { json.put("nativeChatResumeWorkOnRestart", it) }
        botFollowUps?.trim()?.takeIf { it in VALID_BOT_FOLLOW_UPS }?.let {
            json.put("botFollowUps", it)
        }
        prAutoRefresh?.trim()?.takeIf { it in VALID_PR_AUTO_REFRESH_CADENCES }?.let {
            json.put("prAutoRefresh", it)
        }
        if (allowHostNotifications && hostNotifications != null) {
            val nested = JSONObject()
            hostNotifications.enabled?.let { nested.put("enabled", it) }
            hostNotifications.agentTaskComplete?.let { nested.put("agentTaskComplete", it) }
            hostNotifications.agentNeedsInput?.let { nested.put("agentNeedsInput", it) }
            hostNotifications.terminalBell?.let { nested.put("terminalBell", it) }
            if (nested.length() > 0) {
                json.put("hostNotifications", nested)
            }
        }
        return json
    }
}

/** Reply parsed from `settings.update`. */
data class SettingsUpdateResult(
    val settingsJson: JSONObject,
    val botsBlockedByTeam: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): SettingsUpdateResult {
            val settingsJson = json.optJSONObject("settings") ?: json
            val botsBlockedByTeam = json.opt("botsBlockedByTeam") == true ||
                settingsJson.opt("botsBlockedByTeam") == true
            return SettingsUpdateResult(
                settingsJson = settingsJson,
                botsBlockedByTeam = botsBlockedByTeam,
            )
        }
    }
}

/**
 * Builds strict `"upsert"` params for `settings.updateTerminalQuickCommands`.
 *
 * Never emits `"delete"`. Enforces non-blank [id], [label], [command] and bounds
 * `id <= 80`, `label <= 80`, `command <= 4000`, `repoId <= 200`.
 */
fun buildUpsertTerminalQuickCommandParams(
    id: String,
    label: String,
    command: String,
    appendEnter: Boolean = true,
    repoId: String? = null,
): JSONObject? {
    if (id.hasUnsafeControlOrFormat() || label.hasUnsafeControlOrFormat()) return null
    if (command.any { it.isUnsafeControlOrFormat() && it != '\n' && it != '\t' }) return null
    if (repoId != null && repoId.hasUnsafeControlOrFormat()) return null
    val cleanId = id.trim().ifEmpty { return null }
    val cleanLabel = label.trim().ifEmpty { return null }
    val cleanCommand = command.trim().ifEmpty { return null }
    if (cleanId.length > MAX_QUICK_COMMAND_ID_LEN) return null
    if (cleanLabel.length > MAX_QUICK_COMMAND_LABEL_LEN) return null
    if (cleanCommand.length > MAX_QUICK_COMMAND_TEXT_LEN) return null
    val cleanRepoId = repoId?.trim()?.ifEmpty { null }
    if (cleanRepoId != null && cleanRepoId.length > MAX_QUICK_COMMAND_REPO_ID_LEN) return null
    val scope = if (cleanRepoId != null) {
        JSONObject().put("type", "repo").put("repoId", cleanRepoId)
    } else {
        JSONObject().put("type", "global")
    }
    val commandJson = JSONObject()
        .put("id", cleanId)
        .put("label", cleanLabel)
        .put("action", "terminal-command")
        .put("command", cleanCommand)
        .put("appendEnter", appendEnter)
        .put("scope", scope)
    val mutation = JSONObject()
        .put("type", "upsert")
        .put("command", commandJson)
    return JSONObject().put("mutation", mutation)
}

/** One option pick for `settings.mutateNativeChatSessionOptions`. */
data class NativeChatOptionPick(
    val optionId: String,
    val modelId: String,
    val stringValue: String? = null,
    val boolValue: Boolean? = null,
    val adoptModelAsLaunchDefault: Boolean = false,
)

/**
 * Builds strict `"apply-picks"` params for `settings.mutateNativeChatSessionOptions`.
 *
 * Requires 1..8 valid picks where `model|effort|serviceTier` carry a non-blank string value
 * (<= 512 chars) and `fastMode|thinking` carry a boolean value.
 */
fun buildMutateNativeChatSessionOptionsParams(
    agent: String,
    sessionId: String?,
    picks: List<NativeChatOptionPick>,
): JSONObject? {
    val cleanAgent = agent.trim().ifEmpty { return null }
    if (picks.isEmpty() || picks.size > MAX_NATIVE_CHAT_OPTION_PICKS) return null
    val cleanSessionId = sessionId?.trim()?.ifEmpty { null }
    if (cleanSessionId != null && cleanSessionId.length > MAX_NATIVE_CHAT_OPTION_VALUE_LEN) return null
    val picksJson = JSONArray()
    for (pick in picks) {
        val cleanOptionId = pick.optionId.trim()
        val cleanModelId = pick.modelId.trim()
        if (cleanModelId.isEmpty() || cleanModelId.length > MAX_NATIVE_CHAT_OPTION_VALUE_LEN) {
            return null
        }
        val item = JSONObject()
            .put("optionId", cleanOptionId)
            .put("modelId", cleanModelId)
        when (cleanOptionId) {
            in STRING_NATIVE_CHAT_OPTION_IDS -> {
                if (pick.boolValue != null) return null
                val cleanValue = pick.stringValue?.trim()?.ifEmpty { null } ?: return null
                if (cleanValue.length > MAX_NATIVE_CHAT_OPTION_VALUE_LEN) return null
                item.put("value", cleanValue)
            }
            in BOOLEAN_NATIVE_CHAT_OPTION_IDS -> {
                if (pick.stringValue != null) return null
                val boolVal = pick.boolValue ?: return null
                item.put("value", boolVal)
            }
            else -> return null
        }
        if (pick.adoptModelAsLaunchDefault) {
            item.put("adoptModelAsLaunchDefault", true)
        }
        picksJson.put(item)
    }
    return JSONObject()
        .put("type", "apply-picks")
        .put("agent", cleanAgent)
        .put("picks", picksJson)
        .apply {
            if (cleanSessionId != null) put("sessionId", cleanSessionId)
        }
}

// ---------------------------------------------------------------------------
// 6. ui.*
// ---------------------------------------------------------------------------

private val VALID_UI_SORT_BY = setOf("name", "smart", "recent", "repo", "manual")
private val UNSAFE_RECORD_KEYS = setOf("__proto__", "constructor", "prototype")

/** Paired workspace UI filters parsed from `ui.get` / `ui.set`. */
data class PairedUiFilters(
    val showActiveOnly: Boolean = false,
    val hideSleepingWorkspaces: Boolean = false,
    val hideWorkspacesFromOtherDevices: Boolean = false,
    val otherDevicesSupported: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): PairedUiFilters {
            val ui = json.optJSONObject("ui") ?: json
            val otherDevicesSupported = ui.has("hideWorkspacesFromOtherDevices")
            return PairedUiFilters(
                showActiveOnly = ui.opt("showActiveOnly") == true,
                hideSleepingWorkspaces = ui.opt("hideSleepingWorkspaces") == true,
                hideWorkspacesFromOtherDevices = otherDevicesSupported &&
                    ui.opt("hideWorkspacesFromOtherDevices") == true,
                otherDevicesSupported = otherDevicesSupported,
            )
        }
    }
}

/** Strictly safe UI filter patch for `ui.set` (never emits `trustedOrcaHooks` or pairing-local fields). */
data class UiFilterPatch(
    val showActiveOnly: Boolean? = null,
    val hideSleepingWorkspaces: Boolean? = null,
    val hideWorkspacesFromOtherDevices: Boolean? = null,
    val sortBy: String? = null,
) {
    fun toJson(): JSONObject {
        val json = JSONObject()
        showActiveOnly?.let { json.put("showActiveOnly", it) }
        hideSleepingWorkspaces?.let { json.put("hideSleepingWorkspaces", it) }
        hideWorkspacesFromOtherDevices?.let { json.put("hideWorkspacesFromOtherDevices", it) }
        sortBy?.trim()?.takeIf { it in VALID_UI_SORT_BY }?.let { json.put("sortBy", it) }
        return json
    }
}

/**
 * Builds strict `"clear"` params for `ui.mutateOrcaHookTrust`.
 *
 * Never emits `"confirm"` or `"alwaysTrust"`. Rejects blank or unsafe prototype-key [repoId].
 */
fun buildClearOrcaHookTrustParams(repoId: String): JSONObject? {
    if (repoId.hasUnsafeControlOrFormat()) return null
    val cleanRepoId = repoId.trim().ifEmpty { return null }
    if (cleanRepoId.length > MAX_REPO_ID_LEN || cleanRepoId in UNSAFE_RECORD_KEYS) return null
    return JSONObject()
        .put("action", "clear")
        .put("repoId", cleanRepoId)
}

// ---------------------------------------------------------------------------
// 7. agentSession.{create,ensure,close}
// ---------------------------------------------------------------------------

/** Mutation acknowledgment parsed from `agentSession.{create,ensure,close}`. */
data class AgentSessionMutationAck(
    val ok: Boolean,
    val replayed: Boolean = false,
    val fence: Int? = null,
    val sessionId: String? = null,
    val tabId: String? = null,
    val refusalCode: String? = null,
    val refusalMessage: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AgentSessionMutationAck {
            val valueObj = json.optJSONObject("value")
            val refusal = json.optJSONObject("refusal")
            return AgentSessionMutationAck(
                ok = json.opt("ok") == true,
                replayed = json.opt("replayed") == true,
                fence = json.optionalNonNegativeInt("fence")
                    ?: valueObj?.optionalNonNegativeInt("fence"),
                sessionId = valueObj?.trimmedText("sessionId") ?: json.trimmedText("sessionId"),
                tabId = valueObj?.trimmedText("tabId") ?: json.trimmedText("tabId"),
                refusalCode = refusal?.trimmedText("code") ?: json.trimmedText("refusalCode"),
                refusalMessage = refusal?.trimmedText("message") ?: json.trimmedText("refusalMessage"),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 8. session.*
// ---------------------------------------------------------------------------

private const val MAX_TERMINAL_HANDLE_LEN = 256
private const val MAX_PUBLICATION_EPOCH_LEN = 128
private val VALID_LIFECYCLE_CLOSE_REASONS = setOf("pty-exit", "cleanup")

/** Stream frame emitted by `session.tabs.subscribe`. */
sealed class SessionTabsStreamEvent {
    data class Snapshot(val snapshot: SessionTabSnapshot) : SessionTabsStreamEvent()
    data class Updated(val snapshot: SessionTabSnapshot) : SessionTabsStreamEvent()
    data object End : SessionTabsStreamEvent()

    companion object {
        fun parse(json: JSONObject): SessionTabsStreamEvent? = when (json.trimmedText("type")) {
            "snapshot" -> Snapshot(SessionTabSnapshot.parse(json.optJSONObject("snapshot") ?: json))
            "updated" -> Updated(SessionTabSnapshot.parse(json.optJSONObject("snapshot") ?: json))
            "end" -> End
            else -> null
        }
    }
}

/** Stream frame emitted by `session.tabs.subscribeAll`. */
sealed class SessionTabsAllStreamEvent {
    data class Snapshots(
        val snapshots: List<SessionTabSnapshot>,
        val authoritative: Boolean,
    ) : SessionTabsAllStreamEvent()

    data class Updated(val snapshot: SessionTabSnapshot) : SessionTabsAllStreamEvent()
    data class Removed(val worktree: String) : SessionTabsAllStreamEvent()
    data object End : SessionTabsAllStreamEvent()

    companion object {
        fun parse(json: JSONObject): SessionTabsAllStreamEvent? = when (json.trimmedText("type")) {
            "snapshots" -> Snapshots(
                snapshots = json.optJSONArray("snapshots").objects().map(SessionTabSnapshot::parse),
                authoritative = json.opt("authoritative") == true,
            )
            "updated" -> {
                if (json.opt("removed") == true) {
                    val worktree = json.trimmedText("worktree")
                        ?: json.optJSONObject("snapshot")?.trimmedText("worktree")
                        ?: return null
                    Removed(worktree = worktree)
                } else {
                    Updated(SessionTabSnapshot.parse(json.optJSONObject("snapshot") ?: json))
                }
            }
            "removed" -> json.trimmedText("worktree")?.let(::Removed)
            "end" -> End
            else -> null
        }
    }
}

/** Close outcome parsed from `session.tabs.close` and `session.tabs.closeLifecycle`. */
data class SessionTabCloseResult(
    val closed: Boolean,
    val retirementConfirmed: Boolean = false,
    val refused: Boolean = false,
    val refusalReason: String? = null,
    val snapshotRepublished: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): SessionTabCloseResult = SessionTabCloseResult(
            closed = json.opt("closed") == true,
            retirementConfirmed = json.opt("retirementConfirmed") == true,
            refused = json.opt("refused") == true,
            refusalReason = json.trimmedText("refusalReason"),
            snapshotRepublished = json.opt("snapshotRepublished") == true,
        )
    }
}

/** Shell list parsed from `session.tabs.terminalShellChoices`. */
data class SessionTerminalShellChoices(
    val shells: List<String>,
) {
    companion object {
        fun parse(json: JSONObject): SessionTerminalShellChoices = SessionTerminalShellChoices(
            shells = json.optJSONArray("shells").strings(),
        )
    }
}

/** Created terminal reply parsed from `session.tabs.createTerminal`. */
data class SessionTerminalCreatedTab(
    val tab: SessionTabSummary?,
    val publicationEpoch: String? = null,
    val snapshotVersion: Int? = null,
    val warning: String? = null,
    val startupCwdFallback: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SessionTerminalCreatedTab = SessionTerminalCreatedTab(
            tab = json.optJSONObject("tab")?.let(SessionTabSummary::parse),
            publicationEpoch = json.trimmedText("publicationEpoch"),
            snapshotVersion = json.optionalNonNegativeInt("snapshotVersion"),
            warning = json.trimmedText("warning"),
            startupCwdFallback = json.trimmedText("startupCwdFallback"),
        )
    }
}

/** Scrollback snapshot parsed from `session.readTerminalScrollback`. */
data class SessionTerminalScrollbackResult(
    val buffer: String,
) {
    companion object {
        fun parse(json: JSONObject): SessionTerminalScrollbackResult? {
            val buffer = json.opt("buffer") as? String ?: return null
            return SessionTerminalScrollbackResult(buffer = buffer)
        }
    }
}

/** Builds params matching `CreateTerminalTab` for `session.tabs.createTerminal`. */
fun buildCreateTerminalTabParams(
    worktree: String,
    shell: String? = null,
    activate: Boolean = true,
): JSONObject? {
    if (worktree.hasUnsafeControlOrFormat() || (shell != null && shell.hasUnsafeControlOrFormat())) return null
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    if (cleanWorktree.length > MAX_WORKTREE_PATH_LEN) return null
    val cleanShell = shell?.trim()?.ifEmpty { null }
    if (cleanShell != null && cleanShell.length > MAX_SHELL_LEN) return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("activate", activate)
        .apply {
            if (cleanShell != null) put("shell", cleanShell)
        }
}

/** Builds strict user-close params (`reason = "user"`) for `session.tabs.close`. */
fun buildCloseSessionTabParams(
    worktree: String,
    tabId: String,
    force: Boolean = false,
    terminal: String? = null,
): JSONObject? {
    if (
        worktree.hasUnsafeControlOrFormat() ||
        tabId.hasUnsafeControlOrFormat() ||
        (terminal != null && terminal.hasUnsafeControlOrFormat())
    ) {
        return null
    }
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanTabId = tabId.trim().ifEmpty { return null }
    if (cleanWorktree.length > MAX_WORKTREE_PATH_LEN || cleanTabId.length > MAX_TAB_ID_LEN) return null
    val cleanTerminal = terminal?.trim()?.ifEmpty { null }
    if (cleanTerminal != null && cleanTerminal.length > MAX_TERMINAL_HANDLE_LEN) return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("tabId", cleanTabId)
        .put("reason", "user")
        .apply {
            if (force) put("force", true)
            if (cleanTerminal != null) put("terminal", cleanTerminal)
        }
}

/** Builds strict params matching `CloseLifecycleTab` for `session.tabs.closeLifecycle`. */
fun buildCloseLifecycleTabParams(
    worktree: String,
    tabId: String,
    reason: String,
    publicationEpoch: String,
    terminal: String,
): JSONObject? {
    if (
        worktree.hasUnsafeControlOrFormat() ||
        tabId.hasUnsafeControlOrFormat() ||
        reason.hasUnsafeControlOrFormat() ||
        publicationEpoch.hasUnsafeControlOrFormat() ||
        terminal.hasUnsafeControlOrFormat()
    ) {
        return null
    }
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    val cleanTabId = tabId.trim().ifEmpty { return null }
    if (cleanWorktree.length > MAX_WORKTREE_PATH_LEN || cleanTabId.length > MAX_TAB_ID_LEN) return null
    val cleanReason = reason.trim()
    if (cleanReason !in VALID_LIFECYCLE_CLOSE_REASONS) return null
    val cleanEpoch = publicationEpoch.trim().ifEmpty { return null }
    val cleanTerminal = terminal.trim().ifEmpty { return null }
    if (cleanEpoch.length > MAX_PUBLICATION_EPOCH_LEN) return null
    if (cleanTerminal.length > MAX_TERMINAL_HANDLE_LEN) return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("tabId", cleanTabId)
        .put("reason", cleanReason)
        .put("publicationEpoch", cleanEpoch)
        .put("terminal", cleanTerminal)
}

/** Builds strict params matching `SessionReadTerminalScrollbackParams`, validating [ref]. */
fun buildReadTerminalScrollbackParams(
    worktree: String,
    ref: String,
): JSONObject? {
    if (worktree.hasUnsafeControlOrFormat()) return null
    val cleanWorktree = worktree.trim().ifEmpty { return null }
    if (cleanWorktree.length > MAX_WORKTREE_PATH_LEN) return null
    val cleanRef = ref.trim()
    if (!SCROLLBACK_REF_PATTERN.matches(cleanRef)) return null
    return JSONObject()
        .put("worktree", cleanWorktree)
        .put("ref", cleanRef)
}

// ---------------------------------------------------------------------------
// 9. accounts.subscribe & orcaAccount.subscribe
// ---------------------------------------------------------------------------

/** Stream frame emitted by `accounts.subscribe`, reusing [AccountsOverview.parse]. */
sealed class AccountsStreamEvent {
    data class Ready(
        val subscriptionId: String,
        val overview: AccountsOverview?,
    ) : AccountsStreamEvent()

    data class Snapshot(val overview: AccountsOverview?) : AccountsStreamEvent()
    data class UsageDelta(val rosterRevision: Int?) : AccountsStreamEvent()
    data object Switching : AccountsStreamEvent()
    data object End : AccountsStreamEvent()

    companion object {
        fun parse(json: JSONObject): AccountsStreamEvent? = when (json.trimmedText("type")) {
            "ready" -> {
                val subscriptionId = json.trimmedText("subscriptionId") ?: return null
                Ready(
                    subscriptionId = subscriptionId,
                    overview = json.optJSONObject("snapshot")?.let(AccountsOverview::parse),
                )
            }
            "snapshot" -> Snapshot(
                overview = json.optJSONObject("snapshot")?.let(AccountsOverview::parse),
            )
            "usageDelta" -> UsageDelta(
                rosterRevision = json.optionalNonNegativeInt("rosterRevision"),
            )
            "switching" -> Switching
            "end" -> End
            else -> null
        }
    }
}

/** Stream frame emitted by `orcaAccount.subscribe`, reusing [OrcaAccountStatus.parse]. */
sealed class OrcaAccountStreamEvent {
    data class Ready(
        val subscriptionId: String,
        val status: OrcaAccountStatus?,
    ) : OrcaAccountStreamEvent()

    data class Status(val status: OrcaAccountStatus?) : OrcaAccountStreamEvent()
    data object End : OrcaAccountStreamEvent()

    companion object {
        fun parse(json: JSONObject): OrcaAccountStreamEvent? = when (json.trimmedText("type")) {
            "ready" -> {
                val subscriptionId = json.trimmedText("subscriptionId") ?: return null
                Ready(
                    subscriptionId = subscriptionId,
                    status = json.optJSONObject("status")?.let(OrcaAccountStatus::parse),
                )
            }
            "status" -> Status(
                status = json.optJSONObject("status")?.let(OrcaAccountStatus::parse),
            )
            "end" -> End
            else -> null
        }
    }
}

// ---------------------------------------------------------------------------
// 10. google.*
// ---------------------------------------------------------------------------

private const val MAX_GOOGLE_EMAIL_LEN = 320
private const val MAX_GOOGLE_BOT_ACCOUNTS = 100
private val BASIC_EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

/** Per-service readiness row parsed from `google.status`. */
data class GoogleServiceStatus(
    val service: String,
    val state: String,
    val detail: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GoogleServiceStatus? {
            val service = json.trimmedText("service") ?: return null
            val state = json.trimmedText("state") ?: return null
            return GoogleServiceStatus(
                service = service,
                state = state,
                detail = json.trimmedText("detail"),
            )
        }
    }
}

/** Account summary parsed from `google.status`. */
data class GoogleAccountSummary(
    val email: String,
    val status: String,
    val reason: String? = null,
    val googleError: String? = null,
    val services: List<GoogleServiceStatus> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): GoogleAccountSummary? {
            val email = json.trimmedText("email") ?: return null
            val status = json.trimmedText("status") ?: return null
            return GoogleAccountSummary(
                email = email,
                status = status,
                reason = json.trimmedText("reason"),
                googleError = json.trimmedText("googleError"),
                services = json.optJSONArray("services")
                    .objects()
                    .mapNotNull(GoogleServiceStatus::parse),
            )
        }
    }
}

/** Bot access entry parsed from `google.status` (`accounts == null` means every account). */
data class GoogleBotEntry(
    val id: String,
    val name: String,
    val accounts: List<String>? = null,
) {
    companion object {
        fun parse(json: JSONObject): GoogleBotEntry? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            return GoogleBotEntry(
                id = id,
                name = name,
                accounts = json.optJSONArray("accounts")?.strings(),
            )
        }
    }
}

/** Host Google connection status parsed from `google.status`. */
data class GoogleStatusView(
    val hasClient: Boolean,
    val clientId: String? = null,
    val clientKey: String? = null,
    val accounts: List<GoogleAccountSummary> = emptyList(),
    val defaultAccount: String? = null,
    val bots: List<GoogleBotEntry> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): GoogleStatusView {
            val client = json.optJSONObject("client")
            return GoogleStatusView(
                hasClient = client != null,
                clientId = client?.trimmedText("clientId"),
                clientKey = json.trimmedText("clientKey"),
                accounts = json.optJSONArray("accounts")
                    .objects()
                    .mapNotNull(GoogleAccountSummary::parse),
                defaultAccount = json.trimmedText("defaultAccount"),
                bots = json.optJSONArray("bots")
                    .objects()
                    .mapNotNull(GoogleBotEntry::parse),
            )
        }
    }
}

/** Bot Google access mutation reply parsed from `google.bot.set`. */
data class GoogleBotAccessResult(
    val botId: String,
    val botName: String,
    val on: Boolean,
    val accounts: List<String>? = null,
    val warning: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): GoogleBotAccessResult? {
            val bot = json.optJSONObject("bot") ?: return null
            val botId = bot.trimmedText("id") ?: return null
            val botName = bot.trimmedText("name") ?: return null
            return GoogleBotAccessResult(
                botId = botId,
                botName = botName,
                on = bot.opt("google") == true,
                accounts = bot.optJSONArray("accounts")?.strings(),
                warning = json.trimmedText("warning"),
            )
        }
    }
}

/** Builds strict params matching `GoogleDefaultSetParams` for `google.default.set`. */
fun buildGoogleDefaultSetParams(account: String): JSONObject? {
    val email = normalizeGoogleEmail(account) ?: return null
    return JSONObject().put("account", email)
}

/** Builds strict params matching `GoogleBotAccessSetParams` for `google.bot.set`. */
fun buildGoogleBotSetParams(
    botId: String,
    on: Boolean,
    accounts: List<String>? = null,
    allAccounts: Boolean = false,
    basedOnOn: Boolean? = null,
    basedOnAccounts: List<String>? = null,
): JSONObject? {
    val cleanBotId = botId.trim().ifEmpty { return null }
    val params = JSONObject()
        .put("botId", cleanBotId)
        .put("on", on)
    if (!on) return params
    if (accounts != null) {
        val deduped = LinkedHashSet<String>()
        for (raw in accounts) {
            val email = normalizeGoogleEmail(raw) ?: return null
            deduped.add(email)
        }
        if (deduped.isEmpty() || deduped.size > MAX_GOOGLE_BOT_ACCOUNTS) return null
        val arr = JSONArray()
        for (email in deduped) arr.put(email)
        params.put("accounts", arr)
    } else if (allAccounts) {
        params.put("allAccounts", true)
    }
    if (basedOnOn != null) {
        val basedOn = JSONObject().put("on", basedOnOn)
        if (basedOnAccounts != null) {
            if (basedOnAccounts.size > MAX_GOOGLE_BOT_ACCOUNTS) return null
            val arr = JSONArray()
            for (raw in basedOnAccounts) {
                val entry = raw.trim().ifEmpty { continue }
                if (entry.length > MAX_GOOGLE_EMAIL_LEN) return null
                arr.put(entry)
            }
            basedOn.put("accounts", arr)
        }
        params.put("basedOn", basedOn)
    }
    return params
}

// ---------------------------------------------------------------------------
// 11. repo.hooks
// ---------------------------------------------------------------------------

/** Hook metadata parsed from `repo.hooks`. */
data class RepoHooksInfo(
    val hasHooksFile: Boolean,
    val setupScript: String? = null,
    val archiveScript: String? = null,
    val setupRunPolicy: String,
    val source: String? = null,
    val setupTrustHash: String? = null,
    val archiveTrustHash: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): RepoHooksInfo {
            val scripts = json.optJSONObject("hooks")?.optJSONObject("scripts")
            val setupTrust = json.optJSONObject("setupTrust")
            val archiveTrust = json.optJSONObject("archiveTrust")
            return RepoHooksInfo(
                hasHooksFile = json.opt("hasHooksFile") == true,
                setupScript = scripts?.trimmedText("setup")
                    ?: setupTrust?.trimmedText("scriptContent"),
                archiveScript = scripts?.trimmedText("archive")
                    ?: archiveTrust?.trimmedText("scriptContent"),
                setupRunPolicy = json.trimmedText("setupRunPolicy") ?: "ask",
                source = json.trimmedText("source"),
                setupTrustHash = setupTrust?.trimmedText("contentHash"),
                archiveTrustHash = archiveTrust?.trimmedText("contentHash"),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 12. pairing.getDirectEndpoints
// ---------------------------------------------------------------------------

private const val MAX_DIRECT_ENDPOINTS = 64

/** Direct listener endpoint list parsed from `pairing.getDirectEndpoints`. */
data class DirectEndpointsResult(
    val version: Int,
    val endpoints: List<String>,
) {
    companion object {
        fun parse(json: JSONObject): DirectEndpointsResult? {
            val version = json.optionalInt("v") ?: return null
            if (version != 1) return null
            val rawEndpoints = json.optJSONArray("endpoints") ?: return null
            val endpoints = buildList {
                for (i in 0 until rawEndpoints.length()) {
                    if (size >= MAX_DIRECT_ENDPOINTS) break
                    val raw = rawEndpoints.opt(i) as? String ?: continue
                    val safe = normalizeSafeUrl(raw, DIRECT_ENDPOINT_SCHEMES) ?: continue
                    add(safe)
                }
            }
            return DirectEndpointsResult(
                version = version,
                endpoints = endpoints,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// File-private helpers
// ---------------------------------------------------------------------------

private fun normalizeGoogleEmail(raw: String): String? {
    val email = raw.trim().lowercase(Locale.ROOT)
    if (email.isEmpty() || email.length > MAX_GOOGLE_EMAIL_LEN) return null
    return email.takeIf(BASIC_EMAIL_PATTERN::matches)
}

private fun isWithinUtf8ByteLimit(text: String, maxBytes: Int): Boolean {
    var bytes = 0
    var i = 0
    val len = text.length
    while (i < len) {
        val ch = text[i]
        when {
            ch.code <= 0x7F -> {
                bytes += 1
                i += 1
            }
            ch.code <= 0x7FF -> {
                bytes += 2
                i += 1
            }
            Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(text[i + 1]) -> {
                bytes += 4
                i += 2
            }
            Character.isSurrogate(ch) -> {
                bytes += 3
                i += 1
            }
            else -> {
                bytes += 3
                i += 1
            }
        }
        if (bytes > maxBytes) return false
    }
    return true
}

private fun JSONObject.trimmedText(name: String): String? =
    (opt(name) as? String)?.trim()?.ifEmpty { null }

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
