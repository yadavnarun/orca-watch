package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round76ModelsTest {
    @Test
    fun claudeAndCodexManagedAccountsParseRuntimesAndActiveByRuntime() {
        val json = JSONObject()
            .put(
                "claude",
                JSONObject()
                    .put("activeAccountId", "claude-host-1")
                    .put("systemDefaultEmail", "default@anthropic.test")
                    .put("systemDefaultNeedsSignIn", "expired")
                    .put(
                        "activeAccountIdsByRuntime",
                        JSONObject()
                            .put("host", "claude-host-1")
                            .put(
                                "wsl",
                                JSONObject()
                                    .put("Ubuntu", "claude-wsl-ubuntu")
                                    .put("Debian", JSONObject.NULL)
                                    .put("__default__", "claude-wsl-all"),
                            ),
                    )
                    .put(
                        "accounts",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("id", "claude-host-1")
                                    .put("displayName", "Work Claude")
                                    .put("managedAuthRuntime", "host")
                                    .put("runsOnSystemDefault", true),
                            )
                            .put(
                                JSONObject()
                                    .put("id", "claude-host-2")
                                    .put("email", "backup@anthropic.test")
                                    .put("needsSignIn", true)
                                    .put("runsOnSystemDefault", true),
                            )
                            .put(
                                JSONObject()
                                    .put("id", "claude-wsl-ubuntu")
                                    .put("label", "Ubuntu Claude")
                                    .put("managedAuthRuntime", "wsl")
                                    .put("wslDistro", " Ubuntu "),
                            )
                            .put(
                                JSONObject()
                                    .put("id", "claude-wsl-all")
                                    .put("label", "Shared WSL Claude")
                                    .put("managedAuthRuntime", "wsl")
                                    .put("wslDistro", "   "),
                            )
                            .put(JSONObject().put("displayName", "Missing ID skipped")),
                    ),
            )
            .put(
                "codex",
                JSONObject()
                    .put("activeAccountId", "codex-host-1")
                    .put(
                        "systemDefault",
                        JSONObject()
                            .put("email", "sys@openai.test")
                            .put("hasAuth", false),
                    )
                    .put(
                        "activeAccountIdsByRuntime",
                        JSONObject()
                            .put("host", JSONObject.NULL)
                            .put(
                                "wsl",
                                JSONObject()
                                    .put("Ubuntu", "codex-wsl-1")
                                    .put("__default__", JSONObject.NULL)
                                    .put("Fedora", JSONObject.NULL),
                            ),
                    )
                    .put(
                        "accounts",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("id", "codex-host-1")
                                    .put("displayName", "Host Codex")
                                    .put("managedHomeRuntime", "host")
                                    // Ignored for Codex; must read managedHomeRuntime.
                                    .put("managedAuthRuntime", "wsl"),
                            )
                            .put(
                                JSONObject()
                                    .put("id", "codex-wsl-1")
                                    .put("email", "wsl@openai.test")
                                    .put("managedHomeRuntime", "wsl")
                                    .put("wslDistro", "Ubuntu"),
                            ),
                    ),
            )

        val overview = AccountsOverview.parse(json)

        // Existing summary fields remain backward-compatible.
        assertEquals("Work Claude", overview.activeClaude)
        assertEquals("Host Codex", overview.activeCodex)
        assertEquals("expired", overview.claudeNeedsSignIn)
        assertNull(overview.codexNeedsSignIn)

        val claude = overview.claudeAccounts
        assertNotNull(claude)
        claude!!
        assertEquals("claude", claude.provider)
        assertEquals("claude-host-1", claude.activeAccountId)
        assertEquals("claude-host-1", claude.activeHostId)
        assertEquals(
            mapOf(
                "Ubuntu" to "claude-wsl-ubuntu",
                "Debian" to null,
                "__default__" to "claude-wsl-all",
            ),
            claude.activeWslByDistro,
        )
        assertEquals(5, claude.options.size)

        val cHost1 = claude.options[0]
        assertEquals("claude-host-1", cHost1.accountId)
        assertEquals("Work Claude", cHost1.label)
        assertEquals("host", cHost1.runtime)
        assertNull(cHost1.wslDistro)
        assertTrue(cHost1.active)
        assertFalse(cHost1.isSystemDefault)
        assertFalse(cHost1.isWsl)
        assertNull(cHost1.laneLabel)
        assertEquals("expired", cHost1.needsSignIn)

        val cHost2 = claude.options[1]
        assertEquals("claude-host-2", cHost2.accountId)
        assertEquals("backup@anthropic.test", cHost2.label)
        assertFalse(cHost2.active)
        assertEquals("missing", cHost2.needsSignIn)

        val cWslUbuntu = claude.options[2]
        assertEquals("claude-wsl-ubuntu", cWslUbuntu.accountId)
        assertEquals("wsl", cWslUbuntu.runtime)
        assertEquals("Ubuntu", cWslUbuntu.wslDistro)
        assertTrue(cWslUbuntu.active)
        assertTrue(cWslUbuntu.isWsl)
        assertEquals("WSL (Ubuntu)", cWslUbuntu.laneLabel)

        val cWslAll = claude.options[3]
        assertEquals("claude-wsl-all", cWslAll.accountId)
        assertEquals("wsl", cWslAll.runtime)
        assertNull(cWslAll.wslDistro)
        assertTrue(cWslAll.active)
        assertTrue(cWslAll.isWsl)
        assertEquals("All WSL", cWslAll.laneLabel)

        val cSysDefault = claude.options[4]
        assertNull(cSysDefault.accountId)
        assertTrue(cSysDefault.isSystemDefault)
        assertEquals("default@anthropic.test", cSysDefault.label)
        assertEquals("host", cSysDefault.runtime)
        assertNull(cSysDefault.wslDistro)
        assertFalse(cSysDefault.active)
        assertEquals("expired", cSysDefault.needsSignIn)

        // Critical safety invariant: never emit a Claude WSL System default option.
        assertTrue(claude.options.none { it.isWsl && it.isSystemDefault })

        val codex = overview.codexAccounts
        assertNotNull(codex)
        codex!!
        assertEquals("codex", codex.provider)
        assertEquals("codex-host-1", codex.activeAccountId)
        assertNull(codex.activeHostId)
        assertEquals(
            mapOf(
                "Ubuntu" to "codex-wsl-1",
                "__default__" to null,
                "Fedora" to null,
            ),
            codex.activeWslByDistro,
        )
        assertEquals(6, codex.options.size)

        // Host active state comes from activeAccountIdsByRuntime (null), overriding top-level activeAccountId.
        val xHost1 = codex.options[0]
        assertEquals("codex-host-1", xHost1.accountId)
        assertEquals("host", xHost1.runtime)
        assertFalse(xHost1.active)

        val xWsl1 = codex.options[1]
        assertEquals("codex-wsl-1", xWsl1.accountId)
        assertEquals("wsl", xWsl1.runtime)
        assertEquals("Ubuntu", xWsl1.wslDistro)
        assertTrue(xWsl1.active)
        assertEquals("WSL (Ubuntu)", xWsl1.laneLabel)

        val xHostDefault = codex.options[2]
        assertTrue(xHostDefault.isSystemDefault)
        assertEquals("host", xHostDefault.runtime)
        assertEquals("sys@openai.test", xHostDefault.label)
        assertTrue(xHostDefault.active)
        assertEquals("missing", xHostDefault.needsSignIn)

        val wslDefaults = codex.options.filter { it.isWsl && it.isSystemDefault }
        assertEquals(3, wslDefaults.size)

        val xWslUbuntuDefault = wslDefaults.first { it.wslDistro == "Ubuntu" }
        assertEquals("WSL (Ubuntu)", xWslUbuntuDefault.laneLabel)
        assertFalse(xWslUbuntuDefault.active)

        val xWslAllDefault = wslDefaults.first { it.wslDistro == null }
        assertEquals("All WSL", xWslAllDefault.laneLabel)
        assertTrue(xWslAllDefault.active)

        val xWslFedoraDefault = wslDefaults.first { it.wslDistro == "Fedora" }
        assertEquals("WSL (Fedora)", xWslFedoraDefault.laneLabel)
        assertTrue(xWslFedoraDefault.active)
    }

    @Test
    fun managedAccountsFallBackToTopLevelActiveIdAndReturnNullWhenEmpty() {
        val emptyOverview = AccountsOverview.parse(
            JSONObject()
                .put("claude", JSONObject().put("accounts", JSONArray()))
                .put("codex", JSONObject().put("accounts", JSONArray())),
        )
        assertNull(emptyOverview.claudeAccounts)
        assertNull(emptyOverview.codexAccounts)

        val noByRuntime = AccountsOverview.parse(
            JSONObject()
                .put(
                    "claude",
                    JSONObject()
                        .put("activeAccountId", "c2")
                        .put(
                            "accounts",
                            JSONArray()
                                .put(JSONObject().put("id", "c1").put("label", "One"))
                                .put(JSONObject().put("id", "c2").put("label", "Two")),
                        ),
                )
                .put(
                    "codex",
                    JSONObject()
                        .put("activeAccountId", JSONObject.NULL)
                        .put(
                            "systemDefault",
                            JSONObject().put("email", "me@example.com").put("authKind", "chatgpt"),
                        ),
                ),
        )

        val claude = noByRuntime.claudeAccounts!!
        assertEquals("c2", claude.activeHostId)
        assertTrue(claude.activeWslByDistro.isEmpty())
        assertEquals(listOf(false, true, false), claude.options.map { it.active })
        assertEquals("System default", claude.options.last().label)

        val codex = noByRuntime.codexAccounts!!
        assertNull(codex.activeAccountId)
        assertNull(codex.activeHostId)
        assertEquals(1, codex.options.size)
        assertTrue(codex.options[0].isSystemDefault)
        assertTrue(codex.options[0].active)
        assertEquals("me@example.com", codex.options[0].label)
        assertNull(codex.options[0].needsSignIn)
    }

    @Test
    fun claudeWithWslRuntimeEntriesOnlyStillExcludesWslSystemDefault() {
        val overview = AccountsOverview.parse(
            JSONObject().put(
                "claude",
                JSONObject()
                    .put("accounts", JSONArray())
                    .put(
                        "activeAccountIdsByRuntime",
                        JSONObject()
                            .put("host", JSONObject.NULL)
                            .put("wsl", JSONObject().put("Ubuntu", JSONObject.NULL)),
                    ),
            ),
        )
        val claude = overview.claudeAccounts
        assertNotNull(claude)
        assertEquals(mapOf("Ubuntu" to null), claude!!.activeWslByDistro)
        assertTrue(claude.options.isEmpty())
    }

    @Test
    fun claudeSwitchMoveParseHandlesPresentAndAbsentRunningSessions() {
        assertNull(ClaudeSwitchMove.parse(null))
        assertNull(ClaudeSwitchMove.parse(JSONObject()))
        assertNull(ClaudeSwitchMove.parse(JSONObject().put("runningSessions", JSONObject.NULL)))

        val full = ClaudeSwitchMove.parse(
            JSONObject().put(
                "runningSessions",
                JSONObject()
                    .put("restarting", 2)
                    .put("notMoved", 1)
                    .put("canRestart", 3),
            ),
        )
        assertEquals(ClaudeSwitchMove(restarting = 2, notMoved = 1, canRestart = 3), full)

        val defaulted = ClaudeSwitchMove.parse(
            JSONObject().put(
                "runningSessions",
                JSONObject()
                    .put("restarting", -4)
                    .put("notMoved", 1),
            ),
        )
        assertEquals(ClaudeSwitchMove(restarting = 0, notMoved = 1, canRestart = 0), defaulted)
    }

    @Test
    fun worktreeLineageMapSalvagesAllThreeMapsAndRespectsPrecedence() {
        val json = JSONObject()
            .put(
                "workspaceLineage",
                JSONObject()
                    .put(
                        "worktree:repo::child-1",
                        JSONObject()
                            .put("parentWorkspaceKey", "folder:fld-root")
                            .put("capture", JSONObject().put("source", "bot-hand-over")),
                    )
                    .put(
                        "folder:fld-child",
                        JSONObject()
                            .put("parentWorkspaceKey", " worktree:repo::root ")
                            .put("capture", JSONObject().put("source", "user")),
                    )
                    // Malformed entries that must be skipped without blocking salvage.
                    .put("worktree:repo::fallback", JSONObject())
                    .put("bad-prefix:1", JSONObject().put("parentWorkspaceKey", "worktree:r::p"))
                    .put("worktree:   ", JSONObject().put("parentWorkspaceKey", "worktree:r::p"))
                    .put("worktree:not-obj", "oops")
                    .put(
                        "worktree:bad-parent",
                        JSONObject().put("parentWorkspaceKey", "folder:   "),
                    ),
            )
            .put(
                "lineage",
                JSONObject()
                    // Precedence: already populated by workspaceLineage.
                    .put(
                        "repo::child-1",
                        JSONObject().put("parentWorktreeId", "repo::ignored-parent"),
                    )
                    // Salvaged because workspaceLineage entry for worktree:repo::fallback was malformed.
                    .put(
                        "repo::fallback",
                        JSONObject()
                            .put("parentWorktreeId", "repo::parent-2")
                            .put("capture", JSONObject().put("source", "bot-hand-over")),
                    )
                    // Malformed lineage entries.
                    .put("folder:wrong-kind", JSONObject().put("parentWorktreeId", "repo::p"))
                    .put("repo::no-parent", JSONObject().put("parentWorktreeId", JSONObject.NULL))
                    .put("repo::bad-type", 42),
            )
            .put(
                "crossStoreLineage",
                JSONObject()
                    // Precedence: already populated by lineage.
                    .put(
                        "worktree:repo::fallback",
                        JSONObject()
                            .put("parent", JSONObject().put("workspaceKey", "worktree:other::p").put("botOwned", true)),
                    )
                    .put(
                        "worktree:remote-owned",
                        JSONObject()
                            .put("parent", JSONObject().put("workspaceKey", "folder:bot-folder").put("botOwned", true))
                            .put("capture", JSONObject().put("source", "manual")),
                    )
                    .put(
                        "folder:remote-handover",
                        JSONObject()
                            .put("parent", JSONObject().put("workspaceKey", "worktree:r::p").put("botOwned", false))
                            .put("capture", JSONObject().put("source", "bot-hand-over")),
                    )
                    .put(
                        "worktree:remote-user",
                        JSONObject()
                            .put("parent", JSONObject().put("workspaceKey", "worktree:r::u")),
                    )
                    // Malformed cross-store entries.
                    .put("worktree:missing-parent", JSONObject())
                    .put(
                        "worktree:bad-parent-key",
                        JSONObject().put("parent", JSONObject().put("workspaceKey", "bare")),
                    ),
            )

        val result = WorktreeLineageMap.parse(json)
        assertEquals(6, result.size)
        assertEquals(
            WorktreeParentRef(parentKey = "folder:fld-root", botHandover = true, crossStore = false),
            result["worktree:repo::child-1"],
        )
        assertEquals(
            WorktreeParentRef(parentKey = "worktree:repo::root", botHandover = false, crossStore = false),
            result["folder:fld-child"],
        )
        assertEquals(
            WorktreeParentRef(parentKey = "worktree:repo::parent-2", botHandover = true, crossStore = false),
            result["worktree:repo::fallback"],
        )
        assertEquals(
            WorktreeParentRef(parentKey = "folder:bot-folder", botHandover = true, crossStore = true),
            result["worktree:remote-owned"],
        )
        assertEquals(
            WorktreeParentRef(parentKey = "worktree:r::p", botHandover = true, crossStore = true),
            result["folder:remote-handover"],
        )
        assertEquals(
            WorktreeParentRef(parentKey = "worktree:r::u", botHandover = false, crossStore = true),
            result["worktree:remote-user"],
        )
    }

    @Test
    fun upNextUnseenKeepsOnlyPositiveFiniteIntCounts() {
        assertTrue(UpNextUnseen.parse(JSONObject()).isEmpty())
        assertTrue(UpNextUnseen.parse(JSONObject().put("unseen", JSONArray())).isEmpty())

        val unseen = JSONObject()
            .put("bot-a", 3)
            .put("bot-b", 2L)
            .put("bot-c", 4.0)
            .put("bot-zero", 0)
            .put("bot-neg", -2)
            .put("bot-frac", 1.5)
            .put("bot-nan", "NaN")
            .put("bot-inf", "Infinity")
            .put("bot-overflow", Long.MAX_VALUE)
            .put("bot-str", "5")
            .put("bot-bool", true)
            .put("bot-null", JSONObject.NULL)
            .put("   ", 9)

        assertEquals(
            mapOf(
                "bot-a" to 3,
                "bot-b" to 2,
                "bot-c" to 4,
            ),
            UpNextUnseen.parse(JSONObject().put("unseen", unseen)),
        )
    }
}
