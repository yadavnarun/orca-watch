package dev.orcawatch.orca

import java.math.BigDecimal
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round96ModelsTest {

    // -----------------------------------------------------------------------
    // 1. linkPreview.image
    // -----------------------------------------------------------------------

    @Test
    fun extractMarkdownHttpsImagesAcceptsOnlyValidUniqueHttpsUrlsWithinLimit() {
        val oversized = "https://example.com/${"a".repeat(2050)}.png"
        val markdown = """
            ![First](https://example.com/one.png)
            ![Duplicate](https://example.com/one.png "Ignored duplicate")
            ![Parens](https://example.com/img_(1).png "With title")
            ![Angled](<https://example.com/angled.webp>)
            ![Http](http://example.com/insecure.png)
            ![Js](javascript:alert(1))
            ![Data](data:image/png;base64,iVBORw0KGgo=)
            ![Relative](./local.png)
            ![Root](/static/logo.png)
            ![ProtocolRel](//cdn.example.com/x.png)
            ![Empty]()
            ![Blank](   )
            ![NoHost](https:///path.png)
            ![TooLong]($oversized)
            ![Control](https://example.com/bad${'\n'}line.png)
            ![Second](https://example.com/two.jpg)
            ![Third](https://example.com/three.png)
        """.trimIndent()

        val all = extractMarkdownHttpsImages(markdown)
        assertEquals(
            listOf(
                MarkdownImageLink("First", "https://example.com/one.png"),
                MarkdownImageLink("Parens", "https://example.com/img_(1).png"),
                MarkdownImageLink("Angled", "https://example.com/angled.webp"),
                MarkdownImageLink("Second", "https://example.com/two.jpg"),
                MarkdownImageLink("Third", "https://example.com/three.png"),
            ),
            all,
        )
        assertEquals(2, extractMarkdownHttpsImages(markdown, limit = 2).size)
        assertTrue(extractMarkdownHttpsImages(markdown, limit = 0).isEmpty())
        assertTrue(extractMarkdownHttpsImages("   ").isEmpty())
    }

    @Test
    fun linkPreviewImageResultChecksSafeRasterDataUrls() {
        val safe = LinkPreviewImageResult.parse(JSONObject("""{"dataUri":"data:image/png;base64,AAAA"}"""))
        assertEquals("data:image/png;base64,AAAA", safe.dataUri)
        assertTrue(safe.isSafeRaster)

        val svg = LinkPreviewImageResult.parse(JSONObject("""{"dataUri":"data:image/svg+xml;base64,PHN2Zz4="}"""))
        assertEquals("data:image/svg+xml;base64,PHN2Zz4=", svg.dataUri)
        assertFalse(svg.isSafeRaster)

        val https = LinkPreviewImageResult.parse(JSONObject("""{"dataUri":"https://example.com/a.png"}"""))
        assertFalse(https.isSafeRaster)

        val missing = LinkPreviewImageResult.parse(JSONObject("""{"dataUri":null}"""))
        assertNull(missing.dataUri)
        assertFalse(missing.isSafeRaster)
    }

    // -----------------------------------------------------------------------
    // 2. linear.mcpListIssues & linear.createProject
    // -----------------------------------------------------------------------

    @Test
    fun linearMcpListIssuesParsesNestedWorkspaceMetaAndErrors() {
        val result = LinearMcpListResult.parse(
            JSONObject(
                """
                {
                  "issues": [
                    {
                      "id": "i-1",
                      "identifier": "ENG-101",
                      "title": "Fix parser",
                      "state": { "name": "In Progress", "type": "started" },
                      "priority": 2,
                      "workspace": { "id": "ws-nested", "name": "Acme" },
                      "labels": ["bug"]
                    },
                    {
                      "id": "i-2",
                      "identifier": "ENG-102",
                      "title": "Keep explicit workspace",
                      "workspaceId": "ws-direct",
                      "workspace": { "id": "ws-other" }
                    },
                    { "id": "missing-identifier" }
                  ],
                  "meta": {
                    "hasMore": true,
                    "nextCursor": "cur-2",
                    "partial": true,
                    "workspaceErrors": [
                      { "workspace": { "name": "Beta" }, "code": "auth", "message": "Token expired" },
                      "Fallback error",
                      { "workspace": { "name": "NoMsg" } }
                    ]
                  }
                }
                """,
            ),
        )
        assertEquals(2, result.issues.size)
        assertEquals("ws-nested", result.issues[0].workspaceId)
        assertEquals("ws-direct", result.issues[1].workspaceId)
        assertTrue(result.hasMore)
        assertTrue(result.truncated)
        assertEquals("cur-2", result.nextCursor)
        assertTrue(result.partial)
        assertEquals(listOf("Beta: Token expired", "Fallback error"), result.workspaceErrors)

        val explicitNotTruncated = LinearMcpListResult.parse(
            JSONObject("""{"issues":[],"truncated":false,"meta":{"hasMore":true}}"""),
        )
        assertTrue(explicitNotTruncated.hasMore)
        assertFalse(explicitNotTruncated.truncated)
    }

    @Test
    fun linearMcpListIssuesParamsAreStrictAndBounded() {
        val params = linearMcpListIssuesParams(
            query = "  auth bug  ",
            priority = 2,
            orderBy = "updatedAt",
            cursor = "  c1 ",
            workspaceId = " ws-1 ",
            limit = 999,
        )
        assertEquals(setOf("limit", "query", "priority", "orderBy", "cursor", "workspaceId"), params.keySet())
        assertEquals(250, params.getInt("limit"))
        assertEquals("auth bug", params.getString("query"))
        assertEquals(2, params.getInt("priority"))
        assertEquals("updatedAt", params.getString("orderBy"))
        assertEquals("c1", params.getString("cursor"))
        assertEquals("ws-1", params.getString("workspaceId"))

        val sanitized = linearMcpListIssuesParams(
            query = "   ",
            priority = 9,
            orderBy = "title",
            cursor = "",
            workspaceId = " ",
            limit = 0,
        )
        assertEquals(setOf("limit"), sanitized.keySet())
        assertEquals(1, sanitized.getInt("limit"))

        val createdAt = linearMcpListIssuesParams(priority = 0, orderBy = "createdAt")
        assertEquals(0, createdAt.getInt("priority"))
        assertEquals("createdAt", createdAt.getString("orderBy"))
        assertEquals(25, createdAt.getInt("limit"))
    }

    @Test
    fun linearCreateProjectParsesSuccessAndFailure() {
        val ok = LinearCreateProjectResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "project": {
                    "id": "proj-1",
                    "name": "Watch v2",
                    "workspaceId": "ws-1",
                    "status": { "name": "Planned" }
                  }
                }
                """,
            ),
        )
        assertTrue(ok.ok)
        assertEquals("proj-1", ok.project?.id)
        assertEquals("Watch v2", ok.project?.name)
        assertEquals("Planned", ok.project?.status)
        assertNull(ok.error)

        val err = LinearCreateProjectResult.parse(
            JSONObject("""{"ok":false,"error":"Not connected to Linear"}"""),
        )
        assertFalse(err.ok)
        assertNull(err.project)
        assertEquals("Not connected to Linear", err.error)

        val objErr = LinearCreateProjectResult.parse(
            JSONObject("""{"ok":false,"error":{"message":"Permission denied"}}"""),
        )
        assertEquals("Permission denied", objErr.error)
    }

    // -----------------------------------------------------------------------
    // 3. settings.get
    // -----------------------------------------------------------------------

    @Test
    fun globalSettingsSummaryParsesWrappedAndDirectShapes() {
        val wrapped = GlobalSettingsSummary.parse(
            JSONObject(
                """
                {
                  "settings": {
                    "defaultTuiAgent": "claude",
                    "botsEnabled": true,
                    "terminalThemeDark": "Dracula",
                    "compactWorktreeCards": true,
                    "nativeChatResumeWorkOnRestart": false,
                    "botFollowUps": "steer",
                    "prAutoRefresh": "reduced",
                    "hostNotifications": {
                      "enabled": false,
                      "agentTaskComplete": false,
                      "terminalBell": true
                    },
                    "autoUpdate": true
                  },
                  "botsBlockedByTeam": true
                }
                """,
            ),
        )
        assertEquals("claude", wrapped.defaultAgent)
        assertEquals(true, wrapped.botsEnabled)
        assertTrue(wrapped.botsBlockedByTeam)
        assertEquals("Dracula", wrapped.theme)
        assertEquals(false, wrapped.notificationsEnabled)
        assertEquals(true, wrapped.autoUpdate)
        assertTrue(wrapped.compactWorktreeCards)
        assertFalse(wrapped.nativeChatResumeWorkOnRestart)
        assertEquals("steer", wrapped.botFollowUps)
        assertEquals("reduced", wrapped.prAutoRefresh)
        assertEquals(
            HostNotificationSettings(
                enabled = false,
                agentTaskComplete = false,
                agentNeedsInput = true,
                terminalBell = true,
            ),
            wrapped.hostNotifications,
        )

        val direct = GlobalSettingsSummary.parse(
            JSONObject(
                """
                {
                  "defaultAgent": "codex",
                  "botsEnabled": "yes",
                  "theme": "light",
                  "notificationsEnabled": true,
                  "autoUpdate": "false"
                }
                """,
            ),
        )
        assertEquals("codex", direct.defaultAgent)
        assertNull(direct.botsEnabled)
        assertFalse(direct.botsBlockedByTeam)
        assertEquals("light", direct.theme)
        assertEquals(true, direct.notificationsEnabled)
        assertNull(direct.autoUpdate)
        assertFalse(direct.compactWorktreeCards)
        assertTrue(direct.nativeChatResumeWorkOnRestart)
        assertNull(direct.botFollowUps)
        assertNull(direct.prAutoRefresh)
        assertNull(direct.hostNotifications)
    }

    // -----------------------------------------------------------------------
    // 4. ui.setJiraQuickFilters & ui.mutateJiraSavedFilters
    // -----------------------------------------------------------------------

    @Test
    fun jiraFilterParamBuildersStayStrictAndNeverEmitDelete() {
        val oversized = "s".repeat(129)
        val many = (1..60).map { "Status $it" }
        val params = jiraQuickFiltersParams(listOf("  To Do ", "", "In Progress", "To Do", oversized) + many)
        assertEquals(setOf("statuses"), params.keySet())
        val statuses = params.getJSONArray("statuses")
        assertEquals(50, statuses.length())
        assertEquals("To Do", statuses.getString(0))
        assertEquals("In Progress", statuses.getString(1))
        assertEquals("Status 1", statuses.getString(2))

        val select = jiraSelectSavedFilterParams("  flt-7  ")
        assertEquals(setOf("kind", "id"), select.keySet())
        assertEquals("select", select.getString("kind"))
        assertEquals("flt-7", select.getString("id"))

        val clearedBlank = jiraSelectSavedFilterParams("   ")
        assertEquals(setOf("kind", "id"), clearedBlank.keySet())
        assertEquals("select", clearedBlank.getString("kind"))
        assertTrue(clearedBlank.isNull("id"))

        val clearedNull = jiraSelectSavedFilterParams(null)
        assertEquals("select", clearedNull.getString("kind"))
        assertTrue(clearedNull.isNull("id"))
    }

    // -----------------------------------------------------------------------
    // 5. webhooks.sample
    // -----------------------------------------------------------------------

    @Test
    fun webhookSampleResultRequiresNonBlankCallId() {
        assertEquals("call-123", WebhookSampleResult.parse(JSONObject("""{"callId":" call-123 "}"""))?.callId)
        assertNull(WebhookSampleResult.parse(JSONObject("""{"callId":"  "}""")))
        assertNull(WebhookSampleResult.parse(JSONObject()))
    }

    // -----------------------------------------------------------------------
    // 6. github.prFileContents & github.project.*
    // -----------------------------------------------------------------------

    @Test
    fun prFileContentsAndCompactDiffHandleEmptyBinaryLargeAndCaps() {
        val parsed = PrFileContentsResult.parse(
            JSONObject(
                """
                {
                  "original": "",
                  "modified": "hello\n",
                  "originalIsBinary": false,
                  "modifiedIsBinary": true,
                  "originalTooLarge": false,
                  "modifiedTooLarge": true
                }
                """,
            ),
        )!!
        assertEquals("", parsed.original)
        assertEquals("hello\n", parsed.modified)
        assertFalse(parsed.originalIsBinary)
        assertTrue(parsed.modifiedIsBinary)
        assertFalse(parsed.originalTooLarge)
        assertTrue(parsed.modifiedTooLarge)

        assertNull(PrFileContentsResult.parse(JSONObject("""{"original":"a"}""")))
        assertNull(PrFileContentsResult.parse(JSONObject("""{"original":123,"modified":"b"}""")))

        assertTrue(buildCompactFileDiffLines("same\nline\n", "same\nline\n").isEmpty())
        assertTrue(buildCompactFileDiffLines("a", "b", maxLines = 0).isEmpty())

        val diff = buildCompactFileDiffLines(
            original = "h1\nh2\nh3\nold line\nt1\nt2\nt3\n",
            modified = "h1\nh2\nh3\nnew line\nt1\nt2\nt3\n",
            maxLines = 80,
        )
        assertEquals(
            listOf(
                "… 2 unchanged",
                " h3",
                "-old line",
                "+new line",
                " t1",
                "… 2 unchanged",
            ),
            diff,
        )

        val capped = buildCompactFileDiffLines(
            original = (1..20).joinToString("\n") { "old $it" },
            modified = (1..20).joinToString("\n") { "new $it" },
            maxLines = 4,
        )
        assertEquals(4, capped.size)
        assertTrue(capped.last().startsWith("… (+"))
    }

    @Test
    fun gitHubProjectsViewsTableAndWorkItemDetailsParseOrcaWireShapes() {
        val projects = GitHubProjectsResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "projects": [
                    {
                      "id": "p-1",
                      "owner": "acme",
                      "ownerType": "organization",
                      "host": "github.com",
                      "number": 7,
                      "title": "Roadmap",
                      "shortDescription": "Q1 goals",
                      "closed": false,
                      "itemCount": 12
                    },
                    { "id": "bad", "owner": "acme", "ownerType": "user", "number": 0, "title": "Bad" }
                  ],
                  "partialFailures": [
                    { "owner": "other-org", "message": "Timed out" },
                    { "owner": "*", "message": "Org list failed" },
                    "Raw failure"
                  ]
                }
                """,
            ),
        )
        assertTrue(projects.ok)
        assertEquals(1, projects.projects.size)
        assertEquals("Roadmap", projects.projects[0].title)
        assertEquals(12, projects.projects[0].itemCount)
        assertEquals(listOf("other-org: Timed out", "Org list failed", "Raw failure"), projects.partialFailures)

        val projectsErr = GitHubProjectsResult.parse(
            JSONObject("""{"ok":false,"error":{"type":"auth_required","message":"Sign in to GitHub"}}"""),
        )
        assertFalse(projectsErr.ok)
        assertEquals("Sign in to GitHub", projectsErr.error)

        val views = GitHubProjectViewsResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "views": [
                    { "id": "v-1", "number": 1, "name": "Backlog", "layout": "TABLE_LAYOUT" },
                    { "id": "v-missing-name" }
                  ]
                }
                """,
            ),
        )
        assertTrue(views.ok)
        assertEquals(1, views.views.size)
        assertEquals("Backlog", views.views[0].name)
        assertEquals("TABLE_LAYOUT", views.views[0].layout)

        val table = GitHubProjectTableResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "data": {
                    "project": { "host": "ghe.example.com" },
                    "totalCount": 3,
                    "rows": [
                      {
                        "id": "row-1",
                        "itemType": "PULL_REQUEST",
                        "content": {
                          "number": 42,
                          "title": "Add watch view",
                          "state": "OPEN",
                          "isDraft": true,
                          "repository": "acme/dartfish",
                          "labels": [{ "name": "wear", "color": "00ff00" }]
                        },
                        "fieldValuesByFieldId": {
                          "status": { "kind": "single-select", "name": "In Review" }
                        }
                      },
                      {
                        "id": "row-2",
                        "title": "Flat row",
                        "number": 9,
                        "type": "issue",
                        "state": "open",
                        "statusLabel": "Todo",
                        "owner": "acme",
                        "repo": "orca",
                        "host": "github.com",
                        "labels": ["bug"]
                      }
                    ]
                  }
                }
                """,
            ),
        )
        assertTrue(table.ok)
        assertEquals(3, table.totalCount)
        assertEquals(2, table.items.size)
        val nested = table.items[0]
        assertEquals("Add watch view", nested.title)
        assertEquals(42, nested.number)
        assertEquals("PULL_REQUEST", nested.type)
        assertTrue(nested.draft)
        assertEquals("In Review", nested.statusLabel)
        assertEquals("acme", nested.owner)
        assertEquals("dartfish", nested.repo)
        assertEquals("ghe.example.com", nested.host)
        assertEquals(listOf("wear"), nested.labels)
        assertEquals(mapOf("status" to "In Review"), nested.fieldValues)
        assertEquals("Todo", table.items[1].statusLabel)
        assertEquals("github.com", table.items[1].host)

        val tableWithSelectedView = GitHubProjectTableResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "data": {
                    "project": { "id": "PVT_1", "host": "github.com" },
                    "selectedView": {
                      "fields": [
                        { "id": "F_title", "name": "Title", "kind": "field", "dataType": "TITLE" },
                        {
                          "id": "F_status",
                          "name": "Status",
                          "kind": "single-select",
                          "dataType": "SINGLE_SELECT",
                          "options": [
                            { "id": "opt-todo", "name": "Todo", "color": "GRAY" },
                            { "id": "opt-ip", "name": "In Progress", "color": "YELLOW" }
                          ]
                        },
                        {
                          "id": "F_sprint",
                          "name": "Sprint",
                          "dataType": "ITERATION",
                          "iterations": [
                            { "id": "it-1", "title": "Sprint 1", "startDate": "2026-12-01", "duration": 14, "completed": false }
                          ]
                        },
                        {
                          "id": "F_missing_opts",
                          "name": "Priority",
                          "dataType": "SINGLE_SELECT"
                        },
                        {
                          "id": "F_empty_opts",
                          "name": "Area",
                          "kind": "single-select",
                          "options": []
                        }
                      ]
                    },
                    "rows": [
                      {
                        "id": "row-status",
                        "content": { "title": "Resolve opaque status id" },
                        "fieldValuesByFieldId": {
                          "F_status": { "kind": "single-select", "fieldId": "F_status", "optionId": "opt-ip", "name": "In Progress", "color": "YELLOW" },
                          "F_sprint": { "kind": "iteration", "fieldId": "F_sprint", "iterationId": "it-1", "title": "Sprint 1" },
                          "F_note": { "kind": "text", "fieldId": "F_note", "text": "Ship it" },
                          "F_pts": { "kind": "number", "fieldId": "F_pts", "number": 5.0 },
                          "F_due": { "kind": "date", "fieldId": "F_due", "date": "2026-12-31" },
                          "F_labels": { "kind": "labels", "fieldId": "F_labels", "labels": [{ "name": "wear" }] },
                          "F_users": { "kind": "users", "fieldId": "F_users", "users": [{ "login": "alice" }] }
                        }
                      }
                    ]
                  }
                }
                """,
            ),
        )
        assertEquals("PVT_1", tableWithSelectedView.projectId)
        assertEquals(
            listOf(
                GitHubProjectEditableField(
                    id = "F_status",
                    name = "Status",
                    kind = "single-select",
                    options = listOf(
                        GitHubProjectFieldOption("opt-todo", "Todo"),
                        GitHubProjectFieldOption("opt-ip", "In Progress"),
                    ),
                ),
                GitHubProjectEditableField(
                    id = "F_sprint",
                    name = "Sprint",
                    kind = "iteration",
                    options = listOf(GitHubProjectFieldOption("it-1", "Sprint 1")),
                ),
                GitHubProjectEditableField(
                    id = "F_empty_opts",
                    name = "Area",
                    kind = "single-select",
                    options = emptyList(),
                ),
            ),
            tableWithSelectedView.editableFields,
        )
        val statusRow = tableWithSelectedView.items.single()
        assertEquals("In Progress", statusRow.statusLabel)
        assertEquals(
            mapOf(
                "F_status" to "opt-ip",
                "F_sprint" to "it-1",
                "F_note" to "Ship it",
                "F_pts" to "5",
                "F_due" to "2026-12-31",
                "F_labels" to "wear",
                "F_users" to "alice",
            ),
            statusRow.fieldValues,
        )

        val directCompatRow = GitHubProjectItemRow.parseRow(
            JSONObject(
                """
                {
                  "id": "row-compat",
                  "title": "Compat row",
                  "fieldValuesByFieldId": {
                    "status": { "kind": "single-select", "name": "Done" }
                  }
                }
                """,
            ),
            defaultHost = "github.com",
        )!!
        assertEquals("Done", directCompatRow.statusLabel)

        val detail = GitHubProjectWorkItemDetailResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "details": {
                    "item": {
                      "number": 88,
                      "type": "pr",
                      "title": "Refactor models",
                      "state": "draft",
                      "author": "alice",
                      "labels": ["kotlin", { "name": "tests" }],
                      "url": "https://github.com/acme/dartfish/pull/88"
                    },
                    "body": "Summary text",
                    "assignees": ["bob", { "login": "carol" }],
                    "comments": [{ "id": 1 }, { "id": 2 }]
                  }
                }
                """,
            ),
        )
        assertTrue(detail.ok)
        val item = detail.details!!
        assertEquals(88, item.number)
        assertEquals("pr", item.type)
        assertEquals("Refactor models", item.title)
        assertEquals("draft", item.state)
        assertTrue(item.draft)
        assertEquals("alice", item.author)
        assertEquals("Summary text", item.body)
        assertEquals(listOf("kotlin", "tests"), item.labels)
        assertEquals(listOf("bob", "carol"), item.assignees)
        assertEquals(2, item.commentCount)
        assertTrue(item.comments.isEmpty())
        assertEquals("https://github.com/acme/dartfish/pull/88", item.url)
    }

    @Test
    fun gitHubProjectCommentAndWorkItemDetailParse64BitIdsAndCounts() {
        val commentId = 3_123_456_789L
        val detail = GitHubProjectWorkItemDetailResult.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "details": {
                    "item": {
                      "number": 91,
                      "type": "issue",
                      "title": "64-bit comment id"
                    },
                    "comments": [
                      {
                        "id": $commentId,
                        "author": "alice",
                        "body": "Looks great",
                        "createdAt": "2026-12-30T01:02:03Z",
                        "isBot": false
                      },
                      {
                        "id": 42,
                        "author": { "login": "dependabot[bot]", "__typename": "Bot" },
                        "body": "Bump dependency",
                        "createdAt": "   "
                      },
                      { "id": 0, "author": "zero", "body": "Rejected" },
                      { "id": -5, "author": "neg", "body": "Rejected" },
                      { "id": "3123456789", "author": "str", "body": "Rejected" },
                      { "id": true, "author": "bool", "body": "Rejected" },
                      { "id": 1.5, "author": "float", "body": "Rejected" },
                      { "id": 77, "author": "empty", "body": "   " }
                    ]
                  }
                }
                """,
            ),
        ).details!!

        assertEquals(
            listOf(
                GitHubProjectComment(
                    id = commentId,
                    author = "alice",
                    body = "Looks great",
                    createdAt = "2026-12-30T01:02:03Z",
                    isBot = false,
                ),
                GitHubProjectComment(
                    id = 42L,
                    author = "dependabot[bot]",
                    body = "Bump dependency",
                    createdAt = null,
                    isBot = true,
                ),
            ),
            detail.comments,
        )
        assertEquals(8, detail.commentCount)

        val noComments = GitHubProjectWorkItemDetail.parse(
            JSONObject("""{"number":5,"type":"issue","title":"Empty"}"""),
        )!!
        assertTrue(noComments.comments.isEmpty())
        assertEquals(0, noComments.commentCount)
    }

    // -----------------------------------------------------------------------
    // 7. repo.{baseRefDefault,sparsePresets}
    // -----------------------------------------------------------------------

    @Test
    fun repoBaseRefDefaultAndSparsePresetsParseFields() {
        val base = RepoBaseRefDefault.parse(
            JSONObject("""{"defaultBaseRef":"origin/main","remoteCount":2,"refusedWslDistro":"Ubuntu"}"""),
        )
        assertEquals("origin/main", base.defaultBaseRef)
        assertEquals(2, base.remoteCount)
        assertEquals("Ubuntu", base.refusedWslDistro)

        val defaults = RepoBaseRefDefault.parse(JSONObject("""{"defaultBaseRef":null,"remoteCount":-1}"""))
        assertNull(defaults.defaultBaseRef)
        assertEquals(0, defaults.remoteCount)
        assertNull(defaults.refusedWslDistro)

        val presets = RepoSparsePreset.parseList(
            JSONObject(
                """
                {
                  "presets": [
                    { "id": "sp-1", "repoId": "r-1", "name": "Wear", "directories": ["wear", " "] },
                    { "id": "sp-2", "name": "Missing repoId" }
                  ]
                }
                """,
            ),
        )
        assertEquals(1, presets.size)
        assertEquals("sp-1", presets[0].id)
        assertEquals("r-1", presets[0].repoId)
        assertEquals("Wear", presets[0].name)
        assertEquals(listOf("wear"), presets[0].directories)
    }

    // -----------------------------------------------------------------------
    // 8. worktree.{resolvePrBase,resolveMrBase}
    // -----------------------------------------------------------------------

    @Test
    fun worktreeResolvedBaseHandlesPushTargetObjectStringAndError() {
        val resolved = WorktreeResolvedBase.parse(
            JSONObject(
                """
                {
                  "baseBranch": "origin/feat",
                  "compareBaseRef": "origin/main",
                  "pushTarget": { "remoteName": "fork", "branchName": "feat" },
                  "headSha": "abc123",
                  "branchNameOverride": "feat",
                  "maintainerCanModify": false
                }
                """,
            ),
        )
        assertEquals("origin/feat", resolved.baseBranch)
        assertEquals("origin/main", resolved.compareBaseRef)
        assertEquals("fork/feat", resolved.pushTarget)
        assertEquals("abc123", resolved.headSha)
        assertEquals("feat", resolved.branchNameOverride)
        assertEquals(false, resolved.maintainerCanModify)
        assertNull(resolved.error)

        val stringTarget = WorktreeResolvedBase.parse(JSONObject("""{"pushTarget":"origin/dev"}"""))
        assertEquals("origin/dev", stringTarget.pushTarget)

        val failed = WorktreeResolvedBase.parse(JSONObject("""{"error":"Fetch failed"}"""))
        assertNull(failed.baseBranch)
        assertEquals("Fetch failed", failed.error)
    }

    // -----------------------------------------------------------------------
    // 9. mcpServers.{list,details,sessions.stale}
    // -----------------------------------------------------------------------

    @Test
    fun mcpServersListDetailsAndStaleParseAndMaskSecrets() {
        val list = McpServersListResult.parse(
            JSONObject(
                """
                {
                  "servers": [
                    {
                      "id": "srv-1",
                      "name": "Linear",
                      "transport": "http",
                      "remote": true,
                      "signIn": { "state": "signed-out" },
                      "agentsOff": ["pi", "amp"],
                      "sharedProcess": true,
                      "workspaces": { "later": true, "on": [], "off": ["repo-2"] }
                    },
                    {
                      "id": "srv-2",
                      "name": "Broken Key",
                      "transport": "http",
                      "keyMissing": true,
                      "signIn": { "state": "lost", "unreadable": true },
                      "workspaces": { "later": false, "on": ["repo-1"], "off": [] }
                    },
                    { "id": "srv-bad", "name": "Missing transport" }
                  ],
                  "agentFiles": {
                    "grok": true,
                    "cursor": false,
                    "droid": "yes",
                    "antigravity": true
                  },
                  "agentProblems": {
                    "claude": { "kind": "blocked", "detail": "Blocked" },
                    "codex": { "kind": "terminal-off", "detail": "Too old" }
                  }
                }
                """,
            ),
        )
        assertEquals(2, list.servers.size)
        assertEquals(2, list.agentProblemCount)
        assertEquals(mapOf("grok" to true, "cursor" to false, "antigravity" to true), list.agentFiles)
        assertTrue(list.servers[0].remote)
        assertTrue(list.servers[0].needsSignIn)
        assertEquals(2, list.servers[0].agentsOffCount)
        assertEquals(listOf("pi", "amp"), list.servers[0].agentsOff)
        assertTrue(list.servers[0].sharedProcess)
        assertEquals(McpServerWorkspaces(later = true, on = emptyList(), off = listOf("repo-2")), list.servers[0].workspaces)
        assertEquals(
            list.servers[0].workspaces,
            McpServerWorkspaces.parse(list.servers[0].workspaces!!.toJson()),
        )
        assertEquals("All except 1", list.servers[0].scope)

        assertTrue(list.servers[1].keyMissing)
        assertFalse(list.servers[1].needsSignIn)
        assertEquals(emptyList<String>(), list.servers[1].agentsOff)
        assertFalse(list.servers[1].sharedProcess)
        assertEquals(McpServerWorkspaces(later = false, on = listOf("repo-1"), off = emptyList()), list.servers[1].workspaces)
        assertEquals(
            list.servers[1].workspaces,
            McpServerWorkspaces.parse(list.servers[1].workspaces!!.toJson()),
        )
        assertEquals("1 workspace", list.servers[1].scope)
        assertNull(McpServerWorkspaces.parse(null))
        assertNull(McpServerWorkspaces.parse(JSONObject("""{"later":"true","on":[],"off":[]}""")))

        val httpDetails = McpServerDetails.parse(
            JSONObject(
                """
                {
                  "id": "srv-1",
                  "version": "v3",
                  "server": {
                    "name": "Linear",
                    "transport": "http",
                    "url": "https://mcp.linear.app",
                    "headers": [{ "key": "Authorization", "configured": true, "value": "secret" }]
                  }
                }
                """,
            ),
        )!!
        assertEquals("srv-1", httpDetails.id)
        assertEquals("v3", httpDetails.version)
        assertEquals("http", httpDetails.transport)
        assertEquals("https://mcp.linear.app", httpDetails.url)
        assertEquals(listOf(McpMaskedEntry("Authorization", true)), httpDetails.headers)

        val cmdDetails = McpServerDetails.parse(
            JSONObject(
                """
                {
                  "id": "srv-3",
                  "version": "v1",
                  "server": {
                    "name": "LocalTool",
                    "command": "npx",
                    "args": ["-y", "tool"],
                    "env": [{ "key": "API_KEY", "configured": true }]
                  }
                }
                """,
            ),
        )!!
        assertEquals("command", cmdDetails.transport)
        assertEquals("npx", cmdDetails.command)
        assertEquals(listOf("-y", "tool"), cmdDetails.args)
        assertEquals(listOf(McpMaskedEntry("API_KEY", true)), cmdDetails.env)

        assertNull(McpServerDetails.parse(JSONObject("""{"id":"srv-x","server":{"name":"NoTransport"}}""")))

        val stale = McpStaleSessionsSummary.parse(JSONObject("""{"count":5,"restartable":3,"busy":2}"""))
        assertEquals(5, stale.count)
        assertEquals(3, stale.restartable)
        assertEquals(2, stale.busy)
    }

    // -----------------------------------------------------------------------
    // 10. Add-on A: terminal.list, browser.profileList, speech.models.list
    // -----------------------------------------------------------------------

    @Test
    fun addonAModelsParseTerminalsBrowserProfilesAndSpeechModels() {
        val terminals = TerminalListResult.parse(
            JSONObject(
                """
                {
                  "terminals": [
                    {
                      "handle": "term-1",
                      "worktreeId": "wt-1",
                      "paneTitle": "Tests",
                      "worktreePath": "/repo",
                      "agentIdentity": { "name": "claude" },
                      "connected": true
                    },
                    {
                      "handle": "term-2",
                      "title": "Shell",
                      "cwd": "/tmp",
                      "isRunningAgent": false,
                      "orphaned": true
                    },
                    { "title": "Missing handle" }
                  ]
                }
                """,
            ),
        )
        assertEquals(2, terminals.terminals.size)
        assertEquals("term-1", terminals.terminals[0].handle)
        assertEquals("Tests", terminals.terminals[0].title)
        assertEquals("/repo", terminals.terminals[0].cwd)
        assertTrue(terminals.terminals[0].isRunningAgent)
        assertEquals("connected", terminals.terminals[0].status)
        assertEquals("orphaned", terminals.terminals[1].status)
        assertFalse(terminals.terminals[1].isRunningAgent)

        val profiles = BrowserProfileListResult.parse(
            JSONObject(
                """
                {
                  "profiles": [
                    { "id": "default", "label": "Default" },
                    { "id": "work", "label": "Work" }
                  ],
                  "defaultProfileId": "work",
                  "executorRuntimeId": "rt-1"
                }
                """,
            ),
        )
        assertEquals("work", profiles.defaultProfileId)
        assertEquals("rt-1", profiles.executorRuntimeId)
        assertFalse(profiles.profiles[0].isDefault)
        assertTrue(profiles.profiles[1].isDefault)
        assertEquals("Work", profiles.profiles[1].name)

        val fallbackDefault = BrowserProfileListResult.parse(
            JSONObject("""{"profiles":[{"id":"default","name":"Built-in"}]}"""),
        )
        assertTrue(fallbackDefault.profiles[0].isDefault)

        val speechReady = SpeechModelsListResult.parse(
            JSONObject(
                """
                {
                  "enabled": true,
                  "dictationMode": "hold",
                  "selectedModelId": "whisper-small",
                  "models": [
                    { "id": "whisper-small", "label": "Small", "status": "ready", "sizeBytes": 1572864 },
                    { "id": "whisper-large", "label": "Large", "status": "not-downloaded", "sizeBytes": 2048 }
                  ]
                }
                """,
            ),
        )
        assertTrue(speechReady.ready)
        assertEquals(true, speechReady.enabled)
        assertEquals("hold", speechReady.dictationMode)
        assertEquals("whisper-small", speechReady.selectedModelId)
        assertEquals(2, speechReady.models.size)
        assertTrue(speechReady.models[0].installed)
        assertEquals("1.5 MB", speechReady.models[0].sizeLabel)
        assertFalse(speechReady.models[1].installed)
        assertEquals("2.0 KB", speechReady.models[1].sizeLabel)

        val speechNotReady = SpeechModelsListResult.parse(
            JSONObject(
                """
                {
                  "enabled": true,
                  "selectedModelId": "whisper-large",
                  "models": [
                    { "id": "whisper-small", "label": "Small", "status": "ready" },
                    { "id": "whisper-large", "label": "Large", "status": "downloading" }
                  ]
                }
                """,
            ),
        )
        assertFalse(speechNotReady.ready)
        assertEquals(true, speechNotReady.enabled)
        assertNull(speechNotReady.dictationMode)
        assertEquals("whisper-large", speechNotReady.selectedModelId)

        val speechLegacy = SpeechModelsListResult.parse(
            JSONObject(
                """
                {
                  "models": [
                    { "id": "whisper-small", "label": "Small", "installed": true }
                  ]
                }
                """,
            ),
        )
        assertTrue(speechLegacy.ready)
        assertNull(speechLegacy.enabled)
        assertNull(speechLegacy.dictationMode)
        assertNull(speechLegacy.selectedModelId)

        val speechMalformed = SpeechModelsListResult.parse(
            JSONObject("""{"enabled":"true","dictationMode":"   ","selectedModelId":""}"""),
        )
        assertFalse(speechMalformed.ready)
        assertNull(speechMalformed.enabled)
        assertNull(speechMalformed.dictationMode)
        assertNull(speechMalformed.selectedModelId)
    }

    @Test
    fun terminalListRowTrimsIncarnationIdAndNullsMissingBlankOrNullValues() {
        assertEquals(
            "inc_42",
            TerminalListRow.parse(JSONObject().put("handle", "term-1").put("incarnationId", "  inc_42  "))?.incarnationId,
        )
        assertNull(TerminalListRow.parse(JSONObject().put("handle", "term-2"))?.incarnationId)
        assertNull(TerminalListRow.parse(JSONObject().put("handle", "term-3").put("incarnationId", "   "))?.incarnationId)
        assertNull(TerminalListRow.parse(JSONObject().put("handle", "term-4").put("incarnationId", JSONObject.NULL))?.incarnationId)
    }

    @Test
    fun exactNonNegativeLongAndTimestampRejectOverflowAndFractionalValues() {
        val overMaxBig = BigDecimal("9223372036854775808")
        val overMaxDouble = 9223372036854775808.0
        val maxLong = Long.MAX_VALUE

        // Round95Models: FileStatInfo.parse (optionalNonNegativeLong + optionalNonNegativeTimestamp).
        assertNull(FileStatInfo.parse(JSONObject().put("isDirectory", false).put("size", overMaxBig)))
        assertNull(FileStatInfo.parse(JSONObject().put("isDirectory", false).put("size", overMaxDouble)))
        assertEquals(maxLong, FileStatInfo.parse(JSONObject().put("isDirectory", false).put("size", maxLong))?.size)
        // `files.stat` emits Node.js `mtimeMs`/`ctimeMs` floats (src/main/runtime/files/file-access.ts:212),
        // so `optionalNonNegativeTimestamp` truncates finite non-negative fractional epoch ms while rejecting negative and >= 2^63 values.
        val statTimestamps = FileStatInfo.parse(
            JSONObject()
                .put("isDirectory", false)
                .put("size", 0L)
                .put("mtime", 1234.9)
                .put("ctime", maxLong),
        )!!
        assertEquals(1234L, statTimestamps.mtime)
        assertEquals(maxLong, statTimestamps.ctime)
        assertNull(FileStatInfo.parse(JSONObject().put("isDirectory", false).put("size", 0L).put("mtime", -1.0))?.mtime)
        assertNull(FileStatInfo.parse(JSONObject().put("isDirectory", false).put("size", 0L).put("mtime", overMaxBig))?.mtime)
        assertNull(FileStatInfo.parse(JSONObject().put("isDirectory", false).put("size", 0L).put("mtime", overMaxDouble))?.mtime)

        // Round96Models: GitHubProjectComment.parse (exactNonNegativeLongOrNull).
        assertNull(GitHubProjectComment.parse(JSONObject().put("id", overMaxBig).put("body", "hi")))
        assertNull(GitHubProjectComment.parse(JSONObject().put("id", overMaxDouble).put("body", "hi")))
        assertNull(GitHubProjectComment.parse(JSONObject().put("id", BigDecimal("1234.9")).put("body", "hi")))
        assertEquals(maxLong, GitHubProjectComment.parse(JSONObject().put("id", maxLong).put("body", "hi"))?.id)

        // Round97Models: TerminalAutoRestoreFit.parse (exactNonNegativeLongOrNull).
        assertNull(TerminalAutoRestoreFit.parse(JSONObject().put("ms", overMaxBig)).ms)
        assertNull(TerminalAutoRestoreFit.parse(JSONObject().put("ms", overMaxDouble)).ms)
        assertNull(TerminalAutoRestoreFit.parse(JSONObject().put("ms", BigDecimal("1234.9"))).ms)
        assertEquals(maxLong, TerminalAutoRestoreFit.parse(JSONObject().put("ms", maxLong)).ms)
    }

    private fun JSONObject.keySet(): Set<String> = buildSet {
        val iterator = keys()
        while (iterator.hasNext()) {
            add(iterator.next())
        }
    }
}
