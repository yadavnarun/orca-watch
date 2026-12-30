package dev.orcawatch.orca

import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// 1. agent.{list,show,read}
// ---------------------------------------------------------------------------

/** One open agent conversation row from `agent.list` or `agent.show`. */
data class AgentConversationRow(
    val orcaSessionId: String? = null,
    val kind: String,
    val agent: String? = null,
    val state: String,
    val title: String? = null,
    val displayName: String? = null,
    val worktreeId: String,
    val worktreeName: String? = null,
    val repoId: String? = null,
    val repoName: String? = null,
    val branch: String? = null,
    val lastAssistantMessage: String? = null,
    val toolName: String? = null,
    val updatedAt: Long? = null,
    val paneKey: String,
) {
    companion object {
        fun parse(json: JSONObject): AgentConversationRow? {
            val kind = json.trimmedText("kind") ?: return null
            val worktreeId = json.trimmedText("worktreeId") ?: return null
            val paneKey = json.trimmedText("paneKey") ?: return null
            return AgentConversationRow(
                orcaSessionId = json.trimmedText("orcaSessionId"),
                kind = kind,
                agent = json.trimmedText("agent"),
                state = json.trimmedText("state") ?: "idle",
                title = json.trimmedText("title"),
                displayName = json.trimmedText("displayName"),
                worktreeId = worktreeId,
                worktreeName = json.trimmedText("workspace") ?: json.trimmedText("worktreeName"),
                repoId = json.trimmedText("repoId"),
                repoName = json.trimmedText("repo") ?: json.trimmedText("repoName"),
                branch = json.trimmedText("branch"),
                lastAssistantMessage = json.trimmedText("lastAssistantMessage"),
                toolName = json.trimmedText("toolName"),
                updatedAt = json.optionalNonNegativeTimestamp("updatedAt"),
                paneKey = paneKey,
            )
        }
    }
}

/** Result payload parsed from `agent.list`. */
data class AgentListResult(
    val agents: List<AgentConversationRow>,
    val truncated: Boolean = false,
    val hostScope: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AgentListResult = AgentListResult(
            agents = json.optJSONArray("agents").objects().mapNotNull(AgentConversationRow::parse),
            truncated = json.opt("truncated") == true,
            hostScope = parseHostScopeSummary(json.opt("hostScope")),
        )
    }
}

/** Result payload parsed from `agent.show`. */
data class AgentShowResult(
    val orcaSessionId: String,
    val kind: String,
    val places: List<AgentConversationRow>,
) {
    companion object {
        fun parse(json: JSONObject): AgentShowResult? {
            val orcaSessionId = json.trimmedText("orcaSessionId") ?: return null
            val kind = json.trimmedText("kind") ?: return null
            return AgentShowResult(
                orcaSessionId = orcaSessionId,
                kind = kind,
                places = json.optJSONArray("places").objects().mapNotNull(AgentConversationRow::parse),
            )
        }
    }
}

/** Single conversation entry parsed from `agent.read`. */
data class AgentReadEntry(
    val kind: String,
    val role: String? = null,
    val text: String? = null,
    val toolName: String? = null,
    val toolSummary: String? = null,
    val error: String? = null,
    val shortened: Boolean = false,
    val timestamp: Long? = null,
    val pending: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): AgentReadEntry? {
            val kind = json.trimmedText("kind") ?: return null
            val tools = json.optJSONArray("tools").objects()
            val firstTool = tools.firstOrNull()
            val foldedToolsSummary = tools.mapNotNull { tool ->
                val name = tool.trimmedText("name") ?: return@mapNotNull null
                val toolState = tool.trimmedText("state")
                if (toolState != null) "$name ($toolState)" else name
            }.joinToString(", ").ifEmpty { null }
            val text = json.trimmedText("text")
            val error = json.trimmedText("error") ?: if (kind == "error") text else null
            val rawToolSummary = json.trimmedText("toolSummary") ?: json.trimmedText("state")
            val toolSummary = if (kind == "message" && tools.size > 1 && foldedToolsSummary != null) {
                foldedToolsSummary
            } else {
                rawToolSummary ?: foldedToolsSummary
            }
            return AgentReadEntry(
                kind = kind,
                role = json.trimmedText("role"),
                text = text,
                toolName = json.trimmedText("toolName")
                    ?: json.trimmedText("name")
                    ?: firstTool?.trimmedText("name"),
                toolSummary = toolSummary,
                error = error,
                shortened = json.opt("shortened") == true,
                timestamp = json.optionalNonNegativeTimestamp("timestamp")
                    ?: json.optionalNonNegativeTimestamp("updatedAt"),
                pending = json.optBoolean("pending", false),
            )
        }
    }
}

/** Result payload parsed from `agent.read`. */
data class AgentReadResult(
    val orcaSessionId: String,
    val kind: String,
    val agent: String? = null,
    val source: String,
    val state: String? = null,
    val entries: List<AgentReadEntry>,
    val limited: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): AgentReadResult? {
            val orcaSessionId = json.trimmedText("orcaSessionId") ?: return null
            val kind = json.trimmedText("kind") ?: return null
            val source = json.trimmedText("source") ?: return null
            return AgentReadResult(
                orcaSessionId = orcaSessionId,
                kind = kind,
                agent = json.trimmedText("agent"),
                source = source,
                state = json.trimmedText("state"),
                entries = json.optJSONArray("entries").objects().mapNotNull(AgentReadEntry::parse),
                limited = json.opt("limited") == true,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 2. worktree.{list,show,listRetiredNames}
// ---------------------------------------------------------------------------

/** Managed worktree record parsed from `worktree.list` or `worktree.show`. */
data class WorktreeRecord(
    val id: String,
    val repoId: String,
    val name: String,
    val branch: String? = null,
    val baseRef: String? = null,
    val path: String? = null,
    val isMainWorktree: Boolean = false,
    val isArchived: Boolean = false,
    val workspaceStatus: String? = null,
    val parentWorktreeId: String? = null,
    val childWorktreeIds: List<String> = emptyList(),
    val comment: String? = null,
    val linkedLinearIdentifier: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): WorktreeRecord? {
            val id = json.trimmedText("id") ?: return null
            val repoId = json.trimmedText("repoId") ?: return null
            val git = json.optJSONObject("git")
            val branch = (json.trimmedText("branch") ?: git?.trimmedText("branch"))
                ?.removePrefix("refs/heads/")
                ?.trim()
                ?.ifEmpty { null }
            val name = json.trimmedText("displayName")
                ?: json.trimmedText("name")
                ?: branch
                ?: id
            return WorktreeRecord(
                id = id,
                repoId = repoId,
                name = name,
                branch = branch,
                baseRef = json.trimmedText("baseRef"),
                path = json.trimmedText("path") ?: git?.trimmedText("path"),
                isMainWorktree = json.opt("isMainWorktree") == true || git?.opt("isMainWorktree") == true,
                isArchived = json.opt("isArchived") == true,
                workspaceStatus = json.trimmedText("workspaceStatus"),
                parentWorktreeId = json.trimmedText("parentWorktreeId"),
                childWorktreeIds = json.optJSONArray("childWorktreeIds").strings(),
                comment = json.trimmedText("comment"),
                linkedLinearIdentifier = json.trimmedText("linkedLinearIssue")
                    ?: json.trimmedText("linkedLinearIdentifier"),
            )
        }
    }
}

/** Result payload parsed from `worktree.list`. */
data class WorktreeListResult(
    val worktrees: List<WorktreeRecord>,
    val totalCount: Int = worktrees.size,
    val truncated: Boolean = false,
    val hostScope: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): WorktreeListResult {
            val worktrees = json.optJSONArray("worktrees").objects().mapNotNull(WorktreeRecord::parse)
            return WorktreeListResult(
                worktrees = worktrees,
                totalCount = json.optionalNonNegativeInt("totalCount") ?: worktrees.size,
                truncated = json.opt("truncated") == true,
                hostScope = parseHostScopeSummary(json.opt("hostScope")),
            )
        }
    }
}

/** Detailed worktree wrapper parsed from `worktree.show`. */
data class WorktreeDetail(
    val worktree: WorktreeRecord,
    val mobileFileRoot: String? = null,
    val botOwned: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): WorktreeDetail? {
            val worktreeObj = json.optJSONObject("worktree") ?: return null
            val worktree = WorktreeRecord.parse(worktreeObj) ?: return null
            return WorktreeDetail(
                worktree = worktree,
                mobileFileRoot = json.trimmedText("mobileFileRoot"),
                botOwned = json.opt("botOwned") == true,
            )
        }
    }
}

/** Retired worktree names and exhausted tier counts parsed from `worktree.listRetiredNames`. */
data class RetiredWorktreeNames(
    val byRepo: Map<String, List<String>>,
    val tiersByRepo: Map<String, Int>,
) {
    companion object {
        fun parse(json: JSONObject): RetiredWorktreeNames {
            val byRepo = LinkedHashMap<String, List<String>>()
            val namesObj = json.optJSONObject("retiredNamesByRepo")
            if (namesObj != null) {
                val keys = namesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cleanKey = key.trim()
                    if (cleanKey.isEmpty()) continue
                    byRepo[cleanKey] = namesObj.optJSONArray(key).strings()
                }
            }
            val tiersByRepo = LinkedHashMap<String, Int>()
            val tiersObj = json.optJSONObject("retiredNameTiersByRepo")
            if (tiersObj != null) {
                val keys = tiersObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cleanKey = key.trim()
                    if (cleanKey.isEmpty()) continue
                    val tier = tiersObj.optionalNonNegativeInt(key) ?: continue
                    tiersByRepo[cleanKey] = tier
                }
            }
            return RetiredWorktreeNames(byRepo = byRepo, tiersByRepo = tiersByRepo)
        }
    }
}

// ---------------------------------------------------------------------------
// 3. github.{repoSlug,repoIssueSource,workItem,workItemByOwnerRepo}
// ---------------------------------------------------------------------------

/** GitHub repository identity parsed from `github.repoSlug` or `github.repoIssueSource`. */
data class GitHubOwnerRepo(
    val owner: String,
    val repo: String,
    val host: String? = null,
) {
    val slugLabel: String
        get() = "${host?.let { "$it/" }.orEmpty()}$owner/$repo"

    companion object {
        fun parse(json: JSONObject): GitHubOwnerRepo? {
            val target = when {
                json.has("owner") -> json
                json.has("value") -> json.optJSONObject("value") ?: return null
                json.has("ownerRepo") -> json.optJSONObject("ownerRepo") ?: return null
                else -> return null
            }
            val owner = target.trimmedText("owner") ?: return null
            val repo = target.trimmedText("repo") ?: target.trimmedText("ownerRepo") ?: return null
            return GitHubOwnerRepo(
                owner = owner,
                repo = repo,
                host = target.trimmedText("host"),
            )
        }
    }
}

/** Compact GitHub issue or PR summary parsed from `github.workItem` or `github.workItemByOwnerRepo`. */
data class GitHubWorkItemBrief(
    val number: Int,
    val type: String,
    val title: String,
    val state: String? = null,
    val url: String? = null,
    val author: String? = null,
    val draft: Boolean = false,
    val labels: List<String> = emptyList(),
    val updatedAt: Long? = null,
) {
    companion object {
        fun parse(json: JSONObject): GitHubWorkItemBrief? {
            val target = when {
                json.has("number") -> json
                json.has("value") -> json.optJSONObject("value") ?: return null
                else -> return null
            }
            val number = target.optionalInt("number")?.takeIf { it > 0 } ?: return null
            val type = target.trimmedText("type") ?: return null
            val title = target.trimmedText("title") ?: return null
            val state = target.trimmedText("state")
            val author = target.trimmedText("author")
                ?: target.optJSONObject("author")?.trimmedText("login")
            val draft = target.opt("isDraft") == true || target.opt("draft") == true || state == "draft"
            return GitHubWorkItemBrief(
                number = number,
                type = type,
                title = title,
                state = state,
                url = (target.opt("url") as? String)?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) },
                author = author,
                draft = draft,
                labels = target.optJSONArray("labels").strings(),
                updatedAt = target.optionalEpochMillis("updatedAt"),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 4. linear.{listCustomViews,getCustomView,listCustomViewIssues,
//            listCustomViewProjects,resolveCurrentIssue,issueContext,
//            agentSearchIssues}
// ---------------------------------------------------------------------------

/**
 * Custom view summary parsed from `linear.listCustomViews` or `linear.getCustomView`.
 *
 * For `linear.listCustomViewIssues` and `linear.listCustomViewProjects`, reuse
 * [LinearIssue.parse] and [LinearProjectSummary.parse] on the response `"items"` array.
 */
data class LinearCustomViewSummary(
    val id: String,
    val name: String,
    val description: String? = null,
    val model: String,
    val icon: String? = null,
    val color: String? = null,
    val shared: Boolean = false,
    val teamName: String? = null,
    val ownerName: String? = null,
    val workspaceId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): LinearCustomViewSummary? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            val model = json.trimmedText("model") ?: return null
            val team = json.optJSONObject("team")
            val owner = json.optJSONObject("owner") ?: json.optJSONObject("creator")
            return LinearCustomViewSummary(
                id = id,
                name = name,
                description = json.trimmedText("description"),
                model = model,
                icon = json.trimmedText("icon"),
                color = json.trimmedText("color"),
                shared = json.opt("shared") == true,
                teamName = team?.trimmedText("name") ?: team?.trimmedText("key"),
                ownerName = owner?.trimmedText("displayName"),
                workspaceId = json.trimmedText("workspaceId"),
            )
        }

        /** Parses `linear.getCustomView`, accepting `{"value": null}`, `{"view": null}`, wrapped, or direct objects. */
        fun parseNullable(json: JSONObject): LinearCustomViewSummary? {
            val target = when {
                json.has("id") -> json
                json.has("value") -> json.optJSONObject("value") ?: return null
                json.has("view") -> json.optJSONObject("view") ?: return null
                else -> return null
            }
            return parse(target)
        }
    }
}

/** Collection payload parsed from `linear.listCustomViews`. */
data class LinearCustomViewsResult(
    val items: List<LinearCustomViewSummary>,
    val hasMore: Boolean = false,
) {
    companion object {
        fun parse(json: JSONObject): LinearCustomViewsResult = LinearCustomViewsResult(
            items = json.optJSONArray("items").objects().mapNotNull(LinearCustomViewSummary::parse),
            hasMore = json.opt("hasMore") == true,
        )
    }
}

/** Linked issue resolved for a worktree from `linear.resolveCurrentIssue`. */
data class LinearCurrentIssueLink(
    val identifier: String,
    val workspaceId: String? = null,
    val organizationUrlKey: String? = null,
    val worktreeId: String? = null,
    val worktreePath: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): LinearCurrentIssueLink? {
            val target = when {
                json.has("identifier") -> json
                json.has("value") -> json.optJSONObject("value") ?: return null
                else -> return null
            }
            val identifier = target.trimmedText("identifier") ?: return null
            return LinearCurrentIssueLink(
                identifier = identifier,
                workspaceId = target.trimmedText("workspaceId"),
                organizationUrlKey = target.trimmedText("organizationUrlKey"),
                worktreeId = target.trimmedText("worktreeId"),
                worktreePath = target.trimmedText("worktreePath"),
            )
        }
    }
}

/** Related issue summary inside `linear.issueContext`. */
data class LinearIssueRelationSummary(
    val type: String,
    val identifier: String,
    val title: String? = null,
    val state: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): LinearIssueRelationSummary? {
            val type = json.trimmedText("relationship") ?: json.trimmedText("type") ?: return null
            val related = json.optJSONObject("relatedIssue")
            val identifier = related?.trimmedText("identifier")
                ?: json.trimmedText("identifier")
                ?: return null
            val state = related?.optJSONObject("state")?.trimmedText("name")
                ?: related?.trimmedText("state")
                ?: json.optJSONObject("state")?.trimmedText("name")
                ?: json.trimmedText("state")
            return LinearIssueRelationSummary(
                type = type,
                identifier = identifier,
                title = related?.trimmedText("title") ?: json.trimmedText("title"),
                state = state,
            )
        }
    }
}

/** Sub-issue summary inside `linear.issueContext`. */
data class LinearIssueChildSummary(
    val identifier: String,
    val title: String,
    val state: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): LinearIssueChildSummary? {
            val identifier = json.trimmedText("identifier") ?: return null
            val title = json.trimmedText("title") ?: return null
            val state = json.optJSONObject("state")?.trimmedText("name") ?: json.trimmedText("state")
            return LinearIssueChildSummary(
                identifier = identifier,
                title = title,
                state = state,
            )
        }
    }
}

/** Attachment metadata summary inside `linear.issueContext`. */
data class LinearIssueAttachmentSummary(
    val title: String,
    val subtitle: String? = null,
    val url: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): LinearIssueAttachmentSummary? {
            val url = (json.opt("url") as? String)?.let { normalizeSafeUrl(it, WEB_URL_SCHEMES) }
            val title = json.trimmedText("title") ?: url ?: return null
            return LinearIssueAttachmentSummary(
                title = title,
                subtitle = json.trimmedText("subtitle") ?: json.trimmedText("source"),
                url = url,
            )
        }
    }
}

/** Condensed issue context parsed from `linear.issueContext`. */
data class LinearIssueContext(
    val identifier: String,
    val children: List<LinearIssueChildSummary>,
    val relations: List<LinearIssueRelationSummary>,
    val attachments: List<LinearIssueAttachmentSummary>,
) {
    companion object {
        fun parse(json: JSONObject): LinearIssueContext? {
            val identifier = json.optJSONObject("issue")?.trimmedText("identifier")
                ?: json.optJSONObject("meta")?.optJSONObject("resolved")?.trimmedText("identifier")
                ?: json.trimmedText("identifier")
                ?: return null
            return LinearIssueContext(
                identifier = identifier,
                children = json.optJSONArray("children").objects().mapNotNull(LinearIssueChildSummary::parse),
                relations = json.optJSONArray("relations").objects().mapNotNull(LinearIssueRelationSummary::parse),
                attachments = json.optJSONArray("attachments").objects().mapNotNull(LinearIssueAttachmentSummary::parse),
            )
        }
    }
}

/** Search payload parsed from `linear.agentSearchIssues`, reusing [LinearIssue]. */
data class LinearAgentSearchResult(
    val items: List<LinearIssue>,
    val partial: Boolean = false,
    val workspaceErrors: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): LinearAgentSearchResult {
            val rawItems = json.optJSONArray("issues") ?: json.optJSONArray("items")
            val items = rawItems.objects().mapNotNull { obj ->
                val parsed = LinearIssue.parse(obj) ?: return@mapNotNull null
                val nestedWorkspaceId = obj.optJSONObject("workspace")?.trimmedText("id")
                if (parsed.workspaceId == null && nestedWorkspaceId != null) {
                    parsed.copy(workspaceId = nestedWorkspaceId)
                } else {
                    parsed
                }
            }
            val meta = json.optJSONObject("meta")
            val partial = meta?.opt("partial") == true || json.opt("partial") == true
            val rawErrors = meta?.optJSONArray("workspaceErrors") ?: json.optJSONArray("workspaceErrors")
            val workspaceErrors = parseWorkspaceErrors(rawErrors)
            return LinearAgentSearchResult(
                items = items,
                partial = partial,
                workspaceErrors = workspaceErrors,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 5. accounts.antigravityList
// ---------------------------------------------------------------------------

/** One saved Antigravity account row from `accounts.antigravityList`. */
data class AntigravityAccountEntry(
    val id: String,
    val email: String? = null,
    val label: String? = null,
    val isActive: Boolean = false,
    val unread: Boolean = false,
    val expiredAt: Long? = null,
    val cannotRefresh: Boolean = false,
) {
    companion object {
        fun parse(
            json: JSONObject,
            activeAccountId: String? = null,
            currentAccount: JSONObject? = null,
        ): AntigravityAccountEntry? {
            val id = json.trimmedText("id") ?: return null
            val isActive = (activeAccountId != null && id == activeAccountId) || json.opt("isActive") == true
            val activeCurrent = if (isActive) currentAccount else null
            return AntigravityAccountEntry(
                id = id,
                email = json.trimmedText("email"),
                label = json.trimmedText("displayName") ?: json.trimmedText("label"),
                isActive = isActive,
                unread = json.opt("unread") == true || activeCurrent?.opt("unread") == true,
                expiredAt = json.optionalNonNegativeTimestamp("expiredAt")
                    ?: activeCurrent?.optionalNonNegativeTimestamp("expiredAt"),
                cannotRefresh = json.opt("cannotRefresh") == true || activeCurrent?.opt("cannotRefresh") == true,
            )
        }
    }
}

/** Antigravity account and chat routing state parsed from `accounts.antigravityList`. */
data class AntigravityAccountState(
    val accounts: List<AntigravityAccountEntry>,
    val activeAccountId: String? = null,
    val currentAccountId: String? = null,
    val selectedAccountId: String? = null,
    val agyInstalled: Boolean? = null,
    val chatUsesAgy: Boolean? = null,
    val chatAgySignedOut: Boolean? = null,
    val chatAgyVersion: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): AntigravityAccountState {
            val activeAccountId = json.trimmedText("activeAccountId")
            val currentAccount = json.optJSONObject("currentAccount")
            val accounts = json.optJSONArray("accounts").objects().mapNotNull { entry ->
                AntigravityAccountEntry.parse(entry, activeAccountId, currentAccount)
            }
            val currentAccountId = json.trimmedText("currentAccountId")
                ?: currentAccount?.trimmedText("id")
                ?: activeAccountId.takeIf { currentAccount != null }
            return AntigravityAccountState(
                accounts = accounts,
                activeAccountId = activeAccountId,
                currentAccountId = currentAccountId,
                selectedAccountId = json.trimmedText("selectedAccountId"),
                agyInstalled = json.optionalStrictBoolean("agyInstalled"),
                chatUsesAgy = json.optionalStrictBoolean("chatUsesAgy"),
                chatAgySignedOut = json.optionalStrictBoolean("chatAgySignedOut"),
                chatAgyVersion = json.trimmedText("chatAgyVersion"),
            )
        }
    }
}

private const val MAX_WSL_DISTRO_LENGTH = 255

/**
 * Builds STRICT params matching `AntigravityAccountListParams` (`.strict()`).
 *
 * Only emits `"runtime"`, optional `"wslDistro"` when `runtime == "wsl"` and non-blank,
 * and optional `"usageMenu": true` when [usageMenu] is true.
 */
fun antigravityListParams(
    runtime: String = "host",
    wslDistro: String? = null,
    usageMenu: Boolean = false,
): JSONObject {
    require(runtime == "host" || runtime == "wsl") { "runtime must be 'host' or 'wsl'" }
    val params = JSONObject().put("runtime", runtime)
    if (runtime == "wsl") {
        require(wslDistro == null || !wslDistro.hasUnsafeControlOrFormat()) {
            "wslDistro contains invalid control characters"
        }
        val cleanDistro = wslDistro?.trim()?.ifEmpty { null }
        if (cleanDistro != null) {
            require(cleanDistro.length <= MAX_WSL_DISTRO_LENGTH) { "wslDistro exceeds $MAX_WSL_DISTRO_LENGTH characters" }
            params.put("wslDistro", cleanDistro)
        }
    }
    if (usageMenu) {
        params.put("usageMenu", true)
    }
    return params
}

// ---------------------------------------------------------------------------
// 6. orcaAccount.status
// ---------------------------------------------------------------------------

/** Cloud organization entry parsed from `orcaAccount.status` (`OrcaCloudOrgSummary`). */
data class OrcaAccountOrg(
    val orgId: String,
    val name: String,
    val role: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): OrcaAccountOrg? {
            val orgId = json.trimmedText("orgId") ?: return null
            val name = json.trimmedText("name") ?: orgId
            return OrcaAccountOrg(
                orgId = orgId,
                name = name,
                role = json.trimmedText("role"),
            )
        }
    }
}

/** Host Orca account sign-in state parsed from `orcaAccount.status`. */
data class OrcaAccountStatus(
    val state: String,
    val email: String? = null,
    val displayName: String? = null,
    val orgName: String? = null,
    val organizations: List<String> = emptyList(),
    val lastConfirmedAt: Long? = null,
    val reason: String? = null,
    val storageKind: String? = null,
    val orgId: String? = null,
    val orgs: List<OrcaAccountOrg> = emptyList(),
) {
    val needsReconnect: Boolean
        get() = state == "reconnect-required"

    val storageWarning: Boolean
        get() = storageKind != null && storageKind != "os-keychain"

    companion object {
        fun parse(json: JSONObject): OrcaAccountStatus? {
            val state = json.trimmedText("state") ?: return null
            val storageKind = json.optJSONObject("storage")?.trimmedText("kind")
                ?: json.trimmedText("storageKind")
            val (orgs, organizationNames) = parseOrganizations(json.optJSONArray("organizations"))
            return OrcaAccountStatus(
                state = state,
                email = json.trimmedText("email"),
                displayName = json.trimmedText("displayName"),
                orgName = json.trimmedText("orgName"),
                organizations = organizationNames,
                lastConfirmedAt = json.optionalNonNegativeTimestamp("lastConfirmedAt"),
                reason = json.trimmedText("reason"),
                storageKind = storageKind,
                orgId = json.trimmedText("orgId"),
                orgs = orgs,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 7. terminal.agentStatus
// ---------------------------------------------------------------------------

/** Agent running status for one terminal handle parsed from `terminal.agentStatus`. */
data class TerminalAgentStatus(
    val handle: String,
    val isRunningAgent: Boolean,
    val status: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalAgentStatus? {
            val body = json.optJSONObject("agentStatus") ?: json
            val handle = body.trimmedText("handle") ?: return null
            return TerminalAgentStatus(
                handle = handle,
                isRunningAgent = body.opt("isRunningAgent") == true,
                status = body.trimmedText("status"),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 8. files.stat
// ---------------------------------------------------------------------------

private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L
private const val BYTES_PER_GB = 1024L * 1024L * 1024L
private const val POSIX_PERMISSION_MASK = 0x0FFF

/** File metadata parsed from `files.stat`. */
data class FileStatInfo(
    val size: Long,
    val isDirectory: Boolean,
    val mtime: Long? = null,
    val mode: Int? = null,
    val ctime: Long? = null,
) {
    val formattedSize: String
        get() = when {
            size < BYTES_PER_KB -> "$size B"
            size < BYTES_PER_MB -> String.format(Locale.US, "%.1f KB", size / BYTES_PER_KB.toDouble())
            size < BYTES_PER_GB -> String.format(Locale.US, "%.1f MB", size / BYTES_PER_MB.toDouble())
            else -> String.format(Locale.US, "%.1f GB", size / BYTES_PER_GB.toDouble())
        }

    val modeOctal: String?
        get() = mode?.let { (it and POSIX_PERMISSION_MASK).toString(8).padStart(4, '0') }

    companion object {
        fun parse(json: JSONObject): FileStatInfo? {
            val size = json.optionalNonNegativeLong("size") ?: return null
            val isDirectory = json.opt("isDirectory") as? Boolean ?: return null
            return FileStatInfo(
                size = size,
                isDirectory = isDirectory,
                mtime = json.optionalNonNegativeTimestamp("mtime"),
                mode = json.optionalNonNegativeInt("mode"),
                ctime = json.optionalNonNegativeTimestamp("ctime"),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 9. settings.{getAgentLaunch,getTerminalQuickCommands}
// ---------------------------------------------------------------------------

/** Summary of host agent launch preferences parsed from `settings.getAgentLaunch`. */
data class AgentLaunchSettingsSummary(
    val defaultAgent: String? = null,
    val permissionMode: String? = null,
    val autoPermissionMode: Boolean = false,
    val disabledAgents: List<String> = emptyList(),
) {
    companion object {
        fun parse(json: JSONObject): AgentLaunchSettingsSummary {
            val body = json.optJSONObject("settings") ?: json
            val disabled = body.optJSONArray("disabledTuiAgents") ?: body.optJSONArray("disabledAgents")
            return AgentLaunchSettingsSummary(
                defaultAgent = body.trimmedText("defaultTuiAgent") ?: body.trimmedText("defaultAgent"),
                permissionMode = body.trimmedText("permissionMode"),
                autoPermissionMode = body.opt("autoPermissionMode") == true,
                disabledAgents = disabled.strings(),
            )
        }
    }
}

/** One saved terminal quick command or agent prompt from `settings.getTerminalQuickCommands`. */
data class TerminalQuickCommandSummary(
    val id: String,
    val label: String,
    val command: String,
    val scope: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): TerminalQuickCommandSummary? {
            val id = json.trimmedText("id") ?: return null
            val label = json.trimmedText("label") ?: return null
            val command = json.trimmedText("command") ?: json.trimmedText("prompt") ?: return null
            val scope = when (val rawScope = json.opt("scope")) {
                is String -> rawScope.trim().ifEmpty { null }
                is JSONObject -> {
                    val type = rawScope.trimmedText("type")
                    val repoId = rawScope.trimmedText("repoId")
                    if (type == "repo" && repoId != null) "repo:$repoId" else type
                }
                else -> null
            }
            return TerminalQuickCommandSummary(
                id = id,
                label = label,
                command = command,
                scope = scope,
            )
        }

        fun parseList(json: JSONObject): List<TerminalQuickCommandSummary> {
            val array = json.optJSONArray("terminalQuickCommands") ?: json.optJSONArray("commands")
            return array.objects().mapNotNull(::parse)
        }
    }
}

// ---------------------------------------------------------------------------
// 10. ui.{getJiraQuickFilters,getJiraSavedFilters}
// ---------------------------------------------------------------------------

/** Selected Jira status filters parsed from `ui.getJiraQuickFilters`. */
data class JiraQuickFilters(
    val statuses: List<String>,
) {
    companion object {
        fun parse(json: JSONObject): JiraQuickFilters = JiraQuickFilters(
            statuses = json.optJSONArray("statuses").strings(),
        )
    }
}

/** One saved Jira JQL filter parsed from `ui.getJiraSavedFilters`. */
data class JiraSavedFilterSummary(
    val id: String,
    val name: String,
    val jql: String,
) {
    companion object {
        fun parse(json: JSONObject): JiraSavedFilterSummary? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            val jql = json.trimmedText("jql") ?: return null
            return JiraSavedFilterSummary(id = id, name = name, jql = jql)
        }
    }
}

/** Saved Jira JQL filters and active selection parsed from `ui.getJiraSavedFilters`. */
data class JiraSavedFiltersResult(
    val filters: List<JiraSavedFilterSummary>,
    val activeFilterId: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): JiraSavedFiltersResult {
            val filters = json.optJSONArray("filters").objects().mapNotNull(JiraSavedFilterSummary::parse)
            val activeFilterId = json.trimmedText("activeFilterId")
                ?.takeIf { candidate -> filters.any { it.id == candidate } }
            return JiraSavedFiltersResult(
                filters = filters,
                activeFilterId = activeFilterId,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 11. session.tabs.listAll
// ---------------------------------------------------------------------------

/** Compact per-worktree tab snapshot parsed from `session.tabs.listAll`. */
data class SessionTabsAllSnapshot(
    val worktreeId: String,
    val tabCount: Int,
    val activeTabTitle: String? = null,
    val activeTabKind: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): SessionTabsAllSnapshot? {
            val worktreeId = json.trimmedText("worktree") ?: json.trimmedText("worktreeId") ?: return null
            val tabs = json.optJSONArray("tabs").objects()
            val activeTabId = json.trimmedText("activeTabId")
            val activeTab = activeTabId?.let { id -> tabs.firstOrNull { it.trimmedText("id") == id } }
            return SessionTabsAllSnapshot(
                worktreeId = worktreeId,
                tabCount = json.optionalNonNegativeInt("tabCount") ?: tabs.size,
                activeTabTitle = activeTab?.trimmedText("title") ?: json.trimmedText("activeTabTitle"),
                activeTabKind = json.trimmedText("activeTabType")
                    ?: activeTab?.trimmedText("type")
                    ?: json.trimmedText("activeTabKind"),
            )
        }
    }
}

/** Inventory payload parsed from `session.tabs.listAll`. */
data class SessionTabsAllResult(
    val snapshots: List<SessionTabsAllSnapshot>,
    val authoritative: Boolean? = null,
) {
    companion object {
        fun parse(json: JSONObject): SessionTabsAllResult = SessionTabsAllResult(
            snapshots = json.optJSONArray("snapshots").objects().mapNotNull(SessionTabsAllSnapshot::parse),
            authoritative = json.optionalStrictBoolean("authoritative"),
        )
    }
}

// ---------------------------------------------------------------------------
// File-private JSON parsing helpers
// ---------------------------------------------------------------------------

private fun parseHostScopeSummary(raw: Any?): String? = when (raw) {
    is String -> raw.trim().ifEmpty { null }
    is JSONObject -> {
        val hostIds = raw.optJSONArray("hostIds").strings()
        val omittedHostIds = raw.optJSONArray("omittedHostIds").strings()
        when {
            hostIds.isEmpty() && omittedHostIds.isEmpty() -> null
            omittedHostIds.isEmpty() -> hostIds.joinToString(", ")
            hostIds.isEmpty() -> "omitted: ${omittedHostIds.joinToString(", ")}"
            else -> "${hostIds.joinToString(", ")} (omitted: ${omittedHostIds.joinToString(", ")})"
        }
    }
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

private fun parseOrganizations(rawOrgs: JSONArray?): Pair<List<OrcaAccountOrg>, List<String>> {
    if (rawOrgs == null) return emptyList<OrcaAccountOrg>() to emptyList()
    val orgs = ArrayList<OrcaAccountOrg>()
    val names = ArrayList<String>()
    for (i in 0 until rawOrgs.length()) {
        when (val item = rawOrgs.opt(i)) {
            is String -> item.trim().ifEmpty { null }?.let(names::add)
            is JSONObject -> {
                val org = OrcaAccountOrg.parse(item)
                if (org != null) {
                    orgs.add(org)
                    names.add(org.name)
                } else {
                    item.trimmedText("name")?.let(names::add)
                }
            }
        }
    }
    return orgs to names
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

private fun JSONObject.optionalNonNegativeTimestamp(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    val raw = opt(name) as? Number ?: return null
    return when (raw) {
        is Long -> raw.takeIf { it >= 0L }
        is Int -> raw.takeIf { it >= 0 }?.toLong()
        is Short -> raw.takeIf { it >= 0 }?.toLong()
        is Byte -> raw.takeIf { it >= 0 }?.toLong()
        is BigInteger -> raw.takeIf { it >= BigInteger.ZERO && it <= MAX_LONG_BIG_INT }?.toLong()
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

private fun JSONObject.optionalEpochMillis(name: String): Long? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Number -> optionalNonNegativeTimestamp(name)
        is String -> raw.trim().ifEmpty { null }?.let { text ->
            runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
        }
        else -> null
    }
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
private val MAX_LONG_EXCLUSIVE_DECIMAL: BigDecimal = BigDecimal("9223372036854775808")
