package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round88ModelsTest {
    private fun gitLabItemJson(): JSONObject = JSONObject()
        .put("id", "mr-77")
        .put("type", "mr")
        .put("number", 77)
        .put("title", "Add timeout retries")
        .put("state", "opened")

    private fun baseUpdateStatus(
        state: String = "downloaded",
        automatic: Boolean = true,
        manualOnly: Boolean = false,
        externallyManaged: Boolean = false,
        installing: Boolean = false,
    ): HostUpdateStatus = HostUpdateStatus(
        appVersion = "0.9.4",
        runtimeId = "fake-runtime",
        automatic = automatic,
        installMode = "interactive",
        supportReason = "available",
        state = state,
        version = "0.9.5",
        percent = 100.0,
        message = null,
        installing = installing,
        delayedUpdate = false,
        pinnedVersion = null,
        externallyManaged = externallyManaged,
        manualOnly = manualOnly,
    )

    @Test
    fun gitLabWorkItemDetailsFlagsMixedAndUnparsedReviewersAndSeparatesLegacyNames() {
        val maya = JSONObject()
            .put("id", 11)
            .put("username", "maya")
            .put("name", "Maya Chen")
            .put("state", "active")

        val withLegacyString = GitLabWorkItemDetails.parse(
            JSONObject()
                .put("item", gitLabItemJson())
                .put(
                    "reviewers",
                    JSONArray()
                        .put(maya)
                        .put(" legacy_reviewer "),
                ),
            fallbackRepoId = "r-shop",
        )!!
        assertTrue(withLegacyString.hasUnparsedReviewer)
        assertEquals(listOf("maya"), withLegacyString.reviewers.map { it.username })
        assertEquals(listOf("legacy_reviewer"), withLegacyString.legacyReviewerNames)
        assertEquals(listOf("Maya Chen", "legacy_reviewer"), withLegacyString.reviewerNames)
        assertEquals(listOf("Maya Chen"), withLegacyString.reviewers.map { it.displayName })

        val withMissingUsername = GitLabWorkItemDetails.parse(
            JSONObject()
                .put("item", gitLabItemJson())
                .put(
                    "reviewers",
                    JSONArray()
                        .put(maya)
                        .put(JSONObject().put("id", 22).put("name", "No Username")),
                ),
            fallbackRepoId = "r-shop",
        )!!
        assertTrue(withMissingUsername.hasUnparsedReviewer)
        assertEquals(listOf("maya"), withMissingUsername.reviewers.map { it.username })
        assertTrue(withMissingUsername.legacyReviewerNames.isEmpty())
        assertEquals(listOf("Maya Chen", "No Username"), withMissingUsername.reviewerNames)
        assertEquals(listOf("Maya Chen"), withMissingUsername.reviewers.map { it.displayName })

        val structuredOnly = GitLabWorkItemDetails.parse(
            JSONObject()
                .put("item", gitLabItemJson())
                .put("reviewers", JSONArray().put(maya)),
            fallbackRepoId = "r-shop",
        )!!
        assertFalse(structuredOnly.hasUnparsedReviewer)
        assertTrue(structuredOnly.legacyReviewerNames.isEmpty())
        assertEquals(listOf("Maya Chen"), structuredOnly.reviewerNames)
    }

    @Test
    fun gitSummaryConflictLabelHandlesNullAndUnknownOperations() {
        val safeFile = ChangedFile(
            path = "src/deleted.kt",
            tag = "!",
            staged = false,
            added = null,
            removed = null,
            conflictKind = "deleted_by_them",
            conflictStatus = "unresolved",
            fileStatus = "modified",
        )
        val unsafeFile = safeFile.copy(conflictKind = "both_modified")

        for (op in listOf(null, "unknown")) {
            val inlineAvailable = GitSummary(
                count = 1,
                added = 0,
                removed = 0,
                ahead = 0,
                behind = 0,
                files = listOf(safeFile),
                conflictOperation = op,
                conflictedFiles = 1,
            )
            assertEquals("op=$op inline", "Merge conflict (1)", inlineAvailable.conflictLabel)

            val resolveInOrca = inlineAvailable.copy(files = listOf(unsafeFile))
            assertEquals("op=$op unsafe", "Conflict (1) — resolve in Orca", resolveInOrca.conflictLabel)

            val none = inlineAvailable.copy(conflictedFiles = 0)
            assertNull("op=$op none", none.conflictLabel)
        }
    }

    @Test
    fun hostUpdateStatusCanInstallRequiresEveryPrecondition() {
        assertTrue(baseUpdateStatus().canInstall)
        assertFalse(baseUpdateStatus(state = "available").canInstall)
        assertFalse(baseUpdateStatus(state = "downloading").canInstall)
        assertFalse(baseUpdateStatus(state = "idle").canInstall)
        assertFalse(baseUpdateStatus(automatic = false).canInstall)
        assertFalse(baseUpdateStatus(manualOnly = true).canInstall)
        assertFalse(baseUpdateStatus(externallyManaged = true).canInstall)
        assertFalse(baseUpdateStatus(installing = true).canInstall)
    }

    @Test
    fun updateInstallResultParseValidatesAcceptedAndTrimsFields() {
        val accepted = UpdateInstallResult.parse(
            JSONObject()
                .put("accepted", true)
                .put("fromVersion", " 0.9.4 ")
                .put("targetVersion", " 0.9.5 ")
                .put("runtimeId", " fake-runtime "),
        )
        assertNotNull(accepted)
        accepted!!
        assertTrue(accepted.accepted)
        assertEquals("0.9.4", accepted.fromVersion)
        assertEquals("0.9.5", accepted.targetVersion)
        assertEquals("fake-runtime", accepted.runtimeId)

        val rejected = UpdateInstallResult.parse(
            JSONObject()
                .put("accepted", false)
                .put("fromVersion", "   "),
        )!!
        assertFalse(rejected.accepted)
        assertNull(rejected.fromVersion)
        assertNull(rejected.targetVersion)
        assertNull(rejected.runtimeId)

        assertNull(UpdateInstallResult.parse(JSONObject()))
        assertNull(UpdateInstallResult.parse(JSONObject().put("accepted", "true")))
        assertNull(UpdateInstallResult.parse(JSONObject().put("accepted", 1)))
        assertNull(UpdateInstallResult.parse(JSONObject().put("accepted", JSONObject.NULL)))
    }

    @Test
    fun cliUpdateRunResultParseValidatesOkAndOptionalDetails() {
        val ok = CliUpdateRunResult.parse(JSONObject().put("ok", true))!!
        assertTrue(ok.ok)
        assertNull(ok.output)
        assertNull(ok.command)

        val failed = CliUpdateRunResult.parse(
            JSONObject()
                .put("ok", false)
                .put("output", " brew failed ")
                .put("command", " brew upgrade "),
        )!!
        assertFalse(failed.ok)
        assertEquals("brew failed", failed.output)
        assertEquals("brew upgrade", failed.command)

        val blankDetails = CliUpdateRunResult.parse(
            JSONObject()
                .put("ok", false)
                .put("output", "   ")
                .put("command", ""),
        )!!
        assertFalse(blankDetails.ok)
        assertNull(blankDetails.output)
        assertNull(blankDetails.command)

        assertNull(CliUpdateRunResult.parse(JSONObject()))
        assertNull(CliUpdateRunResult.parse(JSONObject().put("ok", "false")))
        assertNull(CliUpdateRunResult.parse(JSONObject().put("ok", 0)))
    }

    @Test
    fun worktreeActivationResultParseRequiresIdsAndBoolean() {
        val parsed = WorktreeActivationResult.parse(
            JSONObject()
                .put("repoId", " r-shop ")
                .put("worktreeId", " w1 ")
                .put("activated", true),
        )!!
        assertEquals("r-shop", parsed.repoId)
        assertEquals("w1", parsed.worktreeId)
        assertTrue(parsed.activated)

        assertNull(WorktreeActivationResult.parse(JSONObject().put("repoId", "   ").put("worktreeId", "w1").put("activated", true)))
        assertNull(WorktreeActivationResult.parse(JSONObject().put("repoId", "r-shop").put("worktreeId", "").put("activated", true)))
        assertNull(WorktreeActivationResult.parse(JSONObject().put("repoId", "r-shop").put("worktreeId", "w1")))
        assertNull(WorktreeActivationResult.parse(JSONObject().put("repoId", "r-shop").put("worktreeId", "w1").put("activated", "true")))
    }

    @Test
    fun linearLabelAndMemberFromJsonHandleFallbacksAndBlanks() {
        val fullLabel = LinearLabel.fromJson(
            JSONObject().put("id", " lbl-bug ").put("name", " Bug ").put("color", " #eb5757 "),
        )!!
        assertEquals("lbl-bug", fullLabel.id)
        assertEquals("Bug", fullLabel.name)
        assertEquals("#eb5757", fullLabel.color)

        val noColor = LinearLabel.fromJson(
            JSONObject().put("id", "lbl-ux").put("name", "UX").put("color", "   "),
        )!!
        assertNull(noColor.color)

        assertNull(LinearLabel.fromJson(JSONObject().put("id", "   ").put("name", "Bug")))
        assertNull(LinearLabel.fromJson(JSONObject().put("id", "lbl-bug").put("name", "   ")))

        val withDisplay = LinearMember.fromJson(
            JSONObject()
                .put("id", "mem-1")
                .put("displayName", " Maya Chen ")
                .put("name", "Maya")
                .put("email", "maya@example.com"),
        )!!
        assertEquals("mem-1", withDisplay.id)
        assertEquals("Maya Chen", withDisplay.displayName)
        assertEquals("Maya", withDisplay.name)
        assertEquals("maya@example.com", withDisplay.email)

        val fallbackName = LinearMember.fromJson(
            JSONObject()
                .put("id", "mem-2")
                .put("displayName", "   ")
                .put("name", "Sam Patel")
                .put("email", "sam@example.com"),
        )!!
        assertEquals("Sam Patel", fallbackName.displayName)

        val fallbackEmail = LinearMember.fromJson(
            JSONObject()
                .put("id", "mem-3")
                .put("name", "")
                .put("email", "alex@example.com"),
        )!!
        assertEquals("alex@example.com", fallbackEmail.displayName)

        assertNull(
            LinearMember.fromJson(
                JSONObject()
                    .put("id", "mem-4")
                    .put("displayName", "   ")
                    .put("name", " ")
                    .put("email", ""),
            ),
        )
        assertNull(LinearMember.fromJson(JSONObject().put("id", " ").put("name", "Maya")))
    }

    @Test
    fun round88RpcTimeoutsAndVersionMismatchErrorMapCorrectly() {
        assertEquals(OrcaClient.PR_ACTION_CALL_TIMEOUT_MS, timeoutForMethod("updater.install"))
        assertEquals(60_000L, OrcaClient.PR_ACTION_CALL_TIMEOUT_MS)
        assertEquals(OrcaClient.MEDIUM_SLOW_CALL_TIMEOUT_MS, timeoutForMethod("agentCliUpdate.run"))
        assertEquals(120_000L, OrcaClient.MEDIUM_SLOW_CALL_TIMEOUT_MS)
        assertEquals(OrcaClient.WORKTREE_CALL_TIMEOUT_MS, timeoutForMethod("ssh.connect"))
        assertEquals(180_000L, OrcaClient.WORKTREE_CALL_TIMEOUT_MS)

        assertEquals(
            "That update version changed. Refresh and try again.",
            humanizeRpcError(JSONObject().put("code", "remote_update_version_mismatch")),
        )
        assertEquals(
            "That update version changed. Refresh and try again.",
            humanizeRpcError(
                JSONObject()
                    .put("code", "remote_update_version_mismatch")
                    .put("message", "remote_update_version_mismatch"),
            ),
        )
    }

    @Test
    fun botChatExposesRewindFilesFailedNoteConstant() {
        assertTrue(BotChat.REWIND_FILES_FAILED_NOTE.isNotBlank())
        assertEquals("Files couldn't be restored — check Orca", BotChat.REWIND_FILES_FAILED_NOTE)
    }
}
