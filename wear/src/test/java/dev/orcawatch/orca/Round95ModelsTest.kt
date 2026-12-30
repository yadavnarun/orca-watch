package dev.orcawatch.orca

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round95ModelsTest {

    // -----------------------------------------------------------------------
    // 1. agent.{list,show,read}
    // -----------------------------------------------------------------------

    @Test
    fun agentListShowAndReadParseOrcaSchemasAndFilterMalformedRows() {
        val list = AgentListResult.parse(
            JSONObject(
                """
                {
                  "agents": [
                    {
                      "orcaSessionId": "sess-1",
                      "kind": "chat",
                      "agent": "claude",
                      "state": "working",
                      "title": "Fix tests",
                      "displayName": "Runner",
                      "worktreeId": "wt-1",
                      "workspace": "feat/tests",
                      "repoId": "repo-1",
                      "repo": "dartfish",
                      "branch": "feat/tests",
                      "lastAssistantMessage": "Checking assertions",
                      "toolName": "Bash",
                      "updatedAt": 1700000000123,
                      "paneKey": "tab-1:leaf-1"
                    },
                    {
                      "orcaSessionId": null,
                      "kind": "terminal",
                      "agent": "codex",
                      "state": "idle",
                      "worktreeId": "wt-2",
                      "workspace": "main",
                      "paneKey": "tab-2:leaf-1"
                    },
                    { "kind": "chat", "worktreeId": "wt-3" },
                    { "kind": "  ", "worktreeId": "wt-3", "paneKey": "p-3" },
                    "invalid"
                  ],
                  "truncated": true,
                  "hostScope": { "hostIds": ["local", "ssh:dev"], "omittedHostIds": ["runtime:old"] }
                }
                """,
            ),
        )
        assertTrue(list.truncated)
        assertEquals("local, ssh:dev (omitted: runtime:old)", list.hostScope)
        assertEquals(2, list.agents.size)

        val first = list.agents[0]
        assertEquals("sess-1", first.orcaSessionId)
        assertEquals("chat", first.kind)
        assertEquals("claude", first.agent)
        assertEquals("working", first.state)
        assertEquals("Fix tests", first.title)
        assertEquals("Runner", first.displayName)
        assertEquals("wt-1", first.worktreeId)
        assertEquals("feat/tests", first.worktreeName)
        assertEquals("repo-1", first.repoId)
        assertEquals("dartfish", first.repoName)
        assertEquals("feat/tests", first.branch)
        assertEquals("Checking assertions", first.lastAssistantMessage)
        assertEquals("Bash", first.toolName)
        assertEquals(1700000000123L, first.updatedAt)
        assertEquals("tab-1:leaf-1", first.paneKey)

        assertNull(list.agents[1].orcaSessionId)
        assertEquals("main", list.agents[1].worktreeName)

        val stringHostScope = AgentListResult.parse(
            JSONObject("""{"agents":[],"truncated":"true","hostScope":"local"}"""),
        )
        assertFalse(stringHostScope.truncated)
        assertEquals("local", stringHostScope.hostScope)

        val emptyHostScope = AgentListResult.parse(
            JSONObject("""{"hostScope":{"hostIds":[],"omittedHostIds":[]}}"""),
        )
        assertNull(emptyHostScope.hostScope)

        assertNull(AgentShowResult.parse(JSONObject("""{"kind":"chat","places":[]}""")))
        val show = AgentShowResult.parse(
            JSONObject(
                """
                {
                  "orcaSessionId": "sess-1",
                  "kind": "chat",
                  "places": [
                    {
                      "orcaSessionId": "sess-1",
                      "kind": "chat",
                      "agent": "claude",
                      "state": "waiting",
                      "worktreeId": "wt-1",
                      "workspace": "feat/tests",
                      "paneKey": "tab-1:leaf-1"
                    }
                  ]
                }
                """,
            ),
        )!!
        assertEquals("sess-1", show.orcaSessionId)
        assertEquals("chat", show.kind)
        assertEquals(1, show.places.size)

        assertNull(AgentReadResult.parse(JSONObject("""{"orcaSessionId":"sess-1","kind":"chat"}""")))
        val read = AgentReadResult.parse(
            JSONObject(
                """
                {
                  "orcaSessionId": "sess-1",
                  "kind": "terminal",
                  "agent": "claude",
                  "source": "transcript",
                  "limited": true,
                  "entries": [
                    {
                      "kind": "message",
                      "role": "assistant",
                      "text": "Done",
                      "tools": [
                        { "name": "Read", "state": "ok" },
                        { "name": "Edit" }
                      ],
                      "shortened": true,
                      "timestamp": 1700000000500
                    },
                    { "kind": "tool", "name": "Bash", "state": "running" },
                    { "kind": "error", "text": "Crash" },
                    { "kind": "  ", "text": "Ignored" },
                    42
                  ]
                }
                """,
            ),
        )!!
        assertEquals("sess-1", read.orcaSessionId)
        assertEquals("terminal", read.kind)
        assertEquals("claude", read.agent)
        assertEquals("transcript", read.source)
        assertNull(read.state)
        assertTrue(read.limited)
        assertEquals(3, read.entries.size)

        assertEquals("message", read.entries[0].kind)
        assertEquals("assistant", read.entries[0].role)
        assertEquals("Done", read.entries[0].text)
        assertEquals("Read", read.entries[0].toolName)
        assertEquals("Read (ok), Edit", read.entries[0].toolSummary)
        assertNull(read.entries[0].error)
        assertTrue(read.entries[0].shortened)
        assertFalse(read.entries[0].pending)
        assertEquals(1700000000500L, read.entries[0].timestamp)

        assertEquals("Bash", read.entries[1].toolName)
        assertEquals("running", read.entries[1].toolSummary)
        assertFalse(read.entries[1].shortened)
        assertFalse(read.entries[1].pending)

        assertEquals("Crash", read.entries[2].error)
        assertEquals("Crash", read.entries[2].text)
        assertFalse(read.entries[2].pending)
    }

    @Test
    fun agentReadEntryParsesPendingAndPreservesMultiToolSummary() {
        val multiTool = AgentReadEntry.parse(
            JSONObject(
                """
                {
                  "kind": "message",
                  "role": "assistant",
                  "text": "Updated files",
                  "state": "done",
                  "toolSummary": "summary override",
                  "tools": [
                    { "name": "Read", "state": "ok" },
                    { "name": "Edit", "state": "ok" }
                  ]
                }
                """,
            ),
        )!!
        assertEquals("Updated files", multiTool.text)
        assertEquals("Read", multiTool.toolName)
        assertEquals("Read (ok), Edit (ok)", multiTool.toolSummary)
        assertFalse(multiTool.pending)

        val pendingApproval = AgentReadEntry.parse(
            JSONObject("""{"kind":"approval","text":"Allow Bash?","pending":true}"""),
        )!!
        assertTrue(pendingApproval.pending)

        val settledQuestion = AgentReadEntry.parse(
            JSONObject("""{"kind":"question","text":"Continue?","pending":false}"""),
        )!!
        assertFalse(settledQuestion.pending)
    }

    @Test
    fun worktreeRecordStripsRefsHeadsPrefixFromBranch() {
        val direct = WorktreeRecord.parse(
            JSONObject("""{"id":"wt-1","repoId":"r1","displayName":"Main","branch":"refs/heads/main"}"""),
        )!!
        assertEquals("main", direct.branch)
        assertEquals("Main", direct.name)

        val nested = WorktreeRecord.parse(
            JSONObject("""{"id":"wt-2","repoId":"r1","git":{"branch":"refs/heads/feat/pr-files"}}"""),
        )!!
        assertEquals("feat/pr-files", nested.branch)
        assertEquals("feat/pr-files", nested.name)

        val emptyAfterPrefix = WorktreeRecord.parse(
            JSONObject("""{"id":"wt-3","repoId":"r1","branch":"refs/heads/"}"""),
        )!!
        assertNull(emptyAfterPrefix.branch)
        assertEquals("wt-3", emptyAfterPrefix.name)

        val tagRef = WorktreeRecord.parse(
            JSONObject("""{"id":"wt-4","repoId":"r1","branch":"refs/tags/v1.0"}"""),
        )!!
        assertEquals("refs/tags/v1.0", tagRef.branch)
    }

    // -----------------------------------------------------------------------
    // 2. worktree.{list,show,listRetiredNames}
    // -----------------------------------------------------------------------

    @Test
    fun worktreeListShowAndRetiredNamesParseFieldsAndDefaults() {
        val list = WorktreeListResult.parse(
            JSONObject(
                """
                {
                  "worktrees": [
                    {
                      "id": "r1::/repo",
                      "repoId": "r1",
                      "displayName": "Main",
                      "branch": "main",
                      "baseRef": "origin/main",
                      "path": "/repo",
                      "isMainWorktree": true,
                      "isArchived": false,
                      "workspaceStatus": "active",
                      "parentWorktreeId": null,
                      "childWorktreeIds": ["r1::/repo-wt1", " "],
                      "comment": "Primary checkout",
                      "linkedLinearIssue": "ENG-42"
                    },
                    {
                      "id": "r1::/repo-wt1",
                      "repoId": "r1",
                      "parentWorktreeId": "r1::/repo",
                      "git": { "branch": "feat/models", "path": "/repo-wt1", "isMainWorktree": true }
                    },
                    { "repoId": "missing-id" }
                  ],
                  "totalCount": 5,
                  "truncated": true,
                  "hostScope": { "hostIds": ["local"], "omittedHostIds": [] }
                }
                """,
            ),
        )
        assertEquals(2, list.worktrees.size)
        assertEquals(5, list.totalCount)
        assertTrue(list.truncated)
        assertEquals("local", list.hostScope)

        val mainWt = list.worktrees[0]
        assertEquals("Main", mainWt.name)
        assertEquals("main", mainWt.branch)
        assertEquals("origin/main", mainWt.baseRef)
        assertEquals("/repo", mainWt.path)
        assertTrue(mainWt.isMainWorktree)
        assertFalse(mainWt.isArchived)
        assertEquals("active", mainWt.workspaceStatus)
        assertNull(mainWt.parentWorktreeId)
        assertEquals(listOf("r1::/repo-wt1"), mainWt.childWorktreeIds)
        assertEquals("Primary checkout", mainWt.comment)
        assertEquals("ENG-42", mainWt.linkedLinearIdentifier)

        val nestedGitWt = list.worktrees[1]
        assertEquals("feat/models", nestedGitWt.name)
        assertEquals("feat/models", nestedGitWt.branch)
        assertEquals("/repo-wt1", nestedGitWt.path)
        assertTrue(nestedGitWt.isMainWorktree)

        assertNull(WorktreeDetail.parse(JSONObject()))
        val detail = WorktreeDetail.parse(
            JSONObject(
                """
                {
                  "worktree": { "id": "r1::/wt", "repoId": "r1", "displayName": "Task WT" },
                  "mobileFileRoot": "/wt/files",
                  "botOwned": true
                }
                """,
            ),
        )!!
        assertEquals("Task WT", detail.worktree.name)
        assertEquals("/wt/files", detail.mobileFileRoot)
        assertTrue(detail.botOwned)

        val retired = RetiredWorktreeNames.parse(
            JSONObject(
                """
                {
                  "retiredNamesByRepo": { "r1": ["alpha", "beta", "  "], " ": ["skip"] },
                  "retiredNameTiersByRepo": { "r1": 2, "r2": -1, "r3": "bad" }
                }
                """,
            ),
        )
        assertEquals(mapOf("r1" to listOf("alpha", "beta")), retired.byRepo)
        assertEquals(mapOf("r1" to 2), retired.tiersByRepo)
    }

    // -----------------------------------------------------------------------
    // 3. github.{repoSlug,repoIssueSource,workItem,workItemByOwnerRepo}
    // -----------------------------------------------------------------------

    @Test
    fun githubOwnerRepoAndWorkItemHandleNullWrappersHostsAndDrafts() {
        assertNull(GitHubOwnerRepo.parse(JSONObject("""{"value":null}""")))
        assertNull(GitHubOwnerRepo.parse(JSONObject()))
        assertNull(GitHubOwnerRepo.parse(JSONObject("""{"owner":" ","repo":"app"}""")))

        val dotcom = GitHubOwnerRepo.parse(JSONObject("""{"owner":"acme","repo":"app"}"""))!!
        assertEquals("acme/app", dotcom.slugLabel)
        assertNull(dotcom.host)

        val ghe = GitHubOwnerRepo.parse(
            JSONObject("""{"ownerRepo":{"owner":"acme","repo":"app","host":"ghe.acme.com"}}"""),
        )!!
        assertEquals("ghe.acme.com/acme/app", ghe.slugLabel)

        val paramShaped = GitHubOwnerRepo.parse(
            JSONObject("""{"owner":"acme","ownerRepo":"dartfish"}"""),
        )!!
        assertEquals("acme/dartfish", paramShaped.slugLabel)

        val wrappedValue = GitHubOwnerRepo.parse(
            JSONObject("""{"value":{"owner":"org","repo":"lib"}}"""),
        )!!
        assertEquals("org/lib", wrappedValue.slugLabel)

        assertNull(GitHubWorkItemBrief.parse(JSONObject("""{"value":null}""")))
        assertNull(GitHubWorkItemBrief.parse(JSONObject("""{"number":0,"type":"issue","title":"Bad"}""")))
        assertNull(GitHubWorkItemBrief.parse(JSONObject("""{"number":1,"type":"pr"}""")))

        val draftPr = GitHubWorkItemBrief.parse(
            JSONObject(
                """
                {
                  "number": 42,
                  "type": "pr",
                  "title": "Add Round 95 models",
                  "state": "draft",
                  "url": "https://github.com/acme/app/pull/42",
                  "author": "alice",
                  "labels": ["enhancement", " "],
                  "updatedAt": "2026-12-28T00:00:00Z"
                }
                """,
            ),
        )!!
        assertEquals(42, draftPr.number)
        assertEquals("pr", draftPr.type)
        assertEquals("Add Round 95 models", draftPr.title)
        assertEquals("draft", draftPr.state)
        assertEquals("https://github.com/acme/app/pull/42", draftPr.url)
        assertEquals("alice", draftPr.author)
        assertTrue(draftPr.draft)
        assertEquals(listOf("enhancement"), draftPr.labels)
        assertEquals(1798416000000L, draftPr.updatedAt)

        val issueObjAuthor = GitHubWorkItemBrief.parse(
            JSONObject(
                """
                {
                  "value": {
                    "number": 7,
                    "type": "issue",
                    "title": "Crash on launch",
                    "state": "open",
                    "author": { "login": "bob" },
                    "isDraft": false,
                    "updatedAt": 1700000000000
                  }
                }
                """,
            ),
        )!!
        assertEquals("bob", issueObjAuthor.author)
        assertFalse(issueObjAuthor.draft)
        assertEquals(1700000000000L, issueObjAuthor.updatedAt)
    }

    // -----------------------------------------------------------------------
    // 4. linear.*
    // -----------------------------------------------------------------------

    @Test
    fun linearCustomViewsCurrentIssueContextAndAgentSearchParseCorrectly() {
        val views = LinearCustomViewsResult.parse(
            JSONObject(
                """
                {
                  "items": [
                    {
                      "id": "v1",
                      "name": "Watch Queue",
                      "description": "Priority items",
                      "model": "issue",
                      "icon": "list",
                      "color": "#ff00aa",
                      "shared": true,
                      "team": { "id": "t1", "name": "Engineering", "key": "ENG" },
                      "owner": { "id": "u1", "displayName": "Alice" },
                      "workspaceId": "ws-1"
                    },
                    { "id": "v2", "name": "Missing model" }
                  ],
                  "hasMore": true
                }
                """,
            ),
        )
        assertTrue(views.hasMore)
        assertEquals(1, views.items.size)
        val view = views.items[0]
        assertEquals("v1", view.id)
        assertEquals("Watch Queue", view.name)
        assertEquals("Priority items", view.description)
        assertEquals("issue", view.model)
        assertEquals("list", view.icon)
        assertEquals("#ff00aa", view.color)
        assertTrue(view.shared)
        assertEquals("Engineering", view.teamName)
        assertEquals("Alice", view.ownerName)
        assertEquals("ws-1", view.workspaceId)

        assertNull(LinearCustomViewSummary.parseNullable(JSONObject("""{"value":null}""")))
        assertNull(LinearCustomViewSummary.parseNullable(JSONObject("""{"view":null}""")))
        assertEquals(
            "v1",
            LinearCustomViewSummary.parseNullable(
                JSONObject("""{"view":{"id":"v1","name":"Watch Queue","model":"project"}}"""),
            )!!.id,
        )
        assertEquals(
            "v2",
            LinearCustomViewSummary.parseNullable(
                JSONObject("""{"id":"v2","name":"Direct","model":"issue"}"""),
            )!!.id,
        )

        assertNull(LinearCurrentIssueLink.parse(JSONObject("""{"value":null}""")))
        val current = LinearCurrentIssueLink.parse(
            JSONObject(
                """
                {
                  "identifier": "ENG-95",
                  "workspaceId": "ws-1",
                  "organizationUrlKey": "acme",
                  "worktreeId": "wt-1",
                  "worktreePath": "/repo/wt-1"
                }
                """,
            ),
        )!!
        assertEquals("ENG-95", current.identifier)
        assertEquals("ws-1", current.workspaceId)
        assertEquals("acme", current.organizationUrlKey)
        assertEquals("wt-1", current.worktreeId)
        assertEquals("/repo/wt-1", current.worktreePath)

        assertNull(LinearIssueContext.parse(JSONObject()))
        val context = LinearIssueContext.parse(
            JSONObject(
                """
                {
                  "issue": { "id": "i1", "identifier": "ENG-95", "title": "Parent" },
                  "children": [
                    { "identifier": "ENG-96", "title": "Subtask", "state": { "name": "In Progress" } },
                    { "identifier": "ENG-97" }
                  ],
                  "relations": [
                    {
                      "relationship": "blockedBy",
                      "relatedIssue": { "identifier": "ENG-12", "title": "Blocker", "state": "Todo" }
                    },
                    { "type": "relatedTo", "identifier": "ENG-15", "title": "Peer" },
                    { "relationship": "blocks" }
                  ],
                  "attachments": [
                    { "title": "PR #42", "subtitle": "GitHub", "url": "https://github.com/acme/app/pull/42" },
                    { "url": "https://example.com/spec" },
                    { "subtitle": "Orphan" }
                  ]
                }
                """,
            ),
        )!!
        assertEquals("ENG-95", context.identifier)
        assertEquals(listOf(LinearIssueChildSummary("ENG-96", "Subtask", "In Progress")), context.children)
        assertEquals(
            listOf(
                LinearIssueRelationSummary("blockedBy", "ENG-12", "Blocker", "Todo"),
                LinearIssueRelationSummary("relatedTo", "ENG-15", "Peer", null),
            ),
            context.relations,
        )
        assertEquals(
            listOf(
                LinearIssueAttachmentSummary("PR #42", "GitHub", "https://github.com/acme/app/pull/42"),
                LinearIssueAttachmentSummary("https://example.com/spec", null, "https://example.com/spec"),
            ),
            context.attachments,
        )

        val search = LinearAgentSearchResult.parse(
            JSONObject(
                """
                {
                  "issues": [
                    {
                      "id": "i1",
                      "identifier": "ENG-10",
                      "title": "Search hit",
                      "state": { "name": "Todo", "type": "unstarted" },
                      "priority": 2,
                      "workspace": { "id": "ws-search", "name": "Acme" }
                    },
                    { "id": "missing-identifier", "title": "Bad" }
                  ],
                  "meta": {
                    "partial": true,
                    "workspaceErrors": [
                      { "workspace": { "id": "ws-2", "name": "Other" }, "code": "auth_failed", "message": "Expired" },
                      "Rate limited"
                    ]
                  }
                }
                """,
            ),
        )
        assertEquals(1, search.items.size)
        assertEquals("ENG-10", search.items[0].identifier)
        assertEquals("ws-search", search.items[0].workspaceId)
        assertTrue(search.partial)
        assertEquals(listOf("Other: Expired", "Rate limited"), search.workspaceErrors)
    }

    // -----------------------------------------------------------------------
    // 5. accounts.antigravityList
    // -----------------------------------------------------------------------

    @Test
    fun antigravityStateAndStrictParamBuilderMatchContract() {
        val state = AntigravityAccountState.parse(
            JSONObject(
                """
                {
                  "accounts": [
                    { "id": "a1", "email": "alice@example.com", "displayName": "Work" },
                    { "id": "a2", "email": "bob@example.com", "label": "Personal" },
                    { "email": "missing-id@example.com" }
                  ],
                  "activeAccountId": "a1",
                  "selectedAccountId": "a2",
                  "currentAccount": {
                    "unread": true,
                    "expiredAt": 1700000000,
                    "cannotRefresh": true
                  },
                  "agyInstalled": true,
                  "chatUsesAgy": true,
                  "chatAgySignedOut": false,
                  "chatAgyVersion": "1.2.3"
                }
                """,
            ),
        )
        assertEquals(2, state.accounts.size)
        assertEquals("a1", state.activeAccountId)
        assertEquals("a1", state.currentAccountId)
        assertEquals("a2", state.selectedAccountId)
        assertEquals(true, state.agyInstalled)
        assertEquals(true, state.chatUsesAgy)
        assertEquals(false, state.chatAgySignedOut)
        assertEquals("1.2.3", state.chatAgyVersion)

        val active = state.accounts[0]
        assertEquals("a1", active.id)
        assertEquals("alice@example.com", active.email)
        assertEquals("Work", active.label)
        assertTrue(active.isActive)
        assertTrue(active.unread)
        assertEquals(1700000000L, active.expiredAt)
        assertTrue(active.cannotRefresh)

        val inactive = state.accounts[1]
        assertFalse(inactive.isActive)
        assertFalse(inactive.unread)
        assertNull(inactive.expiredAt)
        assertFalse(inactive.cannotRefresh)
        assertEquals("Personal", inactive.label)

        val hostOnly = antigravityListParams()
        assertEquals(setOf("runtime"), hostOnly.keys().asSequence().toSet())
        assertEquals("host", hostOnly.getString("runtime"))

        val hostIgnoringDistro = antigravityListParams(runtime = "host", wslDistro = "Ubuntu", usageMenu = false)
        assertEquals(setOf("runtime"), hostIgnoringDistro.keys().asSequence().toSet())
        assertFalse(hostIgnoringDistro.has("wslDistro"))
        assertFalse(hostIgnoringDistro.has("usageMenu"))

        val wslWithMenu = antigravityListParams(runtime = "wsl", wslDistro = " Ubuntu-24.04 ", usageMenu = true)
        assertEquals(setOf("runtime", "wslDistro", "usageMenu"), wslWithMenu.keys().asSequence().toSet())
        assertEquals("wsl", wslWithMenu.getString("runtime"))
        assertEquals("Ubuntu-24.04", wslWithMenu.getString("wslDistro"))
        assertTrue(wslWithMenu.getBoolean("usageMenu"))

        val wslBlankDistro = antigravityListParams(runtime = "wsl", wslDistro = "   ")
        assertEquals(setOf("runtime"), wslBlankDistro.keys().asSequence().toSet())

        var threw = false
        try {
            antigravityListParams(runtime = "docker")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    // -----------------------------------------------------------------------
    // 6. orcaAccount.status
    // -----------------------------------------------------------------------

    @Test
    fun orcaAccountStatusComputesReconnectAndStorageWarnings() {
        assertNull(OrcaAccountStatus.parse(JSONObject()))

        val hostKeyReconnect = OrcaAccountStatus.parse(
            JSONObject(
                """
                {
                  "state": "reconnect-required",
                  "email": "dev@example.com",
                  "displayName": "Dev",
                  "orgId": "o1",
                  "orgName": "Acme",
                  "organizations": [
                    { "orgId": "o1", "name": "Acme", "role": "owner" },
                    { "orgId": "o2" },
                    { "name": "Name Only" },
                    "Fallback Org"
                  ],
                  "lastConfirmedAt": 1700000000000,
                  "reason": "Session revoked",
                  "storage": { "kind": "host-key", "warning": "File key" }
                }
                """,
            ),
        )!!
        assertTrue(hostKeyReconnect.needsReconnect)
        assertTrue(hostKeyReconnect.storageWarning)
        assertEquals("host-key", hostKeyReconnect.storageKind)
        assertEquals("o1", hostKeyReconnect.orgId)
        assertEquals(
            listOf(
                OrcaAccountOrg(orgId = "o1", name = "Acme", role = "owner"),
                OrcaAccountOrg(orgId = "o2", name = "o2", role = null),
            ),
            hostKeyReconnect.orgs,
        )
        assertEquals(listOf("Acme", "o2", "Name Only", "Fallback Org"), hostKeyReconnect.organizations)
        assertEquals(1700000000000L, hostKeyReconnect.lastConfirmedAt)
        assertEquals("Session revoked", hostKeyReconnect.reason)

        assertNull(OrcaAccountOrg.parse(JSONObject("""{"name":"NoId"}""")))
        assertEquals(
            OrcaAccountOrg(orgId = "org-9", name = "Nine", role = null),
            OrcaAccountOrg.parse(JSONObject("""{"orgId":" org-9 ","name":" Nine ","role":"  "}""")),
        )

        val keychainSignedIn = OrcaAccountStatus.parse(
            JSONObject("""{"state":"signed-in","storage":{"kind":"os-keychain"}}"""),
        )!!
        assertFalse(keychainSignedIn.needsReconnect)
        assertFalse(keychainSignedIn.storageWarning)

        val unknownStorage = OrcaAccountStatus.parse(JSONObject("""{"state":"signed-out"}"""))!!
        assertFalse(unknownStorage.needsReconnect)
        assertFalse(unknownStorage.storageWarning)
    }

    // -----------------------------------------------------------------------
    // 7. terminal.agentStatus
    // -----------------------------------------------------------------------

    @Test
    fun terminalAgentStatusParsesWrappedAndDirectPayloads() {
        val wrapped = TerminalAgentStatus.parse(
            JSONObject("""{"agentStatus":{"handle":"term-1","isRunningAgent":true,"status":"working"}}"""),
        )!!
        assertEquals("term-1", wrapped.handle)
        assertTrue(wrapped.isRunningAgent)
        assertEquals("working", wrapped.status)

        val direct = TerminalAgentStatus.parse(
            JSONObject("""{"handle":"term-2","isRunningAgent":"true","status":null}"""),
        )!!
        assertEquals("term-2", direct.handle)
        assertFalse(direct.isRunningAgent)
        assertNull(direct.status)

        assertNull(TerminalAgentStatus.parse(JSONObject("""{"isRunningAgent":true}""")))
    }

    // -----------------------------------------------------------------------
    // 8. files.stat
    // -----------------------------------------------------------------------

    @Test
    fun fileStatInfoFormatsSizesAndPosixModeOctal() {
        assertNull(FileStatInfo.parse(JSONObject("""{"size":-1,"isDirectory":false}""")))
        assertNull(FileStatInfo.parse(JSONObject("""{"size":10,"isDirectory":"false"}""")))

        val bytes = FileStatInfo.parse(
            JSONObject("""{"size":512,"isDirectory":false,"mtime":1700000000123.5,"mode":33188,"ctime":1700000000000}"""),
        )!!
        assertEquals(512L, bytes.size)
        assertFalse(bytes.isDirectory)
        assertEquals("512 B", bytes.formattedSize)
        assertEquals("0644", bytes.modeOctal)
        assertEquals(1700000000123L, bytes.mtime)
        assertEquals(1700000000000L, bytes.ctime)

        assertEquals("1.5 KB", FileStatInfo(1536L, false).formattedSize)
        assertEquals("2.0 MB", FileStatInfo(2L * 1024L * 1024L, true).formattedSize)
        assertEquals("1.5 GB", FileStatInfo(3L * 1024L * 1024L * 512L, false).formattedSize)
        assertEquals("0755", FileStatInfo(0L, true, mode = 16877).modeOctal)
        assertNull(FileStatInfo(0L, false, mode = null).modeOctal)
    }

    // -----------------------------------------------------------------------
    // 9. settings.{getAgentLaunch,getTerminalQuickCommands}
    // -----------------------------------------------------------------------

    @Test
    fun settingsAgentLaunchAndQuickCommandsParseNestedAndScopedEntries() {
        val launch = AgentLaunchSettingsSummary.parse(
            JSONObject(
                """
                {
                  "settings": {
                    "defaultTuiAgent": "claude",
                    "permissionMode": "manual",
                    "autoPermissionMode": true,
                    "disabledTuiAgents": ["codex", " "]
                  }
                }
                """,
            ),
        )
        assertEquals("claude", launch.defaultAgent)
        assertEquals("manual", launch.permissionMode)
        assertTrue(launch.autoPermissionMode)
        assertEquals(listOf("codex"), launch.disabledAgents)

        val fallbackLaunch = AgentLaunchSettingsSummary.parse(
            JSONObject("""{"defaultAgent":"gemini","autoPermissionMode":"true"}"""),
        )
        assertEquals("gemini", fallbackLaunch.defaultAgent)
        assertFalse(fallbackLaunch.autoPermissionMode)

        val commands = TerminalQuickCommandSummary.parseList(
            JSONObject(
                """
                {
                  "terminalQuickCommands": [
                    { "id": "c1", "label": "Test", "command": "./gradlew test", "scope": { "type": "global" } },
                    { "id": "c2", "label": "Lint", "prompt": "Run lint", "scope": { "type": "repo", "repoId": "r1" } },
                    { "id": "c3", "label": "Build", "command": "make", "scope": "local" },
                    { "id": "c4", "label": "Missing command" }
                  ]
                }
                """,
            ),
        )
        assertEquals(
            listOf(
                TerminalQuickCommandSummary("c1", "Test", "./gradlew test", "global"),
                TerminalQuickCommandSummary("c2", "Lint", "Run lint", "repo:r1"),
                TerminalQuickCommandSummary("c3", "Build", "make", "local"),
            ),
            commands,
        )
    }

    // -----------------------------------------------------------------------
    // 10. ui.{getJiraQuickFilters,getJiraSavedFilters}
    // -----------------------------------------------------------------------

    @Test
    fun jiraQuickAndSavedFiltersValidateActiveSelection() {
        val quick = JiraQuickFilters.parse(JSONObject("""{"statuses":["In Progress"," ","Done",123]}"""))
        assertEquals(listOf("In Progress", "Done"), quick.statuses)

        val saved = JiraSavedFiltersResult.parse(
            JSONObject(
                """
                {
                  "filters": [
                    { "id": "f1", "name": "Mine", "jql": "assignee = currentUser()" },
                    { "id": "f2", "name": "Missing JQL" }
                  ],
                  "activeFilterId": "f1"
                }
                """,
            ),
        )
        assertEquals(listOf(JiraSavedFilterSummary("f1", "Mine", "assignee = currentUser()")), saved.filters)
        assertEquals("f1", saved.activeFilterId)

        val dangling = JiraSavedFiltersResult.parse(
            JSONObject(
                """
                {
                  "filters": [{ "id": "f1", "name": "Mine", "jql": "status = Open" }],
                  "activeFilterId": "deleted"
                }
                """,
            ),
        )
        assertNull(dangling.activeFilterId)
    }

    // -----------------------------------------------------------------------
    // 11. session.tabs.listAll
    // -----------------------------------------------------------------------

    @Test
    fun sessionTabsListAllResolvesActiveTabTitleKindAndAuthoritativeFlag() {
        val result = SessionTabsAllResult.parse(
            JSONObject(
                """
                {
                  "authoritative": true,
                  "snapshots": [
                    {
                      "worktree": "wt-1",
                      "activeTabId": "t2",
                      "activeTabType": "agent-session",
                      "tabs": [
                        { "id": "t1", "type": "terminal", "title": "zsh" },
                        { "id": "t2", "type": "agent-session", "title": "Claude" }
                      ]
                    },
                    {
                      "worktreeId": "wt-2",
                      "tabCount": 3,
                      "activeTabTitle": "README.md",
                      "activeTabKind": "markdown"
                    },
                    { "tabs": [] }
                  ]
                }
                """,
            ),
        )
        assertEquals(true, result.authoritative)
        assertEquals(
            listOf(
                SessionTabsAllSnapshot("wt-1", 2, "Claude", "agent-session"),
                SessionTabsAllSnapshot("wt-2", 3, "README.md", "markdown"),
            ),
            result.snapshots,
        )

        val nonAuth = SessionTabsAllResult.parse(JSONObject("""{"snapshots":[],"authoritative":"yes"}"""))
        assertNull(nonAuth.authoritative)
        assertTrue(nonAuth.snapshots.isEmpty())
    }
}
