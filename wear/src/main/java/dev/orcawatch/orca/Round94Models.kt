package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONObject

const val MOBILE_RELAY_TOO_LARGE_CAP = "mobile.relay-host-rows-too-large.v1"
const val MODEL_CATALOG_SAVED_ONLY_CAP = "agent-session.model-catalog.saved-only.v1"
const val MODEL_CATALOG_RELIST_CAP = "agent-session.model-catalog.relist.v1"

/** Parses ignored paths from `git.checkIgnored` (wrapped under `"items"` by [OrcaClient]). */
fun parseGitIgnoredPaths(json: JSONObject): Set<String> {
    val items = json.optJSONArray("items") ?: return emptySet()
    val ignored = LinkedHashSet<String>(items.length())
    for (i in 0 until items.length()) {
        val path = (items.opt(i) as? String)?.trim()?.ifEmpty { null } ?: continue
        ignored.add(path)
    }
    return ignored
}

/** Single model option inside Orca's `agentSession.modelCatalog` reply. */
data class ModelCatalogEntry(
    val id: String,
    val label: String,
) {
    companion object {
        fun parse(json: JSONObject): ModelCatalogEntry? {
            val id = json.trimmedText("id") ?: return null
            val label = json.trimmedText("label") ?: return null
            return ModelCatalogEntry(id = id, label = label)
        }
    }
}

/** Result payload parsed from Orca's `agentSession.modelCatalog`. */
data class ModelCatalogResult(
    val origin: String,
    val models: List<ModelCatalogEntry>,
    val listingInProgress: Boolean = false,
    val waitExpired: Boolean = false,
    val unavailable: Boolean = false,
) {
    companion object {
        private val KNOWN_UNAVAILABLE_REASONS = setOf(
            "notSignedIn",
            "cliMissing",
            "agentCommandNotRunnable",
        )

        fun parse(json: JSONObject): ModelCatalogResult? {
            val origin = json.trimmedText("origin") ?: return null
            val unavailable = when (val rawUnavailable = json.opt("unavailable")) {
                true -> true
                is JSONObject -> rawUnavailable.trimmedText("reason") in KNOWN_UNAVAILABLE_REASONS
                else -> false
            }
            return ModelCatalogResult(
                origin = origin,
                models = json.optJSONArray("models").objects().mapNotNull(ModelCatalogEntry::parse),
                listingInProgress = json.opt("listingInProgress") == true,
                waitExpired = json.opt("waitExpired") == true,
                unavailable = unavailable,
            )
        }
    }
}

/** Reply parsed from Orca's `agentSession.createSupport`. */
data class AgentCreateSupport(
    val supported: Boolean,
    val reason: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AgentCreateSupport? {
            val supported = json.opt("supported") as? Boolean ?: return null
            return AgentCreateSupport(
                supported = supported,
                reason = json.trimmedText("reason"),
            )
        }
    }
}

/** Owner classification reply parsed from Orca's `agentSession.handoffStatus`. */
data class AgentHandoffStatus(
    val owner: String,
    val direction: String? = null,
    val phase: String,
    val stage: String? = null,
    val error: String? = null,
) {
    val summaryLabel: String
        get() = when (phase) {
            "failed" -> error ?: "Handoff failed"
            "switching" -> when (stage) {
                "new-owner-proving" -> "Verifying handoff"
                "recovering" -> "Recovering handoff"
                null -> "Switching"
                else -> "Switching · $stage"
            }
            "idle" -> when (owner) {
                "native" -> "Active"
                "none" -> "Idle"
                else -> owner
            }
            else -> stage?.let { "$phase · $it" } ?: phase
        }

    companion object {
        fun parse(json: JSONObject): AgentHandoffStatus? {
            val owner = json.trimmedText("owner") ?: return null
            val phase = json.trimmedText("phase") ?: return null
            val error = when (val rawError = json.opt("error")) {
                is JSONObject -> rawError.trimmedText("message")
                is String -> rawError.trim().ifEmpty { null }
                else -> null
            }
            return AgentHandoffStatus(
                owner = owner,
                direction = json.trimmedText("direction"),
                phase = phase,
                stage = json.trimmedText("stage"),
                error = error,
            )
        }
    }
}

/** Compact summary of one relayed `worktree.ps` row from `mobileRelay.hosts.worktrees`. */
data class RelayedWorktreeSummary(
    val worktreeId: String,
    val repo: String,
    val branch: String? = null,
    val displayName: String,
    val agentCount: Int,
    val waitingCount: Int,
) {
    companion object {
        private val WAITING_AGENT_STATES = setOf("waiting", "blocked")

        fun parse(json: JSONObject): RelayedWorktreeSummary? {
            val worktreeId = json.trimmedText("worktreeId") ?: return null
            val repo = json.trimmedText("repo") ?: return null
            val branch = json.trimmedText("branch")
            val displayName = json.trimmedText("displayName") ?: branch ?: repo
            val agents = json.optJSONArray("agents").objects()
            val waitingCount = agents.count { it.trimmedText("state") in WAITING_AGENT_STATES }
            return RelayedWorktreeSummary(
                worktreeId = worktreeId,
                repo = repo,
                branch = branch,
                displayName = displayName,
                agentCount = agents.size,
                waitingCount = waitingCount,
            )
        }
    }
}

/** Result parsed from Orca's `mobileRelay.hosts.worktrees`. */
data class RelayedWorktreesResult(
    val worktrees: List<RelayedWorktreeSummary>?,
    val tooLarge: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): RelayedWorktreesResult {
            val rawWorktrees = json.opt("worktrees")
            val worktrees = if (rawWorktrees is JSONArray) {
                rawWorktrees.objects().mapNotNull(RelayedWorktreeSummary::parse)
            } else {
                null
            }
            return RelayedWorktreesResult(
                worktrees = worktrees,
                tooLarge = json.opt("tooLarge") == true,
            )
        }
    }
}

/** Minimal tab row parsed from Orca's `session.tabs.list` snapshot `"tabs"` array. */
data class SessionTabSummary(
    val id: String,
    val type: String,
    val title: String,
    val filePath: String? = null,
    val parentTabId: String? = null,
    val terminal: String? = null,
    val pinned: Boolean = false,
    val exited: Boolean = false,
    val scrollbackRef: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SessionTabSummary? {
            val id = json.trimmedText("id") ?: return null
            val type = json.trimmedText("type") ?: return null
            val title = json.trimmedText("title") ?: id
            return SessionTabSummary(
                id = id,
                type = type,
                title = title,
                filePath = json.trimmedText("filePath"),
                parentTabId = json.trimmedText("parentTabId"),
                terminal = json.trimmedText("terminal")
                    ?: json.trimmedText("terminalId")
                    ?: json.trimmedText("handle"),
                pinned = json.opt("pinned") == true || json.opt("isPinned") == true,
                exited = json.opt("exited") == true || json.opt("ptyExited") == true,
                scrollbackRef = json.trimmedText("scrollbackRef"),
            )
        }

        fun parseList(json: JSONObject): List<SessionTabSummary> =
            json.optJSONArray("tabs").objects().mapNotNull(::parse)
    }
}

/** Tab group row parsed from Orca's `session.tabs.list` snapshot `"tabGroups"` array. */
data class SessionTabGroup(
    val id: String,
    val tabOrder: List<String>,
    val activeTabId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SessionTabGroup? {
            val id = json.trimmedText("id") ?: return null
            return SessionTabGroup(
                id = id,
                tabOrder = json.optJSONArray("tabOrder").strings(),
                activeTabId = json.trimmedText("activeTabId"),
            )
        }
    }
}

/** Full tab snapshot parsed from Orca's `session.tabs.list` reply. */
data class SessionTabSnapshot(
    val worktree: String? = null,
    val publicationEpoch: String? = null,
    val snapshotVersion: Int? = null,
    val activeGroupId: String? = null,
    val activeTabId: String? = null,
    val activeTabType: String? = null,
    val tabs: List<SessionTabSummary> = emptyList(),
    val tabGroups: List<SessionTabGroup> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): SessionTabSnapshot = SessionTabSnapshot(
            worktree = json.trimmedText("worktree"),
            publicationEpoch = json.trimmedText("publicationEpoch"),
            snapshotVersion = json.optionalNonNegativeInt("snapshotVersion"),
            activeGroupId = json.trimmedText("activeGroupId"),
            activeTabId = json.trimmedText("activeTabId"),
            activeTabType = json.trimmedText("activeTabType"),
            tabs = SessionTabSummary.parseList(json),
            tabGroups = json.optJSONArray("tabGroups").objects().mapNotNull(SessionTabGroup::parse),
        )
    }
}

/** Markdown tab document parsed from Orca's `markdown.readTab`. */
data class MarkdownTabDocument(
    val tabId: String,
    val filePath: String?,
    val relativePath: String?,
    val content: String,
    val isDirty: Boolean = false,
    val version: String? = null,
    val editable: Boolean = false,
    val readOnlyReason: String? = null,
    val truncated: Boolean = false,
    val byteLength: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): MarkdownTabDocument? {
            val tabId = json.trimmedText("tabId") ?: return null
            val content = json.opt("content") as? String ?: return null
            return MarkdownTabDocument(
                tabId = tabId,
                filePath = json.trimmedText("filePath"),
                relativePath = json.trimmedText("relativePath"),
                content = content,
                isDirty = json.opt("isDirty") == true,
                version = json.trimmedText("version")
                    ?: json.opt("version")?.takeIf {
                        it is Number && (
                            it is Byte || it is Short || it is Int || it is Long ||
                                it is BigInteger || it is BigDecimal || it.toDouble().isFinite()
                            )
                    }?.toString(),
                editable = json.opt("editable") == true,
                readOnlyReason = json.trimmedText("readOnlyReason"),
                truncated = json.opt("truncated") == true,
                byteLength = json.optionalNonNegativeInt("byteLength"),
            )
        }
    }
}

/** Accepted bot share entry from Orca's `sharedBots.phone.list`. */
data class SharedBotPhoneShare(
    val shareId: String,
    val botId: String,
    val botName: String,
    val ownerName: String,
    val environmentId: String,
    val accountId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SharedBotPhoneShare? {
            val shareId = json.trimmedText("shareId") ?: return null
            val botId = json.trimmedText("botId") ?: return null
            val botName = json.trimmedText("botName") ?: return null
            val ownerName = json.trimmedText("ownerName") ?: return null
            val environmentId = json.trimmedText("environmentId") ?: return null
            return SharedBotPhoneShare(
                shareId = shareId,
                botId = botId,
                botName = botName,
                ownerName = ownerName,
                environmentId = environmentId,
                accountId = json.trimmedText("accountId"),
            )
        }
    }
}

/** Pending bot share request from Orca's `sharedBots.phone.list`. */
data class SharedBotPhoneRequest(
    val shareId: String,
    val botId: String,
    val botName: String,
    val ownerName: String,
    val botPurpose: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SharedBotPhoneRequest? {
            val shareId = json.trimmedText("shareId") ?: return null
            val botId = json.trimmedText("botId") ?: return null
            val botName = json.trimmedText("botName") ?: return null
            val ownerName = json.trimmedText("ownerName") ?: return null
            return SharedBotPhoneRequest(
                shareId = shareId,
                botId = botId,
                botName = botName,
                ownerName = ownerName,
                botPurpose = json.trimmedText("botPurpose"),
            )
        }
    }
}

/** Shared bot shares and pending requests parsed from Orca's `sharedBots.phone.list`. */
data class SharedBotsPhoneList(
    val shares: List<SharedBotPhoneShare>,
    val requests: List<SharedBotPhoneRequest>,
) {
    companion object {
        fun parse(json: JSONObject): SharedBotsPhoneList = SharedBotsPhoneList(
            shares = json.optJSONArray("shares").objects().mapNotNull(SharedBotPhoneShare::parse),
            requests = json.optJSONArray("requests").objects().mapNotNull(SharedBotPhoneRequest::parse),
        )
    }
}

/** Handoff prompts returned by Orca's `aiVault.prepareSessionHandoffPrompt`. */
data class AiVaultHandoffPrompts(
    val focused: String? = null,
    val full: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AiVaultHandoffPrompts = AiVaultHandoffPrompts(
            focused = json.trimmedText("focused"),
            full = json.trimmedText("full"),
        )
    }
}

private const val MAX_HANDOFF_PREVIEW_MESSAGES = 200
private const val MAX_VAULT_PATH_LENGTH = 4096
private const val MAX_VAULT_SESSION_ID_LENGTH = 512
private val VALID_HANDOFF_PREVIEW_ROLES = setOf("user", "assistant", "system", "tool", "unknown")

/**
 * Builds params matching `AiVaultPrepareSessionHandoffPromptParams`, or `null` if [session]
 * lacks a non-blank `agent` or `filePath` (at most 4096 characters).
 */
fun prepareVaultHandoffParams(
    session: VaultSession,
    previewMessages: List<JSONObject> = emptyList(),
): JSONObject? {
    if (session.agent.hasUnsafeControlOrFormat()) return null
    val agent = session.agent.trim().ifEmpty { return null }
    if (session.filePath != null && session.filePath.hasUnsafeControlOrFormat()) return null
    val filePath = session.filePath?.trim()?.ifEmpty { null }
        ?.takeIf { it.length <= MAX_VAULT_PATH_LENGTH } ?: return null
    val sessionId = session.id.takeIf { !it.hasUnsafeControlOrFormat() }?.trim()?.ifEmpty { null }
        ?.takeIf { it.length <= MAX_VAULT_SESSION_ID_LENGTH }
    val cwd = session.cwd?.takeIf { !it.hasUnsafeControlOrFormat() }?.trim()?.ifEmpty { null }
        ?.takeIf { it.length <= MAX_VAULT_PATH_LENGTH }
    val sanitizedMessages = JSONArray()
    for (message in previewMessages.takeLast(MAX_HANDOFF_PREVIEW_MESSAGES)) {
        val text = message.opt("text") as? String ?: continue
        val rawRole = message.trimmedText("role")
        val role = if (rawRole != null && rawRole in VALID_HANDOFF_PREVIEW_ROLES) rawRole else "unknown"
        sanitizedMessages.put(JSONObject().put("role", role).put("text", text))
    }
    return JSONObject()
        .put("agent", agent)
        .put("filePath", filePath)
        .put("title", session.title)
        .put("cwd", cwd ?: JSONObject.NULL)
        .put("previewMessages", sanitizedMessages)
        .apply {
            if (sessionId != null) {
                put("sessionId", sessionId)
            }
        }
}

private val RASTER_DATA_URL_PREFIXES = listOf(
    "data:image/png;base64,",
    "data:image/jpeg;base64,",
    "data:image/webp;base64,",
    "data:image/gif;base64,",
    "data:image/bmp;base64,",
)

/** Strictly allows only base64-encoded PNG, JPEG, WebP, GIF, and BMP data URLs with non-empty payloads. */
fun isRasterDataUrl(url: String): Boolean {
    val candidate = url.trim()
    val matchedPrefix = RASTER_DATA_URL_PREFIXES.firstOrNull {
        candidate.startsWith(it, ignoreCase = true)
    } ?: return false
    for (i in matchedPrefix.length until candidate.length) {
        val ch = candidate[i]
        if (!ch.isWhitespace() && !ch.isUnsafeControlOrFormat()) return true
    }
    return false
}

/** Returns true when [dataUrl] begins with `data:image/svg+xml` (case-insensitive). */
fun isSvgDataUrl(dataUrl: String?): Boolean =
    dataUrl != null && dataUrl.trimStart().startsWith("data:image/svg+xml", ignoreCase = true)

/** Repository icon entry parsed from Orca's repo icon data-URLs reply. */
data class RepoIconEntry(
    val id: String,
    val dataUrl: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): RepoIconEntry? {
            val id = json.trimmedText("id") ?: return null
            val dataUrl = json.trimmedText("dataUrl")?.takeIf(::isRasterDataUrl)
            return RepoIconEntry(id = id, dataUrl = dataUrl)
        }

        fun parseList(json: JSONObject): List<RepoIconEntry> =
            json.optJSONArray("icons").objects().mapNotNull(::parse)
    }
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

private val MIN_INT_BIG_INT: BigInteger = BigInteger.valueOf(Int.MIN_VALUE.toLong())
private val MAX_INT_BIG_INT: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())
