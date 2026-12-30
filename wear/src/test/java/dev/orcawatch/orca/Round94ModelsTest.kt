package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round94ModelsTest {
    private val testHost = Host("host-1", "Mac")

    @Test
    fun capabilityConstantsMatchOrcaContracts() {
        assertEquals("mobile.relay-host-rows-too-large.v1", MOBILE_RELAY_TOO_LARGE_CAP)
        assertEquals("agent-session.model-catalog.saved-only.v1", MODEL_CATALOG_SAVED_ONLY_CAP)
        assertEquals("agent-session.model-catalog.relist.v1", MODEL_CATALOG_RELIST_CAP)
    }

    @Test
    fun parseGitIgnoredPathsFiltersNonStringsBlanksAndDeduplicates() {
        val parsed = parseGitIgnoredPaths(
            JSONObject(
                """
                {
                  "items": [
                    "build/",
                    " local.properties ",
                    "build/",
                    "",
                    "   ",
                    null,
                    42,
                    true,
                    { "path": "ignored.txt" },
                    ["nested"]
                  ]
                }
                """,
            ),
        )

        assertEquals(linkedSetOf("build/", "local.properties"), parsed)
        assertEquals(emptySet<String>(), parseGitIgnoredPaths(JSONObject()))
        assertEquals(emptySet<String>(), parseGitIgnoredPaths(JSONObject("""{"items":null}""")))
        assertEquals(emptySet<String>(), parseGitIgnoredPaths(JSONObject("""{"items":"build/"}""")))
    }

    @Test
    fun modelCatalogResultHandlesLiveUnknownUnavailableObjectAndStrictBooleans() {
        assertNull(ModelCatalogResult.parse(JSONObject()))
        assertNull(ModelCatalogResult.parse(JSONObject("""{"origin":"  "}""")))

        val live = ModelCatalogResult.parse(
            JSONObject(
                """
                {
                  "origin": "live-session",
                  "listingInProgress": true,
                  "waitExpired": true,
                  "unavailable": { "reason": "notSignedIn", "account": "managed" },
                  "models": [
                    { "id": "claude-sonnet-4", "label": "Sonnet 4" },
                    { "id": "claude-opus-4", "label": "Opus 4" },
                    { "id": "missing-label" },
                    { "label": "Missing id" },
                    { "id": " ", "label": "Blank id" },
                    "not-an-object"
                  ]
                }
                """,
            ),
        )!!

        assertEquals("live-session", live.origin)
        assertEquals(
            listOf(
                ModelCatalogEntry("claude-sonnet-4", "Sonnet 4"),
                ModelCatalogEntry("claude-opus-4", "Opus 4"),
            ),
            live.models,
        )
        assertTrue(live.listingInProgress)
        assertTrue(live.waitExpired)
        assertTrue(live.unavailable)

        val unknown = ModelCatalogResult.parse(
            JSONObject(
                """
                {
                  "origin": "unknown",
                  "listingInProgress": "true",
                  "waitExpired": 1,
                  "unavailable": { "reason": "futureUnknownReason" }
                }
                """,
            ),
        )!!

        assertEquals("unknown", unknown.origin)
        assertTrue(unknown.models.isEmpty())
        assertFalse(unknown.listingInProgress)
        assertFalse(unknown.waitExpired)
        assertFalse(unknown.unavailable)

        val booleanUnavailable = ModelCatalogResult.parse(
            JSONObject("""{"origin":"probe","unavailable":true}"""),
        )!!
        assertTrue(booleanUnavailable.unavailable)

        val stringUnavailable = ModelCatalogResult.parse(
            JSONObject("""{"origin":"probe","unavailable":"true"}"""),
        )!!
        assertFalse(stringUnavailable.unavailable)

        val cliMissing = ModelCatalogResult.parse(
            JSONObject("""{"origin":"probe","unavailable":{"reason":"cliMissing"}}"""),
        )!!
        assertTrue(cliMissing.unavailable)

        val notRunnable = ModelCatalogResult.parse(
            JSONObject("""{"origin":"probe","unavailable":{"reason":"agentCommandNotRunnable"}}"""),
        )!!
        assertTrue(notRunnable.unavailable)
    }

    @Test
    fun agentCreateSupportRequiresStrictBooleanSupportedField() {
        val supported = AgentCreateSupport.parse(JSONObject("""{"supported":true}"""))!!
        assertTrue(supported.supported)
        assertNull(supported.reason)

        val unsupported = AgentCreateSupport.parse(
            JSONObject("""{"supported":false,"reason":"windows"}"""),
        )!!
        assertFalse(unsupported.supported)
        assertEquals("windows", unsupported.reason)

        val blankReason = AgentCreateSupport.parse(
            JSONObject("""{"supported":false,"reason":"   "}"""),
        )!!
        assertNull(blankReason.reason)

        assertNull(AgentCreateSupport.parse(JSONObject()))
        assertNull(AgentCreateSupport.parse(JSONObject("""{"supported":null}""")))
        assertNull(AgentCreateSupport.parse(JSONObject("""{"supported":"true"}""")))
        assertNull(AgentCreateSupport.parse(JSONObject("""{"supported":1}""")))
    }

    @Test
    fun agentHandoffStatusParsesObjectAndStringErrorsAndSummaryLabels() {
        assertNull(AgentHandoffStatus.parse(JSONObject()))
        assertNull(AgentHandoffStatus.parse(JSONObject("""{"owner":"native"}""")))
        assertNull(AgentHandoffStatus.parse(JSONObject("""{"phase":"idle"}""")))

        val failedObject = AgentHandoffStatus.parse(
            JSONObject(
                """
                {
                  "owner": "none",
                  "direction": null,
                  "phase": "failed",
                  "stage": "recovering",
                  "operationId": "op-1",
                  "error": { "message": "Host restarted", "recoverableOwner": "none" }
                }
                """,
            ),
        )!!
        assertEquals("none", failedObject.owner)
        assertNull(failedObject.direction)
        assertEquals("failed", failedObject.phase)
        assertEquals("recovering", failedObject.stage)
        assertEquals("Host restarted", failedObject.error)
        assertEquals("Host restarted", failedObject.summaryLabel)

        val failedString = AgentHandoffStatus.parse(
            JSONObject("""{"owner":"none","phase":"failed","error":"Timed out"}"""),
        )!!
        assertEquals("Timed out", failedString.error)
        assertEquals("Timed out", failedString.summaryLabel)

        val failedNoError = AgentHandoffStatus.parse(
            JSONObject("""{"owner":"none","phase":"failed","error":{"message":" "}}"""),
        )!!
        assertNull(failedNoError.error)
        assertEquals("Handoff failed", failedNoError.summaryLabel)

        val proving = AgentHandoffStatus.parse(
            JSONObject("""{"owner":"native","direction":"to-native","phase":"switching","stage":"new-owner-proving"}"""),
        )!!
        assertEquals("to-native", proving.direction)
        assertEquals("Verifying handoff", proving.summaryLabel)

        val recovering = AgentHandoffStatus.parse(
            JSONObject("""{"owner":"native","phase":"switching","stage":"recovering"}"""),
        )!!
        assertEquals("Recovering handoff", recovering.summaryLabel)

        val switchingNoStage = AgentHandoffStatus.parse(
            JSONObject("""{"owner":"native","phase":"switching"}"""),
        )!!
        assertEquals("Switching", switchingNoStage.summaryLabel)

        val switchingCustom = AgentHandoffStatus.parse(
            JSONObject("""{"owner":"native","phase":"switching","stage":"syncing"}"""),
        )!!
        assertEquals("Switching · syncing", switchingCustom.summaryLabel)

        assertEquals("Active", AgentHandoffStatus(owner = "native", phase = "idle").summaryLabel)
        assertEquals("Idle", AgentHandoffStatus(owner = "none", phase = "idle").summaryLabel)
        assertEquals("other · step", AgentHandoffStatus(owner = "native", phase = "other", stage = "step").summaryLabel)
    }

    @Test
    fun relayedWorktreesResultHandlesTooLargeNullListAndWaitingCounts() {
        val tooLarge = RelayedWorktreesResult.parse(
            JSONObject("""{"worktrees":null,"tooLarge":true}"""),
        )
        assertNull(tooLarge.worktrees)
        assertTrue(tooLarge.tooLarge)

        val strictFlag = RelayedWorktreesResult.parse(
            JSONObject("""{"tooLarge":"true"}"""),
        )
        assertNull(strictFlag.worktrees)
        assertFalse(strictFlag.tooLarge)

        val populated = RelayedWorktreesResult.parse(
            JSONObject(
                """
                {
                  "tooLarge": false,
                  "worktrees": [
                    {
                      "worktreeId": "wt-1",
                      "repo": "demo-app",
                      "branch": "main",
                      "displayName": "Demo App Main",
                      "agents": [
                        { "state": "working" },
                        { "state": "waiting" },
                        { "state": "blocked" },
                        { "state": "done" },
                        "invalid-agent-row"
                      ]
                    },
                    {
                      "worktreeId": "wt-2",
                      "repo": "orca",
                      "branch": "feat/relay",
                      "displayName": "  "
                    },
                    {
                      "worktreeId": "wt-3",
                      "repo": "tools"
                    },
                    { "worktreeId": "missing-repo" },
                    { "repo": "missing-id" },
                    null
                  ]
                }
                """,
            ),
        )

        assertFalse(populated.tooLarge)
        val rows = populated.worktrees!!
        assertEquals(3, rows.size)

        assertEquals("wt-1", rows[0].worktreeId)
        assertEquals("demo-app", rows[0].repo)
        assertEquals("main", rows[0].branch)
        assertEquals("Demo App Main", rows[0].displayName)
        assertEquals(4, rows[0].agentCount)
        assertEquals(2, rows[0].waitingCount)

        assertEquals("feat/relay", rows[1].branch)
        assertEquals("feat/relay", rows[1].displayName)
        assertEquals(0, rows[1].agentCount)
        assertEquals(0, rows[1].waitingCount)

        assertNull(rows[2].branch)
        assertEquals("tools", rows[2].displayName)

        val empty = RelayedWorktreesResult.parse(JSONObject("""{"worktrees":[]}"""))
        assertEquals(emptyList<RelayedWorktreeSummary>(), empty.worktrees)
        assertFalse(empty.tooLarge)
    }

    @Test
    fun sessionTabSummaryParseListReadsTabsAndFiltersMalformedEntries() {
        val tabs = SessionTabSummary.parseList(
            JSONObject(
                """
                {
                  "tabs": [
                    { "id": "t-1", "type": "markdown", "title": "README.md", "filePath": "/repo/README.md" },
                    { "id": "t-2", "type": "terminal", "title": "   " },
                    { "id": "t-3", "type": "browser", "title": "Docs", "filePath": " " },
                    { "id": "no-type", "title": "Bad" },
                    { "type": "terminal", "title": "No id" },
                    123
                  ]
                }
                """,
            ),
        )

        assertEquals(
            listOf(
                SessionTabSummary("t-1", "markdown", "README.md", "/repo/README.md"),
                SessionTabSummary("t-2", "terminal", "t-2", null),
                SessionTabSummary("t-3", "browser", "Docs", null),
            ),
            tabs,
        )
        assertEquals(emptyList<SessionTabSummary>(), SessionTabSummary.parseList(JSONObject()))
    }

    @Test
    fun sessionTabSummaryAndSnapshotParseExtendedFieldsAndGroups() {
        val snapshot = SessionTabSnapshot.parse(
            JSONObject(
                """
                {
                  "worktree": "wt-1",
                  "publicationEpoch": "pub-7",
                  "snapshotVersion": 12,
                  "activeGroupId": "grp-1",
                  "activeTabId": "t-1",
                  "activeTabType": "terminal",
                  "tabs": [
                    {
                      "id": "t-1",
                      "type": "terminal",
                      "title": "Shell",
                      "parentTabId": "pt-1",
                      "terminal": "term-1",
                      "isPinned": true,
                      "ptyExited": true,
                      "scrollbackRef": "sb-1"
                    },
                    {
                      "id": "t-2",
                      "type": "terminal",
                      "title": "Fallbacks",
                      "terminalId": "term-2",
                      "pinned": true,
                      "exited": true
                    },
                    {
                      "id": "t-3",
                      "type": "terminal",
                      "title": "Handle",
                      "handle": "term-3",
                      "pinned": "true",
                      "exited": 1,
                      "scrollbackRef": "  "
                    }
                  ],
                  "tabGroups": [
                    {
                      "id": "grp-1",
                      "tabOrder": ["t-1", " ", 42, "t-2"],
                      "activeTabId": "t-1"
                    },
                    {
                      "id": "grp-2",
                      "tabOrder": [],
                      "activeTabId": null
                    },
                    { "tabOrder": ["t-3"] },
                    "invalid"
                  ]
                }
                """,
            ),
        )

        assertEquals("wt-1", snapshot.worktree)
        assertEquals("pub-7", snapshot.publicationEpoch)
        assertEquals(12, snapshot.snapshotVersion)
        assertEquals("grp-1", snapshot.activeGroupId)
        assertEquals("t-1", snapshot.activeTabId)
        assertEquals("terminal", snapshot.activeTabType)
        assertEquals(
            listOf(
                SessionTabSummary(
                    id = "t-1",
                    type = "terminal",
                    title = "Shell",
                    filePath = null,
                    parentTabId = "pt-1",
                    terminal = "term-1",
                    pinned = true,
                    exited = true,
                    scrollbackRef = "sb-1",
                ),
                SessionTabSummary(
                    id = "t-2",
                    type = "terminal",
                    title = "Fallbacks",
                    filePath = null,
                    parentTabId = null,
                    terminal = "term-2",
                    pinned = true,
                    exited = true,
                    scrollbackRef = null,
                ),
                SessionTabSummary(
                    id = "t-3",
                    type = "terminal",
                    title = "Handle",
                    filePath = null,
                    parentTabId = null,
                    terminal = "term-3",
                    pinned = false,
                    exited = false,
                    scrollbackRef = null,
                ),
            ),
            snapshot.tabs,
        )
        assertEquals(
            listOf(
                SessionTabGroup("grp-1", listOf("t-1", "t-2"), "t-1"),
                SessionTabGroup("grp-2", emptyList(), null),
            ),
            snapshot.tabGroups,
        )

        val empty = SessionTabSnapshot.parse(JSONObject("""{"snapshotVersion":-1}"""))
        assertNull(empty.worktree)
        assertNull(empty.publicationEpoch)
        assertNull(empty.snapshotVersion)
        assertNull(empty.activeGroupId)
        assertNull(empty.activeTabId)
        assertNull(empty.activeTabType)
        assertTrue(empty.tabs.isEmpty())
        assertTrue(empty.tabGroups.isEmpty())
    }

    @Test
    fun markdownTabDocumentHandlesEmptyContentStrictFlagsAndNumericVersions() {
        assertNull(MarkdownTabDocument.parse(JSONObject()))
        assertNull(MarkdownTabDocument.parse(JSONObject("""{"tabId":"t-1"}""")))
        assertNull(MarkdownTabDocument.parse(JSONObject("""{"tabId":"t-1","content":null}""")))
        assertNull(MarkdownTabDocument.parse(JSONObject("""{"tabId":"t-1","content":123}""")))

        val full = MarkdownTabDocument.parse(
            JSONObject(
                """
                {
                  "tabId": "tab-1",
                  "filePath": "/repo/README.md",
                  "relativePath": "README.md",
                  "content": "# Hello\n",
                  "isDirty": true,
                  "version": 7,
                  "editable": true,
                  "readOnlyReason": "file_too_large",
                  "truncated": true,
                  "byteLength": 2097200
                }
                """,
            ),
        )!!

        assertEquals("tab-1", full.tabId)
        assertEquals("/repo/README.md", full.filePath)
        assertEquals("README.md", full.relativePath)
        assertEquals("# Hello\n", full.content)
        assertTrue(full.isDirty)
        assertEquals("7", full.version)
        assertTrue(full.editable)
        assertEquals("file_too_large", full.readOnlyReason)
        assertTrue(full.truncated)
        assertEquals(2097200, full.byteLength)

        val emptyContentAndHashVersion = MarkdownTabDocument.parse(
            JSONObject(
                """
                {
                  "tabId": "tab-2",
                  "content": "",
                  "isDirty": "true",
                  "version": "content:0:cbf29ce484222325",
                  "source": "file",
                  "editable": 1,
                  "truncated": "yes",
                  "byteLength": -5
                }
                """,
            ),
        )!!

        assertEquals("", emptyContentAndHashVersion.content)
        assertNull(emptyContentAndHashVersion.filePath)
        assertNull(emptyContentAndHashVersion.relativePath)
        assertFalse(emptyContentAndHashVersion.isDirty)
        assertEquals("content:0:cbf29ce484222325", emptyContentAndHashVersion.version)
        assertFalse(emptyContentAndHashVersion.editable)
        assertNull(emptyContentAndHashVersion.readOnlyReason)
        assertFalse(emptyContentAndHashVersion.truncated)
        assertNull(emptyContentAndHashVersion.byteLength)

        val fractional = MarkdownTabDocument.parse(
            JSONObject("""{"tabId":"tab-3","content":"x","version":1.5,"byteLength":4.2}"""),
        )!!
        assertEquals("1.5", fractional.version)
        assertNull(fractional.byteLength)

        val blankVersion = MarkdownTabDocument.parse(
            JSONObject("""{"tabId":"tab-4","content":"x","version":"   "}"""),
        )!!
        assertNull(blankVersion.version)

        val nullVersion = MarkdownTabDocument.parse(
            JSONObject("""{"tabId":"tab-5","content":"x","version":null}"""),
        )!!
        assertNull(nullVersion.version)

        val booleanVersion = MarkdownTabDocument.parse(
            JSONObject("""{"tabId":"tab-6","content":"x","version":true}"""),
        )!!
        assertNull(booleanVersion.version)
    }

    @Test
    fun sharedBotsPhoneListHandlesSharesWithAndWithoutRequests() {
        val withRequests = SharedBotsPhoneList.parse(
            JSONObject(
                """
                {
                  "shares": [
                    {
                      "shareId": "sh-1",
                      "botId": "bot-1",
                      "botName": "Ops Bot",
                      "ownerName": "Alice",
                      "environmentId": "env-1",
                      "accountId": "acct-1"
                    },
                    {
                      "shareId": "sh-2",
                      "botId": "bot-2",
                      "botName": "Build Bot",
                      "ownerName": "Bob",
                      "environmentId": "env-2"
                    },
                    { "shareId": "missing-env", "botId": "b", "botName": "n", "ownerName": "o" },
                    "bad"
                  ],
                  "requests": [
                    {
                      "shareId": "req-1",
                      "botId": "bot-3",
                      "botName": "Triage Bot",
                      "ownerName": "Carol",
                      "botPurpose": "Triages alerts"
                    },
                    {
                      "shareId": "req-2",
                      "botId": "bot-4",
                      "botName": "Helper",
                      "ownerName": "Dan",
                      "botPurpose": "   "
                    },
                    { "shareId": "missing-owner", "botId": "b", "botName": "n" }
                  ]
                }
                """,
            ),
        )

        assertEquals(
            listOf(
                SharedBotPhoneShare("sh-1", "bot-1", "Ops Bot", "Alice", "env-1", "acct-1"),
                SharedBotPhoneShare("sh-2", "bot-2", "Build Bot", "Bob", "env-2", null),
            ),
            withRequests.shares,
        )
        assertEquals(
            listOf(
                SharedBotPhoneRequest("req-1", "bot-3", "Triage Bot", "Carol", "Triages alerts"),
                SharedBotPhoneRequest("req-2", "bot-4", "Helper", "Dan", null),
            ),
            withRequests.requests,
        )

        val withoutRequests = SharedBotsPhoneList.parse(
            JSONObject(
                """
                {
                  "shares": [
                    {
                      "shareId": "sh-1",
                      "botId": "bot-1",
                      "botName": "Ops Bot",
                      "ownerName": "Alice",
                      "environmentId": "env-1"
                    }
                  ]
                }
                """,
            ),
        )
        assertEquals(1, withoutRequests.shares.size)
        assertTrue(withoutRequests.requests.isEmpty())

        val empty = SharedBotsPhoneList.parse(JSONObject())
        assertTrue(empty.shares.isEmpty())
        assertTrue(empty.requests.isEmpty())
    }

    @Test
    fun aiVaultHandoffPromptsAndParamsMatchExactContract() {
        val prompts = AiVaultHandoffPrompts.parse(
            JSONObject("""{"focused":"Focus prompt","full":"Full prompt"}"""),
        )
        assertEquals("Focus prompt", prompts.focused)
        assertEquals("Full prompt", prompts.full)

        val partial = AiVaultHandoffPrompts.parse(JSONObject("""{"focused":"  ","full":null}"""))
        assertNull(partial.focused)
        assertNull(partial.full)

        val missingPath = VaultSession(
            host = testHost,
            id = "sess-1",
            agent = "claude",
            title = "Debug build",
            folder = "demo-app",
            branch = "main",
            model = null,
            messageCount = 2,
            updatedAt = 0L,
            filePath = null,
        )
        assertNull(prepareVaultHandoffParams(missingPath))
        assertNull(prepareVaultHandoffParams(missingPath.copy(filePath = "   ")))
        assertNull(prepareVaultHandoffParams(missingPath.copy(filePath = "/tmp/s.jsonl", agent = " ")))

        val fullSession = missingPath.copy(filePath = " /tmp/session.jsonl ", cwd = "/Users/dev/demo-app")
        val preview = listOf(
            JSONObject("""{"role":"user","text":"Fix tests"}"""),
            JSONObject("""{"role":"assistant","text":"Checking now"}"""),
            JSONObject("""{"role":"bogus","text":"Mapped role"}"""),
            JSONObject("""{"role":"user","text":123}"""),
        )
        val params = prepareVaultHandoffParams(fullSession, preview)
        assertNotNull(params)
        assertEquals(
            setOf("agent", "filePath", "sessionId", "title", "cwd", "previewMessages"),
            params!!.keys().asSequence().toSet(),
        )
        assertEquals("claude", params.getString("agent"))
        assertEquals("/tmp/session.jsonl", params.getString("filePath"))
        assertEquals("sess-1", params.getString("sessionId"))
        assertEquals("Debug build", params.getString("title"))
        assertEquals("/Users/dev/demo-app", params.getString("cwd"))

        val messages = params.getJSONArray("previewMessages")
        assertEquals(3, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals("Fix tests", messages.getJSONObject(0).getString("text"))
        assertEquals("assistant", messages.getJSONObject(1).getString("role"))
        assertEquals("unknown", messages.getJSONObject(2).getString("role"))
        assertEquals("Mapped role", messages.getJSONObject(2).getString("text"))

        val nullCwdAndNoSessionId = prepareVaultHandoffParams(
            fullSession.copy(id = "   ", cwd = null),
        )!!
        assertFalse(nullCwdAndNoSessionId.has("sessionId"))
        assertTrue(nullCwdAndNoSessionId.has("cwd"))
        assertTrue(nullCwdAndNoSessionId.isNull("cwd"))
        assertEquals(JSONArray().toString(), nullCwdAndNoSessionId.getJSONArray("previewMessages").toString())

        val overflowPreview = (1..205).map { JSONObject().put("role", "user").put("text", "msg-$it") }
        val capped = prepareVaultHandoffParams(fullSession, overflowPreview)!!
        val cappedMessages = capped.getJSONArray("previewMessages")
        assertEquals(200, cappedMessages.length())
        assertEquals("msg-6", cappedMessages.getJSONObject(0).getString("text"))
        assertEquals("msg-205", cappedMessages.getJSONObject(199).getString("text"))
    }

    @Test
    fun prepareVaultHandoffParamsEnforcesLengthCaps() {
        val base = VaultSession(
            host = testHost,
            id = "sess-1",
            agent = "claude",
            title = "Length check",
            folder = "demo-app",
            branch = "main",
            model = null,
            messageCount = 1,
            updatedAt = 0L,
            filePath = "/tmp/session.jsonl",
            cwd = "/Users/dev/demo-app",
        )

        val maxPath = "/" + "a".repeat(4095)
        val overPath = "/" + "a".repeat(4096)
        val maxSessionId = "s".repeat(512)
        val overSessionId = "s".repeat(513)

        val atLimit = prepareVaultHandoffParams(
            base.copy(id = maxSessionId, filePath = maxPath, cwd = maxPath),
        )
        assertNotNull(atLimit)
        assertEquals(maxPath, atLimit!!.getString("filePath"))
        assertEquals(maxPath, atLimit.getString("cwd"))
        assertEquals(maxSessionId, atLimit.getString("sessionId"))

        assertNull(prepareVaultHandoffParams(base.copy(filePath = overPath)))

        val overCwd = prepareVaultHandoffParams(base.copy(cwd = overPath))!!
        assertTrue(overCwd.has("cwd"))
        assertTrue(overCwd.isNull("cwd"))

        val overId = prepareVaultHandoffParams(base.copy(id = overSessionId))!!
        assertFalse(overId.has("sessionId"))
        assertEquals("/tmp/session.jsonl", overId.getString("filePath"))
        assertEquals("/Users/dev/demo-app", overId.getString("cwd"))
    }

    @Test
    fun isRasterDataUrlAndRepoIconEntryRejectSvgAndNonRasterUrls() {
        assertTrue(isRasterDataUrl("data:image/png;base64,iVBORw0KGgo="))
        assertTrue(isRasterDataUrl("data:image/jpeg;base64,/9j/4AAQ"))
        assertTrue(isRasterDataUrl("data:image/webp;base64,UklGR"))
        assertTrue(isRasterDataUrl("data:image/gif;base64,R0lGODlh"))
        assertTrue(isRasterDataUrl("data:image/bmp;base64,Qk0="))
        assertTrue(isRasterDataUrl("DATA:IMAGE/PNG;BASE64,YWJj"))

        assertFalse(isRasterDataUrl("data:image/png;base64,"))
        assertFalse(isRasterDataUrl("data:image/gif;base64,"))
        assertFalse(isRasterDataUrl("data:image/bmp;base64,"))
        assertFalse(isRasterDataUrl("data:image/svg+xml;base64,PHN2Zz4="))
        assertFalse(isRasterDataUrl("data:image/svg+xml,<svg/>"))
        assertFalse(isRasterDataUrl("data:image/jpg;base64,/9j/4AAQ"))
        assertFalse(isRasterDataUrl("data:image/png,rawdata"))
        assertFalse(isRasterDataUrl("https://example.com/icon.png"))
        assertFalse(isRasterDataUrl("   "))

        assertTrue(isSvgDataUrl("data:image/svg+xml;base64,PHN2Zz4="))
        assertTrue(isSvgDataUrl("  DATA:IMAGE/SVG+XML,<svg/>"))
        assertFalse(isSvgDataUrl("data:image/png;base64,iVBORw0KGgo="))
        assertFalse(isSvgDataUrl("https://example.com/icon.svg"))
        assertFalse(isSvgDataUrl(null))

        val icons = RepoIconEntry.parseList(
            JSONObject(
                """
                {
                  "icons": [
                    { "id": "local|r1", "dataUrl": "data:image/png;base64,iVBORw0KGgo=" },
                    { "id": "local|r2", "dataUrl": "data:image/svg+xml;base64,PHN2Zz4=" },
                    { "id": "local|r3", "dataUrl": null },
                    { "id": "local|r4", "dataUrl": "data:image/webp;base64,UklGR" },
                    { "id": " ", "dataUrl": "data:image/png;base64,AAAA" },
                    "invalid"
                  ]
                }
                """,
            ),
        )

        assertEquals(
            listOf(
                RepoIconEntry("local|r1", "data:image/png;base64,iVBORw0KGgo="),
                RepoIconEntry("local|r2", null),
                RepoIconEntry("local|r3", null),
                RepoIconEntry("local|r4", "data:image/webp;base64,UklGR"),
            ),
            icons,
        )
        assertEquals(emptyList<RepoIconEntry>(), RepoIconEntry.parseList(JSONObject()))
    }
}
