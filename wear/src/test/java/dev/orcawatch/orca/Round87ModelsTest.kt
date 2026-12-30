package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round87ModelsTest {
    @Test
    fun gitSummaryRetainsUnresolvedConflictsPastMaxFilesCapAndLateDuplicate() {
        val entries = JSONArray()
        // Indices 0..11: 12 normal changed files (fills MAX_FILES = 12).
        for (i in 0 until 12) {
            entries.put(
                JSONObject()
                    .put("path", "src/file-$i.kt")
                    .put("area", "unstaged")
                    .put("status", "modified")
                    .put("added", 1),
            )
        }
        // Index 12 (entry 13): unresolved conflict past MAX_FILES.
        entries.put(
            JSONObject()
                .put("path", "src/conflict-13.kt")
                .put("area", "unstaged")
                .put("status", "modified")
                .put("conflictStatus", "unresolved")
                .put("conflictKind", "deleted_by_them"),
        )
        // Index 13 (entry 14): duplicate unresolved conflict whose first non-conflict row was also past index 12.
        entries.put(
            JSONObject()
                .put("path", "src/conflict-14.kt")
                .put("area", "staged")
                .put("status", "modified")
                .put("added", 5),
        )
        // Index 14 (entry 15): 13th non-conflicted file (must be dropped by MAX_FILES cap).
        entries.put(
            JSONObject()
                .put("path", "src/extra-15.kt")
                .put("area", "unstaged")
                .put("status", "modified")
                .put("added", 1),
        )
        // Duplicate unresolved row for conflict-14.kt appearing after the 15th file's first row.
        entries.put(
            JSONObject()
                .put("path", "src/conflict-14.kt")
                .put("area", "unstaged")
                .put("status", "deleted")
                .put("conflictStatus", "unresolved")
                .put("conflictKind", "deleted_by_us"),
        )

        val summary = GitSummary.parse(
            JSONObject()
                .put("conflictOperation", "merge")
                .put("entries", entries),
        )

        assertNotNull(summary)
        summary!!
        assertEquals(15, summary.count)
        assertEquals(2, summary.conflictedFiles)
        assertEquals(14, summary.files.size)

        val nonConflicts = summary.files.filter { it.conflictStatus != "unresolved" && it.fileStatus != "conflicted" }
        assertEquals(12, nonConflicts.size)
        assertFalse(summary.files.any { it.path == "src/extra-15.kt" })

        val byPath = summary.files.associateBy { it.path }
        val c13 = byPath.getValue("src/conflict-13.kt")
        assertEquals("!", c13.tag)
        assertEquals("deleted_by_them", c13.conflictKind)
        assertEquals("unresolved", c13.conflictStatus)
        assertEquals("modified", c13.fileStatus)
        assertEquals(listOf("keep_file", "keep_deletion"), c13.safeConflictResolutions)

        val c14 = byPath.getValue("src/conflict-14.kt")
        assertEquals("!", c14.tag)
        assertTrue(c14.staged)
        assertEquals(5, c14.added)
        assertEquals("deleted_by_us", c14.conflictKind)
        assertEquals("unresolved", c14.conflictStatus)
        assertEquals("deleted", c14.fileStatus)
        assertEquals(listOf("keep_deletion"), c14.safeConflictResolutions)
    }

    @Test
    fun safeConflictResolutionsForDeletedKindsDependStrictlyOnFileStatus() {
        for (kind in listOf("deleted_by_us", "deleted_by_them")) {
            val modified = GitSummary.parse(
                JSONObject().put(
                    "entries",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "$kind-mod.kt")
                            .put("area", "unstaged")
                            .put("status", "modified")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", kind),
                    ),
                ),
            )!!.files.single()
            assertEquals("$kind modified", listOf("keep_file", "keep_deletion"), modified.safeConflictResolutions)
            assertFalse("mark_resolved" in modified.safeConflictResolutions)

            val deleted = GitSummary.parse(
                JSONObject().put(
                    "entries",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "$kind-del.kt")
                            .put("area", "unstaged")
                            .put("status", "deleted")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", kind),
                    ),
                ),
            )!!.files.single()
            assertEquals("$kind deleted", listOf("keep_deletion"), deleted.safeConflictResolutions)
            assertFalse("mark_resolved" in deleted.safeConflictResolutions)

            val missingStatus = GitSummary.parse(
                JSONObject().put(
                    "entries",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "$kind-null.kt")
                            .put("area", "unstaged")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", kind),
                    ),
                ),
            )!!.files.single()
            assertNull(missingStatus.fileStatus)
            assertEquals("$kind null", emptyList<String>(), missingStatus.safeConflictResolutions)
            assertFalse("mark_resolved" in missingStatus.safeConflictResolutions)

            val added = GitSummary.parse(
                JSONObject().put(
                    "entries",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "$kind-add.kt")
                            .put("area", "unstaged")
                            .put("status", "added")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", kind),
                    ),
                ),
            )!!.files.single()
            assertEquals("$kind added", emptyList<String>(), added.safeConflictResolutions)
            assertFalse("mark_resolved" in added.safeConflictResolutions)
        }
    }

    @Test
    fun gitSummaryDedupMergesConflictMetadataAsCohesiveTriple() {
        // Two unresolved rows with different (kind, status) triples: keep the first row's triple intact.
        val keepFirst = GitSummary.parse(
            JSONObject().put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "src/a.kt")
                            .put("area", "unstaged")
                            .put("status", "")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_us"),
                    )
                    .put(
                        JSONObject()
                            .put("path", "src/a.kt")
                            .put("area", "staged")
                            .put("status", "modified")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_them"),
                    ),
            ),
        )!!.files.single()
        assertEquals("deleted_by_us", keepFirst.conflictKind)
        assertEquals("unresolved", keepFirst.conflictStatus)
        assertNull(keepFirst.fileStatus)
        assertEquals(emptyList<String>(), keepFirst.safeConflictResolutions)

        // First unresolved row has null conflictKind and status "deleted"; second has kind and status "modified".
        // Must take the entire second triple so "deleted_by_them" is never paired with "deleted".
        val takeSecond = GitSummary.parse(
            JSONObject().put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "src/b.kt")
                            .put("area", "unstaged")
                            .put("status", "deleted")
                            .put("conflictStatus", "unresolved"),
                    )
                    .put(
                        JSONObject()
                            .put("path", "src/b.kt")
                            .put("area", "staged")
                            .put("status", "modified")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_them"),
                    ),
            ),
        )!!.files.single()
        assertEquals("deleted_by_them", takeSecond.conflictKind)
        assertEquals("unresolved", takeSecond.conflictStatus)
        assertEquals("modified", takeSecond.fileStatus)
        assertEquals(listOf("keep_file", "keep_deletion"), takeSecond.safeConflictResolutions)

        // Legacy conflicted row followed by structured unresolved row takes the structured triple atomically.
        val legacyThenStructured = GitSummary.parse(
            JSONObject().put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "src/c.kt")
                            .put("area", "unstaged")
                            .put("status", "conflicted"),
                    )
                    .put(
                        JSONObject()
                            .put("path", "src/c.kt")
                            .put("area", "staged")
                            .put("status", "deleted")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_us"),
                    ),
            ),
        )!!.files.single()
        assertEquals("deleted_by_us", legacyThenStructured.conflictKind)
        assertEquals("unresolved", legacyThenStructured.conflictStatus)
        assertEquals("deleted", legacyThenStructured.fileStatus)
        assertEquals(listOf("keep_deletion"), legacyThenStructured.safeConflictResolutions)
    }

    @Test
    fun gitSummaryConflictLabelIndicatesWhetherInlineResolutionExists() {
        val inlineAvailable = GitSummary(
            count = 1,
            added = 0,
            removed = 0,
            ahead = 0,
            behind = 0,
            files = listOf(
                ChangedFile(
                    path = "src/deleted.kt",
                    tag = "!",
                    staged = false,
                    added = null,
                    removed = null,
                    conflictKind = "deleted_by_them",
                    conflictStatus = "unresolved",
                    fileStatus = "modified",
                ),
            ),
            conflictOperation = "merge",
            conflictedFiles = 1,
        )
        assertEquals("Merge conflict (1)", inlineAvailable.conflictLabel)

        val resolveInOrca = inlineAvailable.copy(
            files = listOf(
                inlineAvailable.files.single().copy(conflictKind = "both_modified"),
            ),
        )
        assertEquals("Merge conflict (1) — resolve in Orca", resolveInOrca.conflictLabel)
    }

    @Test
    fun gitLabUserFromJsonValidatesIdAndActiveState() {
        val valid = GitLabUser.fromJson(
            JSONObject()
                .put("id", 11)
                .put("username", " maya ")
                .put("name", " Maya Chen ")
                .put("state", "active"),
        )!!
        assertEquals(11, valid.id)
        assertEquals("maya", valid.username)
        assertEquals("Maya Chen", valid.displayName)
        assertTrue(valid.isActive)

        val missingId = GitLabUser.fromJson(
            JSONObject()
                .put("username", "noid")
                .put("name", "   "),
        )!!
        assertNull(missingId.id)
        assertEquals("noid", missingId.displayName)
        assertTrue(missingId.isActive)

        val blocked = GitLabUser.fromJson(
            JSONObject()
                .put("id", 14)
                .put("username", "oldbot")
                .put("state", "blocked"),
        )!!
        assertEquals(14, blocked.id)
        assertFalse(blocked.isActive)

        // Negative, floating-point, boolean, and string IDs are rejected (id becomes null).
        assertNull(GitLabUser.fromJson(JSONObject().put("id", -1).put("username", "neg"))!!.id)
        assertNull(GitLabUser.fromJson(JSONObject().put("id", 11.5).put("username", "dbl"))!!.id)
        assertNull(GitLabUser.fromJson(JSONObject().put("id", true).put("username", "bool"))!!.id)
        assertNull(GitLabUser.fromJson(JSONObject().put("id", "11").put("username", "str"))!!.id)
        assertNull(GitLabUser.fromJson(JSONObject().put("id", Long.MAX_VALUE).put("username", "big"))!!.id)

        // Blank or missing username rejects the entire entry.
        assertNull(GitLabUser.fromJson(JSONObject().put("id", 11).put("username", "   ")))
        assertNull(GitLabUser.fromJson(JSONObject().put("id", 11)))
    }

    @Test
    fun gitLabWorkItemDetailsParsesObjectAndLegacyStringReviewers() {
        val details = GitLabWorkItemDetails.parse(
            JSONObject()
                .put(
                    "item",
                    JSONObject()
                        .put("id", "mr-77")
                        .put("type", "mr")
                        .put("number", 77)
                        .put("title", "Add timeout retries")
                        .put("state", "opened"),
                )
                .put(
                    "reviewers",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("id", 11)
                                .put("username", "maya")
                                .put("name", "Maya Chen")
                                .put("state", "active"),
                        )
                        .put(JSONObject().put("name", "Fallback Name"))
                        .put("legacy_reviewer")
                        .put("   "),
                ),
            fallbackRepoId = "r-shop",
        )

        assertNotNull(details)
        details!!
        assertEquals(1, details.reviewers.size)
        assertEquals(11, details.reviewers.single().id)
        assertEquals("maya", details.reviewers.single().username)
        assertEquals(listOf("Maya Chen", "Fallback Name", "legacy_reviewer"), details.reviewerNames)
    }

    @Test
    fun gitLabReviewersUpdateResultParsesOkAndErrors() {
        val okResult = GitLabReviewersUpdateResult.parse(
            JSONObject()
                .put("ok", true)
                .put(
                    "reviewers",
                    JSONArray()
                        .put(JSONObject().put("id", 11).put("username", "maya").put("name", "Maya Chen"))
                        .put(JSONObject().put("id", 12).put("username", "sam").put("name", "Sam Patel")),
                ),
        )
        assertTrue(okResult.ok)
        assertNull(okResult.error)
        assertEquals(listOf(11, 12), okResult.reviewers.map { it.id })

        val stringErr = GitLabReviewersUpdateResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", "Permission denied"),
        )
        assertFalse(stringErr.ok)
        assertEquals("Permission denied", stringErr.error)
        assertTrue(stringErr.reviewers.isEmpty())

        val objectErr = GitLabReviewersUpdateResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", JSONObject().put("message", "Reviewer not found").put("code", "not_found")),
        )
        assertFalse(objectErr.ok)
        assertEquals("Reviewer not found", objectErr.error)

        val objectCodeErr = GitLabReviewersUpdateResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", JSONObject().put("code", "rate_limited")),
        )
        assertFalse(objectCodeErr.ok)
        assertEquals("rate_limited", objectCodeErr.error)
    }

    @Test
    fun sshStatusesAndConnectionStateParsingClassifyStatesAccurately() {
        for (status in listOf("deploying-relay", "reconnecting")) {
            val state = SshConnectionState(status)
            assertTrue(status, state.isConnecting)
            assertFalse(status, state.isFailed)
            assertFalse(status, state.isAuthFailed)
            val summary = SshTargetSummary(id = "t1", label = "Box", connectionStatus = status)
            assertTrue(status, summary.isConnecting)
            assertFalse(status, summary.isFailed)
            assertFalse(status, summary.isAuthFailed)
        }

        for (status in listOf("auth-failed", "reconnection-failed", "error", "failed")) {
            val state = SshConnectionState(status)
            assertTrue(status, state.isFailed)
            assertFalse(status, state.isConnecting)
            assertEquals(status, status == "auth-failed", state.isAuthFailed)
            val summary = SshTargetSummary(id = "t1", label = "Box", connectionStatus = status)
            assertTrue(status, summary.isFailed)
            assertFalse(status, summary.isConnecting)
            assertEquals(status, status == "auth-failed", summary.isAuthFailed)
        }

        val wrapped = SshConnectionState.fromJson(
            JSONObject().put(
                "state",
                JSONObject()
                    .put("status", " auth-failed ")
                    .put("error", " SSH authentication failed "),
            ),
        )!!
        assertEquals("auth-failed", wrapped.status)
        assertEquals("SSH authentication failed", wrapped.error)
        assertTrue(wrapped.isAuthFailed)
        assertTrue(wrapped.isFailed)

        assertNull(SshConnectionState.fromJson(JSONObject().put("state", JSONObject.NULL)))

        val direct = SshConnectionState.fromJson(
            JSONObject()
                .put("status", "reconnecting")
                .put("error", "   "),
        )!!
        assertEquals("reconnecting", direct.status)
        assertNull(direct.error)
        assertTrue(direct.isConnecting)
    }

    @Test
    fun rewindCheckpointResultMapsAllReasonsAndRequiresBoolean() {
        val reasons = listOf(
            "no-checkpoint" to "No file checkpoint",
            "non-git" to "Not a git repo",
            "checkpoint-unavailable" to "Checkpoint unavailable",
            "workspace-busy" to "Workspace busy",
            "capture-failed" to "Checkpoint failed",
            "unsupported" to "Not supported",
        )
        for ((raw, expected) in reasons) {
            val parsed = RewindCheckpointResult.parse(
                JSONObject()
                    .put("canRestoreFiles", false)
                    .put("reason", raw),
            )!!
            assertFalse(parsed.canRestoreFiles)
            assertEquals(raw, parsed.reason)
            assertEquals(expected, parsed.shortReason)
        }

        val available = RewindCheckpointResult.parse(
            JSONObject()
                .put("canRestoreFiles", true)
                .put("reason", "no-checkpoint"),
        )!!
        assertTrue(available.canRestoreFiles)
        assertNull(available.reason)
        assertNull(available.shortReason)

        assertNull(RewindCheckpointResult.parse(JSONObject()))
        assertNull(RewindCheckpointResult.parse(JSONObject().put("canRestoreFiles", JSONObject.NULL)))
        assertNull(RewindCheckpointResult.parse(JSONObject().put("canRestoreFiles", "true")))
        assertNull(RewindCheckpointResult.parse(JSONObject().put("canRestoreFiles", 1)))
        assertNull(RewindCheckpointResult.parse(JSONObject().put("canRestoreFiles", 0)))
    }

    @Test
    fun round87RpcMethodsUseExpectedTimeouts() {
        listOf(
            "gitlab.updateMR",
            "gitlab.listAssignableUsers",
            "gitlab.updateMRReviewers",
        ).forEach { method ->
            assertEquals(method, OrcaClient.PR_ACTION_CALL_TIMEOUT_MS, timeoutForMethod(method))
        }
        assertEquals(OrcaClient.WORKTREE_CALL_TIMEOUT_MS, timeoutForMethod("ssh.connect"))
    }
}
