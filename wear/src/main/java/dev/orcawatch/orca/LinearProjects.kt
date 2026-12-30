package dev.orcawatch.orca

import org.json.JSONObject
import kotlin.math.roundToInt

private const val LINEAR_PROJECT_LIMIT_MIN = 1
private const val LINEAR_PROJECT_LIMIT_MAX = 50

/** True iff [workspaceId] is non-blank and does not denote the multi-workspace `"all"` selector. */
fun isConcreteLinearWorkspaceId(workspaceId: String?): Boolean {
    val trimmed = workspaceId?.trim() ?: return false
    return trimmed.isNotEmpty() && !trimmed.equals("all", ignoreCase = true)
}

/** Selectable priority value for Linear issue updates (`0..4`). */
data class LinearPriorityOption(val value: Int, val label: String)

/** Priority choices matching Orca's `LinearPriority` (`0..4`) contract. */
val LINEAR_PRIORITY_OPTIONS: List<LinearPriorityOption> = listOf(
    LinearPriorityOption(0, "None"),
    LinearPriorityOption(1, "Urgent"),
    LinearPriorityOption(2, "High"),
    LinearPriorityOption(3, "Medium"),
    LinearPriorityOption(4, "Low"),
)

/** Summary of one Linear project from `linear.listProjects` or `linear.getProject`. */
data class LinearProjectSummary(
    val id: String,
    val slugId: String? = null,
    val workspaceId: String? = null,
    val workspaceName: String? = null,
    val name: String,
    val description: String? = null,
    val status: String? = null,
    val health: String? = null,
    val priority: Int? = null,
    val priorityLabel: String? = null,
    val leadName: String? = null,
    val teamNames: List<String> = emptyList(),
    val progress: Double? = null,
    val issueCount: Int? = null,
    val completedIssueCount: Int? = null,
    val targetDate: String? = null,
) {
    /** Compact single-line subtitle for watch list rows. */
    val subtitle: String
        get() = buildSubtitle(includeWorkspace = true)

    /** Compact single-line subtitle for project detail headers where the eyebrow already shows `workspaceName`. */
    val detailSubtitle: String
        get() = buildSubtitle(includeWorkspace = false)

    private fun buildSubtitle(includeWorkspace: Boolean): String {
        val pct = progress?.takeIf { it.isFinite() }?.let { raw ->
            val value = if (raw <= 1.0) (raw * 100.0).roundToInt() else raw.roundToInt()
            "${value.coerceIn(0, 100)}%"
        }
        val issues = when {
            issueCount != null && issueCount > 0 && completedIssueCount != null ->
                "$completedIssueCount/$issueCount"
            issueCount == 1 -> "1 issue"
            issueCount != null && issueCount > 1 -> "$issueCount issues"
            else -> null
        }
        return listOfNotNull(
            status?.trim()?.ifEmpty { null },
            pct,
            issues,
            teamNames.takeIf { it.isNotEmpty() }?.joinToString(", "),
            if (includeWorkspace) workspaceName?.trim()?.ifEmpty { null } else null,
        ).joinToString(" · ")
    }

    companion object {
        fun parse(json: JSONObject): LinearProjectSummary? {
            val id = json.trimmedText("id") ?: return null
            val name = json.trimmedText("name") ?: return null
            val status = json.optJSONObject("status")?.trimmedText("name")
                ?: json.trimmedText("status")
            val priority = json.optionalInt("priority")
            val priorityLabel = json.trimmedText("priorityLabel")
                ?: priority?.takeIf { it in 1..4 }?.let { value ->
                    LINEAR_PRIORITY_OPTIONS.firstOrNull { it.value == value }?.label
                }
            val teamNames = json.optJSONArray("teams").objects().mapNotNull { team ->
                team.trimmedText("name") ?: team.trimmedText("key")
            }
            return LinearProjectSummary(
                id = id,
                slugId = json.trimmedText("slugId"),
                workspaceId = json.trimmedText("workspaceId"),
                workspaceName = json.trimmedText("workspaceName"),
                name = name,
                description = json.trimmedText("description"),
                status = status,
                health = json.trimmedText("health"),
                priority = priority,
                priorityLabel = priorityLabel,
                leadName = json.optJSONObject("lead")?.trimmedText("displayName"),
                teamNames = teamNames,
                progress = json.optionalFiniteDouble("progress"),
                issueCount = json.optionalInt("issueCount")?.takeIf { it >= 0 },
                completedIssueCount = json.optionalInt("completedIssueCount")?.takeIf { it >= 0 },
                targetDate = json.trimmedText("targetDate"),
            )
        }
    }
}

/** Detailed Linear project payload from `linear.getProject`. */
data class LinearProjectDetail(
    val summary: LinearProjectSummary,
    val milestones: List<String> = emptyList(),
    val latestUpdate: String? = null,
) {
    companion object {
        fun parse(json: JSONObject): LinearProjectDetail? {
            val summary = LinearProjectSummary.parse(json) ?: return null
            val milestones = json.optJSONArray("milestones").objects().mapNotNull { milestone ->
                milestone.trimmedText("name")
            }
            val latestUpdate = json.optJSONObject("latestUpdate")?.trimmedText("body")
                ?: json.trimmedText("latestUpdate")
            return LinearProjectDetail(
                summary = summary,
                milestones = milestones,
                latestUpdate = latestUpdate,
            )
        }
    }
}

/** Collection-level pagination and partial workspace error metadata from Linear list responses. */
data class LinearCollectionMeta(
    val hasMore: Boolean = false,
    val errors: List<String> = emptyList(),
)

/** Parses `hasMore` and `errors` metadata from a Linear collection RPC response. */
fun parseLinearCollectionMeta(json: JSONObject): LinearCollectionMeta {
    val hasMore = json.opt("hasMore") == true
    val rawErrors = json.optJSONArray("errors")
    val errors = buildList {
        if (rawErrors != null) {
            for (i in 0 until rawErrors.length()) {
                when (val item = rawErrors.opt(i)) {
                    is String -> item.trim().ifEmpty { null }?.let(::add)
                    is JSONObject -> {
                        val message = item.trimmedText("message") ?: continue
                        val workspaceName = item.trimmedText("workspaceName")
                        add(if (workspaceName != null) "$workspaceName: $message" else message)
                    }
                }
            }
        }
    }
    return LinearCollectionMeta(hasMore = hasMore, errors = errors)
}

/** Builds RPC params for `linear.listProjects`. */
fun linearListProjectsParams(
    query: String? = null,
    limit: Int = 20,
    workspaceId: String? = null,
    force: Boolean = false,
): JSONObject {
    val params = JSONObject()
        .put("limit", limit.coerceIn(LINEAR_PROJECT_LIMIT_MIN, LINEAR_PROJECT_LIMIT_MAX))
    query?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("query", it) }
    workspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("workspaceId", it) }
    if (force) params.put("force", true)
    return params
}

/** Builds RPC params for `linear.listProjectIssues`, or null if [projectId] or concrete [workspaceId] is invalid. */
fun linearListProjectIssuesParams(
    projectId: String,
    workspaceId: String,
    limit: Int = 30,
    force: Boolean = false,
): JSONObject? {
    val cleanProjectId = projectId.trim()
    val cleanWorkspaceId = workspaceId.trim()
    if (cleanProjectId.isEmpty() || !isConcreteLinearWorkspaceId(cleanWorkspaceId)) return null
    val params = JSONObject()
        .put("projectId", cleanProjectId)
        .put("workspaceId", cleanWorkspaceId)
        .put("limit", limit.coerceIn(LINEAR_PROJECT_LIMIT_MIN, LINEAR_PROJECT_LIMIT_MAX))
    if (force) params.put("force", true)
    return params
}

/** Builds RPC params for `linear.getProject`, or null if [projectId] or concrete [workspaceId] is invalid. */
fun linearGetProjectParams(
    projectId: String,
    workspaceId: String,
    force: Boolean = false,
): JSONObject? {
    val cleanProjectId = projectId.trim()
    val cleanWorkspaceId = workspaceId.trim()
    if (cleanProjectId.isEmpty() || !isConcreteLinearWorkspaceId(cleanWorkspaceId)) return null
    val params = JSONObject()
        .put("id", cleanProjectId)
        .put("workspaceId", cleanWorkspaceId)
    if (force) params.put("force", true)
    return params
}

/** Builds RPC params for `linear.updateIssue` priority updates, or null if [issueId] is blank or [priority] is outside `0..4`. */
fun linearIssuePriorityUpdateParams(
    issueId: String,
    priority: Int,
    workspaceId: String? = null,
): JSONObject? {
    val cleanIssueId = issueId.trim()
    if (cleanIssueId.isEmpty() || priority !in 0..4) return null
    val params = JSONObject()
        .put("id", cleanIssueId)
        .put("updates", JSONObject().put("priority", priority))
    workspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let { params.put("workspaceId", it) }
    return params
}

private fun JSONObject.trimmedText(name: String): String? =
    (opt(name) as? String)?.trim()?.ifEmpty { null }

private fun JSONObject.optionalInt(name: String): Int? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Int -> raw
        is Short -> raw.toInt()
        is Byte -> raw.toInt()
        is Long -> raw.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
        is Number -> raw.toDouble()
            .takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= Int.MIN_VALUE.toDouble() && it <= Int.MAX_VALUE.toDouble() }
            ?.toInt()
        else -> null
    }
}

private fun JSONObject.optionalFiniteDouble(name: String): Double? {
    if (!has(name) || isNull(name)) return null
    return when (val raw = opt(name)) {
        is Number -> raw.toDouble().takeIf { it.isFinite() }
        else -> null
    }
}
