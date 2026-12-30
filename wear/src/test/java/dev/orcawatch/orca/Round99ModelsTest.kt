package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round99ModelsTest {

    // -----------------------------------------------------------------------
    // 1. Constants
    // -----------------------------------------------------------------------

    @Test
    fun constantsMatchOrcaContract() {
        assertEquals("session.terminal-scrollback-read.v1", SESSION_TERMINAL_SCROLLBACK_CAP)
        assertEquals("session-tabs.close-force.v1", SESSION_TAB_CLOSE_FORCE_CAP)
        assertEquals("settings.host-notification-settings.v1", HOST_NOTIFICATION_SETTINGS_CAP)
        assertEquals("google.connect.v1", GOOGLE_CONNECT_CAP)
        assertEquals("google.botAccounts.v1", GOOGLE_BOT_ACCOUNTS_CAP)
        assertEquals(262_144, MOBILE_MARKDOWN_EDIT_MAX_BYTES)
        assertTrue(SCROLLBACK_REF_PATTERN.matches("v1-0123456789abcdef0123456789abcdef"))
        assertFalse(SCROLLBACK_REF_PATTERN.matches("v1-0123456789ABCDEF0123456789abcdef"))
        assertFalse(SCROLLBACK_REF_PATTERN.matches("v1-0123456789abcdef"))
        assertFalse(SCROLLBACK_REF_PATTERN.matches("../v1-0123456789abcdef0123456789abcdef"))
        assertEquals("terminal-tabs", FEATURE_INTERACTION_TERMINAL_TABS)
        assertEquals("quick-commands", FEATURE_INTERACTION_QUICK_COMMANDS)
        assertEquals("usage-tracking", FEATURE_INTERACTION_USAGE_TRACKING)
        assertEquals("workspace-agent-sessions", FEATURE_INTERACTION_WORKSPACE_AGENT_SESSIONS)
        assertEquals("mobile-pairing", FEATURE_INTERACTION_MOBILE_PAIRING)
    }

    // -----------------------------------------------------------------------
    // 2. markdown.saveTab
    // -----------------------------------------------------------------------

    @Test
    fun markdownSaveTabResultParsesValidAndRejectsIncomplete() {
        val parsed = MarkdownSaveTabResult.parse(
            JSONObject(
                """
                {
                  "tabId": "  tab-md-1  ",
                  "version": "content:5:0123456789abcdef",
                  "isDirty": false,
                  "content": "# Hello"
                }
                """,
            ),
        )
        assertEquals(
            MarkdownSaveTabResult(
                tabId = "tab-md-1",
                version = "content:5:0123456789abcdef",
                isDirty = false,
                content = "# Hello",
            ),
            parsed,
        )

        val numericVersion = MarkdownSaveTabResult.parse(
            JSONObject("""{"tabId":"tab-1","version":7,"isDirty":true,"content":""}"""),
        )
        assertEquals("7", numericVersion?.version)
        assertTrue(numericVersion?.isDirty == true)
        assertEquals("", numericVersion?.content)

        assertNull(MarkdownSaveTabResult.parse(JSONObject("""{"tabId":"tab-1","version":"v1"}""")))
        assertNull(MarkdownSaveTabResult.parse(JSONObject("""{"tabId":" ","version":"v1","content":"x"}""")))
        assertNull(MarkdownSaveTabResult.parse(JSONObject("""{"tabId":"tab-1","content":"x"}""")))
    }

    @Test
    fun buildMarkdownSaveTabParamsEnforcesRequiredFieldsAndUtf8Limit() {
        val ok = buildMarkdownSaveTabParams("  id:wt-1  ", " tab-1 ", " v1 ", "hello")
        assertNotNull(ok)
        assertEquals("id:wt-1", ok!!.getString("worktree"))
        assertEquals("tab-1", ok.getString("tabId"))
        assertEquals("v1", ok.getString("baseVersion"))
        assertEquals("hello", ok.getString("content"))
        assertEquals(4, ok.length())

        assertNull(buildMarkdownSaveTabParams(" ", "tab-1", "v1", "ok"))
        assertNull(buildMarkdownSaveTabParams("id:wt-1", "", "v1", "ok"))
        assertNull(buildMarkdownSaveTabParams("id:wt-1", "tab-1", "   ", "ok"))

        val exactAscii = "a".repeat(MOBILE_MARKDOWN_EDIT_MAX_BYTES)
        assertNotNull(buildMarkdownSaveTabParams("id:wt-1", "tab-1", "v1", exactAscii))
        assertNull(buildMarkdownSaveTabParams("id:wt-1", "tab-1", "v1", exactAscii + "b"))

        // 4-byte UTF-8 emoji: 65,536 emojis == 262,144 bytes exactly.
        val exactEmoji = "\uD83D\uDE80".repeat(MOBILE_MARKDOWN_EDIT_MAX_BYTES / 4)
        assertNotNull(buildMarkdownSaveTabParams("id:wt-1", "tab-1", "v1", exactEmoji))
        assertNull(buildMarkdownSaveTabParams("id:wt-1", "tab-1", "v1", exactEmoji + "x"))
    }

    // -----------------------------------------------------------------------
    // 3. orchestration.workerChatTouch / workerTerminalUserInput
    // -----------------------------------------------------------------------

    @Test
    fun workerTouchResultAndSubjectParams() {
        assertEquals(WorkerTouchResult(changed = 0), WorkerTouchResult.parse(JSONObject("""{"changed":0}""")))
        assertEquals(WorkerTouchResult(changed = 2), WorkerTouchResult.parse(JSONObject("""{"changed":2}""")))
        assertNull(WorkerTouchResult.parse(JSONObject("""{"changed":-1}""")))
        assertNull(WorkerTouchResult.parse(JSONObject("""{"changed":1.5}""")))
        assertNull(WorkerTouchResult.parse(JSONObject("{}")))

        assertNull(buildWorkerSubjectParams())
        assertNull(buildWorkerSubjectParams(paneKey = "  ", sessionId = "", terminal = "   "))

        val one = buildWorkerSubjectParams(sessionId = " sess-1 ")
        assertNotNull(one)
        assertEquals(1, one!!.length())
        assertEquals("sess-1", one.getString("sessionId"))

        val all = buildWorkerSubjectParams(paneKey = " pane-1 ", sessionId = "sess-1", terminal = "term-1")
        assertNotNull(all)
        assertEquals(3, all!!.length())
        assertEquals("pane-1", all.getString("paneKey"))
        assertEquals("sess-1", all.getString("sessionId"))
        assertEquals("term-1", all.getString("terminal"))
    }

    // -----------------------------------------------------------------------
    // 4. nativeChat.{readSession,subscribe}
    // -----------------------------------------------------------------------

    @Test
    fun nativeChatTranscriptMessagePageAndEventsParse() {
        val msgJson = JSONObject(
            """
            {
              "id": "m-1",
              "role": "assistant",
              "timestamp": 1700000000123,
              "transcriptOrder": 4096,
              "blocks": [
                { "type": "text", "text": "Checking files..." },
                { "type": "tool-call", "name": "read_file", "input": {} },
                { "type": "text", "text": "All good." },
                { "type": "tool-call", "name": "  " }
              ]
            }
            """,
        )
        val msg = NativeChatTranscriptMessage.parse(msgJson)
        assertEquals(
            NativeChatTranscriptMessage(
                id = "m-1",
                role = "assistant",
                text = "Checking files...\nAll good.",
                toolNames = listOf("read_file"),
                timestamp = 1700000000123L,
                transcriptOrder = 4096L,
            ),
            msg,
        )

        val fallbackMsg = NativeChatTranscriptMessage.parse(
            JSONObject("""{"id":"m-2","role":"user","text":"  ping  "}"""),
        )
        assertEquals("ping", fallbackMsg?.text)
        assertTrue(fallbackMsg?.toolNames?.isEmpty() == true)
        assertNull(fallbackMsg?.timestamp)
        assertNull(NativeChatTranscriptMessage.parse(JSONObject("""{"id":"m-3"}""")))

        val page = NativeChatTranscriptPage.parse(
            JSONObject()
                .put("messages", JSONArray().put(msgJson))
                .put("hasMore", true)
                .put("beforeOffset", 128)
                .put("lifecycle", JSONObject().put("state", "completed").put("turnId", "turn-7")),
        )
        assertNotNull(page)
        assertEquals(1, page!!.messages.size)
        assertTrue(page.hasMore)
        assertEquals(128, page.beforeOffset)
        assertEquals("completed", page.lifecycleState)
        assertEquals("turn-7", page.lifecycleTurnId)
        assertNull(NativeChatTranscriptPage.parse(JSONObject("""{"error":"missing"}""")))

        val snapshot = NativeChatTranscriptEvent.parse(
            JSONObject()
                .put("type", "snapshot")
                .put("messages", JSONArray())
                .put("hasMore", false)
                .put("pending", true)
                .put("resumed", true)
                .put("error", "still loading"),
        ) as NativeChatTranscriptEvent.Snapshot
        assertTrue(snapshot.pending)
        assertTrue(snapshot.resumed)
        assertEquals("still loading", snapshot.error)
        assertEquals(0, snapshot.page.beforeOffset)

        val pendingNoMessages = NativeChatTranscriptEvent.parse(
            JSONObject("""{"type":"snapshot","pending":true}"""),
        ) as NativeChatTranscriptEvent.Snapshot
        assertTrue(pendingNoMessages.pending)
        assertTrue(pendingNoMessages.page.messages.isEmpty())

        val replacement = NativeChatTranscriptEvent.parse(
            JSONObject()
                .put("type", "replacement")
                .put("messages", JSONArray().put(msgJson))
                .put("hasMore", false)
                .put("beforeOffset", 0),
        ) as NativeChatTranscriptEvent.Replacement
        assertEquals(1, replacement.page.messages.size)
        assertNull(NativeChatTranscriptEvent.parse(JSONObject("""{"type":"replacement"}""")))

        val appended = NativeChatTranscriptEvent.parse(
            JSONObject()
                .put("type", "appended")
                .put("messages", JSONArray().put(msgJson))
                .put("lifecycle", JSONObject().put("state", "working").put("turnId", "turn-8")),
        ) as NativeChatTranscriptEvent.Appended
        assertEquals(1, appended.messages.size)
        assertEquals("working", appended.lifecycleState)
        assertEquals("turn-8", appended.lifecycleTurnId)

        assertEquals(NativeChatTranscriptEvent.End, NativeChatTranscriptEvent.parse(JSONObject("""{"type":"end"}""")))
        assertNull(NativeChatTranscriptEvent.parse(JSONObject("""{"type":"unknown"}""")))
    }

    @Test
    fun buildNativeChatSessionParamsValidatesAndClamps() {
        val params = buildNativeChatSessionParams(
            agent = " claude ",
            sessionId = " sess-1 ",
            limit = 5000,
            transcriptPath = " /tmp/t.jsonl ",
            beforeOffset = 0,
        )
        assertNotNull(params)
        assertEquals("claude", params!!.getString("agent"))
        assertEquals("sess-1", params.getString("sessionId"))
        assertEquals(2000, params.getInt("limit"))
        assertEquals("/tmp/t.jsonl", params.getString("transcriptPath"))
        assertEquals(0, params.getInt("beforeOffset"))

        val clampedLow = buildNativeChatSessionParams(agent = "codex", sessionId = "s1", limit = 0)
        assertEquals(1, clampedLow!!.getInt("limit"))
        assertFalse(clampedLow.has("transcriptPath"))
        assertFalse(clampedLow.has("beforeOffset"))

        assertNull(buildNativeChatSessionParams(agent = " ", sessionId = "s1"))
        assertNull(buildNativeChatSessionParams(agent = "codex", sessionId = ""))
        assertNull(buildNativeChatSessionParams(agent = "codex", sessionId = "s1", beforeOffset = -1))
    }

    // -----------------------------------------------------------------------
    // 5. settings.*
    // -----------------------------------------------------------------------

    @Test
    fun settingsUpdatePatchGatesHostNotificationsAndAllowsOnlySafeKeys() {
        val patch = SettingsUpdatePatch(
            botsEnabled = true,
            compactWorktreeCards = false,
            nativeChatResumeWorkOnRestart = true,
            botFollowUps = "queue",
            prAutoRefresh = "reduced",
            hostNotifications = HostNotificationSettingsPatch(
                enabled = true,
                agentTaskComplete = false,
                terminalBell = true,
            ),
        )
        val withoutNotif = patch.toJson(allowHostNotifications = false)
        assertTrue(withoutNotif.getBoolean("botsEnabled"))
        assertFalse(withoutNotif.getBoolean("compactWorktreeCards"))
        assertTrue(withoutNotif.getBoolean("nativeChatResumeWorkOnRestart"))
        assertEquals("queue", withoutNotif.getString("botFollowUps"))
        assertEquals("reduced", withoutNotif.getString("prAutoRefresh"))
        assertFalse(withoutNotif.has("hostNotifications"))

        val withNotif = patch.toJson(allowHostNotifications = true)
        val nested = withNotif.getJSONObject("hostNotifications")
        assertTrue(nested.getBoolean("enabled"))
        assertFalse(nested.getBoolean("agentTaskComplete"))
        assertFalse(nested.has("agentNeedsInput"))
        assertTrue(nested.getBoolean("terminalBell"))

        val emptyNotif = SettingsUpdatePatch(
            hostNotifications = HostNotificationSettingsPatch(),
            botFollowUps = "invalid",
            prAutoRefresh = "hourly",
        ).toJson(allowHostNotifications = true)
        assertEquals(0, emptyNotif.length())

        val result = SettingsUpdateResult.parse(
            JSONObject("""{"settings":{"botsEnabled":false},"botsBlockedByTeam":true}"""),
        )
        assertTrue(result.botsBlockedByTeam)
        assertFalse(result.settingsJson.getBoolean("botsEnabled"))
    }

    @Test
    fun buildUpsertTerminalQuickCommandParamsEnforcesUpsertAndBounds() {
        val global = buildUpsertTerminalQuickCommandParams(
            id = " cmd-1 ",
            label = " Build ",
            command = " npm test ",
            appendEnter = false,
        )
        assertNotNull(global)
        val mutation = global!!.getJSONObject("mutation")
        assertEquals("upsert", mutation.getString("type"))
        val cmd = mutation.getJSONObject("command")
        assertEquals("cmd-1", cmd.getString("id"))
        assertEquals("Build", cmd.getString("label"))
        assertEquals("terminal-command", cmd.getString("action"))
        assertEquals("npm test", cmd.getString("command"))
        assertFalse(cmd.getBoolean("appendEnter"))
        assertEquals("global", cmd.getJSONObject("scope").getString("type"))

        val repoScoped = buildUpsertTerminalQuickCommandParams(
            id = "cmd-2",
            label = "Lint",
            command = "pnpm lint",
            repoId = "repo-42",
        )
        val scope = repoScoped!!.getJSONObject("mutation").getJSONObject("command").getJSONObject("scope")
        assertEquals("repo", scope.getString("type"))
        assertEquals("repo-42", scope.getString("repoId"))

        assertNull(buildUpsertTerminalQuickCommandParams("", "Build", "npm test"))
        assertNull(buildUpsertTerminalQuickCommandParams("id", " ", "npm test"))
        assertNull(buildUpsertTerminalQuickCommandParams("id", "Build", " "))
        assertNotNull(buildUpsertTerminalQuickCommandParams("a".repeat(80), "l", "c"))
        assertNull(buildUpsertTerminalQuickCommandParams("a".repeat(81), "l", "c"))
        assertNotNull(buildUpsertTerminalQuickCommandParams("id", "l".repeat(80), "c"))
        assertNull(buildUpsertTerminalQuickCommandParams("id", "l".repeat(81), "c"))
        assertNotNull(buildUpsertTerminalQuickCommandParams("id", "l", "c".repeat(4000)))
        assertNull(buildUpsertTerminalQuickCommandParams("id", "l", "c".repeat(4001)))
        assertNotNull(buildUpsertTerminalQuickCommandParams("id", "l", "c", repoId = "r".repeat(200)))
        assertNull(buildUpsertTerminalQuickCommandParams("id", "l", "c", repoId = "r".repeat(201)))
    }

    @Test
    fun buildMutateNativeChatSessionOptionsParamsValidatesPickShapes() {
        val params = buildMutateNativeChatSessionOptionsParams(
            agent = " codex ",
            sessionId = " sess-1 ",
            picks = listOf(
                NativeChatOptionPick(
                    optionId = "effort",
                    modelId = "gpt-5",
                    stringValue = "high",
                    adoptModelAsLaunchDefault = true,
                ),
                NativeChatOptionPick(
                    optionId = "fastMode",
                    modelId = "gpt-5",
                    boolValue = true,
                ),
            ),
        )
        assertNotNull(params)
        assertEquals("apply-picks", params!!.getString("type"))
        assertEquals("codex", params.getString("agent"))
        assertEquals("sess-1", params.getString("sessionId"))
        val picks = params.getJSONArray("picks")
        assertEquals(2, picks.length())
        assertEquals("high", picks.getJSONObject(0).getString("value"))
        assertTrue(picks.getJSONObject(0).getBoolean("adoptModelAsLaunchDefault"))
        assertTrue(picks.getJSONObject(1).getBoolean("value"))
        assertFalse(picks.getJSONObject(1).has("adoptModelAsLaunchDefault"))

        val noSession = buildMutateNativeChatSessionOptionsParams(
            agent = "claude",
            sessionId = null,
            picks = listOf(NativeChatOptionPick(optionId = "model", modelId = "sonnet", stringValue = "sonnet-4")),
        )
        assertNotNull(noSession)
        assertFalse(noSession!!.has("sessionId"))

        // Invalid: empty, > 8, unknown optionId, mismatched value types, blank modelId
        assertNull(buildMutateNativeChatSessionOptionsParams("claude", null, emptyList()))
        assertNull(
            buildMutateNativeChatSessionOptionsParams(
                "claude",
                null,
                List(9) { NativeChatOptionPick(optionId = "thinking", modelId = "m", boolValue = false) },
            ),
        )
        assertNull(
            buildMutateNativeChatSessionOptionsParams(
                "claude",
                null,
                listOf(NativeChatOptionPick(optionId = "unknown", modelId = "m", stringValue = "x")),
            ),
        )
        assertNull(
            buildMutateNativeChatSessionOptionsParams(
                "claude",
                null,
                listOf(NativeChatOptionPick(optionId = "effort", modelId = "m", boolValue = true)),
            ),
        )
        assertNull(
            buildMutateNativeChatSessionOptionsParams(
                "claude",
                null,
                listOf(NativeChatOptionPick(optionId = "fastMode", modelId = "m", stringValue = "true")),
            ),
        )
        assertNull(
            buildMutateNativeChatSessionOptionsParams(
                "claude",
                null,
                listOf(NativeChatOptionPick(optionId = "effort", modelId = "m", stringValue = "high", boolValue = true)),
            ),
        )
    }

    // -----------------------------------------------------------------------
    // 6. ui.*
    // -----------------------------------------------------------------------

    @Test
    fun uiFilterPatchAndClearOrcaHookTrustParamsAreStrictlySafe() {
        val patch = UiFilterPatch(
            showActiveOnly = true,
            hideSleepingWorkspaces = false,
            hideWorkspacesFromOtherDevices = true,
            sortBy = "recent",
        ).toJson()
        assertEquals(4, patch.length())
        assertTrue(patch.getBoolean("showActiveOnly"))
        assertFalse(patch.getBoolean("hideSleepingWorkspaces"))
        assertTrue(patch.getBoolean("hideWorkspacesFromOtherDevices"))
        assertFalse(patch.has("showAgentModels"))
        assertFalse(patch.has("agentsCompactMode"))
        assertEquals("recent", patch.getString("sortBy"))
        assertFalse(patch.has("trustedOrcaHooks"))

        val wrappedFilters = PairedUiFilters.parse(
            JSONObject(
                """
                {
                  "ui": {
                    "showActiveOnly": true,
                    "hideSleepingWorkspaces": false,
                    "hideWorkspacesFromOtherDevices": true
                  }
                }
                """,
            ),
        )
        assertEquals(
            PairedUiFilters(
                showActiveOnly = true,
                hideSleepingWorkspaces = false,
                hideWorkspacesFromOtherDevices = true,
                otherDevicesSupported = true,
            ),
            wrappedFilters,
        )

        val directWithoutOtherDevices = PairedUiFilters.parse(
            JSONObject("""{"showActiveOnly":"yes","hideSleepingWorkspaces":true}"""),
        )
        assertEquals(
            PairedUiFilters(
                showActiveOnly = false,
                hideSleepingWorkspaces = true,
                hideWorkspacesFromOtherDevices = false,
                otherDevicesSupported = false,
            ),
            directWithoutOtherDevices,
        )

        val falseOtherDevices = PairedUiFilters.parse(
            JSONObject("""{"ui":{"hideWorkspacesFromOtherDevices":false}}"""),
        )
        assertTrue(falseOtherDevices.otherDevicesSupported)
        assertFalse(falseOtherDevices.hideWorkspacesFromOtherDevices)

        val invalidSort = UiFilterPatch(sortBy = "bogus").toJson()
        assertEquals(0, invalidSort.length())

        val clear = buildClearOrcaHookTrustParams(" repo-1 ")
        assertNotNull(clear)
        assertEquals(2, clear!!.length())
        assertEquals("clear", clear.getString("action"))
        assertEquals("repo-1", clear.getString("repoId"))

        assertNull(buildClearOrcaHookTrustParams(" "))
        assertNull(buildClearOrcaHookTrustParams("__proto__"))
        assertNull(buildClearOrcaHookTrustParams("constructor"))
        assertNull(buildClearOrcaHookTrustParams("prototype"))
    }

    // -----------------------------------------------------------------------
    // 7. agentSession.{create,ensure,close}
    // -----------------------------------------------------------------------

    @Test
    fun agentSessionMutationAckParsesSuccessAndRefusal() {
        val okAck = AgentSessionMutationAck.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "replayed": true,
                  "fence": 4,
                  "value": { "sessionId": "sess-1", "tabId": "tab-9" }
                }
                """,
            ),
        )
        assertEquals(
            AgentSessionMutationAck(
                ok = true,
                replayed = true,
                fence = 4,
                sessionId = "sess-1",
                tabId = "tab-9",
            ),
            okAck,
        )

        val refusedAck = AgentSessionMutationAck.parse(
            JSONObject(
                """
                {
                  "ok": false,
                  "refusal": { "code": "agent_session_closed", "message": "Closed first" }
                }
                """,
            ),
        )
        assertEquals(
            AgentSessionMutationAck(
                ok = false,
                refusalCode = "agent_session_closed",
                refusalMessage = "Closed first",
            ),
            refusedAck,
        )
    }

    // -----------------------------------------------------------------------
    // 8. session.*
    // -----------------------------------------------------------------------

    @Test
    fun sessionTabsStreamAndAllStreamEventsParse() {
        val snapJson = JSONObject(
            """
            {
              "worktree": "id:wt-1",
              "publicationEpoch": "ep-1",
              "snapshotVersion": 3,
              "tabs": [{ "id": "t-1", "type": "terminal", "title": "bash" }]
            }
            """,
        )
        val expectedSnap = SessionTabSnapshot.parse(snapJson)

        val streamSnap = SessionTabsStreamEvent.parse(
            JSONObject(snapJson.toString()).put("type", "snapshot"),
        ) as SessionTabsStreamEvent.Snapshot
        assertEquals(expectedSnap, streamSnap.snapshot)

        val streamUpdated = SessionTabsStreamEvent.parse(
            JSONObject().put("type", "updated").put("snapshot", snapJson),
        ) as SessionTabsStreamEvent.Updated
        assertEquals(expectedSnap, streamUpdated.snapshot)
        assertEquals(SessionTabsStreamEvent.End, SessionTabsStreamEvent.parse(JSONObject("""{"type":"end"}""")))
        assertNull(SessionTabsStreamEvent.parse(JSONObject("""{"type":"other"}""")))

        val allSnapshots = SessionTabsAllStreamEvent.parse(
            JSONObject()
                .put("type", "snapshots")
                .put("authoritative", true)
                .put("snapshots", JSONArray().put(snapJson)),
        ) as SessionTabsAllStreamEvent.Snapshots
        assertTrue(allSnapshots.authoritative)
        assertEquals(listOf(expectedSnap), allSnapshots.snapshots)

        val allUpdated = SessionTabsAllStreamEvent.parse(
            JSONObject(snapJson.toString()).put("type", "updated"),
        ) as SessionTabsAllStreamEvent.Updated
        assertEquals(expectedSnap, allUpdated.snapshot)

        val allRemovedFlag = SessionTabsAllStreamEvent.parse(
            JSONObject("""{"type":"updated","worktree":"id:wt-2","removed":true}"""),
        ) as SessionTabsAllStreamEvent.Removed
        assertEquals("id:wt-2", allRemovedFlag.worktree)

        val allRemovedEvent = SessionTabsAllStreamEvent.parse(
            JSONObject("""{"type":"removed","worktree":"id:wt-3"}"""),
        ) as SessionTabsAllStreamEvent.Removed
        assertEquals("id:wt-3", allRemovedEvent.worktree)
        assertEquals(SessionTabsAllStreamEvent.End, SessionTabsAllStreamEvent.parse(JSONObject("""{"type":"end"}""")))
    }

    @Test
    fun sessionCloseShellsCreatedScrollbackAndBuilders() {
        val close = SessionTabCloseResult.parse(
            JSONObject(
                """
                {
                  "closed": true,
                  "retirementConfirmed": false,
                  "refused": true,
                  "refusalReason": "stale-terminal",
                  "snapshotRepublished": true
                }
                """,
            ),
        )
        assertEquals(
            SessionTabCloseResult(
                closed = true,
                retirementConfirmed = false,
                refused = true,
                refusalReason = "stale-terminal",
                snapshotRepublished = true,
            ),
            close,
        )

        assertEquals(
            SessionTerminalShellChoices(shells = listOf("pwsh.exe", "cmd.exe")),
            SessionTerminalShellChoices.parse(JSONObject("""{"shells":["pwsh.exe"," ","cmd.exe"]}""")),
        )

        val created = SessionTerminalCreatedTab.parse(
            JSONObject(
                """
                {
                  "tab": { "id": "t-2", "type": "terminal", "title": "zsh" },
                  "publicationEpoch": "ep-9",
                  "snapshotVersion": 12,
                  "warning": "desktop-tab-not-shown",
                  "startupCwdFallback": "workspace-root"
                }
                """,
            ),
        )
        assertEquals("t-2", created.tab?.id)
        assertEquals("ep-9", created.publicationEpoch)
        assertEquals(12, created.snapshotVersion)
        assertEquals("desktop-tab-not-shown", created.warning)
        assertEquals("workspace-root", created.startupCwdFallback)

        assertEquals(
            SessionTerminalScrollbackResult(buffer = "line1\nline2"),
            SessionTerminalScrollbackResult.parse(JSONObject("""{"buffer":"line1\nline2"}""")),
        )
        assertNull(SessionTerminalScrollbackResult.parse(JSONObject("{}")))

        val createParams = buildCreateTerminalTabParams(" id:wt-1 ", shell = " pwsh.exe ", activate = false)
        assertEquals("id:wt-1", createParams!!.getString("worktree"))
        assertEquals("pwsh.exe", createParams.getString("shell"))
        assertFalse(createParams.getBoolean("activate"))
        assertNull(buildCreateTerminalTabParams(" "))

        val closeParams = buildCloseSessionTabParams("id:wt-1", "tab-1", force = false, terminal = "term-1")
        assertEquals("user", closeParams!!.getString("reason"))
        assertFalse(closeParams.has("force"))
        assertEquals("term-1", closeParams.getString("terminal"))

        val forcedClose = buildCloseSessionTabParams("id:wt-1", "tab-1", force = true)
        assertTrue(forcedClose!!.getBoolean("force"))
        assertFalse(forcedClose.has("terminal"))
        assertNull(buildCloseSessionTabParams("id:wt-1", "tab-1", terminal = "x".repeat(257)))

        val lifecycle = buildCloseLifecycleTabParams("id:wt-1", "tab-1", "pty-exit", "ep-1", "term-1")
        assertNotNull(lifecycle)
        assertEquals("pty-exit", lifecycle!!.getString("reason"))
        assertNull(buildCloseLifecycleTabParams("id:wt-1", "tab-1", "user", "ep-1", "term-1"))
        assertNull(buildCloseLifecycleTabParams("id:wt-1", "tab-1", "cleanup", "e".repeat(129), "term-1"))
        assertNull(buildCloseLifecycleTabParams("id:wt-1", "tab-1", "cleanup", "ep-1", "t".repeat(257)))

        val validRef = "v1-0123456789abcdef0123456789abcdef"
        val scrollbackParams = buildReadTerminalScrollbackParams(" id:wt-1 ", validRef)
        assertEquals("id:wt-1", scrollbackParams!!.getString("worktree"))
        assertEquals(validRef, scrollbackParams.getString("ref"))
        assertNull(buildReadTerminalScrollbackParams("id:wt-1", "bad-ref"))
        assertNull(buildReadTerminalScrollbackParams(" ", validRef))
    }

    // -----------------------------------------------------------------------
    // 9. accounts.subscribe & orcaAccount.subscribe
    // -----------------------------------------------------------------------

    @Test
    fun accountsAndOrcaAccountStreamEventsParse() {
        val accReady = AccountsStreamEvent.parse(
            JSONObject("""{"type":"ready","subscriptionId":"accounts-1","snapshot":{}}"""),
        ) as AccountsStreamEvent.Ready
        assertEquals("accounts-1", accReady.subscriptionId)
        assertNotNull(accReady.overview)
        assertNull(AccountsStreamEvent.parse(JSONObject("""{"type":"ready"}""")))

        val accSnap = AccountsStreamEvent.parse(
            JSONObject("""{"type":"snapshot","snapshot":{}}"""),
        ) as AccountsStreamEvent.Snapshot
        assertNotNull(accSnap.overview)

        val accDelta = AccountsStreamEvent.parse(
            JSONObject("""{"type":"usageDelta","rosterRevision":5}"""),
        ) as AccountsStreamEvent.UsageDelta
        assertEquals(5, accDelta.rosterRevision)
        assertEquals(AccountsStreamEvent.Switching, AccountsStreamEvent.parse(JSONObject("""{"type":"switching"}""")))
        assertEquals(AccountsStreamEvent.End, AccountsStreamEvent.parse(JSONObject("""{"type":"end"}""")))

        val orcaReady = OrcaAccountStreamEvent.parse(
            JSONObject("""{"type":"ready","subscriptionId":"oa-1","status":{"state":"signed-in","email":"a@b.com"}}"""),
        ) as OrcaAccountStreamEvent.Ready
        assertEquals("oa-1", orcaReady.subscriptionId)
        assertEquals("signed-in", orcaReady.status?.state)
        assertEquals("a@b.com", orcaReady.status?.email)
        assertNull(OrcaAccountStreamEvent.parse(JSONObject("""{"type":"ready","status":{"state":"signed-in"}}""")))

        val orcaStatus = OrcaAccountStreamEvent.parse(
            JSONObject("""{"type":"status","status":{"state":"reconnect-required"}}"""),
        ) as OrcaAccountStreamEvent.Status
        assertTrue(orcaStatus.status?.needsReconnect == true)
        assertEquals(OrcaAccountStreamEvent.End, OrcaAccountStreamEvent.parse(JSONObject("""{"type":"end"}""")))
    }

    // -----------------------------------------------------------------------
    // 10. google.*
    // -----------------------------------------------------------------------

    @Test
    fun googleStatusViewBotAccessAndBuilders() {
        val status = GoogleStatusView.parse(
            JSONObject(
                """
                {
                  "client": { "clientId": "123.apps.googleusercontent.com" },
                  "clientKey": "works",
                  "defaultAccount": "me@example.com",
                  "accounts": [
                    {
                      "email": "me@example.com",
                      "status": "reconnect",
                      "reason": "revoked",
                      "googleError": "invalid_grant",
                      "services": [
                        { "service": "gmail", "state": "needs-permission", "detail": "Re-auth" }
                      ]
                    }
                  ],
                  "bots": [
                    { "id": "b-all", "name": "AllBot" },
                    { "id": "b-some", "name": "SomeBot", "accounts": ["me@example.com"] }
                  ]
                }
                """,
            ),
        )
        assertTrue(status.hasClient)
        assertEquals("123.apps.googleusercontent.com", status.clientId)
        assertEquals("works", status.clientKey)
        assertEquals("me@example.com", status.defaultAccount)
        assertEquals(1, status.accounts.size)
        assertEquals("invalid_grant", status.accounts[0].googleError)
        assertEquals(
            GoogleServiceStatus(service = "gmail", state = "needs-permission", detail = "Re-auth"),
            status.accounts[0].services[0],
        )
        assertNull(status.bots[0].accounts)
        assertEquals(listOf("me@example.com"), status.bots[1].accounts)

        val botResult = GoogleBotAccessResult.parse(
            JSONObject(
                """
                {
                  "bot": { "id": "b-1", "name": "Scout", "google": true, "accounts": ["me@example.com"] },
                  "warning": "Shared bot"
                }
                """,
            ),
        )
        assertEquals(
            GoogleBotAccessResult(
                botId = "b-1",
                botName = "Scout",
                on = true,
                accounts = listOf("me@example.com"),
                warning = "Shared bot",
            ),
            botResult,
        )
        assertNull(GoogleBotAccessResult.parse(JSONObject("{}")))

        val defaultParams = buildGoogleDefaultSetParams("  Alice@Example.COM ")
        assertEquals("alice@example.com", defaultParams!!.getString("account"))
        assertNull(buildGoogleDefaultSetParams("not-an-email"))
        assertNull(buildGoogleDefaultSetParams("a".repeat(315) + "@x.com"))

        val offParams = buildGoogleBotSetParams("b-1", on = false, accounts = listOf("a@b.com"), allAccounts = true)
        assertEquals(2, offParams!!.length())
        assertFalse(offParams.getBoolean("on"))

        val someParams = buildGoogleBotSetParams(
            botId = " b-1 ",
            on = true,
            accounts = listOf("Alice@Example.com", "alice@example.com", "bob@example.com"),
            basedOnOn = true,
            basedOnAccounts = listOf("old@example.com"),
        )
        assertEquals(2, someParams!!.getJSONArray("accounts").length())
        assertEquals("alice@example.com", someParams.getJSONArray("accounts").getString(0))
        assertFalse(someParams.has("allAccounts"))
        assertTrue(someParams.getJSONObject("basedOn").getBoolean("on"))
        assertEquals("old@example.com", someParams.getJSONObject("basedOn").getJSONArray("accounts").getString(0))

        val allParams = buildGoogleBotSetParams("b-1", on = true, allAccounts = true)
        assertTrue(allParams!!.getBoolean("allAccounts"))
        assertFalse(allParams.has("accounts"))

        assertNull(buildGoogleBotSetParams("b-1", on = true, accounts = emptyList()))
        assertNull(buildGoogleBotSetParams("b-1", on = true, accounts = listOf("bad")))
        assertNull(buildGoogleBotSetParams(" ", on = true))
    }

    // -----------------------------------------------------------------------
    // 11. repo.hooks
    // -----------------------------------------------------------------------

    @Test
    fun repoHooksInfoParsesScriptsAndTrustHashes() {
        val hooks = RepoHooksInfo.parse(
            JSONObject(
                """
                {
                  "hasHooksFile": true,
                  "hooks": { "scripts": { "setup": "npm ci", "archive": "rm -rf dist" } },
                  "setupRunPolicy": "always",
                  "source": "orca.yaml",
                  "setupTrust": { "contentHash": "hash-setup", "scriptContent": "npm ci" },
                  "archiveTrust": { "contentHash": "hash-archive", "scriptContent": "rm -rf dist" }
                }
                """,
            ),
        )
        assertEquals(
            RepoHooksInfo(
                hasHooksFile = true,
                setupScript = "npm ci",
                archiveScript = "rm -rf dist",
                setupRunPolicy = "always",
                source = "orca.yaml",
                setupTrustHash = "hash-setup",
                archiveTrustHash = "hash-archive",
            ),
            hooks,
        )

        val empty = RepoHooksInfo.parse(JSONObject("{}"))
        assertEquals(RepoHooksInfo(hasHooksFile = false, setupRunPolicy = "ask"), empty)
    }

    // -----------------------------------------------------------------------
    // 12. pairing.getDirectEndpoints
    // -----------------------------------------------------------------------

    @Test
    fun directEndpointsResultValidatesVersionAndCap() {
        val parsed = DirectEndpointsResult.parse(
            JSONObject("""{"v":1,"endpoints":["ws://10.0.0.2:7777","  ","wss://host.ts.net"]}"""),
        )
        assertEquals(
            DirectEndpointsResult(
                version = 1,
                endpoints = listOf("ws://10.0.0.2:7777", "wss://host.ts.net"),
            ),
            parsed,
        )
        assertEquals(
            DirectEndpointsResult(version = 1, endpoints = emptyList()),
            DirectEndpointsResult.parse(JSONObject("""{"v":1,"endpoints":[]}""")),
        )
        assertNull(DirectEndpointsResult.parse(JSONObject("""{"v":2,"endpoints":["ws://a"]}""")))
        assertNull(DirectEndpointsResult.parse(JSONObject("""{"version":1,"endpoints":[]}""")))
        assertNull(DirectEndpointsResult.parse(JSONObject("""{"v":1}""")))

        val many = JSONArray()
        for (i in 0 until 70) many.put("ws://10.0.0.$i:7777")
        val capped = DirectEndpointsResult.parse(JSONObject().put("v", 1).put("endpoints", many))
        assertEquals(64, capped?.endpoints?.size)
    }
}
