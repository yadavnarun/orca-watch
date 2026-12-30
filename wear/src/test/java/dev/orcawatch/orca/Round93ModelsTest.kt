package dev.orcawatch.orca

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round93ModelsTest {
    @Test
    fun projectHostSetupSummaryParsesFieldsBadgesAndFiltersMalformedEntries() {
        val list = ProjectHostSetupSummary.parseList(
            JSONObject(
                """
                {
                  "setups": [
                    {
                      "id": "setup-1",
                      "projectId": "proj-1",
                      "memberId": "mem-1",
                      "hostId": "local",
                      "repoId": "repo-1",
                      "displayName": "Orca Watch",
                      "setupState": "ready",
                      "setupMethod": "legacy-repo"
                    },
                    {
                      "id": "setup-2",
                      "projectId": "proj-1",
                      "hostId": "runtime:mac",
                      "repoId": "repo-2",
                      "displayName": "API",
                      "setupState": "setting-up",
                      "setupMethod": "cloned"
                    },
                    {
                      "id": "setup-3",
                      "projectId": "proj-1",
                      "hostId": "runtime:linux",
                      "repoId": "repo-3",
                      "displayName": "Worker",
                      "setupState": "error",
                      "setupMethod": "imported-existing-folder"
                    },
                    {
                      "id": "setup-4",
                      "projectId": "proj-2",
                      "hostId": "runtime:win",
                      "repoId": "repo-4",
                      "displayName": "Desktop",
                      "setupState": "not-set-up",
                      "setupMethod": "provisioned"
                    },
                    {
                      "id": "setup-5",
                      "projectId": "proj-2",
                      "hostId": "runtime:bsd",
                      "repoId": "repo-5",
                      "displayName": "BSD Tool",
                      "setupState": "unsupported",
                      "setupMethod": "cloned"
                    },
                    {
                      "id": "setup-6",
                      "projectId": "proj-2",
                      "hostId": "local",
                      "repoId": "repo-6",
                      "displayName": "Future",
                      "setupState": "migrating"
                    },
                    { "id": "missing-state", "projectId": "proj-1", "hostId": "local", "repoId": "r", "displayName": "Bad" },
                    { "id": " ", "projectId": "proj-1", "hostId": "local", "repoId": "r", "displayName": "Blank", "setupState": "ready" },
                    "not-an-object"
                  ]
                }
                """,
            ),
        )

        assertEquals(6, list.size)
        assertEquals("mem-1", list[0].memberId)
        assertNull(list[0].badgeLabel)
        assertNull(list[1].memberId)
        assertEquals("Setting up", list[1].badgeLabel)
        assertEquals("Setup error", list[2].badgeLabel)
        assertEquals("Not set up", list[3].badgeLabel)
        assertEquals("Unsupported", list[4].badgeLabel)
        assertEquals("migrating", list[5].badgeLabel)
        assertEquals("legacy-repo", list[5].setupMethod)
        assertEquals(emptyList<ProjectHostSetupSummary>(), ProjectHostSetupSummary.parseList(JSONObject()))
        assertNull(
            ProjectHostSetupSummary.parse(
                JSONObject("""{"id":"s","projectId":"p","hostId":"h","repoId":"r","displayName":"d","setupState":"  "}"""),
            ),
        )
    }

    @Test
    fun folderWorkspaceSummaryParsesAllFieldsStrictBooleansAndMalformedRows() {
        val list = FolderWorkspaceSummary.parseList(
            JSONObject(
                """
                {
                  "folderWorkspaces": [
                    {
                      "id": "fw-1",
                      "projectGroupId": "pg-1",
                      "projectId": "proj-1",
                      "name": "Scratchpad",
                      "folderPath": "/Users/dev/scratch",
                      "connectionId": "ssh-home",
                      "isArchived": true,
                      "isUnread": true,
                      "isPinned": true,
                      "workspaceStatus": "working",
                      "createdWithAgent": "claude",
                      "lastActivityAt": 1767058555000
                    },
                    {
                      "id": "fw-2",
                      "projectGroupId": "   ",
                      "name": "Minimal",
                      "folderPath": "/tmp/min",
                      "connectionId": null,
                      "isArchived": "true",
                      "isUnread": 1,
                      "isPinned": false,
                      "lastActivityAt": "not-a-number"
                    },
                    {
                      "id": "fw-3",
                      "name": "Fractional Activity",
                      "folderPath": "/tmp/frac",
                      "lastActivityAt": 1767058555000.5
                    },
                    { "id": "bad", "name": "Missing Path" },
                    { "id": "bad2", "folderPath": "/tmp/no-name" },
                    null
                  ]
                }
                """,
            ),
        )

        assertEquals(3, list.size)

        val first = list[0]
        assertEquals("fw-1", first.id)
        assertEquals("pg-1", first.projectGroupId)
        assertEquals("proj-1", first.projectId)
        assertEquals("Scratchpad", first.name)
        assertEquals("/Users/dev/scratch", first.folderPath)
        assertEquals("ssh-home", first.connectionId)
        assertTrue(first.isArchived)
        assertTrue(first.isUnread)
        assertTrue(first.isPinned)
        assertEquals("working", first.workspaceStatus)
        assertEquals("claude", first.createdWithAgent)
        assertEquals(1767058555000L, first.lastActivityAt)

        val second = list[1]
        assertNull(second.projectGroupId)
        assertNull(second.projectId)
        assertNull(second.connectionId)
        assertFalse(second.isArchived)
        assertFalse(second.isUnread)
        assertFalse(second.isPinned)
        assertNull(second.lastActivityAt)

        assertNull(list[2].lastActivityAt)
        assertEquals(emptyList<FolderWorkspaceSummary>(), FolderWorkspaceSummary.parseList(JSONObject()))
    }

    @Test
    fun mobileProjectSectionsCatalogHandlesNullCatalogAndHiddenRepoFormats() {
        assertNull(MobileProjectSectionsCatalog.parse(JSONObject()))
        assertNull(MobileProjectSectionsCatalog.parse(JSONObject("""{"catalog":null}""")))
        assertNull(MobileProjectSectionsCatalog.parse(JSONObject("""{"catalog":[]}""")))

        val iso = "2026-12-30T01:00:00Z"
        val expectedIsoMillis = Instant.parse(iso).toEpochMilli()

        val catalog = MobileProjectSectionsCatalog.parse(
            JSONObject(
                """
                {
                  "catalog": {
                    "repos": [
                      { "id": "r-visible" },
                      { "id": "r-null", "hiddenAt": null },
                      { "id": "r-blank", "hiddenAt": "   " },
                      { "id": "r-false", "hiddenAt": false },
                      { "id": "r-zero", "hiddenAt": 0 },
                      { "id": "r-num", "hiddenAt": 1767058555000 },
                      { "id": "r-iso", "hiddenAt": "$iso" },
                      { "id": "r-str", "hiddenAt": "archived" },
                      { "id": "r-bool", "hiddenAt": true },
                      { "id": "r-obj", "hiddenAt": {} },
                      { "hiddenAt": 100 }
                    ],
                    "projects": [
                      { "id": "p-1", "displayName": "Dartfish" },
                      { "id": "p-bad" }
                    ],
                    "setups": [
                      {
                        "id": "s-1",
                        "projectId": "p-1",
                        "hostId": "local",
                        "repoId": "r-visible",
                        "path": "/repo",
                        "displayName": "Dartfish",
                        "setupMethod": "legacy-repo"
                      },
                      {
                        "id": "s-2",
                        "projectId": "p-1",
                        "hostId": "runtime:mac",
                        "repoId": "r-num",
                        "path": "/repo-2",
                        "displayName": "Dartfish Remote",
                        "setupState": "error",
                        "setupMethod": "cloned"
                      }
                    ],
                    "projectOrderBy": "recent",
                    "projectGroups": [
                      {
                        "id": "pg-1",
                        "name": "Core",
                        "parentGroupId": null,
                        "tabOrder": 2,
                        "isCollapsed": true,
                        "color": "#ff00aa"
                      }
                    ]
                  }
                }
                """,
            ),
        )

        assertNotNull(catalog)
        val parsed = catalog!!
        assertEquals("recent", parsed.projectOrderBy)
        assertEquals(10, parsed.repos.size)
        assertFalse(parsed.repos[0].hidden)
        assertNull(parsed.repos[0].hiddenAt)
        assertFalse(parsed.repos[1].hidden)
        assertFalse(parsed.repos[2].hidden)
        assertFalse(parsed.repos[3].hidden)
        assertTrue(parsed.repos[4].hidden)
        assertEquals(0L, parsed.repos[4].hiddenAt)
        assertTrue(parsed.repos[5].hidden)
        assertEquals(1767058555000L, parsed.repos[5].hiddenAt)
        assertTrue(parsed.repos[6].hidden)
        assertEquals(expectedIsoMillis, parsed.repos[6].hiddenAt)
        assertTrue(parsed.repos[7].hidden)
        assertNull(parsed.repos[7].hiddenAt)
        assertTrue(parsed.repos[8].hidden)
        assertNull(parsed.repos[8].hiddenAt)
        assertFalse(parsed.repos[9].hidden)
        assertNull(parsed.repos[9].hiddenAt)

        assertEquals(1, parsed.projects.size)
        assertEquals("Dartfish", parsed.projects[0].displayName)

        assertEquals(2, parsed.setups.size)
        assertEquals("ready", parsed.setups[0].setupState)
        assertNull(parsed.setups[0].badgeLabel)
        assertEquals("error", parsed.setups[1].setupState)
        assertEquals("Setup error", parsed.setups[1].badgeLabel)

        assertEquals(1, parsed.projectGroups.size)
        assertEquals("Core", parsed.projectGroups[0].name)
        assertEquals(2, parsed.projectGroups[0].tabOrder)
        assertTrue(parsed.projectGroups[0].isCollapsed)

        val fallback = MobileProjectSectionsCatalog.parse(
            JSONObject("""{"catalog":{"projectOrderBy":"bogus"}}"""),
        )!!
        assertEquals("manual", fallback.projectOrderBy)
        assertTrue(fallback.repos.isEmpty())
        assertTrue(fallback.projectGroups.isEmpty())
    }

    @Test
    fun mobileProjectSectionRepoParsesExecutionHostIdWithConnectionFallback() {
        val explicit = MobileProjectSectionRepo.parse(
            JSONObject("""{"id":"r-1","executionHostId":"runtime:mac","connectionId":"ssh:fallback"}"""),
        )!!
        assertEquals("runtime:mac", explicit.executionHostId)

        val fallback = MobileProjectSectionRepo.parse(
            JSONObject("""{"id":"r-2","connectionId":"ssh:home"}"""),
        )!!
        assertEquals("ssh:home", fallback.executionHostId)

        val blankExplicit = MobileProjectSectionRepo.parse(
            JSONObject("""{"id":"r-3","executionHostId":"   ","connectionId":"ssh:home"}"""),
        )!!
        assertEquals("ssh:home", blankExplicit.executionHostId)

        val absent = MobileProjectSectionRepo.parse(JSONObject("""{"id":"r-4"}"""))!!
        assertNull(absent.executionHostId)

        val blankBoth = MobileProjectSectionRepo.parse(
            JSONObject("""{"id":"r-5","executionHostId":null,"connectionId":"  "}"""),
        )!!
        assertNull(blankBoth.executionHostId)
    }

    @Test
    fun artifactListPageHandlesAllFourBranchesAndMalformedPayloads() {
        val okPage = ArtifactListPage.parse(
            JSONObject(
                """
                {
                  "status": "ok",
                  "value": {
                    "nextCursor": "cursor-2",
                    "artifacts": [
                      {
                        "shareUrl": "https://share.onorca.dev/a/abc123",
                        "artifact": {
                          "slug": "abc123",
                          "title": "Design Spec",
                          "originalFileName": "spec.html",
                          "sourceContentType": "text/html",
                          "updatedAt": "2026-12-30T01:00:00Z",
                          "expiresAt": "2027-01-30T01:00:00Z"
                        }
                      },
                      {
                        "shareUrl": "https://share.onorca.dev/a/md1",
                        "artifact": {
                          "slug": "md1",
                          "title": "   ",
                          "originalFileName": "notes.md",
                          "sourceContentType": "text/markdown; charset=utf-8",
                          "updatedAt": "2026-01-05"
                        }
                      },
                      {
                        "shareUrl": "https://share.onorca.dev/a/slug-only",
                        "artifact": {
                          "slug": "slug-only",
                          "title": null,
                          "originalFileName": null,
                          "sourceContentType": "application/pdf"
                        }
                      },
                      {
                        "shareUrl": "https://share.onorca.dev/a/missing-type",
                        "artifact": { "slug": "missing-type" }
                      },
                      {
                        "artifact": { "slug": "missing-url", "sourceContentType": "text/html" }
                      },
                      {
                        "shareUrl": "https://share.onorca.dev/a/flat-invalid",
                        "slug": "flat-invalid",
                        "sourceContentType": "text/html"
                      }
                    ]
                  }
                }
                """,
            ),
        )

        assertTrue(okPage is ArtifactListPage.Ok)
        val ok = okPage as ArtifactListPage.Ok
        assertEquals("cursor-2", ok.nextCursor)
        assertEquals(3, ok.artifacts.size)

        assertEquals("Design Spec", ok.artifacts[0].displayName)
        assertEquals("HTML · Dec 30", ok.artifacts[0].subtitle)
        assertEquals("2027-01-30T01:00:00Z", ok.artifacts[0].expiresAt)

        assertEquals("notes.md", ok.artifacts[1].displayName)
        assertEquals("Markdown · 2026-01-05", ok.artifacts[1].subtitle)
        assertNull(ok.artifacts[1].expiresAt)

        assertEquals("slug-only", ok.artifacts[2].displayName)
        assertEquals("PDF", ok.artifacts[2].subtitle)

        val emptyOk = ArtifactListPage.parse(
            JSONObject("""{"status":"ok","value":{"artifacts":[],"nextCursor":"  "}}"""),
        ) as ArtifactListPage.Ok
        assertTrue(emptyOk.artifacts.isEmpty())
        assertNull(emptyOk.nextCursor)

        assertEquals(ArtifactListPage.Disabled, ArtifactListPage.parse(JSONObject("""{"status":"disabled"}""")))
        assertEquals(
            ArtifactListPage.ReconnectRequired,
            ArtifactListPage.parse(JSONObject("""{"status":"reconnect-required"}""")),
        )
        assertEquals(ArtifactListPage.Unconfigured, ArtifactListPage.parse(JSONObject("""{"status":"unconfigured"}""")))

        assertNull(ArtifactListPage.parse(JSONObject("""{"status":"ok"}""")))
        assertNull(ArtifactListPage.parse(JSONObject("""{"status":"ok","value":{}}""")))
        assertNull(ArtifactListPage.parse(JSONObject("""{"status":"unknown"}""")))
        assertNull(ArtifactListPage.parse(JSONObject()))
    }

    @Test
    fun slackMirrorStateParsesStatusFlagsWarningsAndBadgeLabels() {
        assertNull(SlackMirrorState.parse(JSONObject()))
        assertNull(SlackMirrorState.parse(JSONObject("""{"status":null}""")))
        assertNull(SlackMirrorState.parse(JSONObject("""{"status":"bad"}""")))

        val normal = SlackMirrorState.parse(
            JSONObject("""{"status":{"channelName":"eng-alerts","external":true,"customize":true}}"""),
        )!!
        assertEquals("eng-alerts", normal.channelName)
        assertTrue(normal.external)
        assertTrue(normal.customize)
        assertFalse(normal.isWarning)
        assertEquals("#eng-alerts · External", normal.badgeLabel)

        val externalDmWarning = SlackMirrorState(
            channelName = "ignored",
            external = true,
            dm = true,
            missing = true,
            archived = true,
        )
        assertTrue(externalDmWarning.isWarning)
        assertEquals("DM · External · missing, archived", externalDmWarning.badgeLabel)

        val externalFallback = SlackMirrorState(external = true)
        assertFalse(externalFallback.isWarning)
        assertEquals("Slack · External", externalFallback.badgeLabel)

        val prefixed = SlackMirrorState.parse(
            JSONObject("""{"status":{"channelName":"#ops","archived":true}}"""),
        )!!
        assertTrue(prefixed.isWarning)
        assertTrue(prefixed.archived)
        assertEquals("#ops · archived", prefixed.badgeLabel)

        val dmMissing = SlackMirrorState.parse(
            JSONObject("""{"status":{"channelName":"ignored","dm":true,"missing":true}}"""),
        )!!
        assertTrue(dmMissing.dm)
        assertTrue(dmMissing.missing)
        assertTrue(dmMissing.isWarning)
        assertEquals("DM · missing", dmMissing.badgeLabel)

        val notInChannel = SlackMirrorState.parse(
            JSONObject("""{"status":{"channelName":"eng","notInChannel":true,"customize":"true","archived":1}}"""),
        )!!
        assertTrue(notInChannel.notInChannel)
        assertFalse(notInChannel.archived)
        assertFalse(notInChannel.customize)
        assertTrue(notInChannel.isWarning)
        assertEquals("#eng · not in channel", notInChannel.badgeLabel)

        val fallback = SlackMirrorState.parse(
            JSONObject("""{"status":{"channelName":"${"a".repeat(201)}"}}"""),
        )!!
        assertNull(fallback.channelName)
        assertFalse(fallback.isWarning)
        assertEquals("Slack", fallback.badgeLabel)

        val multiWarning = SlackMirrorState(
            channelName = "alerts",
            missing = true,
            archived = true,
            notInChannel = true,
        )
        assertTrue(multiWarning.isWarning)
        assertEquals("#alerts · missing, archived, not in channel", multiWarning.badgeLabel)
    }

    @Test
    fun aiVaultConstantsAndResolvedTitlesParseCorrectly() {
        assertEquals("aiVault.session-titles.v1", AI_VAULT_TITLES_CAP)
        assertEquals("aiVault.antigravity-session-titles.v1", AI_VAULT_ANTIGRAVITY_TITLES_CAP)
        assertEquals(64, AI_VAULT_MAX_TITLE_REQUESTS)

        val titles = VaultResolvedTitle.parseList(
            JSONObject(
                """
                {
                  "titles": [
                    { "agent": "claude", "sessionId": "s-1", "title": "Fix relay retry", "kind": "named" },
                    { "agent": "antigravity", "sessionId": "s-2", "title": "Antigravity abcdef12" },
                    { "agent": "codex", "sessionId": "s-3", "title": "   " },
                    { "agent": "codex", "title": "Missing session" },
                    { "sessionId": "s-4", "title": "Missing agent" },
                    42
                  ]
                }
                """,
            ),
        )

        assertEquals(2, titles.size)
        assertEquals(VaultResolvedTitle("claude", "s-1", "Fix relay retry", "named"), titles[0])
        assertEquals(VaultResolvedTitle("antigravity", "s-2", "Antigravity abcdef12", null), titles[1])
        assertEquals(emptyList<VaultResolvedTitle>(), VaultResolvedTitle.parseList(JSONObject()))
    }

    @Test
    fun earlierOperationsResultAndParamsEnforceStrictShapesAndBounds() {
        val found = EarlierOperationsResult.parse(
            JSONObject("""{"earliestSequence":42,"supportsFromSequence":true}"""),
        )!!
        assertEquals(42L, found.earliestSequence)
        assertTrue(found.supportsFromSequence)

        val zero = EarlierOperationsResult.parse(
            JSONObject("""{"earliestSequence":0}"""),
        )!!
        assertEquals(0L, zero.earliestSequence)
        assertFalse(zero.supportsFromSequence)

        val none = EarlierOperationsResult.parse(
            JSONObject("""{"earliestSequence":null,"supportsFromSequence":"true"}"""),
        )!!
        assertNull(none.earliestSequence)
        assertFalse(none.supportsFromSequence)

        assertNull(EarlierOperationsResult.parse(JSONObject()))
        assertNull(EarlierOperationsResult.parse(JSONObject("""{"earliestSequence":-1}""")))
        assertNull(EarlierOperationsResult.parse(JSONObject("""{"earliestSequence":1.5}""")))
        assertNull(EarlierOperationsResult.parse(JSONObject("""{"earliestSequence":"42"}""")))

        assertNull(earlierOperationsParams("   ", listOf("op-1"), 0L))
        assertNull(earlierOperationsParams("sess-1", emptyList(), 0L))
        assertNull(earlierOperationsParams("sess-1", listOf("", "  "), 0L))
        assertNull(earlierOperationsParams("sess-1", listOf("op-1"), -1L))

        val tooMany = (1..129).map { "op-$it" }
        assertNull(earlierOperationsParams("sess-1", tooMany, 10L))

        val exact128WithDuplicates = (1..128).map { " op-$it " } + listOf("op-1", "  ")
        val maxParams = earlierOperationsParams(" sess-1 ", exact128WithDuplicates, 0L)
        assertNotNull(maxParams)
        assertEquals("sess-1", maxParams!!.getString("sessionId"))
        assertEquals(0L, maxParams.getLong("beforeSequence"))
        assertFalse(maxParams.has("epoch"))
        assertEquals(128, maxParams.getJSONArray("operationIds").length())
        assertEquals("op-1", maxParams.getJSONArray("operationIds").getString(0))
        assertEquals("op-128", maxParams.getJSONArray("operationIds").getString(127))
        assertEquals(setOf("sessionId", "operationIds", "beforeSequence"), maxParams.keys().asSequence().toSet())

        val withEpoch = earlierOperationsParams("sess-1", listOf("op-a", "op-a", "op-b"), 25L, " ep-7 ")
        assertNotNull(withEpoch)
        assertEquals(
            JSONArray(listOf("op-a", "op-b")).toString(),
            withEpoch!!.getJSONArray("operationIds").toString(),
        )
        assertEquals(25L, withEpoch.getLong("beforeSequence"))
        assertEquals("ep-7", withEpoch.getString("epoch"))
        assertEquals(setOf("sessionId", "operationIds", "beforeSequence", "epoch"), withEpoch.keys().asSequence().toSet())

        val blankEpoch = earlierOperationsParams("sess-1", listOf("op-a"), 5L, "   ")!!
        assertFalse(blankEpoch.has("epoch"))
    }

    @Test
    fun folderWorkspaceSummaryParsesExternalConversationLinksAndFailedMirrorPosts() {
        val workspace = FolderWorkspaceSummary.parse(
            JSONObject(
                """
                {
                  "id": "fw-ext",
                  "name": "Bot Home",
                  "folderPath": "/Users/dev/bot-home",
                  "externalConversations": [
                    {
                      "source": "slack",
                      "externalId": "thread-1",
                      "sessionId": " sess-1 ",
                      "bot": { "kind": "bot", "botId": " bot-nested " },
                      "mirror": true,
                      "mirrorBlocked": " not_in_channel ",
                      "mirrorPosts": {
                        "post-b": { "state": "failed", "at": 2, "error": "timeout" },
                        "post-ok": { "state": "posted", "at": 1 },
                        "post-wait": { "state": "posting", "at": 3 },
                        "post-a": { "state": "failed", "at": 4 },
                        "post-bad": "not-an-object",
                        "   ": { "state": "failed", "at": 5 }
                      }
                    },
                    {
                      "sessionId": "sess-2",
                      "botId": " bot-flat ",
                      "mirror": "true",
                      "mirrorBlocked": "   "
                    },
                    {
                      "sessionId": "   ",
                      "mirror": true
                    },
                    "bad-entry"
                  ]
                }
                """,
            ),
        )!!

        assertEquals(2, workspace.externalConversations.size)
        assertEquals(
            ExternalConversationLink(
                botId = "bot-nested",
                sessionId = "sess-1",
                mirror = true,
                mirrorBlocked = "not_in_channel",
                failedMirrorPostIds = listOf("post-a", "post-b"),
                source = "slack",
                botKind = "bot",
                mirrorChosen = false,
                mirrorExternal = null,
            ),
            workspace.externalConversations[0],
        )
        assertTrue(workspace.externalConversations[0].isSlackMirrorEligible)
        assertFalse(workspace.externalConversations[0].effectiveMirrorOn)
        assertEquals(
            ExternalConversationLink(
                botId = "bot-flat",
                sessionId = "sess-2",
                mirror = false,
                mirrorBlocked = null,
                failedMirrorPostIds = emptyList(),
                source = null,
                botKind = null,
                mirrorChosen = false,
                mirrorExternal = null,
            ),
            workspace.externalConversations[1],
        )
        assertFalse(workspace.externalConversations[1].isSlackMirrorEligible)
        assertFalse(workspace.externalConversations[1].effectiveMirrorOn)
    }

    @Test
    fun externalConversationLinkComputesSlackMirrorEligibilityAndEffectiveState() {
        val nonSlack = ExternalConversationLink.parse(
            JSONObject(
                """
                {
                  "source": "github",
                  "sessionId": "sess-gh",
                  "bot": { "kind": "bot", "botId": "bot-1" },
                  "mirror": true
                }
                """,
            ),
        )!!
        assertEquals("github", nonSlack.source)
        assertEquals("bot", nonSlack.botKind)
        assertFalse(nonSlack.isSlackMirrorEligible)
        assertTrue(nonSlack.effectiveMirrorOn)

        val botChat = ExternalConversationLink.parse(
            JSONObject(
                """
                {
                  "source": "slack",
                  "sessionId": "sess-bc",
                  "bot": { "kind": "bot-chat", "botId": "bot-1" },
                  "mirror": true,
                  "mirrorChosen": "true",
                  "mirrorExternal": 1
                }
                """,
            ),
        )!!
        assertEquals("slack", botChat.source)
        assertEquals("bot-chat", botChat.botKind)
        assertFalse(botChat.mirrorChosen)
        assertNull(botChat.mirrorExternal)
        assertFalse(botChat.isSlackMirrorEligible)
        assertTrue(botChat.effectiveMirrorOn)

        val slackConnectDefaultOff = ExternalConversationLink.parse(
            JSONObject(
                """
                {
                  "source": "slack",
                  "sessionId": "sess-sc-off",
                  "bot": { "kind": "bot", "botId": "bot-1" },
                  "mirror": true,
                  "mirrorExternal": true,
                  "mirrorChosen": false
                }
                """,
            ),
        )!!
        assertTrue(slackConnectDefaultOff.isSlackMirrorEligible)
        assertEquals(true, slackConnectDefaultOff.mirrorExternal)
        assertFalse(slackConnectDefaultOff.mirrorChosen)
        assertFalse(slackConnectDefaultOff.effectiveMirrorOn)

        val slackConnectChosenOn = ExternalConversationLink.parse(
            JSONObject(
                """
                {
                  "source": "slack",
                  "sessionId": "sess-sc-on",
                  "bot": { "kind": "bot", "botId": "bot-1" },
                  "mirror": true,
                  "mirrorExternal": true,
                  "mirrorChosen": true
                }
                """,
            ),
        )!!
        assertTrue(slackConnectChosenOn.isSlackMirrorEligible)
        assertTrue(slackConnectChosenOn.mirrorChosen)
        assertEquals(true, slackConnectChosenOn.mirrorExternal)
        assertTrue(slackConnectChosenOn.effectiveMirrorOn)

        val slackInternalOn = ExternalConversationLink.parse(
            JSONObject(
                """
                {
                  "source": "slack",
                  "sessionId": "sess-internal",
                  "bot": { "kind": "bot", "botId": "bot-1" },
                  "mirror": true,
                  "mirrorExternal": false
                }
                """,
            ),
        )!!
        assertTrue(slackInternalOn.isSlackMirrorEligible)
        assertEquals(false, slackInternalOn.mirrorExternal)
        assertTrue(slackInternalOn.effectiveMirrorOn)
    }

    @Test
    fun linearStatusParsesWorkspacesAndActiveWorkspaceId() {
        val status = LinearStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeWorkspaceId", " ws-2 ")
                .put(
                    "workspaces",
                    JSONArray()
                        .put(JSONObject().put("id", " ws-1 ").put("organizationName", " Acme Corp ").put("name", "Ignored"))
                        .put(JSONObject().put("id", "ws-2").put("organizationName", "  ").put("name", " Fallback Org "))
                        .put(JSONObject().put("id", "   ").put("organizationName", "No Id"))
                        .put(JSONObject().put("id", "ws-3").put("organizationName", "").put("name", "  "))
                        .put("bad"),
                ),
        )

        assertEquals("ws-2", status.activeWorkspaceId)
        assertEquals(
            listOf(
                LinearWorkspaceOption(id = "ws-1", name = "Acme Corp"),
                LinearWorkspaceOption(id = "ws-2", name = "Fallback Org"),
            ),
            status.workspaces,
        )

        val empty = LinearStatus.parse(JSONObject().put("connected", true))
        assertNull(empty.activeWorkspaceId)
        assertEquals(emptyList<LinearWorkspaceOption>(), empty.workspaces)
    }

    @Test
    fun linearIssueParsesStringObjectAndMixedLabelsWithDerivedLabelIds() {
        val objectsOnly = LinearIssue.parse(
            JSONObject()
                .put("id", "lin-1")
                .put("identifier", "ENG-1")
                .put("title", "Object labels")
                .put(
                    "labels",
                    JSONArray()
                        .put(JSONObject().put("id", " lbl-1 ").put("name", " Bug ").put("color", "#f00"))
                        .put(JSONObject().put("id", "lbl-2").put("name", "   "))
                        .put(JSONObject().put("color", "#0f0"))
                        .put("   ")
                        .put(42),
                ),
        )!!
        assertEquals(listOf("Bug", "lbl-2"), objectsOnly.labels)
        assertEquals(listOf("lbl-1", "lbl-2"), objectsOnly.labelIds)

        val mixedWithExplicitIds = LinearIssue.parse(
            JSONObject()
                .put("id", "lin-2")
                .put("identifier", "ENG-2")
                .put("title", "Mixed labels")
                .put(
                    "labels",
                    JSONArray()
                        .put(" Urgent ")
                        .put(JSONObject().put("id", "lbl-obj").put("name", "Backend")),
                )
                .put("labelIds", JSONArray().put(" explicit-1 ")),
        )!!
        assertEquals(listOf("Urgent", "Backend"), mixedWithExplicitIds.labels)
        assertEquals(listOf("explicit-1"), mixedWithExplicitIds.labelIds)

        val emptyExplicitIds = LinearIssue.parse(
            JSONObject()
                .put("id", "lin-3")
                .put("identifier", "ENG-3")
                .put("title", "Empty explicit labelIds")
                .put(
                    "labels",
                    JSONArray()
                        .put(JSONObject().put("id", "lbl-a").put("name", "Docs")),
                )
                .put("labelIds", JSONArray()),
        )!!
        assertEquals(listOf("Docs"), emptyExplicitIds.labels)
        assertEquals(listOf("lbl-a"), emptyExplicitIds.labelIds)
    }
}
