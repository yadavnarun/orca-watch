package dev.orcawatch.orca

import java.math.BigDecimal
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round100ModelsTest {

    // -----------------------------------------------------------------------
    // Cluster A: bots.* (18 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun botUnseenChatsParsesValidAndDropsInvalidEntries() {
        val parsed = BotUnseenChats.parse(
            JSONObject("""{"unseen":{"bot-1":3,"bot-2":0," ":5,"bad":-1,"frac":1.5,"str":"2"}}"""),
        )
        assertEquals(mapOf("bot-1" to 3, "bot-2" to 0), parsed.counts)
        assertEquals(emptyMap<String, Int>(), BotUnseenChats.parse(JSONObject("{}")).counts)
    }

    @Test
    fun botGitHubStateDropsInstallUrlAndParsesEnvelope() {
        val ok = BotGitHubState.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "value": {
                    "installUrl": "https://github.com/apps/orca/installations/new?state=secret-token",
                    "account": { "userId": "42", "login": "octocat" },
                    "gh": "signed-in",
                    "defaultBotId": "bot-1",
                    "ipAllowListBlocked": true,
                    "installations": [
                      {
                        "installationId": "1001",
                        "accountLogin": "acme",
                        "repositories": [{ "fullName": "acme/web" }, { "fullName": " " }]
                      },
                      {
                        "installationId": "1002",
                        "accountLogin": "personal",
                        "repositories": null
                      }
                    ]
                  }
                }
                """,
            ),
        )
        assertTrue(ok.ok)
        assertEquals("octocat", ok.account)
        assertEquals("signed-in", ok.ghStatus)
        assertEquals("bot-1", ok.defaultBotId)
        assertTrue(ok.ipAllowListBlocked)
        assertNull(ok.error)
        assertEquals(2, ok.installations.size)
        assertEquals(listOf("acme/web"), ok.installations[0].repositories)
        assertNull(ok.installations[1].repositories)
        assertFalse(ok.toString().contains("installUrl"))
        assertFalse(ok.toString().contains("secret-token"))

        val err = BotGitHubState.parse(JSONObject("""{"ok":false,"error":"github_off"}"""))
        assertFalse(err.ok)
        assertEquals("github_off", err.error)
        assertTrue(err.installations.isEmpty())
    }

    @Test
    fun botDirectoryMembersAndUsersParamsParseAndValidate() {
        val parsed = BotDirectoryMembersResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "value": {
                    "members": [
                      { "id": "U1", "name": "Alice", "handle": "@alice", "app": false },
                      { "id": "B1", "name": "Helper (app)", "app": true },
                      { "id": " ", "name": "Dropped" }
                    ],
                    "complete": true
                  }
                }
                """,
            ),
        )
        assertTrue(parsed.ok)
        assertTrue(parsed.complete)
        assertEquals(
            listOf(
                BotDirectoryMember(id = "U1", name = "Alice", handle = "@alice", isApp = false),
                BotDirectoryMember(id = "B1", name = "Helper (app)", handle = null, isApp = true),
            ),
            parsed.members,
        )

        val err = BotDirectoryMembersResult.parse(JSONObject("""{"ok":false,"error":"rate_limited"}"""))
        assertFalse(err.ok)
        assertEquals("rate_limited", err.error)

        assertEquals("octo", buildBotGitHubUsersParams("  octo  ")!!.getString("query"))
        assertEquals("", buildBotGitHubUsersParams("")!!.getString("query"))
        assertNotNull(buildBotGitHubUsersParams("a".repeat(200)))
        assertNull(buildBotGitHubUsersParams("a".repeat(201)))
    }

    @Test
    fun botGitHubSetDefaultParamsAndSimpleResultValidate() {
        val set = buildBotGitHubSetDefaultParams(" bot-1 ", "123456")
        assertNotNull(set)
        assertEquals("bot-1", set!!.getString("botId"))
        assertEquals("123456", set.getString("userId"))

        val clear = buildBotGitHubSetDefaultParams(null)
        assertNotNull(clear)
        assertTrue(clear!!.isNull("botId"))
        assertFalse(clear.has("userId"))

        assertNull(buildBotGitHubSetDefaultParams(" "))
        assertNull(buildBotGitHubSetDefaultParams("b".repeat(257)))
        assertNull(buildBotGitHubSetDefaultParams("bot-1", "0123"))
        assertNull(buildBotGitHubSetDefaultParams("bot-1", "abc"))
        assertNull(buildBotGitHubSetDefaultParams("bot-1", "1".repeat(21)))
        assertNotNull(buildBotGitHubSetDefaultParams("bot-1", "9" + "0".repeat(19)))

        val simple = BotSimpleResult.parse(JSONObject("""{"ok":false,"error":"slack_refused","detail":"denied"}"""))
        assertEquals(BotSimpleResult(ok = false, error = "slack_refused", detail = "denied"), simple)
    }

    @Test
    fun botLinearStateDropsInstallUrlAndBuildersValidate() {
        val state = BotLinearState.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "value": {
                    "installUrl": "https://linear.app/oauth/authorize?secret=drop-me",
                    "workspaces": [
                      {
                        "workspaceId": "ws-1",
                        "name": "Acme",
                        "urlKey": "acme",
                        "installed": true,
                        "userId": "u-1",
                        "userName": "Dana",
                        "defaultBotId": "bot-2"
                      }
                    ]
                  }
                }
                """,
            ),
        )
        assertTrue(state.ok)
        assertEquals(
            listOf(
                BotLinearWorkspace(
                    workspaceId = "ws-1",
                    name = "Acme",
                    urlKey = "acme",
                    installed = true,
                    userId = "u-1",
                    userName = "Dana",
                    defaultBotId = "bot-2",
                ),
            ),
            state.workspaces,
        )
        assertFalse(state.toString().contains("installUrl"))
        assertFalse(state.toString().contains("drop-me"))

        val membersParams = buildBotLinearMembersParams(" ws-1 ", "dana")
        assertEquals("ws-1", membersParams!!.getString("workspaceId"))
        assertEquals("dana", membersParams.getString("query"))
        assertNull(buildBotLinearMembersParams(" ", "dana"))
        assertNull(buildBotLinearMembersParams("ws-1", "x".repeat(201)))

        val clearDefault = buildBotLinearSetDefaultParams("ws-1", null)
        assertEquals("ws-1", clearDefault!!.getString("workspaceId"))
        assertTrue(clearDefault.isNull("botId"))
        assertEquals("bot-1", buildBotLinearSetDefaultParams("ws-1", " bot-1 ")!!.getString("botId"))
        assertNull(buildBotLinearSetDefaultParams("ws-1", "   "))
    }

    @Test
    fun botSlackStateAndMembersParamsParseAndValidate() {
        val state = BotSlackState.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "value": {
                    "state": "installed",
                    "teamId": "T1",
                    "teamName": "Acme",
                    "teams": [{ "state": "installed", "teamId": "T1" }, { "state": "created", "teamId": "T2" }]
                  }
                }
                """,
            ),
        )
        assertEquals(
            BotSlackState(ok = true, state = "installed", teamId = "T1", teamName = "Acme", teamCount = 2),
            state,
        )

        val err = BotSlackState.parse(JSONObject("""{"ok":false,"error":"signed_out"}"""))
        assertFalse(err.ok)
        assertEquals("signed_out", err.error)

        val p1 = buildBotSlackStateParams(" bot-1 ")
        assertEquals("bot-1", p1!!.getString("botId"))
        assertFalse(p1.has("teamId"))
        assertEquals("T1", buildBotSlackStateParams("bot-1", " T1 ")!!.getString("teamId"))
        assertNull(buildBotSlackStateParams(" "))

        val mp = buildBotSlackMembersParams("bot-1", "bob", "T1")
        assertEquals("bot-1", mp!!.getString("botId"))
        assertEquals("bob", mp.getString("query"))
        assertEquals("T1", mp.getString("teamId"))
        assertNull(buildBotSlackMembersParams("bot-1", "q".repeat(201)))
    }

    @Test
    fun botComposioModelsDropPendingUrlAndValidateSlugs() {
        val status = BotComposioStatus.parse(
            JSONObject("""{"key":"ok","limit":{"retryAt":1700000000123.7},"added":true}"""),
        )
        assertEquals(BotComposioStatus(keyState = "ok", retryAt = 1700000000123L, added = true), status)
        assertNull(BotComposioStatus.parse(JSONObject("{}")))

        val apps = BotComposioAppsResult.parse(
            JSONObject(
                """
                {
                  "apps": [
                    {
                      "slug": "github",
                      "name": "GitHub",
                      "description": "Code hosting",
                      "logo": "https://logos.composio.dev/api/github",
                      "signIn": "composio"
                    }
                  ],
                  "nextCursor": "cur-2"
                }
                """,
            ),
        )
        assertEquals(1, apps.apps.size)
        assertEquals(BotComposioApp("github", "GitHub", "Code hosting", "composio"), apps.apps[0])
        assertEquals("cur-2", apps.nextCursor)
        assertFalse(apps.toString().contains("logos.composio.dev"))

        assertEquals("bot-1", buildBotComposioBotParams(" bot-1 ")!!.getString("botId"))
        assertNull(buildBotComposioBotParams("b".repeat(201)))

        val appsParams = buildBotComposioAppsParams("bot-1", search = " git ", cursor = "c1")
        assertEquals("git", appsParams!!.getString("search"))
        assertEquals("c1", appsParams.getString("cursor"))
        assertNull(buildBotComposioAppsParams("bot-1", search = "s".repeat(101)))
        assertNull(buildBotComposioAppsParams("bot-1", cursor = "c".repeat(201)))

        assertNotNull(buildBotComposioAppParams("bot-1", "google_calendar-v2"))
        assertNull(buildBotComposioAppParams("bot-1", "GitHub"))
        assertNull(buildBotComposioAppParams("bot-1", "-bad"))

        val connections = BotComposioConnectionsResult.parse(
            JSONObject(
                """
                {
                  "connections": [
                    { "id": "ca-1", "app": "gmail", "name": "Gmail", "status": "active", "label": "me@x.com" }
                  ],
                  "pending": [
                    { "app": "slack", "url": "https://connect.example.com/secret-oauth-link", "startedAt": 123 }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(BotComposioConnection("ca-1", "gmail", "Gmail", "active", "me@x.com")),
            connections.connections,
        )
        assertEquals(listOf("slack"), connections.pendingApps)
        assertFalse(connections.toString().contains("secret-oauth-link"))
        assertFalse(connections.toString().contains("https://"))

        val eventsStatus = BotComposioEventsStatus.parse(
            JSONObject("""{"target":"ours","on":true,"ingress":{"hookId":"hk-1","signed":true}}"""),
        )
        assertEquals(BotComposioEventsStatus(target = "ours", on = true, signed = true), eventsStatus)
        assertNull(BotComposioEventsStatus.parse(JSONObject("""{"on":true}""")))

        assertNotNull(buildBotComposioEventsStatusParams("bot-1", "hook-1", "GITHUB_PR_OPENED"))
        assertNull(buildBotComposioEventsStatusParams("bot-1", "hook-1", "github_pr"))
        assertNull(buildBotComposioEventsStatusParams("bot-1", "hook-1", "A".repeat(121)))

        assertEquals(BotComposioLimitCheck(limited = false), BotComposioLimitCheck.parse(JSONObject("""{"limited":false}""")))
        assertEquals(BotComposioLimitCheck(limited = true), BotComposioLimitCheck.parse(JSONObject("""{"limited":true}""")))
    }

    @Test
    fun botGoogleSetupAndShareModelsParseAndValidate() {
        val gs = BotGoogleSetupState.parse(
            JSONObject(
                """
                {
                  "run": { "id": "r1", "state": "running" },
                  "blocker": { "kind": "no-key", "actions": [] },
                  "keyMissing": true
                }
                """,
            ),
        )
        assertEquals(BotGoogleSetupState(hasRun = true, status = "running", blocker = "no-key", keyMissing = true), gs)
        assertEquals(BotGoogleSetupState(hasRun = false), BotGoogleSetupState.parse(JSONObject("""{"run":null,"blocker":null,"keyMissing":false}""")))

        val gsParams = buildBotGoogleSetupReadParams(" bot-1 ")
        assertNotNull(gsParams)
        assertEquals(1, gsParams!!.length())
        assertEquals("bot-1", gsParams.getString("botId"))
        assertNull(buildBotGoogleSetupReadParams(" "))

        val files = BotSharePartFile.parseList(
            JSONObject(
                """
                {
                  "files": [
                    { "path": "SOUL.md", "homePath": "/h/SOUL.md", "text": "Be kind\n", "flags": [{ "line": 1, "kind": "url" }] },
                    { "path": "avatar.png", "homePath": null, "text": null, "flags": [] }
                  ]
                }
                """,
            ),
        )
        assertEquals(2, files.size)
        assertEquals("Be kind\n", files[0].text)
        assertEquals(1, files[0].flagCount)
        assertNull(files[1].text)
        assertNull(files[1].homePath)

        assertNotNull(buildBotShareViewParams("bot-1", "cand-1", "skill:alpha"))
        assertNull(buildBotShareViewParams("bot-1", "cand-1", "p".repeat(301)))

        val longText = "a".repeat(4_500)
        val review = BotShareReviewResult.parse(
            JSONObject()
                .put(
                    "review",
                    JSONObject()
                        .put("reviewId", "rv-1")
                        .put("shareId", "sh_1")
                        .put("versionId", "ver-2")
                        .put("publisher", "Dana")
                        .put("publishedAt", "2026-12-01T10:20:30Z")
                        .put("avatarDataUrl", "data:image/png;base64,secret-avatar")
                        .put("bot", JSONObject().put("name", "Scout"))
                        .put(
                            "files",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("path", "SOUL.md")
                                        .put("text", longText)
                                        .put("flags", JSONArray().put(JSONObject().put("kind", "url"))),
                                )
                                .put(
                                    JSONObject()
                                        .put("path", "MEMORY.md")
                                        .put("text", "Remember me")
                                        .put("flags", JSONArray()),
                                ),
                        )
                        .put("flags", JSONArray().put(JSONObject()))
                        .put(
                            "leftOut",
                            JSONArray()
                                .put("scripts/run.sh")
                                .put(JSONObject().put("what", "allowed-tools in skill"))
                                .put(JSONObject().put("path", "hooks/pre.sh"))
                                .put(JSONObject().put("name", "deploy")),
                        ),
                ),
        )
        assertEquals(
            BotShareReviewResult(
                shareId = "sh_1",
                versionId = "ver-2",
                publisher = "Dana",
                botName = "Scout",
                fileCount = 2,
                flagCount = 1,
                leftOutCount = 4,
                reviewId = "rv-1",
                publishedAt = "2026-12-01T10:20:30Z",
                files = listOf(
                    BotSharePartFile(path = "SOUL.md", text = "a".repeat(4_000), flagCount = 1),
                    BotSharePartFile(path = "MEMORY.md", text = "Remember me", flagCount = 0),
                ),
                leftOut = listOf("scripts/run.sh", "allowed-tools in skill", "hooks/pre.sh", "deploy"),
            ),
            review,
        )
        assertFalse(review.toString().contains("avatarDataUrl"))
        assertFalse(review.toString().contains("secret-avatar"))

        val minimalReview = BotShareReviewResult.parse(
            JSONObject("""{"review":{"shareId":"sh_2","files":[{},{}],"leftOut":[" ",{"other":"x"}]}}"""),
        )
        assertEquals(2, minimalReview!!.fileCount)
        assertTrue(minimalReview.files.isEmpty())
        assertEquals(2, minimalReview.leftOutCount)
        assertTrue(minimalReview.leftOut.isEmpty())
        assertNull(minimalReview.reviewId)
        assertNull(minimalReview.publishedAt)
        assertNull(BotShareReviewResult.parse(JSONObject("""{"review":null}""")))

        assertNotNull(buildBotShareReviewParams("share_1-A", "ver_2"))
        assertNull(buildBotShareReviewParams("bad/share"))
        assertNull(buildBotShareReviewParams("share_1", "bad version"))
    }

    // -----------------------------------------------------------------------
    // Cluster B: files.* (10 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun filesBrowseResolveArtifactsAndNoClobberBuildersWork() {
        val dir = ServerDirBrowseResult.parse(
            JSONObject(
                """
                {
                  "resolvedPath": "/Users/me/code",
                  "pathFlavor": "posix",
                  "isGitRepo": false,
                  "entries": [
                    { "name": "app", "isDirectory": true, "isGitRepo": true },
                    { "name": "notes.md", "isDirectory": false }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            ServerDirBrowseResult(
                resolvedPath = "/Users/me/code",
                entries = listOf(
                    ServerDirEntry("app", isDirectory = true, isGitRepo = true),
                    ServerDirEntry("notes.md", isDirectory = false, isGitRepo = false),
                ),
                pathFlavor = "posix",
                isGitRepo = false,
            ),
            dir,
        )
        assertNull(buildBrowseServerDirParams("  ", markGitRepos = true))

        val resolved = TerminalPathResolution.parse(
            JSONObject("""{"worktree":"wt-1","relativePath":"","absolutePath":"/repo","exists":true,"isDirectory":true}"""),
        )
        assertEquals("", resolved.relativePath)
        assertTrue(resolved.exists && resolved.isDirectory)

        val rp = buildResolveTerminalPathParams("wt-1", "src/a.kt", terminal = "t1", cwd = "/repo", existenceOnly = true)
        assertEquals("t1", rp!!.getString("terminal"))
        assertTrue(rp.getBoolean("existenceOnly"))
        assertNull(buildResolveTerminalPathParams(" ", "src/a.kt"))

        val stat = TerminalArtifactStat.parse(
            JSONObject("""{"size":2048,"isDirectory":false,"mtime":1700000000123.5,"ctime":1700000000000}"""),
        )
        assertEquals(TerminalArtifactStat(2048L, false, 1700000000123L, 1700000000000L), stat)
        assertNotNull(buildTerminalArtifactParams("wt-1", "g-1", "/tmp/out.log"))
        assertNull(buildTerminalArtifactParams("wt-1", " ", "/tmp/out.log"))

        val text = TerminalArtifactText.parse(
            JSONObject("""{"relativePath":"/tmp/out.log","content":"hi","truncated":true,"byteLength":2}"""),
        )
        assertEquals(TerminalArtifactText("/tmp/out.log", "hi", true, 2), text)

        val previewText = TerminalArtifactPreview.parse(
            JSONObject("""{"content":"hello preview","isBinary":false,"truncated":false,"byteLength":13}"""),
        )
        assertEquals("hello preview", previewText.text)
        assertFalse(previewText.isBinary)

        val previewBinary = TerminalArtifactPreview.parse(
            JSONObject("""{"content":"iVBORw0KGgo=","isBinary":true,"mimeType":"image/png"}"""),
        )
        assertNull(previewBinary.text)
        assertTrue(previewBinary.isBinary)

        val chunk = TerminalArtifactChunk.parse(
            JSONObject("""{"contentBase64":"aGk=","bytesRead":2,"eof":true}"""),
            fallbackOffset = 100,
        )
        assertEquals(TerminalArtifactChunk("aGk=", 100, 2, true), chunk)
        assertNotNull(buildTerminalArtifactChunkParams("wt-1", "g-1", "/tmp/a", 0, 524_288))
        assertNull(buildTerminalArtifactChunkParams("wt-1", "g-1", "/tmp/a", -1, 16))
        assertNull(buildTerminalArtifactChunkParams("wt-1", "g-1", "/tmp/a", 0, 0))
        assertNull(buildTerminalArtifactChunkParams("wt-1", "g-1", "/tmp/a", 0, 524_289))

        assertEquals("a/b.txt", buildFileCreateParams("wt-1", "a/b.txt")!!.getString("relativePath"))
        assertNull(buildFileCreateParams("wt-1", "../escape"))
        val ren = buildFileRenameParams("wt-1", "old.kt", "new.kt")
        assertEquals("old.kt", ren!!.getString("oldRelativePath"))
        assertEquals("new.kt", ren.getString("newRelativePath"))
        assertNull(buildFileRenameParams("wt-1", "a", "../b"))
        val cp = buildFileCopyParams("wt-1", "src.kt", "dst.kt")
        assertEquals("src.kt", cp!!.getString("sourceRelativePath"))
        assertEquals("dst.kt", cp.getString("destinationRelativePath"))
        assertNull(buildFileCopyParams("wt-1", "a\u0000b", "dst.kt"))
    }

    // -----------------------------------------------------------------------
    // Cluster C: mcpServers.* (2 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun mcpPreviewPasteAndCopyValidate() {
        val list = McpPastePreviewServer.parseList(
            JSONObject(
                """
                {
                  "servers": [
                    { "name": "docs", "transport": "http", "detail": "https://docs.example/mcp" },
                    { "name": "local", "transport": "command", "detail": "npx local-mcp" }
                  ]
                }
                """,
            ),
        )
        assertEquals(2, list.size)
        assertEquals("http", list[0].transport)
        assertEquals("npx local-mcp", list[1].detail)

        assertEquals("npx foo", buildMcpPreviewPasteParams(" npx foo ")!!.getString("source"))
        assertNull(buildMcpPreviewPasteParams(" "))
        assertNull(buildMcpPreviewPasteParams("x".repeat(65_537)))
        assertEquals("k1", buildMcpCopyParams(" k1 ")!!.getString("key"))
        assertNull(buildMcpCopyParams(""))
        assertNull(buildMcpCopyParams("k".repeat(513)))
    }

    // -----------------------------------------------------------------------
    // Cluster D: terminal.* (3 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun terminalFocusDisplayModeAndViewportValidate() {
        val focus = TerminalFocusResult.parse(
            JSONObject("""{"focus":{"handle":"term-1","tabId":"tab-1","worktreeId":"wt-1","navigated":true}}"""),
        )
        assertEquals(TerminalFocusResult("term-1", "tab-1", "wt-1", true), focus)
        assertEquals("caller", buildTerminalFocusParams("term-1")!!.getString("navigation"))
        assertEquals("host", buildTerminalFocusParams("term-1", "host")!!.getString("navigation"))
        assertNull(buildTerminalFocusParams("term-1", "other"))

        val mode = TerminalDisplayModeResult.parse(JSONObject("""{"mode":"auto","seq":7}"""))
        assertEquals(TerminalDisplayModeResult("auto", 7), mode)
        val mp = buildTerminalDisplayModeParams("term-1", "auto", clientId = "watch-1", cols = 80, rows = 24)
        assertEquals("auto", mp!!.getString("mode"))
        assertEquals("watch-1", mp.getJSONObject("client").getString("id"))
        assertEquals(80, mp.getJSONObject("viewport").getInt("cols"))
        assertNull(buildTerminalDisplayModeParams("term-1", "bogus"))
        assertNull(buildTerminalDisplayModeParams("term-1", "auto", cols = 80, rows = null))
        assertNull(buildTerminalDisplayModeParams("term-1", "auto", cols = 0, rows = 24))

        val vpRes = TerminalViewportUpdateResult.parse(JSONObject("""{"updated":true,"applied":false,"seq":9}"""))
        assertEquals(TerminalViewportUpdateResult(true, false, 9), vpRes)
        val vp = buildTerminalViewportParams("term-1", "watch-1", cols = 20, rows = 8, claim = true)
        assertNotNull(vp)
        assertTrue(vp!!.getBoolean("claim"))
        assertNotNull(buildTerminalViewportParams("term-1", "watch-1", cols = 1024, rows = 500))
        assertNull(buildTerminalViewportParams("term-1", "watch-1", cols = 19, rows = 24))
        assertNull(buildTerminalViewportParams("term-1", "watch-1", cols = 1025, rows = 24))
        assertNull(buildTerminalViewportParams("term-1", "watch-1", cols = 80, rows = 7))
        assertNull(buildTerminalViewportParams("term-1", "watch-1", cols = 80, rows = 501))
    }

    // -----------------------------------------------------------------------
    // Cluster E: repo.* & folderWorkspace.create (3 RPCs)
    // -----------------------------------------------------------------------

    @Test
    fun repoSparsePresetAndSafeUpdateEnforceAllowlist() {
        val saved = SavedSparsePresetResult.parse(
            JSONObject("""{"preset":{"id":"p1","repoId":"r1","name":"Docs","directories":["docs","rfcs"]}}"""),
        )
        assertEquals(SavedSparsePresetResult("p1", "r1", "Docs", listOf("docs", "rfcs")), saved)

        val saveParams = buildSaveSparsePresetParams("r1", " Docs ", listOf("docs", " "), id = "p1")
        assertEquals("r1", saveParams!!.getString("repo"))
        assertEquals("Docs", saveParams.getString("name"))
        assertEquals(JSONArray(listOf("docs")).toString(), saveParams.getJSONArray("directories").toString())
        assertEquals("p1", saveParams.getString("id"))
        assertNull(buildSaveSparsePresetParams("r1", "n".repeat(81), listOf("docs")))
        assertNull(buildSaveSparsePresetParams("r1", "Docs", listOf("  ")))

        val safe = buildRepoSafeUpdateParams(
            "repo-1",
            RepoSafeUpdates(
                displayName = " Orca ",
                badgeColor = "#AbC",
                worktreeBaseRef = "origin/main",
                issueSourcePreference = "upstream",
                forkSyncMode = "safe-auto",
                externalWorktreeVisibility = "hide",
                agentWorktreeVisibility = "show",
            ),
        )
        assertNotNull(safe)
        assertEquals("repo-1", safe!!.getString("repo"))
        val u = safe.getJSONObject("updates")
        assertEquals(7, u.length())
        assertEquals("Orca", u.getString("displayName"))
        assertEquals("#aabbcc", u.getString("badgeColor"))
        assertEquals("origin/main", u.getString("worktreeBaseRef"))
        assertEquals("upstream", u.getString("issueSourcePreference"))
        assertEquals("safe-auto", u.getString("forkSyncMode"))
        assertEquals("hide", u.getString("externalWorktreeVisibility"))
        assertEquals("show", u.getString("agentWorktreeVisibility"))
        assertFalse(u.has("hookSettings"))
        assertFalse(u.has("editorFormatter"))
        assertFalse(u.has("symlinkPaths"))
        assertFalse(u.has("ghAccount"))
        assertFalse(u.has("workspaceCleanupPolicy"))

        assertNull(buildRepoSafeUpdateParams("repo-1", RepoSafeUpdates()))
        assertNull(buildRepoSafeUpdateParams("repo-1", RepoSafeUpdates(issueSourcePreference = "bad")))
        assertNull(buildRepoSafeUpdateParams("repo-1", RepoSafeUpdates(forkSyncMode = "force")))
        assertNull(buildRepoSafeUpdateParams("repo-1", RepoSafeUpdates(externalWorktreeVisibility = "all")))
        assertNull(buildRepoSafeUpdateParams("repo-1", RepoSafeUpdates(badgeColor = "red")))
    }

    @Test
    fun folderWorkspaceCreateIsStrictlyMetadataOnly() {
        val params = buildFolderWorkspaceCreateParams(
            projectGroupId = " grp-1 ",
            name = " Notes ",
            folderPath = " /tmp/notes ",
            connectionId = " conn-1 ",
        )
        assertNotNull(params)
        assertEquals("grp-1", params!!.getString("projectGroupId"))
        assertEquals("skip", params.getString("setupDecision"))
        assertFalse(params.getBoolean("runHooks"))
        assertEquals("Notes", params.getString("name"))
        assertEquals("/tmp/notes", params.getString("folderPath"))
        assertEquals("conn-1", params.getString("connectionId"))
        assertEquals(6, params.length())
        assertFalse(params.has("startupCommand"))
        assertFalse(params.has("startupEnv"))
        assertFalse(params.has("startupAgent"))
        assertFalse(params.has("startupPrompt"))
        assertFalse(params.has("approvedSetupHash"))
        assertFalse(params.has("approvedSetupHashes"))
        assertNull(buildFolderWorkspaceCreateParams(" "))

        val result = FolderWorkspaceCreateResult.parse(
            JSONObject(
                """
                {
                  "folderWorkspace": {
                    "id": "fw-1",
                    "name": "Notes",
                    "folderPath": "/tmp/notes"
                  },
                  "warning": "none"
                }
                """,
            ),
        )
        assertEquals(FolderWorkspaceCreateResult("fw-1", "Notes", "/tmp/notes", "none"), result)
    }

    // -----------------------------------------------------------------------
    // Round 108 hardening checks
    // -----------------------------------------------------------------------

    @Test
    fun browseServerDirParamsAllowValidPathsAndRejectTraversalOrControlChars() {
        val posix = buildBrowseServerDirParams("/Users/dev", markGitRepos = true)
        assertNotNull(posix)
        assertEquals("/Users/dev", posix!!.getString("path"))
        assertTrue(posix.getBoolean("markGitRepos"))

        val windows = buildBrowseServerDirParams("C:\\Users\\dev", markGitRepos = false)
        assertNotNull(windows)
        assertEquals("C:\\Users\\dev", windows!!.getString("path"))
        assertFalse(windows.getBoolean("markGitRepos"))

        for (bad in listOf("", "  ", "/Users/../etc", "/Users\u0000/dev", "/Users/\u202Edev")) {
            assertNull("Expected rejection for path=$bad", buildBrowseServerDirParams(bad))
        }
    }

    @Test
    fun saveSparsePresetParamsRejectTraversalAbsoluteAndFormatChars() {
        assertNull(buildSaveSparsePresetParams("r1", "Docs", listOf("../x")))
        assertNull(buildSaveSparsePresetParams("r1", "Docs", listOf("/abs")))
        assertNull(buildSaveSparsePresetParams("r1", "Docs", listOf("a\u202Eb")))
        assertNull(buildSaveSparsePresetParams("r1\u0000", "Docs", listOf("docs")))
        assertNull(buildSaveSparsePresetParams("r1", "Docs\n", listOf("docs")))
        assertNull(buildSaveSparsePresetParams("r1", "Docs", listOf("docs"), id = "p\u202E1"))
    }

    @Test
    fun botShareViewParamsEnforceBoundsPartSafetyAndControlChars() {
        assertNotNull(buildBotShareViewParams("b".repeat(256), "c".repeat(256), "skill:alpha"))
        assertNull(buildBotShareViewParams("b".repeat(257), "cand-1", "skill:alpha"))
        assertNull(buildBotShareViewParams("bot-1", "c".repeat(257), "skill:alpha"))

        for (badPart in listOf("a/b", "a\\b", "..", "../x", "a/../b", "a/..")) {
            assertNull("Expected rejection for part=$badPart", buildBotShareViewParams("bot-1", "cand-1", badPart))
        }

        for (ctrl in listOf("\u0000", "\n", "\u202E")) {
            assertNull(buildBotShareViewParams("bot${ctrl}1", "cand-1", "skill:alpha"))
            assertNull(buildBotShareViewParams("bot-1", "cand${ctrl}1", "skill:alpha"))
            assertNull(buildBotShareViewParams("bot-1", "cand-1", "skill${ctrl}alpha"))
        }
    }

    @Test
    fun round100PathAndWorkspaceBuildersRejectControlAndFormatChars() {
        for (ctrl in listOf("\u0000", "\n", "\u202E")) {
            assertNull(buildResolveTerminalPathParams("wt${ctrl}1", "src/a.kt"))
            assertNull(buildResolveTerminalPathParams("wt-1", "src/${ctrl}a.kt"))
            assertNull(buildResolveTerminalPathParams("wt-1", "src/a.kt", terminal = "t${ctrl}1"))
            assertNull(buildResolveTerminalPathParams("wt-1", "src/a.kt", cwd = "/repo${ctrl}"))

            assertNull(buildTerminalArtifactParams("wt${ctrl}1", "g-1", "/tmp/out.log"))
            assertNull(buildTerminalArtifactParams("wt-1", "g${ctrl}1", "/tmp/out.log"))
            assertNull(buildTerminalArtifactParams("wt-1", "g-1", "/tmp/${ctrl}out.log"))

            assertNull(buildFolderWorkspaceCreateParams("grp${ctrl}1"))
            assertNull(buildFolderWorkspaceCreateParams("grp-1", name = "Notes${ctrl}"))
            assertNull(buildFolderWorkspaceCreateParams("grp-1", folderPath = "/tmp/${ctrl}notes"))
            assertNull(buildFolderWorkspaceCreateParams("grp-1", connectionId = "conn${ctrl}1"))
        }
    }

    @Test
    fun optionalNonNegativeEpochMsAndExactLongHandleBoundariesAndBigDecimals() {
        val statusDoubleOverflow = BotComposioStatus.parse(
            JSONObject().put("key", "ok").put("limit", JSONObject().put("retryAt", 9223372036854775808.0)),
        )
        assertNull(statusDoubleOverflow!!.retryAt)

        val statusDecimalOverflow = BotComposioStatus.parse(
            JSONObject().put("key", "ok").put("limit", JSONObject().put("retryAt", BigDecimal("9223372036854775808"))),
        )
        assertNull(statusDecimalOverflow!!.retryAt)

        val statusHugeExponent = BotComposioStatus.parse(
            JSONObject().put("key", "ok").put("limit", JSONObject().put("retryAt", BigDecimal("1e1000000"))),
        )
        assertNull(statusHugeExponent!!.retryAt)

        val statusTinyPositive = BotComposioStatus.parse(
            JSONObject().put("key", "ok").put("limit", JSONObject().put("retryAt", BigDecimal("1e-1000000"))),
        )
        assertEquals(0L, statusTinyPositive!!.retryAt)

        val statusFractional = BotComposioStatus.parse(
            JSONObject("""{"key":"ok","limit":{"retryAt":1700000000123.7}}"""),
        )
        assertEquals(1700000000123L, statusFractional!!.retryAt)

        val statFractional = TerminalArtifactStat.parse(
            JSONObject("""{"size":10,"isDirectory":false,"mtime":1700000000123.5}"""),
        )
        assertEquals(1700000000123L, statFractional!!.mtime)

        assertNull(
            TerminalArtifactStat.parse(
                JSONObject().put("size", 9223372036854775808.0).put("isDirectory", false),
            ),
        )
    }
}
