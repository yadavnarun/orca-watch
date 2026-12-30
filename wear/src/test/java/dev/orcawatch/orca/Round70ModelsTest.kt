package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round70ModelsTest {
    private val host = Host("h1", "Mac Mini")

    @Test
    fun parsesRestartResumeCandidateChatTerminalWaitingAndMissingSessionId() {
        val chat = RestartResumeCandidate.parse(
            JSONObject()
                .put("sessionId", "sess-1")
                .put("workspaceId", "wt-1")
                .put("agent", "claude")
                .put("trigger", "update")
                .put("recordedAt", 1_700_000_000_000L)
                .put("latestPrompt", "Fix the flaky test")
                .put("workspaceKind", "worktree")
                .put("model", "opus")
                .put("surface", "chat")
                .put(
                    "activity",
                    JSONObject().put("prompts", JSONArray().put(JSONObject().put("id", "p1"))),
                ),
            host,
        )
        assertNotNull(chat)
        chat!!
        assertEquals(host, chat.host)
        assertEquals("sess-1", chat.sessionId)
        assertEquals("wt-1", chat.workspaceId)
        assertEquals("claude", chat.agent)
        assertEquals("After update", chat.triggerLabel)
        assertEquals(1_700_000_000_000L, chat.recordedAt)
        assertEquals("Fix the flaky test", chat.latestPrompt)
        assertEquals("worktree", chat.workspaceKind)
        assertEquals("opus", chat.model)
        assertFalse(chat.isTerminal)
        assertTrue(chat.waitingForAnswer)

        val terminal = RestartResumeCandidate.parse(
            JSONObject()
                .put("sessionId", "sess-2")
                .put("agent", "codex")
                .put("trigger", "crash")
                .put("surface", "terminal")
                .put("activity", JSONObject().put("prompts", JSONArray())),
        )!!
        assertEquals(Host(null, ""), terminal.host)
        assertEquals("After crash", terminal.triggerLabel)
        assertEquals("codex", terminal.latestPrompt)
        assertNull(terminal.model)
        assertTrue(terminal.isTerminal)
        assertFalse(terminal.waitingForAnswer)

        val fallback = RestartResumeCandidate.parse(
            JSONObject().put("sessionId", "sess-3").put("trigger", "quit"),
        )!!
        assertEquals("After quit", fallback.triggerLabel)
        assertEquals("agent", fallback.agent)
        assertEquals("Interrupted chat", fallback.latestPrompt)

        val unknown = RestartResumeCandidate.parse(
            JSONObject().put("sessionId", "sess-4").put("trigger", "other"),
        )!!
        assertEquals("Interrupted", unknown.triggerLabel)

        assertNull(RestartResumeCandidate.parse(JSONObject().put("agent", "claude")))
        assertNull(RestartResumeCandidate.parse(JSONObject().put("sessionId", "   ")))
    }

    @Test
    fun parsesRestartResumeFailureWithRetryableAndFallbacks() {
        val retryable = RestartResumeFailure.parse(
            JSONObject()
                .put("sessionId", "sess-fail-1")
                .put("agent", "claude")
                .put("failedAt", 42_000L)
                .put("outcome", "unconfirmed")
                .put("reason", "Timed out waiting for agent")
                .put("retryable", true),
            host,
        )!!
        assertEquals("sess-fail-1", retryable.candidate.sessionId)
        assertEquals(host, retryable.candidate.host)
        assertEquals(42_000L, retryable.failedAt)
        assertEquals("unconfirmed", retryable.outcome)
        assertEquals("Timed out waiting for agent", retryable.reason)
        assertTrue(retryable.retryable)

        val defaults = RestartResumeFailure.parse(
            JSONObject().put("sessionId", "sess-fail-2"),
        )!!
        assertEquals(0L, defaults.failedAt)
        assertEquals("refused", defaults.outcome)
        assertEquals("Could not resume", defaults.reason)
        assertFalse(defaults.retryable)

        assertNull(RestartResumeFailure.parse(JSONObject().put("reason", "missing session")))
    }

    @Test
    fun parsesRestartResumeResultCountsAndSummary() {
        val result = RestartResumeResult.parse(
            JSONObject()
                .put(
                    "sessions",
                    JSONArray()
                        .put(JSONObject().put("sessionId", "s1").put("trigger", "update"))
                        .put(JSONObject().put("sessionId", "")),
                )
                .put(
                    "failed",
                    JSONArray()
                        .put(JSONObject().put("sessionId", "f1").put("reason", "Boom")),
                )
                .put("dismissed", 2)
                .put(
                    "resumed",
                    JSONArray()
                        .put(JSONObject().put("outcome", "resumed"))
                        .put(JSONObject().put("outcome", "refused"))
                        .put(JSONObject().put("outcome", "ignored")),
                )
                .put(
                    "continued",
                    JSONArray()
                        .put(JSONObject().put("outcome", "continued"))
                        .put(JSONObject().put("outcome", "pending"))
                        .put(JSONObject().put("outcome", "refused")),
                ),
        )
        assertEquals(1, result.sessions.size)
        assertEquals(1, result.failed.size)
        assertEquals(2, result.dismissed)
        assertEquals(1, result.resumedCount)
        assertEquals(2, result.continuedCount)
        assertEquals(2, result.refusedCount)
        assertEquals("2 continued · 1 resumed · 2 refused · 2 dismissed", result.summary)

        val empty = RestartResumeResult.parse(JSONObject())
        assertTrue(empty.sessions.isEmpty())
        assertTrue(empty.failed.isEmpty())
        assertEquals(0, empty.dismissed)
        assertEquals("Done", empty.summary)
    }

    @Test
    fun parsesTaskFolderStatusAcrossReposAndConvertsChangedFiles() {
        val status = TaskFolderStatus.parse(
            JSONObject()
                .put("workspaceRoot", "/work/task")
                .put("totalChangedFiles", 6)
                .put(
                    "repositories",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("rootPath", "/work/task/api")
                                .put("relativePath", "api")
                                .put("displayName", "API")
                                .put("branch", "feat/sync")
                                .put("upstream", "origin/feat/sync")
                                .put("ahead", 2)
                                .put("behind", 1)
                                .put(
                                    "changes",
                                    JSONArray()
                                        .put(
                                            JSONObject()
                                                .put("path", "src/added.kt")
                                                .put("indexStatus", "A")
                                                .put("worktreeStatus", " ")
                                                .put("staged", true),
                                        )
                                        .put(
                                            JSONObject()
                                                .put("path", "src/deleted.kt")
                                                .put("indexStatus", " ")
                                                .put("worktreeStatus", "D")
                                                .put("unstaged", true),
                                        )
                                        .put(
                                            JSONObject()
                                                .put("path", "src/new_name.kt")
                                                .put("oldPath", "src/old_name.kt")
                                                .put("indexStatus", "R")
                                                .put("staged", true),
                                        )
                                        .put(
                                            JSONObject()
                                                .put("path", "src/modified.kt")
                                                .put("indexStatus", "M")
                                                .put("worktreeStatus", "M")
                                                .put("staged", true)
                                                .put("unstaged", true),
                                        )
                                        .put(
                                            JSONObject()
                                                .put("path", "src/untracked.txt")
                                                .put("untracked", true),
                                        )
                                        .put(
                                            JSONObject()
                                                .put("path", "src/conflict.kt")
                                                .put("indexStatus", "U")
                                                .put("worktreeStatus", "U")
                                                .put("unmerged", true),
                                        ),
                                ),
                        )
                        .put(
                            JSONObject()
                                .put("rootPath", "/work/task/broken")
                                .put("relativePath", "broken")
                                .put("error", "Not a git repository"),
                        )
                        .put(JSONObject().put("displayName", "Missing Root")),
                ),
        )
        assertEquals("/work/task", status.workspaceRoot)
        assertEquals(6, status.totalChangedFiles)
        assertEquals(2, status.repositories.size)

        val api = status.repositories[0]
        assertEquals("API", api.displayName)
        assertEquals("feat/sync", api.branch)
        assertEquals("origin/feat/sync", api.upstream)
        assertEquals(2, api.ahead)
        assertEquals(1, api.behind)
        assertNull(api.error)

        assertEquals(listOf("A", "D", "R", "M", "?", "!"), api.changes.map { it.tag })
        assertEquals("src/old_name.kt", api.changes[2].oldPath)
        assertEquals("added.kt", api.changes[0].name)

        val converted = api.changes[0].toChangedFile()
        assertEquals(ChangedFile("src/added.kt", "A", staged = true, added = null, removed = null), converted)
        val unmergedConverted = api.changes[5].toChangedFile()
        assertEquals(ChangedFile("src/conflict.kt", "!", staged = false, added = null, removed = null), unmergedConverted)

        val broken = status.repositories[1]
        assertEquals("broken", broken.displayName)
        assertEquals("Not a git repository", broken.error)
        assertTrue(broken.changes.isEmpty())
    }

    @Test
    fun taskFolderStatusFallsBackTotalCountAndDisplayName() {
        val status = TaskFolderStatus.parse(
            JSONObject().put(
                "repositories",
                JSONArray().put(
                    JSONObject()
                        .put("rootPath", "/work/solo/")
                        .put("changes", JSONArray().put(JSONObject().put("path", "README.md"))),
                ),
            ),
        )
        assertEquals("", status.workspaceRoot)
        assertEquals(1, status.totalChangedFiles)
        assertEquals("solo", status.repositories.single().displayName)
        assertEquals("M", status.repositories.single().changes.single().tag)
    }

    @Test
    fun fromUnifiedDiffHandlesEmptyAndBoilerplateOnlyInputs() {
        val (emptyLines, emptyNote) = DiffPreview.fromUnifiedDiff("   \n\t ")
        assertTrue(emptyLines.isEmpty())
        assertEquals("Binary or empty diff. View in Orca.", emptyNote)

        val (binaryLines, binaryNote) = DiffPreview.fromUnifiedDiff(
            """
            diff --git a/image.png b/image.png
            index 1111111..2222222 100644
            Binary files a/image.png and b/image.png differ
            """.trimIndent(),
        )
        assertTrue(binaryLines.isEmpty())
        assertEquals("Binary or empty diff. View in Orca.", binaryNote)
    }

    @Test
    fun fromUnifiedDiffKeepsBannersHunksEditsAndSingleAdjacentContext() {
        val diff = """
            === Staged ===
            diff --git a/app.kt b/app.kt
            index abc..def 100644
            --- a/app.kt
            +++ b/app.kt
            @@ -1,7 +1,7 @@
             far before
             near before
            -old line
            +new line
             near after
             far after
            === Unstaged ===
            @@ -10,2 +10,2 @@
            -foo
            +bar
        """.trimIndent()
        val (lines, note) = DiffPreview.fromUnifiedDiff(diff)
        assertNull(note)
        assertEquals(
            listOf(
                DiffLine('@', "=== Staged ==="),
                DiffLine('@', "@@ -1,7 +1,7 @@"),
                DiffLine(' ', "near before"),
                DiffLine('-', "old line"),
                DiffLine('+', "new line"),
                DiffLine(' ', "near after"),
                DiffLine('@', "=== Unstaged ==="),
                DiffLine('@', "@@ -10,2 +10,2 @@"),
                DiffLine('-', "foo"),
                DiffLine('+', "bar"),
            ),
            lines,
        )
    }

    @Test
    fun fromUnifiedDiffReportsTruncationMarkersAndCapsAtSixtyLines() {
        val marked = """
            @@ -1,2 +1,2 @@
            -before
            +after
            ... (diff truncated)
        """.trimIndent()
        val (markedLines, markedNote) = DiffPreview.fromUnifiedDiff(marked)
        assertEquals("Truncated — view in Orca.", markedNote)
        assertEquals(
            listOf(
                DiffLine('@', "@@ -1,2 +1,2 @@"),
                DiffLine('-', "before"),
                DiffLine('+', "after"),
            ),
            markedLines,
        )

        val previewMarked = "+line\n... (file preview truncated)"
        val (_, previewNote) = DiffPreview.fromUnifiedDiff(previewMarked)
        assertEquals("Truncated — view in Orca.", previewNote)

        val huge = (1..80).joinToString("\n") { "+added line $it " + "x".repeat(120) }
        val (cappedLines, cappedNote) = DiffPreview.fromUnifiedDiff(huge)
        assertEquals(60, cappedLines.size)
        assertEquals("Truncated — view in Orca.", cappedNote)
        assertTrue(cappedLines.all { it.text.length == 90 })
    }
}
