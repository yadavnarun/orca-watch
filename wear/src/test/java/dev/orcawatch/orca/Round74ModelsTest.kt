package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round74ModelsTest {
    @Test
    fun cliUpdateResultParseHandlesEmptyObject() {
        val result = CliUpdateResult.parse(JSONObject())
        assertTrue(result.updates.isEmpty())
        assertEquals(0, result.currentCount)
    }

    @Test
    fun cliUpdateResultParseHandlesVersionVariantsCurrentCountAndSkipsBlankAgent() {
        val payload = JSONObject()
            .put(
                "updates",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("agent", "claude")
                            .put("installedVersion", "2.1.0")
                            .put("latestVersion", "2.1.4")
                            .put("runnable", true)
                            .put("message", "Bug fixes"),
                    )
                    .put(
                        JSONObject()
                            .put("agent", "codex")
                            .put("installedVersion", JSONObject.NULL)
                            .put("latestVersion", "0.9.2")
                            .put("runnable", false),
                    )
                    .put(
                        JSONObject()
                            .put("agent", "gemini")
                            .put("installedVersion", "1.0.0")
                            .put("latestVersion", "   "),
                    )
                    .put(
                        JSONObject()
                            .put("agent", "opencode"),
                    )
                    .put(
                        JSONObject()
                            .put("agent", "   ")
                            .put("latestVersion", "9.9.9"),
                    )
                    .put(
                        JSONObject()
                            .put("latestVersion", "8.8.8"),
                    ),
            )
            .put(
                "current",
                JSONArray()
                    .put(JSONObject().put("agent", "cursor"))
                    .put(JSONObject().put("agent", "aider"))
                    .put(JSONObject().put("agent", "devin")),
            )

        val result = CliUpdateResult.parse(payload)
        assertEquals(3, result.currentCount)
        assertEquals(4, result.updates.size)

        val claude = result.updates[0]
        assertEquals("claude", claude.agent)
        assertEquals("2.1.0", claude.installedVersion)
        assertEquals("2.1.4", claude.latestVersion)
        assertTrue(claude.runnable)
        assertEquals("Bug fixes", claude.message)
        assertEquals("2.1.0 → 2.1.4", claude.summaryLabel)

        val codex = result.updates[1]
        assertEquals("codex", codex.agent)
        assertNull(codex.installedVersion)
        assertEquals("0.9.2", codex.latestVersion)
        assertFalse(codex.runnable)
        assertNull(codex.message)
        assertEquals("Update to 0.9.2", codex.summaryLabel)

        val gemini = result.updates[2]
        assertEquals("gemini", gemini.agent)
        assertEquals("1.0.0", gemini.installedVersion)
        assertNull(gemini.latestVersion)
        assertFalse(gemini.runnable)
        assertNull(gemini.message)
        assertEquals("Update available", gemini.summaryLabel)

        val opencode = result.updates[3]
        assertEquals("opencode", opencode.agent)
        assertNull(opencode.installedVersion)
        assertNull(opencode.latestVersion)
        assertFalse(opencode.runnable)
        assertNull(opencode.message)
        assertEquals("Update available", opencode.summaryLabel)
    }

    @Test
    fun cliUpdateItemSummaryLabelTrimsBlankVersions() {
        assertEquals(
            "2.1.0 → 2.1.4",
            CliUpdateItem("claude", " 2.1.0 ", " 2.1.4 ", runnable = true, message = null).summaryLabel,
        )
        assertEquals(
            "Update to 2.1.4",
            CliUpdateItem("claude", "  ", "2.1.4", runnable = true, message = null).summaryLabel,
        )
        assertEquals(
            "Update available",
            CliUpdateItem("claude", "2.1.0", "  ", runnable = false, message = null).summaryLabel,
        )
        assertEquals(
            "Update available",
            CliUpdateItem("claude", null, null, runnable = false, message = null).summaryLabel,
        )
    }

    @Test
    fun gitLabTodoParseRejectsMissingOrInvalidIdOrTitle() {
        assertNull(GitLabTodo.parse(JSONObject()))
        assertNull(GitLabTodo.parse(JSONObject().put("targetTitle", "Fix build")))
        assertNull(GitLabTodo.parse(JSONObject().put("id", 0L).put("targetTitle", "Fix build")))
        assertNull(GitLabTodo.parse(JSONObject().put("id", -5L).put("targetTitle", "Fix build")))
        assertNull(GitLabTodo.parse(JSONObject().put("id", 42L)))
        assertNull(GitLabTodo.parse(JSONObject().put("id", 42L).put("targetTitle", JSONObject.NULL)))
        assertNull(GitLabTodo.parse(JSONObject().put("id", 42L).put("targetTitle", "   ")))
    }

    @Test
    fun gitLabTodoParseMapsFieldsAndTargetLabels() {
        val mr = GitLabTodo.parse(
            JSONObject()
                .put("id", 101L)
                .put("actionName", "review_requested")
                .put("targetType", "MergeRequest")
                .put("targetIid", 77)
                .put("targetTitle", "Refactor watch sync")
                .put("projectPath", "orca/watch")
                .put("authorUsername", "alice")
                .put("updatedAt", "2026-12-29T20:00:00Z")
                .put("state", "pending"),
        )!!
        assertEquals(101L, mr.id)
        assertEquals("review_requested", mr.actionName)
        assertEquals("MergeRequest", mr.targetType)
        assertEquals(77, mr.targetIid)
        assertEquals("Refactor watch sync", mr.targetTitle)
        assertEquals("orca/watch", mr.projectPath)
        assertEquals("alice", mr.authorUsername)
        assertEquals("2026-12-29T20:00:00Z", mr.updatedAt)
        assertEquals("pending", mr.state)
        assertEquals("Review requested", mr.actionLabel)
        assertEquals("MR !77", mr.targetLabel)

        val issue = GitLabTodo.parse(
            JSONObject()
                .put("id", 102)
                .put("actionName", "assigned")
                .put("targetType", "Issue")
                .put("targetIid", 12)
                .put("targetTitle", "Fix notification badge"),
        )!!
        assertEquals(102L, issue.id)
        assertEquals("Issue #12", issue.targetLabel)
        assertEquals("", issue.projectPath)
        assertEquals("", issue.authorUsername)
        assertEquals("", issue.updatedAt)
        assertEquals("", issue.state)

        val otherWithIid = GitLabTodo.parse(
            JSONObject()
                .put("id", 103L)
                .put("actionName", "marked")
                .put("targetType", "Epic")
                .put("targetIid", 5)
                .put("targetTitle", "Q1 roadmap"),
        )!!
        assertEquals("Epic #5", otherWithIid.targetLabel)

        val otherWithoutIid = GitLabTodo.parse(
            JSONObject()
                .put("id", 104L)
                .put("actionName", "marked")
                .put("targetType", "Design")
                .put("targetIid", JSONObject.NULL)
                .put("targetTitle", "Icon tweaks"),
        )!!
        assertNull(otherWithoutIid.targetIid)
        assertEquals("Design", otherWithoutIid.targetLabel)

        val invalidIid = GitLabTodo.parse(
            JSONObject()
                .put("id", 105L)
                .put("targetType", "Commit")
                .put("targetIid", 0)
                .put("targetTitle", "Initial commit"),
        )!!
        assertNull(invalidIid.targetIid)
        assertEquals("Commit", invalidIid.targetLabel)
    }

    @Test
    fun gitLabTodoActionLabelsCoverKnownMappingsAndFallback() {
        val cases = listOf(
            "review_requested" to "Review requested",
            "assigned" to "Assigned",
            "mentioned" to "Mentioned",
            "directly_addressed" to "Addressed you",
            "build_failed" to "Pipeline failed",
            "marked" to "Marked",
            "approval_required" to "Approval needed",
            "unbuildable_merge_train" to "Unbuildable merge train",
            "custom" to "Custom",
            "" to "",
        )
        for ((actionName, expectedLabel) in cases) {
            val todo = GitLabTodo(
                id = 1L,
                actionName = actionName,
                targetType = "Issue",
                targetIid = 1,
                targetTitle = "Test",
                projectPath = "group/repo",
                authorUsername = "bob",
                updatedAt = "2026-12-29T20:00:00Z",
                state = "pending",
            )
            assertEquals("actionName=$actionName", expectedLabel, todo.actionLabel)
        }
    }

    @Test
    fun workspaceMuteStateParseReturnsNullWhenKeyMissingOrNull() {
        assertNull(WorkspaceMuteState.parse(JSONObject()))
        assertNull(WorkspaceMuteState.parse(JSONObject().put("ui", JSONObject())))
        assertNull(
            WorkspaceMuteState.parse(
                JSONObject().put("notificationsMutedByWorktree", JSONObject.NULL),
            ),
        )
        assertNull(
            WorkspaceMuteState.parse(
                JSONObject().put(
                    "ui",
                    JSONObject().put("notificationsMutedByWorktree", JSONObject.NULL),
                ),
            ),
        )
        assertNull(
            WorkspaceMuteState.parse(
                JSONObject().put("notificationsMutedByWorktree", "invalid"),
            ),
        )
    }

    @Test
    fun workspaceMuteStateParseHandlesWrappedAndDirectMaps() {
        assertEquals(
            emptyMap<String, Boolean>(),
            WorkspaceMuteState.parse(
                JSONObject().put("notificationsMutedByWorktree", JSONObject()),
            ),
        )
        assertEquals(
            emptyMap<String, Boolean>(),
            WorkspaceMuteState.parse(
                JSONObject().put(
                    "ui",
                    JSONObject().put("notificationsMutedByWorktree", JSONObject()),
                ),
            ),
        )
        assertEquals(
            mapOf("w1" to true),
            WorkspaceMuteState.parse(
                JSONObject().put(
                    "notificationsMutedByWorktree",
                    JSONObject()
                        .put("w1", true)
                        .put("w2", false)
                        .put("w3", "true")
                        .put("w4", 1),
                ),
            ),
        )
        assertEquals(
            mapOf("w1" to true, "w3" to true),
            WorkspaceMuteState.parse(
                JSONObject().put(
                    "ui",
                    JSONObject().put(
                        "notificationsMutedByWorktree",
                        JSONObject()
                            .put("w1", true)
                            .put("w2", false)
                            .put("w3", true),
                    ),
                ),
            ),
        )
    }
}
