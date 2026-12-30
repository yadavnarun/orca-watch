package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round77ModelsTest {
    @Test
    fun accountsOverviewEmitsSwitcherRowsForManagedAccountsWithoutMetadata() {
        val systemDefaultNoMetadata = AccountsOverview.parse(
            JSONObject()
                .put(
                    "claude",
                    JSONObject()
                        .put("activeAccountId", JSONObject.NULL)
                        .put(
                            "accounts",
                            JSONArray().put(JSONObject().put("id", "cl-1").put("label", "Work Claude")),
                        ),
                )
                .put(
                    "codex",
                    JSONObject()
                        .put("activeAccountId", JSONObject.NULL)
                        .put("systemDefault", JSONObject()),
                ),
        )
        assertNotNull(systemDefaultNoMetadata.claudeAccounts)
        assertNotNull(systemDefaultNoMetadata.codexAccounts)
        assertEquals(
            listOf(
                AccountOverviewItem("claude", "System default", needsSignIn = null, quotaSummary = null),
                AccountOverviewItem("codex", "System default", needsSignIn = null, quotaSummary = null),
            ),
            systemDefaultNoMetadata.accounts,
        )

        val unknownActiveIdNoMetadata = AccountsOverview.parse(
            JSONObject()
                .put(
                    "claude",
                    JSONObject()
                        .put("activeAccountId", "missing-cl")
                        .put(
                            "accounts",
                            JSONArray().put(JSONObject().put("id", "cl-1").put("label", "Work Claude")),
                        ),
                )
                .put(
                    "codex",
                    JSONObject()
                        .put("activeAccountId", "missing-cx")
                        .put(
                            "accounts",
                            JSONArray().put(JSONObject().put("id", "cx-1").put("label", "Work Codex")),
                        ),
                ),
        )
        assertEquals(
            listOf(
                AccountOverviewItem("claude", "Claude", needsSignIn = null, quotaSummary = null),
                AccountOverviewItem("codex", "Codex", needsSignIn = null, quotaSummary = null),
            ),
            unknownActiveIdNoMetadata.accounts,
        )

        val emptyManagedAccounts = AccountsOverview.parse(
            JSONObject()
                .put("claude", JSONObject().put("accounts", JSONArray()))
                .put("codex", JSONObject().put("accounts", JSONArray())),
        )
        assertNull(emptyManagedAccounts.claudeAccounts)
        assertNull(emptyManagedAccounts.codexAccounts)
        assertTrue(emptyManagedAccounts.accounts.isEmpty())

        // Backward compatibility: missing-auth system default without email keeps provider label "Codex".
        val codexMissingAuth = AccountsOverview.parse(
            JSONObject().put(
                "codex",
                JSONObject()
                    .put("accounts", JSONArray())
                    .put("activeAccountId", JSONObject.NULL)
                    .put("systemDefault", JSONObject().put("hasAuth", false).put("authKind", "none")),
            ),
        )
        assertEquals(
            listOf(AccountOverviewItem("codex", "Codex", needsSignIn = "missing", quotaSummary = null)),
            codexMissingAuth.accounts,
        )
    }

    @Test
    fun gitLabCommentParsesThreadIdAndActionResultParsesFields() {
        val withThread = GitLabComment.parse(
            JSONObject()
                .put("id", 42L)
                .put("author", "alice")
                .put("body", "Please rebase")
                .put("threadId", "disc-abc-123"),
        )!!
        assertEquals("disc-abc-123", withThread.threadId)

        val blankThread = GitLabComment.parse(
            JSONObject()
                .put("id", 43L)
                .put("threadId", "   "),
        )!!
        assertNull(blankThread.threadId)

        val missingThread = GitLabComment.parse(JSONObject().put("id", 44L))!!
        assertNull(missingThread.threadId)

        val okAutoMerge = GitLabActionResult.parse(
            JSONObject()
                .put("ok", true)
                .put("autoMerge", true)
                .put("error", JSONObject.NULL),
        )
        assertTrue(okAutoMerge.ok)
        assertTrue(okAutoMerge.autoMerge)
        assertNull(okAutoMerge.error)

        val failed = GitLabActionResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", "Merge blocked by pipeline"),
        )
        assertFalse(failed.ok)
        assertFalse(failed.autoMerge)
        assertEquals("Merge blocked by pipeline", failed.error)

        val defaults = GitLabActionResult.parse(JSONObject())
        assertFalse(defaults.ok)
        assertFalse(defaults.autoMerge)
        assertNull(defaults.error)
    }

    @Test
    fun gitLabJobTraceResultStripsAnsiAndPreservesMultilineLines() {
        val raw = buildString {
            append("\u001b]0;job-title\u0007")
            append("\u001b[32mStep 1 ok\u001b[0m\r\n")
            append("Downloading 10%\rDownloading 100%\n")
            append("\u001b[31mFAIL\u001b[0m\r\n")
        }
        val parsed = GitLabJobTraceResult.parse(
            JSONObject()
                .put("ok", true)
                .put("trace", raw),
        )
        assertTrue(parsed.ok)
        assertEquals("Step 1 ok\nDownloading 100%\nFAIL", parsed.trace)

        val ansiBeforeCap = "\u001b[32m" + "x".repeat(16_000) + "\u001b[0m"
        val capped = GitLabJobTraceResult.parse(
            JSONObject()
                .put("ok", true)
                .put("trace", ansiBeforeCap),
        )
        assertEquals(16_000, capped.trace?.length)
        assertFalse(capped.trace!!.contains('\u001b'))
    }

    @Test
    fun worktreeLineageMapParseOrNullDistinguishesMalformedFromEmpty() {
        assertNull(WorktreeLineageMap.parseOrNull(JSONObject()))
        assertNull(
            WorktreeLineageMap.parseOrNull(
                JSONObject()
                    .put("workspaceLineage", JSONArray())
                    .put("lineage", "bad")
                    .put("crossStoreLineage", JSONObject.NULL),
            ),
        )
        assertTrue(WorktreeLineageMap.parse(JSONObject()).isEmpty())

        val explicitEmpty = WorktreeLineageMap.parseOrNull(
            JSONObject().put("workspaceLineage", JSONObject()),
        )
        assertNotNull(explicitEmpty)
        assertTrue(explicitEmpty!!.isEmpty())

        val onlyLineage = WorktreeLineageMap.parseOrNull(
            JSONObject().put(
                "lineage",
                JSONObject().put(
                    "repo::child",
                    JSONObject().put("parentWorktreeId", "repo::parent"),
                ),
            ),
        )
        assertEquals(
            mapOf("worktree:repo::child" to WorktreeParentRef("worktree:repo::parent")),
            onlyLineage,
        )

        val onlyCrossStore = WorktreeLineageMap.parseOrNull(
            JSONObject().put("crossStoreLineage", JSONObject()),
        )
        assertNotNull(onlyCrossStore)
        assertTrue(onlyCrossStore!!.isEmpty())
    }

    @Test
    fun upNextUnseenParseOrNullDistinguishesMalformedFromEmpty() {
        assertNull(UpNextUnseen.parseOrNull(JSONObject()))
        assertNull(UpNextUnseen.parseOrNull(JSONObject().put("unseen", JSONObject.NULL)))
        assertNull(UpNextUnseen.parseOrNull(JSONObject().put("unseen", JSONArray())))
        assertNull(UpNextUnseen.parseOrNull(JSONObject().put("unseen", 5)))
        assertTrue(UpNextUnseen.parse(JSONObject().put("unseen", JSONArray())).isEmpty())

        val explicitEmpty = UpNextUnseen.parseOrNull(JSONObject().put("unseen", JSONObject()))
        assertNotNull(explicitEmpty)
        assertTrue(explicitEmpty!!.isEmpty())

        val valid = UpNextUnseen.parseOrNull(
            JSONObject().put("unseen", JSONObject().put("bot-1", 2).put("bot-zero", 0)),
        )
        assertEquals(mapOf("bot-1" to 2), valid)
    }

    @Test
    fun itemOthersLastEventNumberParsesValidEventIdsOnly() {
        fun itemWith(othersLast: String?) =
            Item("i1", 1, "Title", "needs_you", null, null, 1L, 0L, othersLast = othersLast)

        assertEquals(41, itemWith("e41").othersLastEventNumber)
        assertEquals(41, itemWith("41").othersLastEventNumber)
        assertEquals(41, itemWith(" e41 ").othersLastEventNumber)
        assertNull(itemWith(null).othersLastEventNumber)
        assertNull(itemWith("").othersLastEventNumber)
        assertNull(itemWith("   ").othersLastEventNumber)
        assertNull(itemWith("e").othersLastEventNumber)
        assertNull(itemWith("0").othersLastEventNumber)
        assertNull(itemWith("e0").othersLastEventNumber)
        assertNull(itemWith("-5").othersLastEventNumber)
        assertNull(itemWith("e-5").othersLastEventNumber)
        assertNull(itemWith("ee41").othersLastEventNumber)
        assertNull(itemWith("e41a").othersLastEventNumber)
        assertNull(itemWith("abc").othersLastEventNumber)
        assertNull(itemWith("e999999999999999999").othersLastEventNumber)
    }

    @Test
    fun itemMarkParserConfirmsClearedEventThreshold() {
        val result = JSONObject().put(
            "marks",
            JSONObject()
                .put("i1", JSONObject().put("cleared", 41))
                .put("i2", JSONObject().put("cleared", 45))
                .put("i3", JSONObject().put("cleared", "bad"))
                .put("i4", JSONObject.NULL),
        )
        assertTrue(ItemMarkParser.isCleared(result, "i1", 41))
        assertTrue(ItemMarkParser.isCleared(result, "i1", 40))
        assertFalse(ItemMarkParser.isCleared(result, "i1", 42))
        assertTrue(ItemMarkParser.isCleared(result, "i2", 45))
        assertFalse(ItemMarkParser.isCleared(result, "i3", 1))
        assertFalse(ItemMarkParser.isCleared(result, "i4", 1))
        assertFalse(ItemMarkParser.isCleared(result, "missing", 1))
        assertFalse(ItemMarkParser.isCleared(JSONObject(), "i1", 1))
        assertFalse(ItemMarkParser.isCleared(JSONObject().put("marks", JSONArray()), "i1", 1))
        assertFalse(ItemMarkParser.isCleared(result, "", 1))
        assertFalse(ItemMarkParser.isCleared(result, "i1", 0))
        assertFalse(ItemMarkParser.isCleared(result, "i1", -1))
    }
}
