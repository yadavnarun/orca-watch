package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Host setup row parsed from Orca's `projectHostSetup.list` (and `mobileRelay.projectSections` setups). */
data class ProjectHostSetupSummary(
    val id: String,
    val projectId: String,
    val memberId: String? = null,
    val hostId: String,
    val repoId: String,
    val displayName: String,
    val setupState: String,
    val setupMethod: String,
) {
    val badgeLabel: String?
        get() = when (setupState) {
            "ready" -> null
            "setting-up" -> "Setting up"
            "error" -> "Setup error"
            "not-set-up" -> "Not set up"
            "unsupported" -> "Unsupported"
            else -> setupState
        }

    companion object {
        fun parse(json: JSONObject): ProjectHostSetupSummary? =
            parseWithDefaults(json, defaultSetupState = null)

        /** `mobileRelay.projectSections` omits `setupState` from projected sidebar setups. */
        internal fun parseSection(json: JSONObject): ProjectHostSetupSummary? =
            parseWithDefaults(json, defaultSetupState = "ready")

        private fun parseWithDefaults(
            json: JSONObject,
            defaultSetupState: String?,
        ): ProjectHostSetupSummary? {
            val id = json.trimmedText("id") ?: return null
            val projectId = json.trimmedText("projectId") ?: return null
            val hostId = json.trimmedText("hostId") ?: return null
            val repoId = json.trimmedText("repoId") ?: return null
            val displayName = json.trimmedText("displayName") ?: return null
            val setupState = json.trimmedText("setupState") ?: defaultSetupState ?: return null
            val setupMethod = json.trimmedText("setupMethod") ?: "legacy-repo"
            return ProjectHostSetupSummary(
                id = id,
                projectId = projectId,
                memberId = json.trimmedText("memberId"),
                hostId = hostId,
                repoId = repoId,
                displayName = displayName,
                setupState = setupState,
                setupMethod = setupMethod,
            )
        }

        fun parseList(json: JSONObject): List<ProjectHostSetupSummary> =
            json.optJSONArray("setups").objects().mapNotNull(::parse)
    }
}

/** External conversation link attached to a folder workspace in `folderWorkspace.list`. */
data class ExternalConversationLink(
    val botId: String? = null,
    val sessionId: String,
    val mirror: Boolean = false,
    val mirrorBlocked: String? = null,
    val failedMirrorPostIds: List<String> = emptyList(),
    val source: String? = null,
    val botKind: String? = null,
    val mirrorChosen: Boolean = false,
    val mirrorExternal: Boolean? = null,
) {
    val isSlackMirrorEligible: Boolean
        get() = source == "slack" && botKind == "bot"

    val effectiveMirrorOn: Boolean
        get() = mirror && mirrorBlocked == null && (mirrorChosen || mirrorExternal != true)

    companion object {
        fun parse(json: JSONObject): ExternalConversationLink? {
            val sessionId = json.trimmedText("sessionId") ?: return null
            val botObj = json.optJSONObject("bot")
            val botId = botObj?.trimmedText("botId")
                ?: json.trimmedText("botId")
            val botKind = botObj?.trimmedText("kind")
            val mirrorPosts = json.optJSONObject("mirrorPosts")
            val failedMirrorPostIds = if (mirrorPosts == null) {
                emptyList()
            } else {
                mirrorPosts.keys().asSequence()
                    .filter { key ->
                        key.isNotBlank() &&
                            mirrorPosts.optJSONObject(key)?.trimmedText("state") == "failed"
                    }
                    .sorted()
                    .toList()
            }
            return ExternalConversationLink(
                botId = botId,
                sessionId = sessionId,
                mirror = json.opt("mirror") == true,
                mirrorBlocked = json.trimmedText("mirrorBlocked"),
                failedMirrorPostIds = failedMirrorPostIds,
                source = json.trimmedText("source"),
                botKind = botKind,
                mirrorChosen = json.opt("mirrorChosen") == true,
                mirrorExternal = json.opt("mirrorExternal") as? Boolean,
            )
        }
    }
}

/** Folder workspace summary parsed from Orca's `folderWorkspace.list`. */
data class FolderWorkspaceSummary(
    val id: String,
    val projectGroupId: String? = null,
    val projectId: String? = null,
    val name: String,
    val folderPath: String,
    val connectionId: String? = null,
    val isArchived: Boolean = false,
    val isUnread: Boolean = false,
    val isPinned: Boolean = false,
    val workspaceStatus: String? = null,
    val createdWithAgent: String? = null,
    val lastActivityAt: Long? = null,
    val externalConversations: List<ExternalConversationLink> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): FolderWorkspaceSummary? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            val folderPath = json.trimmedText("folderPath") ?: return null
            return FolderWorkspaceSummary(
                id = id,
                projectGroupId = json.trimmedText("projectGroupId"),
                projectId = json.trimmedText("projectId"),
                name = name,
                folderPath = folderPath,
                connectionId = json.trimmedText("connectionId"),
                isArchived = json.opt("isArchived") == true,
                isUnread = json.opt("isUnread") == true,
                isPinned = json.opt("isPinned") == true,
                workspaceStatus = json.trimmedText("workspaceStatus"),
                createdWithAgent = json.trimmedText("createdWithAgent"),
                lastActivityAt = json.optionalLong("lastActivityAt"),
                externalConversations = json.optJSONArray("externalConversations").objects()
                    .mapNotNull(ExternalConversationLink::parse),
            )
        }

        fun parseList(json: JSONObject): List<FolderWorkspaceSummary> =
            json.optJSONArray("folderWorkspaces").objects().mapNotNull(::parse)
    }
}

/** Sidebar repo entry inside `mobileRelay.projectSections` catalog. */
data class MobileProjectSectionRepo(
    val id: String,
    val hiddenAt: Long? = null,
    val hidden: Boolean = hiddenAt != null,
    val executionHostId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): MobileProjectSectionRepo? {
            val id = json.trimmedText("id") ?: return null
            val rawHiddenAt = json.opt("hiddenAt")
            val (hiddenAt, hidden) = when (rawHiddenAt) {
                null, JSONObject.NULL -> null to false
                is Boolean -> null to rawHiddenAt
                is Number -> {
                    val millis = exactLongOrNull(rawHiddenAt)
                    millis to (millis != null)
                }
                is String -> {
                    val trimmed = rawHiddenAt.trim()
                    if (trimmed.isEmpty()) {
                        null to false
                    } else {
                        val parsed = runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()
                        parsed to true
                    }
                }
                else -> null to false
            }
            return MobileProjectSectionRepo(
                id = id,
                hiddenAt = hiddenAt,
                hidden = hidden,
                executionHostId = json.text("executionHostId") ?: json.text("connectionId"),
            )
        }
    }
}

/** Project sections catalog returned by Orca's `mobileRelay.projectSections`. */
data class MobileProjectSectionsCatalog(
    val repos: List<MobileProjectSectionRepo>,
    val projects: List<OrcaProjectSummary>,
    val setups: List<ProjectHostSetupSummary>,
    val projectOrderBy: String,
    val projectGroups: List<OrcaProjectGroup>,
) {
    companion object {
        fun parse(json: JSONObject): MobileProjectSectionsCatalog? {
            val catalog = json.optJSONObject("catalog") ?: return null
            val projectOrderBy = when (catalog.trimmedText("projectOrderBy")) {
                "recent" -> "recent"
                else -> "manual"
            }
            return MobileProjectSectionsCatalog(
                repos = catalog.optJSONArray("repos").objects().mapNotNull(MobileProjectSectionRepo::parse),
                projects = catalog.optJSONArray("projects").objects().mapNotNull(OrcaProjectSummary::parse),
                setups = catalog.optJSONArray("setups").objects().mapNotNull(ProjectHostSetupSummary::parseSection),
                projectOrderBy = projectOrderBy,
                projectGroups = catalog.optJSONArray("projectGroups").objects().mapNotNull(OrcaProjectGroup::parse),
            )
        }
    }
}

/** Published artifact item parsed from Orca's `artifacts.mobileList`. */
data class ArtifactSummary(
    val slug: String,
    val title: String? = null,
    val originalFileName: String? = null,
    val sourceContentType: String,
    val updatedAt: String? = null,
    val expiresAt: String? = null,
    val shareUrl: String,
) {
    val displayName: String
        get() = title?.trim()?.ifEmpty { null }
            ?: originalFileName?.trim()?.ifEmpty { null }
            ?: slug

    val subtitle: String
        get() {
            val typeLabel = formatArtifactType(sourceContentType)
            val dateLabel = formatShortDate(updatedAt)
            return if (dateLabel != null) "$typeLabel · $dateLabel" else typeLabel
        }

    companion object {
        fun parse(json: JSONObject): ArtifactSummary? {
            val shareUrl = (json.opt("shareUrl") as? String)
                ?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) }
                ?: return null
            val artifact = json.optJSONObject("artifact") ?: return null
            val slug = artifact.trimmedText("slug") ?: return null
            val sourceContentType = artifact.trimmedText("sourceContentType") ?: return null
            return ArtifactSummary(
                slug = slug,
                title = artifact.trimmedText("title"),
                originalFileName = artifact.trimmedText("originalFileName"),
                sourceContentType = sourceContentType,
                updatedAt = artifact.trimmedText("updatedAt"),
                expiresAt = artifact.trimmedText("expiresAt"),
                shareUrl = shareUrl,
            )
        }
    }
}

/** Discriminated response union returned by Orca's `artifacts.mobileList`. */
sealed interface ArtifactListPage {
    data class Ok(
        val artifacts: List<ArtifactSummary>,
        val nextCursor: String? = null,
    ) : ArtifactListPage

    data object Disabled : ArtifactListPage
    data object ReconnectRequired : ArtifactListPage
    data object Unconfigured : ArtifactListPage

    companion object {
        fun parse(json: JSONObject): ArtifactListPage? = when (json.trimmedText("status")) {
            "ok" -> {
                val value = json.optJSONObject("value") ?: return null
                val artifactsArray = value.optJSONArray("artifacts") ?: return null
                Ok(
                    artifacts = artifactsArray.objects().mapNotNull(ArtifactSummary::parse),
                    nextCursor = value.trimmedText("nextCursor"),
                )
            }
            "disabled" -> Disabled
            "reconnect-required" -> ReconnectRequired
            "unconfigured" -> Unconfigured
            else -> null
        }
    }
}

/** Slack mirror status parsed from Orca's `connector.slackMirror.status`. */
data class SlackMirrorState(
    val channelName: String? = null,
    val external: Boolean = false,
    val archived: Boolean = false,
    val notInChannel: Boolean = false,
    val missing: Boolean = false,
    val dm: Boolean = false,
    val customize: Boolean = false,
) {
    val isWarning: Boolean
        get() = archived || notInChannel || missing

    val badgeLabel: String
        get() {
            val base = when {
                dm -> "DM"
                else -> {
                    val trimmed = channelName?.trim()?.ifEmpty { null }
                    when {
                        trimmed == null -> "Slack"
                        trimmed.startsWith("#") -> trimmed
                        else -> "#$trimmed"
                    }
                }
            }
            val parts = mutableListOf(base)
            if (external) parts += "External"
            if (isWarning) {
                val warnings = listOfNotNull(
                    "missing".takeIf { missing },
                    "archived".takeIf { archived },
                    "not in channel".takeIf { notInChannel },
                )
                parts += warnings.joinToString(", ")
            }
            return parts.joinToString(" · ")
        }

    companion object {
        private const val MAX_CHANNEL_NAME_LENGTH = 200

        fun parse(json: JSONObject): SlackMirrorState? {
            val status = json.optJSONObject("status") ?: return null
            val rawChannelName = status.opt("channelName") as? String
            val channelName = rawChannelName
                ?.takeIf { it.length <= MAX_CHANNEL_NAME_LENGTH && !it.hasUnsafeControlOrFormat() }
                ?.trim()
                ?.ifEmpty { null }
            return SlackMirrorState(
                channelName = channelName,
                external = status.opt("external") == true,
                archived = status.opt("archived") == true,
                notInChannel = status.opt("notInChannel") == true,
                missing = status.opt("missing") == true,
                dm = status.opt("dm") == true,
                customize = status.opt("customize") == true,
            )
        }
    }
}

const val AI_VAULT_TITLES_CAP = "aiVault.session-titles.v1"
const val AI_VAULT_ANTIGRAVITY_TITLES_CAP = "aiVault.antigravity-session-titles.v1"
const val AI_VAULT_MAX_TITLE_REQUESTS = 64

/** Session title entry parsed from Orca's `aiVault.resolveSessionTitles`. */
data class VaultResolvedTitle(
    val agent: String,
    val sessionId: String,
    val title: String,
    val kind: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): VaultResolvedTitle? {
            val agent = json.trimmedText("agent") ?: return null
            val sessionId = json.trimmedText("sessionId") ?: return null
            val title = json.trimmedText("title") ?: return null
            return VaultResolvedTitle(
                agent = agent,
                sessionId = sessionId,
                title = title,
                kind = json.trimmedText("kind"),
            )
        }

        fun parseList(json: JSONObject): List<VaultResolvedTitle> =
            json.optJSONArray("titles").objects().mapNotNull(::parse)
    }
}

/** Result payload parsed from Orca's `agentSession.earlierOperations`. */
data class EarlierOperationsResult(
    val earliestSequence: Long?,
    val supportsFromSequence: Boolean,
) {
    companion object {
        fun parse(json: JSONObject): EarlierOperationsResult? {
            if (!json.has("earliestSequence")) return null
            val earliestSequence = if (json.isNull("earliestSequence")) {
                null
            } else {
                json.nonNegativeExactLong("earliestSequence") ?: return null
            }
            return EarlierOperationsResult(
                earliestSequence = earliestSequence,
                supportsFromSequence = json.opt("supportsFromSequence") == true,
            )
        }
    }
}

private const val MAX_EARLIER_OPERATIONS_QUERY = 128

/** Builds strict RPC params for `agentSession.earlierOperations`, or `null` when out of bounds. */
fun earlierOperationsParams(
    sessionId: String,
    operationIds: List<String>,
    beforeSequence: Long,
    epoch: String? = null,
): JSONObject? {
    if (sessionId.hasUnsafeControlOrFormat()) return null
    val cleanSessionId = sessionId.trim().ifEmpty { return null }
    if (beforeSequence < 0L) return null
    val cleanOperationIds = ArrayList<String>(operationIds.size)
    val seenOperationIds = LinkedHashSet<String>()
    for (rawId in operationIds) {
        if (rawId.hasUnsafeControlOrFormat()) return null
        val cleanId = rawId.trim().ifEmpty { continue }
        if (seenOperationIds.add(cleanId)) {
            cleanOperationIds.add(cleanId)
        }
    }
    if (cleanOperationIds.isEmpty() || cleanOperationIds.size > MAX_EARLIER_OPERATIONS_QUERY) {
        return null
    }
    if (epoch != null && epoch.hasUnsafeControlOrFormat()) return null
    val cleanEpoch = epoch?.trim()?.ifEmpty { null }
    return JSONObject()
        .put("sessionId", cleanSessionId)
        .put("operationIds", JSONArray(cleanOperationIds))
        .put("beforeSequence", beforeSequence)
        .apply {
            if (cleanEpoch != null) {
                put("epoch", cleanEpoch)
            }
        }
}

private val SHORT_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val ISO_DATE_PREFIX = Regex("""\d{4}-\d{2}-\d{2}""")

private fun formatArtifactType(sourceContentType: String): String {
    val normalized = sourceContentType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return when (normalized) {
        "text/html", "application/xhtml+xml" -> "HTML"
        "text/markdown", "text/x-markdown" -> "Markdown"
        "text/plain" -> "Text"
        "application/pdf" -> "PDF"
        "application/json" -> "JSON"
        "" -> "Artifact"
        else -> normalized.substringAfter('/').ifEmpty { normalized }
    }
}

private fun formatShortDate(raw: String?): String? {
    val trimmed = raw?.trim()?.ifEmpty { null } ?: return null
    return runCatching {
        SHORT_DATE_FORMATTER.format(Instant.parse(trimmed).atOffset(ZoneOffset.UTC))
    }.getOrElse {
        trimmed.take(10).takeIf { it.matches(ISO_DATE_PREFIX) }
    }
}

private fun JSONObject.trimmedText(name: String): String? =
    (opt(name) as? String)?.trim()?.ifEmpty { null }

private fun JSONObject.optionalLong(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return exactLongOrNull(raw)
}

private fun JSONObject.nonNegativeExactLong(name: String): Long? {
    val raw = opt(name) as? Number ?: return null
    return exactLongOrNull(raw)?.takeIf { it >= 0L }
}

private fun exactLongOrNull(raw: Number): Long? = when (raw) {
    is Long -> raw
    is Int -> raw.toLong()
    is Short -> raw.toLong()
    is Byte -> raw.toLong()
    is BigInteger -> raw.takeIf { it in MIN_LONG_BIG_INT..MAX_LONG_BIG_INT }?.toLong()
    is BigDecimal -> runCatching { raw.longValueExact() }.getOrNull()
    else -> {
        val doubleValue = raw.toDouble()
        if (
            doubleValue.isFinite() &&
            doubleValue % 1.0 == 0.0 &&
            doubleValue >= MIN_LONG_DOUBLE &&
            doubleValue < MAX_LONG_EXCLUSIVE_DOUBLE
        ) {
            doubleValue.toLong()
        } else {
            null
        }
    }
}

private val MIN_LONG_BIG_INT: BigInteger = BigInteger.valueOf(Long.MIN_VALUE)
private val MAX_LONG_BIG_INT: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
private const val MIN_LONG_DOUBLE: Double = -9223372036854775808.0
private const val MAX_LONG_EXCLUSIVE_DOUBLE: Double = 9223372036854775808.0
