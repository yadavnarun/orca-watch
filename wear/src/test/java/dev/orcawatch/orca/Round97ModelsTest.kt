package dev.orcawatch.orca

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Round97ModelsTest {

    // -----------------------------------------------------------------------
    // 1. git.{remoteCommitUrl, discoverCommitMessageModels, forkSync}
    // -----------------------------------------------------------------------

    @Test
    fun parseRemoteCommitUrlReadsTrimmedValueOrNull() {
        assertEquals(
            "https://github.com/stablyai/orca/commit/abc123",
            parseRemoteCommitUrl(JSONObject("""{"value":"  https://github.com/stablyai/orca/commit/abc123  "}""")),
        )
        assertNull(parseRemoteCommitUrl(JSONObject("""{"value":"   "}""")))
        assertNull(parseRemoteCommitUrl(JSONObject("""{"value":null}""")))
        assertNull(parseRemoteCommitUrl(JSONObject("""{"value":42}""")))
        assertNull(parseRemoteCommitUrl(JSONObject("{}")))
    }

    @Test
    fun gitCommitMessageModelsResultParsesSuccessAndFailure() {
        val ok = GitCommitMessageModelsResult.parse(
            JSONObject(
                """
                {
                  "success": true,
                  "defaultModelId": "sonnet-4",
                  "catalogOrigin": "probe",
                  "models": [
                    { "id": "sonnet-4", "label": "Sonnet 4", "isDefault": true, "defaultThinkingLevel": "medium" },
                    { "id": "haiku-4", "label": "Haiku 4" },
                    { "id": "missing-label" },
                    { "label": "Missing Id" }
                  ]
                }
                """,
            ),
        )
        assertTrue(ok.success)
        assertEquals("sonnet-4", ok.defaultModelId)
        assertEquals("probe", ok.catalogOrigin)
        assertNull(ok.error)
        assertEquals(
            listOf(
                GitCommitMessageModel("sonnet-4", "Sonnet 4", isDefault = true, defaultThinkingLevel = "medium"),
                GitCommitMessageModel("haiku-4", "Haiku 4"),
            ),
            ok.models,
        )

        val err = GitCommitMessageModelsResult.parse(
            JSONObject("""{"success":false,"error":"CLI not signed in"}"""),
        )
        assertFalse(err.success)
        assertTrue(err.models.isEmpty())
        assertEquals("CLI not signed in", err.error)
    }

    @Test
    fun gitForkSyncResultParsesSyncedBlockedAndDefaults() {
        val synced = GitForkSyncResult.parse(
            JSONObject(
                """
                {
                  "status": "synced",
                  "originRemote": "origin",
                  "upstreamRemote": "upstream",
                  "branchName": "main",
                  "ahead": 0,
                  "behind": 7
                }
                """,
            ),
        )
        assertEquals("synced", synced.status)
        assertNull(synced.reason)
        assertEquals("origin", synced.originRemote)
        assertEquals("upstream", synced.upstreamRemote)
        assertEquals("main", synced.branchName)
        assertEquals(0, synced.ahead)
        assertEquals(7, synced.behind)

        val blocked = GitForkSyncResult.parse(
            JSONObject("""{"status":"blocked","reason":"diverged","ahead":2,"behind":-5}"""),
        )
        assertEquals("blocked", blocked.status)
        assertEquals("diverged", blocked.reason)
        assertEquals(2, blocked.ahead)
        assertEquals(0, blocked.behind)

        val empty = GitForkSyncResult.parse(JSONObject("{}"))
        assertEquals("blocked", empty.status)
        assertEquals(0, empty.ahead)
        assertEquals(0, empty.behind)
    }

    // -----------------------------------------------------------------------
    // 2. bots.{roster, chats, agentChoices, skillProjects.scan, tools.*, groups.*}
    // -----------------------------------------------------------------------

    @Test
    fun botRosterResultParsesNestedChatsServerAndDropsInvalidRows() {
        val result = BotRosterResult.parse(
            JSONObject(
                """
                {
                  "bots": [
                    {
                      "id": "bot-1",
                      "name": "Reviewer",
                      "agent": "claude",
                      "paused": true,
                      "specialty": "Reviews PRs",
                      "linked": ["GitHub", " ", "Slack workspace T1"],
                      "chats": { "count": 4, "home": true },
                      "server": { "name": "Studio Mac", "on": "studio" }
                    },
                    {
                      "id": "bot-2",
                      "name": "Helper",
                      "chatCount": 2,
                      "serverName": "Mini"
                    },
                    { "id": "no-name" },
                    { "name": "no-id" }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(
                BotRosterEntry(
                    id = "bot-1",
                    name = "Reviewer",
                    agent = "claude",
                    paused = true,
                    specialty = "Reviews PRs",
                    linked = listOf("GitHub", "Slack workspace T1"),
                    chatCount = 4,
                    serverName = "Studio Mac",
                ),
                BotRosterEntry(
                    id = "bot-2",
                    name = "Helper",
                    chatCount = 2,
                    serverName = "Mini",
                ),
            ),
            result.bots,
        )
    }

    @Test
    fun botChatsListResultParsesRowsAndReaches() {
        val result = BotChatsListResult.parse(
            JSONObject(
                """
                {
                  "bot": "Reviewer",
                  "chats": [
                    {
                      "id": "sess-1",
                      "title": "Home Chat",
                      "lastActivityAt": 1730000000000,
                      "lastAsked": "Check build",
                      "lastSaid": "Green",
                      "home": true,
                      "closed": false
                    },
                    {
                      "id": "sess-2",
                      "title": "Old thread",
                      "lastActivityAt": -10,
                      "closed": true,
                      "reason": "other-host"
                    },
                    { "title": "missing-id" }
                  ]
                }
                """,
            ),
        )
        assertEquals("Reviewer", result.bot)
        assertEquals(2, result.chats.size)
        assertEquals(
            BotChatRow(
                id = "sess-1",
                title = "Home Chat",
                lastActivityAt = 1730000000000L,
                lastAsked = "Check build",
                lastSaid = "Green",
                home = true,
                closed = false,
                reason = null,
            ),
            result.chats[0],
        )
        assertNull(result.chats[1].lastActivityAt)
        assertTrue(result.chats[1].closed)
        assertEquals("other-host", result.chats[1].reason)
    }

    @Test
    fun botAgentChoicesResultParsesAgentsUnavailableAndOfferFlag() {
        val result = BotAgentChoicesResult.parse(
            JSONObject(
                """
                {
                  "agents": ["claude", "codex"],
                  "defaultAgent": "claude",
                  "unavailable": {
                    "gemini": "not-installed",
                    "grok": "   ",
                    " ": "ignored"
                  },
                  "offer": {
                    "botsEnabled": true,
                    "nameTaken": false,
                    "accountReady": true
                  }
                }
                """,
            ),
        )
        assertEquals(listOf("claude", "codex"), result.agents)
        assertEquals("claude", result.defaultAgent)
        assertEquals(mapOf("gemini" to "not-installed"), result.unavailable)
        assertEquals(true, result.botsEnabled)

        val direct = BotAgentChoicesResult.parse(JSONObject("""{"botsEnabled":"yes"}"""))
        assertNull(direct.botsEnabled)
    }

    @Test
    fun botSkillProjectsScanResultParsesProjectAndOwnSkillsObjectsAndStrings() {
        val result = BotSkillProjectsScanResult.parse(
            JSONObject(
                """
                {
                  "projects": [
                    {
                      "repoId": "repo-1",
                      "name": "orca",
                      "status": "local",
                      "skillsDir": "/repo/skills",
                      "skills": [
                        { "name": "review", "description": "Code review" },
                        "deploy",
                        { "description": "Missing name" }
                      ]
                    },
                    { "repoId": "repo-2", "status": "remote" },
                    { "name": "missing-repo-id" }
                  ],
                  "own": {
                    "skillsDir": "/bot/skills",
                    "skills": [{ "name": "triage", "folder": "triage" }],
                    "agentOnly": [{ "name": "codex-helper", "folder": "codex-helper" }]
                  }
                }
                """,
            ),
        )
        assertEquals(
            listOf(
                BotSkillProjectEntry("repo-1", "orca", "local", "/repo/skills", listOf("review", "deploy")),
                BotSkillProjectEntry("repo-2", "repo-2", "remote", null, emptyList()),
            ),
            result.projects,
        )
        assertEquals(listOf("triage", "codex-helper"), result.ownSkills)

        val flat = BotSkillProjectsScanResult.parse(JSONObject("""{"ownSkills":["alpha"," ","beta"]}"""))
        assertEquals(listOf("alpha", "beta"), flat.ownSkills)
    }

    @Test
    fun botToolDetailsMasksSecretsAndInfersStdioTransport() {
        val http = BotToolDetails.parse(
            JSONObject(
                """
                {
                  "version": "v7",
                  "server": {
                    "name": "linear",
                    "url": "https://mcp.linear.app",
                    "transport": "http",
                    "headers": [
                      { "key": "Authorization", "configured": true, "value": "SHOULD_NOT_LEAK" },
                      { "key": "X-Empty", "configured": false },
                      { "configured": true }
                    ]
                  }
                }
                """,
            ),
        )!!
        assertEquals("v7", http.version)
        assertEquals("linear", http.name)
        assertEquals("http", http.transport)
        assertEquals("https://mcp.linear.app", http.url)
        assertNull(http.command)
        assertEquals(
            listOf(McpMaskedEntry("Authorization", true), McpMaskedEntry("X-Empty", false)),
            http.headers,
        )
        assertFalse(http.toString().contains("SHOULD_NOT_LEAK"))

        val stdio = BotToolDetails.parse(
            JSONObject(
                """
                {
                  "version": "v8",
                  "server": {
                    "name": "fs",
                    "command": "npx",
                    "args": ["-y", "@mcp/fs"],
                    "env": [{ "key": "API_TOKEN", "configured": true, "value": "TOP_SECRET" }]
                  }
                }
                """,
            ),
        )!!
        assertEquals("command", stdio.transport)
        assertEquals("npx", stdio.command)
        assertEquals(listOf("-y", "@mcp/fs"), stdio.args)
        assertEquals(listOf(McpMaskedEntry("API_TOKEN", true)), stdio.env)
        assertFalse(stdio.toString().contains("TOP_SECRET"))

        assertNull(BotToolDetails.parse(JSONObject("""{"server":{"name":"broken"}}""")))
        assertNull(BotToolDetails.parse(JSONObject("""{"server":{"url":"https://x"}}""")))
    }

    @Test
    fun botToolsContextAndSignInStatusParseExpectedShapes() {
        val ctx = BotToolsContext.parse(
            JSONObject("""{"folder":"/bots/a","platform":"darwin","agent":"claude"}"""),
        )
        assertEquals(BotToolsContext("/bots/a", "darwin", "claude"), ctx)

        val waiting = BotToolSignInStatus.parse(
            JSONObject(
                """
                {
                  "status": "pending",
                  "progress": {
                    "state": "waiting",
                    "authorizationOrigin": "https://oauth.example.com",
                    "expiresAt": 999999
                  }
                }
                """,
            ),
        )
        assertEquals("pending", waiting.status)
        assertEquals("Waiting in browser", waiting.stateLabel)
        assertFalse(waiting.toString().contains("oauth.example.com"))

        val failed = BotToolSignInStatus.parse(
            JSONObject("""{"status":"failed","progress":{"state":"failed","code":"expired"}}"""),
        )
        assertEquals("failed", failed.status)
        assertEquals("Failed · expired", failed.stateLabel)

        val none = BotToolSignInStatus.parse(JSONObject("""{"status":"none"}"""))
        assertEquals("none", none.status)
        assertNull(none.stateLabel)

        val done = BotToolSignInStatus.parse(JSONObject("""{"status":"done"}"""))
        assertEquals("done", done.status)
        assertEquals("Signed in", done.stateLabel)

        val idle = BotToolSignInStatus.parse(JSONObject("""{"status":"none","progress":{"state":"idle"}}"""))
        assertEquals("Not started", idle.stateLabel)
    }

    @Test
    fun botGroupTurnRowsResultParsesJournalBodiesAndFlatRows() {
        val result = BotGroupTurnRowsResult.parse(
            JSONObject(
                """
                {
                  "items": [
                    {
                      "itemId": "m1",
                      "sequence": 1,
                      "body": {
                        "kind": "message",
                        "role": "assistant",
                        "blocks": [
                          { "type": "text", "text": "Line 1" },
                          { "type": "image", "url": "data:image/png;base64,abc" },
                          { "type": "text", "text": "Line 2" }
                        ]
                      }
                    },
                    { "body": { "kind": "tool-call", "name": "read_file", "state": "completed" } },
                    { "body": { "kind": "approval", "title": "Run tests", "toolName": "shell" } },
                    { "body": { "kind": "question", "question": "Continue?" } },
                    { "body": { "kind": "diff", "path": "wear/Foo.kt" } },
                    { "body": { "kind": "status", "text": "Compacted" } },
                    { "kind": "message", "role": "user", "text": "Flat" },
                    { "body": {} }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(
                BotGroupTurnRow("message", role = "assistant", text = "Line 1\nLine 2"),
                BotGroupTurnRow("tool-call", toolName = "read_file"),
                BotGroupTurnRow("approval", text = "Run tests", toolName = "shell"),
                BotGroupTurnRow("question", text = "Continue?"),
                BotGroupTurnRow("diff", text = "wear/Foo.kt"),
                BotGroupTurnRow("status", text = "Compacted"),
                BotGroupTurnRow("message", role = "user", text = "Flat"),
            ),
            result.items,
        )
    }

    // -----------------------------------------------------------------------
    // 3. mcpServers.*
    // -----------------------------------------------------------------------

    @Test
    fun mcpServerProblemsResultPrioritizesLostLoginAndSkipsInvalidEntries() {
        val result = McpServerProblemsResult.parse(
            JSONObject(
                """
                {
                  "problems": {
                    "srv-lost": { "kind": "sign-in", "reason": "lost-login", "detail": "Ignored host copy" },
                    "srv-fail": { "kind": "failed", "detail": "ENOENT uvx" },
                    "srv-signin": { "kind": "sign-in" },
                    "srv-unc": { "kind": "unconfirmed" },
                    "srv-generic": {},
                    "srv-not-obj": "bad"
                  }
                }
                """,
            ),
        )
        assertEquals(
            mapOf(
                "srv-lost" to McpServerProblemEntry("srv-lost", "Saved sign-in or key is missing", "sign-in"),
                "srv-fail" to McpServerProblemEntry("srv-fail", "ENOENT uvx", "failed"),
                "srv-signin" to McpServerProblemEntry("srv-signin", "Needs sign-in in Orca", "sign-in"),
                "srv-unc" to McpServerProblemEntry("srv-unc", "Unconfirmed", "unconfirmed"),
                "srv-generic" to McpServerProblemEntry("srv-generic", "Unavailable", null),
            ),
            result.problems,
        )
    }

    @Test
    fun mcpDiscoverRestartAndAgentFilesParseCorrectly() {
        val discover = McpDiscoverResult.parse(
            JSONObject(
                """
                {
                  "servers": [
                    {
                      "key": "k-1",
                      "name": "sentry",
                      "detail": "https://mcp.sentry.dev",
                      "transport": "http",
                      "agents": ["claude", "codex"],
                      "files": ["/Users/alice/.claude.json"],
                      "projectNames": ["orca"],
                      "movable": true
                    },
                    { "key": "missing-transport", "name": "x" }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(
                McpDiscoveredServerRow(
                    key = "k-1",
                    name = "sentry",
                    detail = "https://mcp.sentry.dev",
                    transport = "http",
                    agents = listOf("claude", "codex"),
                    projectNames = listOf("orca"),
                    movable = true,
                ),
            ),
            discover.servers,
        )

        val restart = McpSessionsRestartResult.parse(JSONObject("""{"restarted":3,"skipped":-1}"""))
        assertEquals(McpSessionsRestartResult(restarted = 3, skipped = 0), restart)

        val agentFiles = McpAgentFilesResult.parse(
            JSONObject("""{"agentFiles":{"grok":true,"cursor":false,"droid":"yes","antigravity":true}}"""),
        )
        assertEquals(
            mapOf("grok" to true, "cursor" to false, "antigravity" to true),
            agentFiles.agentFiles,
        )
    }

    // -----------------------------------------------------------------------
    // 4. github.project.*
    // -----------------------------------------------------------------------

    @Test
    fun githubProjectRefLabelsUsersMutationAndCommentParseCorrectly() {
        val ref = GitHubProjectRefResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "owner": "stablyai",
                  "ownerType": "organization",
                  "number": 12,
                  "title": "Roadmap",
                  "host": "github.com",
                  "viewNumber": 3
                }
                """,
            ),
        )
        assertEquals(
            GitHubProjectRefResult(true, "stablyai", "organization", 12, "Roadmap", "github.com", 3, null),
            ref,
        )
        val refErr = GitHubProjectRefResult.parse(
            JSONObject("""{"ok":false,"error":{"type":"not_found","message":"Project not found"}}"""),
        )
        assertFalse(refErr.ok)
        assertEquals("Project not found", refErr.error)

        val labels = GitHubSlugLabelsResult.parse(
            JSONObject("""{"ok":true,"labels":["bug",{"name":"enhancement"}," "]}"""),
        )
        assertTrue(labels.ok)
        assertEquals(listOf("bug", "enhancement"), labels.labels)

        val users = GitHubAssignableUsersResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "users": [
                    { "login": "alice", "name": "Alice" },
                    { "login": "bob", "name": null },
                    { "name": "No login" }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(GitHubAssignableUser("alice", "Alice"), GitHubAssignableUser("bob", null)),
            users.users,
        )

        val mutation = GitHubProjectMutationResult.parse(JSONObject("""{"ok":true}"""))
        assertTrue(mutation.ok)
        assertNull(mutation.error)

        val comment = GitHubProjectCommentResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "comment": {
                    "id": 987654321,
                    "author": "alice",
                    "body": "Looks good"
                  }
                }
                """,
            ),
        )
        assertEquals(
            GitHubProjectCommentResult(true, "987654321", "alice", "Looks good", null),
            comment,
        )
    }

    @Test
    fun projectItemFieldUpdateParamsSupportsAllKindsAndRejectsInvalidInput() {
        val singleSelect = projectItemFieldUpdateParams(
            projectId = " PVT_1 ",
            itemId = " PVTI_2 ",
            fieldId = " PVTF_3 ",
            valueKind = "single-select",
            value = " opt_9 ",
            hostName = " ghe.example.com ",
        )
        assertEquals("PVT_1", singleSelect.getString("projectId"))
        assertEquals("PVTI_2", singleSelect.getString("itemId"))
        assertEquals("PVTF_3", singleSelect.getString("fieldId"))
        assertEquals("ghe.example.com", singleSelect.getString("host"))
        assertEquals("single-select", singleSelect.getJSONObject("value").getString("kind"))
        assertEquals("opt_9", singleSelect.getJSONObject("value").getString("optionId"))

        val iteration = projectItemFieldUpdateParams("p", "i", "f", "iteration", "it-1")
        assertFalse(iteration.has("host"))
        assertEquals("iteration", iteration.getJSONObject("value").getString("kind"))
        assertEquals("it-1", iteration.getJSONObject("value").getString("iterationId"))

        val text = projectItemFieldUpdateParams("p", "i", "f", "text", "", hostName = "   ")
        assertFalse(text.has("host"))
        assertEquals("text", text.getJSONObject("value").getString("kind"))
        assertEquals("", text.getJSONObject("value").getString("text"))

        val intNumber = projectItemFieldUpdateParams("p", "i", "f", "number", "42")
        assertEquals(42, intNumber.getJSONObject("value").getInt("number"))

        val floatNumber = projectItemFieldUpdateParams("p", "i", "f", "number", "3.5")
        assertEquals(3.5, floatNumber.getJSONObject("value").getDouble("number"), 0.0001)

        val date = projectItemFieldUpdateParams("p", "i", "f", "date", "2026-12-30")
        assertEquals("date", date.getJSONObject("value").getString("kind"))
        assertEquals("2026-12-30", date.getJSONObject("value").getString("date"))

        assertThrowsIllegalArg { projectItemFieldUpdateParams("p", "i", "f", "checkbox", "true") }
        assertThrowsIllegalArg { projectItemFieldUpdateParams("p", "i", "f", "number", "not-a-num") }
        assertThrowsIllegalArg { projectItemFieldUpdateParams("p", "i", "f", "number", "NaN") }
        assertThrowsIllegalArg { projectItemFieldUpdateParams("p", "i", "f", "number", "Infinity") }
        assertThrowsIllegalArg { projectItemFieldUpdateParams("p", "i", "f", "number", "1e309") }
        assertThrowsIllegalArg { projectItemFieldUpdateParams(" ", "i", "f", "text", "hi") }
        assertThrowsIllegalArg { projectItemFieldUpdateParams("p", "i", "f", "single-select", " ") }
    }

    // -----------------------------------------------------------------------
    // 5. session.tabs.reopenClosed
    // -----------------------------------------------------------------------

    @Test
    fun sessionTabReopenResultHandlesHostClientAndEmptyReplies() {
        assertEquals(
            SessionTabReopenResult(reopened = true, tabId = "tab-9", clientReopen = false),
            SessionTabReopenResult.parse(JSONObject("""{"reopened":true,"tabId":"tab-9"}""")),
        )
        assertEquals(
            SessionTabReopenResult(reopened = false, tabId = null, clientReopen = true),
            SessionTabReopenResult.parse(JSONObject("""{"reopened":"client","browser":{"browserTabId":"b1"}}""")),
        )
        assertEquals(
            SessionTabReopenResult(reopened = false, tabId = null, clientReopen = false),
            SessionTabReopenResult.parse(JSONObject("""{"reopened":false}""")),
        )
    }

    // -----------------------------------------------------------------------
    // 6. Add-on: agentSession.{reveal, readVisual}, terminal.{getAutoRestoreFit, setAutoRestoreFit}
    // -----------------------------------------------------------------------

    @Test
    fun agentSessionRevealParamsAndResultHandleOkAndRefusal() {
        val params = revealSessionParams("  sess-0042  ")
        assertEquals(2, params.length())
        assertEquals("sess-0042", params.getString("sessionId"))
        assertEquals("caller", params.getString("navigation"))
        assertThrowsIllegalArg { revealSessionParams("   ") }
        assertThrowsIllegalArg { revealSessionParams("sess-42") }
        assertThrowsIllegalArg { revealSessionParams("a".repeat(129)) }
        assertThrowsIllegalArg { revealSessionParams("sess/1234") }
        assertThrowsIllegalArg { revealSessionParams("sess.1234") }
        assertThrowsIllegalArg { revealSessionParams("sess 1234") }

        val ok = AgentSessionRevealResult.parse(
            JSONObject(
                """{"ok":true,"sessionId":"sess-0042","workspaceId":"ws-1","agent":"claude","readable":true}""",
            ),
        )
        assertEquals(
            AgentSessionRevealResult(true, "sess-0042", "ws-1", "claude", true, null),
            ok,
        )

        val refused = AgentSessionRevealResult.parse(
            JSONObject(
                """{"ok":false,"refusal":{"code":"agent_session_workspace_removed","message":"Workspace gone"}}""",
            ),
        )
        assertFalse(refused.ok)
        assertEquals("Workspace gone", refused.refusal)
    }

    @Test
    fun agentSessionVisualParamsAndResultEnforceBareHtmlAndOptionalRevision() {
        val withoutRev = readVisualParams("sess-0001", "chart.html", knownRevision = "   ")
        assertEquals(2, withoutRev.length())
        assertEquals("sess-0001", withoutRev.getString("sessionId"))
        assertEquals("chart.html", withoutRev.getString("file"))
        assertFalse(withoutRev.has("knownRevision"))

        val withRev = readVisualParams("sess-0001", "report_2.html", knownRevision = " 0123456789abcdef ")
        assertEquals(3, withRev.length())
        assertEquals("0123456789abcdef", withRev.getString("knownRevision"))

        val withMaxRev = readVisualParams("a".repeat(128), "report_2.html", knownRevision = "a".repeat(64))
        assertEquals("a".repeat(128), withMaxRev.getString("sessionId"))
        assertEquals("a".repeat(64), withMaxRev.getString("knownRevision"))

        assertThrowsIllegalArg { readVisualParams("", "chart.html") }
        assertThrowsIllegalArg { readVisualParams("sess-1", "chart.html") }
        assertThrowsIllegalArg { readVisualParams("sess/0001", "chart.html") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "../secret.html") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "dir/chart.html") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "chart.svg") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "CON.html") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "chart.html", knownRevision = "0123456789abcde") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "chart.html", knownRevision = "0123456789ABCDEF") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "chart.html", knownRevision = "0123456789abcdefg") }
        assertThrowsIllegalArg { readVisualParams("sess-0001", "chart.html", knownRevision = "a".repeat(65)) }

        val loaded = AgentSessionVisualResult.parse(
            JSONObject("""{"ok":true,"revision":"abcdef0123456789","sizeBytes":24,"html":"<h1>Hi</h1>\n"}"""),
        )
        assertTrue(loaded.ok)
        assertEquals("abcdef0123456789", loaded.revision)
        assertEquals(24, loaded.sizeBytes)
        assertEquals("<h1>Hi</h1>\n", loaded.html)
        assertFalse(loaded.unchanged)

        val unchanged = AgentSessionVisualResult.parse(
            JSONObject("""{"ok":true,"revision":"abcdef0123456789","sizeBytes":24,"unchanged":true}"""),
        )
        assertTrue(unchanged.ok)
        assertTrue(unchanged.unchanged)
        assertNull(unchanged.html)

        val err = AgentSessionVisualResult.parse(JSONObject("""{"ok":false,"error":"not_found"}"""))
        assertFalse(err.ok)
        assertEquals("not_found", err.error)
    }

    @Test
    fun terminalAutoRestoreFitReadsNonNegativeLongOrNull() {
        assertEquals(1500L, TerminalAutoRestoreFit.parse(JSONObject("""{"ms":1500}""")).ms)
        assertEquals(0L, TerminalAutoRestoreFit.parse(JSONObject("""{"ms":0}""")).ms)
        assertNull(TerminalAutoRestoreFit.parse(JSONObject("""{"ms":null}""")).ms)
        assertNull(TerminalAutoRestoreFit.parse(JSONObject("{}")).ms)
        assertNull(TerminalAutoRestoreFit.parse(JSONObject("""{"ms":-50}""")).ms)
        assertNull(TerminalAutoRestoreFit.parse(JSONObject("""{"ms":"1500"}""")).ms)
    }

    private fun assertThrowsIllegalArg(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
