package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class Round86ModelsTest {
    @Test
    fun gitSummaryParsesRealHostDeletedByThemConflict() {
        val summary = GitSummary.parse(
            JSONObject()
                .put("conflictOperation", "merge")
                .put(
                    "entries",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "src/deleted.kt")
                            .put("area", "unstaged")
                            .put("status", "modified")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_them"),
                    ),
                ),
        )

        assertNotNull(summary)
        summary!!
        assertEquals(1, summary.conflictedFiles)
        assertEquals(1, summary.files.size)
        val file = summary.files.single()
        assertEquals("!", file.tag)
        assertEquals("unresolved", file.conflictStatus)
        assertEquals("deleted_by_them", file.conflictKind)
        assertEquals("modified", file.fileStatus)
        assertNull(file.submoduleRoot)
        assertEquals(listOf("keep_file", "keep_deletion"), file.safeConflictResolutions)
    }

    @Test
    fun gitSummaryParsesBothDeletedModifiedSubmoduleAndLegacyConflicts() {
        val summary = GitSummary.parse(
            JSONObject()
                .put("conflictOperation", "merge")
                .put(
                    "entries",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("path", "src/both-deleted.kt")
                                .put("area", "unstaged")
                                .put("status", "deleted")
                                .put("conflictStatus", "unresolved")
                                .put("conflictKind", "both_deleted"),
                        )
                        .put(
                            JSONObject()
                                .put("path", "src/both-modified.kt")
                                .put("area", "unstaged")
                                .put("status", "modified")
                                .put("conflictStatus", "unresolved")
                                .put("conflictKind", "both_modified"),
                        )
                        .put(
                            JSONObject()
                                .put("path", "vendor/sub")
                                .put("area", "unstaged")
                                .put("status", "modified")
                                .put("conflictStatus", "unresolved")
                                .put("conflictKind", "deleted_by_us")
                                .put("submoduleRoot", "vendor/sub"),
                        )
                        .put(
                            JSONObject()
                                .put("path", "src/legacy.kt")
                                .put("area", "unstaged")
                                .put("status", "conflicted"),
                        ),
                ),
        )

        assertNotNull(summary)
        summary!!
        assertEquals(4, summary.conflictedFiles)
        val byPath = summary.files.associateBy { it.path }

        val bothDeleted = byPath.getValue("src/both-deleted.kt")
        assertEquals("!", bothDeleted.tag)
        assertEquals(listOf("keep_deletion"), bothDeleted.safeConflictResolutions)

        val bothModified = byPath.getValue("src/both-modified.kt")
        assertEquals("!", bothModified.tag)
        assertEquals(emptyList<String>(), bothModified.safeConflictResolutions)

        val submodule = byPath.getValue("vendor/sub")
        assertEquals("!", submodule.tag)
        assertEquals("vendor/sub", submodule.submoduleRoot)
        assertEquals(emptyList<String>(), submodule.safeConflictResolutions)

        val legacy = byPath.getValue("src/legacy.kt")
        assertEquals("!", legacy.tag)
        assertEquals("conflicted", legacy.fileStatus)
        assertEquals(emptyList<String>(), legacy.safeConflictResolutions)
    }

    @Test
    fun gitSummaryDedupPreservesUnresolvedConflictMetadataInEitherOrder() {
        val unresolvedFirst = GitSummary.parse(
            JSONObject().put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "src/conflict.kt")
                            .put("area", "unstaged")
                            .put("status", "modified")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_them"),
                    )
                    .put(
                        JSONObject()
                            .put("path", "src/conflict.kt")
                            .put("area", "staged")
                            .put("status", "added")
                            .put("conflictStatus", "resolved")
                            .put("added", 3),
                    ),
            ),
        )!!
        assertEquals(1, unresolvedFirst.conflictedFiles)
        val firstFile = unresolvedFirst.files.single()
        assertEquals("!", firstFile.tag)
        assertEquals(true, firstFile.staged)
        assertEquals(3, firstFile.added)
        assertEquals("unresolved", firstFile.conflictStatus)
        assertEquals("deleted_by_them", firstFile.conflictKind)
        assertEquals("modified", firstFile.fileStatus)
        assertEquals(listOf("keep_file", "keep_deletion"), firstFile.safeConflictResolutions)

        val normalFirst = GitSummary.parse(
            JSONObject().put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "src/conflict.kt")
                            .put("area", "staged")
                            .put("status", "added")
                            .put("conflictStatus", "resolved")
                            .put("added", 2),
                    )
                    .put(
                        JSONObject()
                            .put("path", "src/conflict.kt")
                            .put("area", "unstaged")
                            .put("status", "deleted")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_us"),
                    ),
            ),
        )!!
        assertEquals(1, normalFirst.conflictedFiles)
        val secondFile = normalFirst.files.single()
        assertEquals("!", secondFile.tag)
        assertEquals(true, secondFile.staged)
        assertEquals(2, secondFile.added)
        assertEquals("unresolved", secondFile.conflictStatus)
        assertEquals("deleted_by_us", secondFile.conflictKind)
        assertEquals("deleted", secondFile.fileStatus)
        assertEquals(listOf("keep_deletion"), secondFile.safeConflictResolutions)

        val submoduleOnDuplicate = GitSummary.parse(
            JSONObject().put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "vendor/sub")
                            .put("area", "unstaged")
                            .put("status", "modified")
                            .put("conflictStatus", "unresolved")
                            .put("conflictKind", "deleted_by_them"),
                    )
                    .put(
                        JSONObject()
                            .put("path", "vendor/sub")
                            .put("area", "staged")
                            .put("status", "modified")
                            .put("submoduleRoot", "vendor/sub"),
                    ),
            ),
        )!!
        assertEquals(emptyList<String>(), submoduleOnDuplicate.files.single().safeConflictResolutions)
    }

    @Test
    fun changedFileSafeConflictResolutionsChecksAllGuards() {
        val deletedByUsModified = ChangedFile(
            path = "a.kt",
            tag = "!",
            staged = false,
            added = null,
            removed = null,
            conflictKind = "deleted_by_us",
            conflictStatus = "unresolved",
            fileStatus = "modified",
        )
        assertEquals(listOf("keep_file", "keep_deletion"), deletedByUsModified.safeConflictResolutions)

        assertEquals(
            emptyList<String>(),
            deletedByUsModified.copy(conflictStatus = "resolved").safeConflictResolutions,
        )
        assertEquals(
            emptyList<String>(),
            deletedByUsModified.copy(conflictKind = null).safeConflictResolutions,
        )
        assertEquals(
            emptyList<String>(),
            deletedByUsModified.copy(submoduleRoot = "sub").safeConflictResolutions,
        )
    }

    @Test
    fun linearAndJiraBannerLabelsShortenLongCredentialErrors() {
        val exact72 = "a".repeat(72)
        val longWithTrailingSpaceBeforeCut = "x".repeat(68) + "     " + "y".repeat(20)
        val expectedShort = "x".repeat(68) + "…"

        val linearExact = LinearStatus(connected = true, credentialError = exact72)
        assertEquals("Linear auth error: $exact72", linearExact.bannerLabel)

        val linearLong = LinearStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("credentialError", longWithTrailingSpaceBeforeCut),
        )
        assertEquals("Linear auth error: $expectedShort", linearLong.bannerLabel)

        val jiraExact = JiraStatus(connected = true, credentialError = exact72)
        assertEquals("Jira auth error: $exact72", jiraExact.bannerLabel)

        val jiraLong = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("credentialError", longWithTrailingSpaceBeforeCut),
        )
        assertEquals("Jira auth error: $expectedShort", jiraLong.bannerLabel)
    }

    @Test
    fun jiraStatusScopeLabelPrefersSelectedSiteIdMatchOverActiveSiteName() {
        val sites = JSONArray()
            .put(
                JSONObject()
                    .put("id", "site-active")
                    .put("displayName", "Active Site")
                    .put("siteUrl", "https://active.atlassian.net"),
            )
            .put(
                JSONObject()
                    .put("id", "site-selected")
                    .put("displayName", "Selected Site")
                    .put("siteUrl", "https://selected.atlassian.net"),
            )

        val differentSelected = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", "site-active")
                .put("selectedSiteId", " site-selected ")
                .put("sites", sites),
        )
        assertEquals("Active Site", differentSelected.activeSiteName)
        assertEquals("site-selected", differentSelected.selectedSiteId)
        assertEquals("Selected Site", differentSelected.scopeLabel)

        val selectedUrlFallback = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", "site-active")
                .put("selectedSiteId", "site-url")
                .put(
                    "sites",
                    JSONArray()
                        .put(JSONObject().put("id", "site-active").put("displayName", "Active Site"))
                        .put(
                            JSONObject()
                                .put("id", "site-url")
                                .put("displayName", "   ")
                                .put("siteUrl", " https://url-only.atlassian.net "),
                        ),
                ),
        )
        assertEquals("Active Site", selectedUrlFallback.activeSiteName)
        assertEquals("https://url-only.atlassian.net", selectedUrlFallback.scopeLabel)

        val unmatchedSelectedFallsBackToActive = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", "site-active")
                .put("selectedSiteId", "missing")
                .put("sites", sites),
        )
        assertEquals("Active Site", unmatchedSelectedFallsBackToActive.activeSiteName)
        assertEquals("Active Site", unmatchedSelectedFallsBackToActive.scopeLabel)

        val allSites = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", "site-active")
                .put("selectedSiteId", "all")
                .put("sites", sites),
        )
        assertEquals("Active Site", allSites.activeSiteName)
        assertEquals("All sites", allSites.scopeLabel)
    }
}
