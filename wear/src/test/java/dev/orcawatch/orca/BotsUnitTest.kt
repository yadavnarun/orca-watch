package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotsUnitTest {
    private val local = Host(null, "")
    private val remote = Host("runtime:other", "other-mac")

    @Test
    fun parsesProjectBranchesAndSkipsFloatingOrBotRows() {
        val row = JSONObject()
            .put("worktreeId", "w1")
            .put("repo", "galaxy-watch")
            .put("branch", "refs/heads/galaxy-watch4-custom-os")
            .put("displayName", "Galaxy watch4 custom os")
            .put("isPinned", true)
            .put("linkedLinearIssue", "ENG-142")
            .put("lastOutputAt", 100L)
        val project = Project.parse(row, local, emptyList())!!
        assertEquals("galaxy-watch", project.detail)
        assertTrue(project.pinned)
        assertEquals("ENG-142", project.issueTag)

        val ghIssue = Project.parse(
            JSONObject().put("worktreeId", "w9").put("repo", "shop").put("displayName", "Shop").put("linkedIssue", 18),
            local,
            emptyList(),
        )!!
        assertEquals("Issue #18", ghIssue.issueTag)

        val diffBranch = Project.parse(row.put("branch", "refs/heads/fix-audio"), remote, emptyList())!!
        assertEquals("galaxy-watch · fix-audio · other-mac", diffBranch.detail)

        assertNull(Project.parse(JSONObject().put("worktreeId", "global-floating-terminal"), local, emptyList()))
        assertNull(Project.parse(JSONObject().put("worktreeId", "w2").put("botHome", true), local, emptyList()))
        assertNull(Project.parse(JSONObject().put("worktreeId", "w3").put("isArchived", true), local, emptyList()))
    }

    @Test
    fun parsesReposSkippingFoldersAndOtherRuntimes() {
        val git = Project.parseRepo(JSONObject().put("id", "r1").put("displayName", "shop").put("kind", "git"), local)!!
        assertTrue(git.createInRepo)
        assertEquals("New workspace", git.detail)
        assertNull(Project.parseRepo(JSONObject().put("id", "r2").put("kind", "folder"), local))
        assertNull(Project.parseRepo(JSONObject().put("id", "r3").put("executionHostId", "runtime:other"), local))
    }

    @Test
    fun computesCompactDiffPreviews() {
        val lines = DiffPreview.compute(
            listOf("a", "b", "c", "d", "e"),
            listOf("a", "b", "C", "X", "d", "e"),
        )
        assertEquals(listOf(DiffLine(' ', "b"), DiffLine('-', "c"), DiffLine('+', "C"), DiffLine('+', "X"), DiffLine(' ', "d")), lines)

        val (binLines, binNote) = DiffPreview.fromResult(JSONObject().put("kind", "binary"))
        assertTrue(binLines.isEmpty())
        assertTrue(binNote!!.contains("Binary"))

        val (bigLines, bigNote) = DiffPreview.fromResult(JSONObject().put("tooLarge", true))
        assertTrue(bigLines.isEmpty())
        assertTrue(bigNote!!.contains("Too large"))
    }

    @Test
    fun parsesGitSummaryAndRespectsReadErrors() {
        assertNull(GitSummary.parse(JSONObject().put("readError", "not a git repo")))
        val summary = GitSummary.parse(
            JSONObject()
                .put("didHitLimit", true)
                .put("statusLength", 120)
                .put("upstreamStatus", JSONObject().put("hasUpstream", true).put("ahead", 3).put("behind", 1))
                .put(
                    "entries",
                    JSONArray()
                        .put(JSONObject().put("path", "a/Foo.kt").put("status", "modified").put("area", "staged").put("added", 5).put("removed", 2))
                        .put(JSONObject().put("path", "a/Foo.kt").put("status", "modified").put("area", "unstaged").put("added", 1).put("removed", 0)),
                ),
        )!!
        assertEquals(120, summary.count)
        assertEquals("+6 −2 ↑3 ↓1", summary.lineStats)
        assertEquals(1, summary.files.size)
        assertTrue(summary.files.single().staged)
    }

    @Test
    fun filtersClosedOrUnactionableWorkerApprovals() {
        val open = JSONObject()
            .put("worker", JSONObject().put("label", "Fix login"))
            .put(
                "approval",
                JSONObject()
                    .put("approvalId", "a1")
                    .put("state", "open")
                    .put("worker", JSONObject().put("dispatchId", "d1"))
                    .put("summary", JSONObject().put("title", "Run tests").put("detail", "./gradlew test"))
                    .put("allowedActions", JSONArray().put("allow").put("deny")),
            )
        val parsed = WorkerApproval.parse(open)!!
        assertEquals("Fix login", parsed.workerName)
        assertTrue(parsed.canAllow && parsed.canDeny)

        open.getJSONObject("approval").put("state", "answered")
        assertNull(WorkerApproval.parse(open))
    }

    @Test
    fun retainsDeeperChatHistoryWhenRequested() {
        val state = ChatState()
        val items = JSONArray()
        for (i in 1..12) {
            items.put(
                JSONObject()
                    .put("itemId", "m$i")
                    .put("sequence", i)
                    .put(
                        "body",
                        JSONObject()
                            .put("kind", "message")
                            .put("role", if (i % 2 == 1) "user" else "assistant")
                            .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", "msg $i"))),
                    ),
            )
        }
        state.apply(JSONObject().put("type", "snapshot").put("fence", 1).put("page", JSONObject().put("items", items)))
        assertEquals(6, state.lines("Watch").size)
        assertEquals(12, state.lines("Watch", limit = 40).size)
        assertFalse(state.lines("Watch", limit = 40).first().text == "msg 7")
        assertEquals("msg 1", state.lines("Watch", limit = 40).first().text)
    }

    @Test
    fun parsesUpNextSuggestionsWithSourceLabelsAndNewBadge() {
        val raw = JSONObject()
            .put("id", "s1")
            .put("title", "Check PR")
            .put("why", "Ready to merge")
            .put("ask", "Review and merge PR #1")
            .put("source", "github")
            .put("createdAt", 200L)
        val fresh = Suggestion.parse(raw, seenAt = 100L)!!
        assertEquals("GitHub", fresh.sourceLabel)
        assertTrue(fresh.isNew)
        val seen = Suggestion.parse(raw, seenAt = 300L)!!
        assertFalse(seen.isNew)
    }

    @Test
    fun parsesAutomationRunsWaitingFailureAndFoldedOccurrences() {
        val failed = AutomationRun.parse(
            JSONObject()
                .put("id", "r1")
                .put("status", "dispatch_failed")
                .put("trigger", "scheduled")
                .put("scheduledFor", 1000L)
                .put("occurrenceCount", 3)
                .put("lastOccurrenceAt", 5000L)
                .put("error", "API timed out"),
        )!!
        assertEquals("Failed", failed.statusLabel)
        assertTrue(failed.failed)
        assertEquals(5000L, failed.at)
        assertEquals(3, failed.occurrenceCount)
        assertEquals("API timed out", failed.snippet)

        val waiting = AutomationRun.parse(
            JSONObject()
                .put("id", "r2")
                .put("status", "dispatched")
                .put("trigger", "manual")
                .put("dispatchedAt", 2000L)
                .put("chatSessionId", "s-1")
                .put("waiting", JSONObject().put("on", "permission").put("since", 2100L).put("what", "Run deploy")),
        )!!
        assertTrue(waiting.needsYou)
        assertEquals("Needs approval", waiting.statusLabel)
        assertEquals("Run deploy", waiting.snippet)
        assertEquals("s-1", waiting.chatSessionId)
    }

    @Test
    fun parsesLinearIssueAndComments() {
        val issue = LinearIssue.parse(
            JSONObject()
                .put("id", "lin-142")
                .put("workspaceId", "lw-1")
                .put("identifier", "ENG-142")
                .put("title", "Polish checkout flow")
                .put("state", JSONObject().put("name", "In Progress").put("type", "started"))
                .put("priority", 2)
                .put("assignee", JSONObject().put("displayName", "Narun"))
                .put("labels", JSONArray().put("checkout")),
        )!!
        assertEquals("ENG-142", issue.identifier)
        assertEquals("High", issue.priorityLabel)
        assertEquals("Narun", issue.assignee)
        assertFalse(issue.isClosed)
        assertEquals(listOf("checkout"), issue.labels)

        val comment = LinearComment.parse(
            JSONObject()
                .put("id", "lc-1")
                .put("body", "Looks good")
                .put("user", JSONObject().put("displayName", "Alice")),
        )!!
        assertEquals("Alice", comment.author)
        assertEquals("Looks good", comment.body)

        val states = listOf(
            LinearWorkflowState.parse(JSONObject().put("id", "s3").put("name", "Done").put("type", "completed").put("position", 3.0))!!,
            LinearWorkflowState.parse(JSONObject().put("id", "s1").put("name", "Todo").put("type", "unstarted").put("position", 0.0))!!,
            LinearWorkflowState.parse(JSONObject().put("id", "s2").put("name", "In Progress").put("type", "started").put("position", 1.0))!!,
        ).sortedWith(compareBy<LinearWorkflowState> { it.sortOrder }.thenBy { it.position })
        assertEquals(listOf("Todo", "In Progress", "Done"), states.map { it.name })

        val team = LinearTeam.parse(JSONObject().put("id", "t-eng").put("name", "Engineering").put("key", "ENG").put("workspaceId", "lw-1"))!!
        assertEquals("ENG", team.key)
        assertEquals("lw-1", team.workspaceId)
    }

    @Test
    fun parsesBotMemoryChangesAndStripsBulletPrefix() {
        val added = MemoryChange.parse(
            JSONObject()
                .put("id", "m1")
                .put("at", 5000L)
                .put("by", JSONObject().put("kind", "owner"))
                .put("chat", JSONObject.NULL)
                .put("undoable", true)
                .put("change", JSONObject().put("added", JSONArray().put(JSONObject().put("line", "- Never deploy on Fridays"))).put("removed", JSONArray())),
        )!!
        assertEquals("You", added.byLabel)
        assertEquals("Never deploy on Fridays", added.summary)
        assertTrue(added.isAddition)
        assertTrue(added.undoable)

        val removed = MemoryChange.parse(
            JSONObject()
                .put("id", "m2")
                .put("at", 6000L)
                .put("by", JSONObject().put("kind", "tidy-up"))
                .put("undoable", false)
                .put("change", JSONObject().put("added", JSONArray()).put("removed", JSONArray().put(JSONObject().put("line", "* Old staging URL")))),
        )!!
        assertEquals("Tidy-up", removed.byLabel)
        assertEquals("Forgot: Old staging URL", removed.summary)
        assertTrue(removed.isRemoval)

        val tidy = TidyUpStatus.parse(
            JSONObject().put(
                "tidyUp",
                JSONObject()
                    .put("setting", JSONObject().put("on", true).put("every", "night").put("at", "03:00"))
                    .put("running", false)
                    .put(
                        "last",
                        JSONObject()
                            .put("at", 4000L)
                            .put("rowId", "r-1")
                            .put("learned", JSONArray().put("Fact A").put("Fact B"))
                            .put("replaced", JSONArray())
                            .put("moved", 0)
                            .put("merged", 1)
                            .put("undone", false),
                    ),
            ),
        )!!
        assertEquals("Nightly at 03:00", tidy.scheduleLabel)
        assertEquals("2 learned · 1 merged", tidy.lastSummary)
        assertEquals("r-1", tidy.lastRowId)
        assertFalse(tidy.lastUndone)

        val tools = BotToolsView.parse(
            JSONObject()
                .put("agent", "claude")
                .put("hostMcpServers", true)
                .put("own", JSONArray().put(JSONObject().put("name", "github").put("detail", "https://mcp.example").put("remote", true)))
                .put("inherited", JSONArray().put(JSONObject().put("name", "playwright").put("plugin", true))),
        )
        assertEquals(listOf("github"), tools.own.map { it.name })
        assertEquals(listOf("playwright" to "Plugin"), tools.inherited.map { it.name to it.detail })
        assertEquals(true, tools.hostMcpServers)

        val lost = BotToolProblem.parse(JSONObject().put("kind", "sign-in").put("reason", "lost-login").put("detail", "raw"))
        assertEquals("Saved sign-in or key is missing", lost.message)

        val group = BotGroup.parse(
            JSONObject()
                .put("id", "g1")
                .put("name", "Launch squad")
                .put("revision", 2)
                .put("members", JSONArray().put(JSONObject().put("botId", "b1")).put(JSONObject().put("botId", "b2")))
                .put("remoteMembers", JSONArray().put(JSONObject().put("botId", "b3").put("name", "MacMini")))
                .put(
                    "threads",
                    JSONArray()
                        .put(JSONObject().put("id", "t1").put("title", "Old").put("createdAt", 100L))
                        .put(JSONObject().put("id", "t2").put("title", "Newer").put("createdAt", 200L)),
                )
                .put("replyMode", JSONObject().put("kind", "mentions"))
                .put("latest", JSONObject().put("authorName", "Busy bot").put("text", "Ready").put("at", 1000L)),
        )!!
        assertEquals("Launch squad", group.name)
        assertEquals(3, group.memberCount)
        assertEquals("Ready", group.latestText)
        assertEquals("Only when @mentioned", group.replyModeLabel)
        assertEquals(listOf("t2" to "Newer", "t1" to "Old"), group.threads.map { it.id to it.title })

        val transcript = GroupTranscript.parse(
            JSONObject().put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("author", JSONObject().put("kind", "owner"))
                        .put("text", "Status?")
                        .put(
                            "turns",
                            JSONArray()
                                .put(JSONObject().put("botName", "Watch").put("reply", "Green").put("outcome", "completed"))
                                .put(JSONObject().put("botName", "Helper").put("answer", "Peer answer").put("outcome", "completed"))
                                .put(JSONObject().put("botName", "Busy bot")),
                        )
                        .put(
                            "remoteAsks",
                            JSONArray()
                                .put(JSONObject().put("name", "RemoteBot").put("state", "sent").put("reply", JSONObject().put("kind", "answer").put("text", "Remote OK")))
                                .put(JSONObject().put("name", "SlowRemote").put("computer", "Studio").put("state", "sent")),
                        ),
                ),
            ),
        )
        assertTrue(transcript.anyWorking)
        assertEquals(
            listOf(
                "You" to "Status?",
                "Watch" to "Green",
                "Helper" to "Peer answer",
                "Busy bot" to "Working…",
                "RemoteBot" to "Remote OK",
                "SlowRemote" to "Asking on Studio…",
            ),
            transcript.lines.map { it.author to it.text },
        )

        val host = Host(null, "Mac")
        val vs = VaultSession.parse(
            JSONObject()
                .put("sessionId", "s-1")
                .put("agent", "claude")
                .put("title", "Fix tax")
                .put("cwd", "/Users/dev/shop")
                .put("branch", "fix/tax")
                .put("model", "claude-sonnet-4-6")
                .put("messageCount", 12)
                .put("updatedAt", "2026-12-29T10:00:00.000Z")
                .put("structuredSession", JSONObject().put("sessionId", "s-1").put("workspaceId", "w-1"))
                .put(
                    "previewMessages",
                    JSONArray()
                        .put(JSONObject().put("role", "user").put("text", "Fix rounding"))
                        .put(JSONObject().put("role", "tool").put("text", "ignored tool output"))
                        .put(JSONObject().put("role", "assistant").put("text", "Done")),
                ),
            host,
        )!!
        assertEquals("Claude", vs.agentName)
        assertEquals("shop", vs.folder)
        assertEquals("s-1", vs.structuredSessionId)
        assertEquals(listOf("user" to "Fix rounding", "assistant" to "Done"), vs.preview.map { it.role to it.text })

        val hit = VaultSession.parseHit(
            JSONObject()
                .put("sessionId", "s-2")
                .put("agent", "codex")
                .put("title", "Health check")
                .put("cwd", "/Users/dev/api")
                .put("messageCount", 4)
                .put("evidence", JSONObject().put("snippet", "Added /healthz")),
            host,
        )!!
        assertEquals("Codex", hit.agentName)
        assertEquals("api", hit.folder)
        assertEquals("Added /healthz", hit.snippet)

        val hook = BotWebhook.parse(
            JSONObject()
                .put("hookId", "wh_1234567890abcdef")
                .put("automationName", "Stripe billing events")
                .put("state", "live")
                .put("adapter", "stripe")
                .put("host", "online")
                .put("pendingCalls", 2)
                .put("lastCall", JSONObject().put("at", 5000L).put("state", "completed").put("signatureValid", true)),
        )!!
        assertEquals("Live", hook.stateLabel)
        assertEquals("Stripe", hook.adapterLabel)
        assertEquals(2, hook.pendingCalls)
        assertFalse(hook.isPaused)

        val callRow = WebhookCall.parse(
            JSONObject()
                .put("kind", "call")
                .put("receivedAt", 5000L)
                .put("state", "failed")
                .put("runNumber", 13)
                .put("reason", "Timed out"),
        )!!
        assertEquals("Failed #13", callRow.headline)
        assertEquals("Timed out", callRow.reason)

        val refusedRow = WebhookCall.parse(
            JSONObject()
                .put("kind", "refused")
                .put("minute", 4000L)
                .put("count", 3),
        )!!
        assertEquals("3 refused", refusedRow.headline)

        val ar = AccessRequest.parse(
            JSONObject()
                .put("requestId", "ar-1")
                .put("botId", "b1")
                .put("source", "slack")
                .put("workspaceName", "Acme HQ")
                .put("requester", JSONObject().put("id", "u1").put("name", "Maya Patel").put("handle", "@maya").put("detail", "maya@acme.com"))
                .put("createdAt", 1000L)
                .put("expiresAt", 9000L),
        )!!
        assertEquals("Slack", ar.sourceLabel)
        assertEquals("Maya Patel", ar.requesterName)
        assertEquals("@maya", ar.requesterHandle)
        assertEquals("Acme HQ", ar.workspaceName)

        val jira = JiraIssue.parse(
            JSONObject()
                .put("id", "j-1")
                .put("key", "OPS-204")
                .put("title", "Investigate latency")
                .put("description", "P95 spiked")
                .put("status", JSONObject().put("name", "In Progress").put("categoryKey", "indeterminate"))
                .put("priority", JSONObject().put("name", "High"))
                .put("issueType", JSONObject().put("name", "Bug"))
                .put("assignee", JSONObject().put("displayName", "Arun"))
                .put("sprint", "Sprint 42")
                .put("labels", JSONArray().put("perf"))
                .put("siteId", "site-1"),
        )!!
        assertEquals("OPS-204", jira.key)
        assertEquals("In Progress", jira.status)
        assertEquals("High", jira.priority)
        assertEquals(listOf("perf"), jira.labels)
        assertFalse(jira.isClosed)

        val jc = JiraComment.parse(
            JSONObject()
                .put("id", "jc-1")
                .put("body", "Fixed pool warmup")
                .put("user", JSONObject().put("displayName", "Priya")),
        )!!
        assertEquals("Priya", jc.author)
        assertEquals("Fixed pool warmup", jc.body)

        val actWorker = ActivityRow.parse(
            JSONObject()
                .put("kind", "worker")
                .put("key", "w1")
                .put("title", "Verify tax")
                .put("dot", "working")
                .put("origin", JSONObject().put("kind", "thread").put("source", "slack"))
                .put("tool", JSONObject().put("name", "Bash").put("input", "npm test")),
        )!!
        assertEquals("Verify tax", actWorker.title)
        assertEquals("working", actWorker.dot)
        assertTrue(actWorker.detail!!.contains("Slack thread"))

        val actRun = ActivityRow.parse(
            JSONObject()
                .put("kind", "run")
                .put("key", "r1")
                .put("automationName", "Nightly sync")
                .put("status", "dispatch_failed")
                .put("dot", "failed")
                .put("at", 5000L),
        )!!
        assertEquals("Nightly sync", actRun.title)
        assertEquals("Failed to start", actRun.detail)
        assertEquals(5000L, actRun.at)

        val actThread = ActivityRow.parse(
            JSONObject()
                .put("kind", "thread")
                .put("key", "t1")
                .put("title", "#releases")
                .put("source", "linear")
                .put("dot", "working"),
        )!!
        assertEquals("#releases", actThread.title)
        assertEquals("Linear", actThread.detail)

        val la = LookAround.parse(JSONObject().put("on", true).put("every", "twice-daily").put("weekdaysOnly", false).put("focus", "Failing CI"))
        assertEquals("Twice a day · Every day", la.summary)
        assertEquals("Failing CI", la.focus)
        assertEquals("Off", LookAround(on = false).summary)
        assertEquals("Using a tool", step("mcp__", null))
        assertEquals(1, JSONArray().put(JSONObject.NULL).put(JSONObject().put("k", "v")).objects().size)

        val md = """
            # Memory
            - One line per fact, newest first. Longer notes go in memory/<topic>.md.
            - 2026-12-28 Always run unit tests
            - 2026-12-27 Deploy freeze Fridays · from: Slack
            ```
            - not a fact inside code fence
            ```
            * Plain bullet fact
        """.trimIndent()
        val parsedFacts = MemoryFact.parseAll(md)
        assertEquals(
            listOf(
                MemoryFact("Always run unit tests", "2026-12-28", null),
                MemoryFact("Deploy freeze Fridays", "2026-12-27", "Slack"),
                MemoryFact("Plain bullet fact", null, null),
            ),
            parsedFacts,
        )
    }

    @Test
    fun parsesDirItemsAndFilePreviewsWithTruncationAndBinaryFlags() {
        val dir = DirItem.parse(JSONObject().put("name", "src").put("isDirectory", true))!!
        assertTrue(dir.isDirectory)
        assertEquals("src", dir.name)

        val longText = (1..100).joinToString("\n") { "line $it" }
        val preview = FilePreview.parse(JSONObject().put("content", longText).put("isBinary", false))
        assertFalse(preview.isBinary)
        assertTrue(preview.truncated)
        assertTrue(preview.text!!.startsWith("line 1\n"))
        assertFalse("line 90" in preview.text)

        val bin = FilePreview.parse(JSONObject().put("content", "").put("isBinary", true))
        assertTrue(bin.isBinary)
        assertNull(bin.text)
        assertNull(bin.imageBase64)

        val match = FileMatch.parse(JSONObject().put("relativePath", "src/tax.ts").put("basename", "tax.ts").put("kind", "text"))!!
        assertEquals("src", match.parent)
        assertEquals("tax.ts", match.basename)
        assertFalse(match.isBinary)

        val focused = FilePreview.parse(JSONObject().put("content", longText).put("isBinary", false), focusLine = 55)
        assertTrue(focused.truncated)
        assertEquals(21, focused.startLine)
        assertTrue("line 55" in focused.text!!)

        val codeHits = CodeMatch.parseAll(
            JSONObject().put(
                "files",
                JSONArray().put(
                    JSONObject()
                        .put("relativePath", "src/tax.ts")
                        .put("matches", JSONArray().put(JSONObject().put("line", 2).put("lineContent", "  return Math.round(cents * 0.08)"))),
                ),
            ),
        )
        assertEquals(listOf("tax.ts" to 2), codeHits.map { it.basename to it.line })
        assertEquals("return Math.round(cents * 0.08)", codeHits.single().preview)
    }

    @Test
    fun parsesGitCommitsWithFallbackShortHash() {
        val commit = GitCommit.parse(
            JSONObject()
                .put("id", "abcdef1234567890")
                .put("subject", "Fix watch pairing")
                .put("author", "Narun")
                .put("timestamp", 1000L)
                .put("statistics", JSONObject().put("insertions", 12).put("deletions", 3)),
        )!!
        assertEquals("abcdef1", commit.shortId)
        assertEquals("Fix watch pairing", commit.subject)
        assertEquals(12, commit.added)
        assertEquals(3, commit.removed)
        assertNull(commit.oid)

        val fullSha = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"
        val full = GitCommit.parse(
            JSONObject()
                .put("id", fullSha)
                .put("displayId", "a1b2c3d")
                .put("subject", "Add tax")
                .put("message", "Add tax\n\nIncludes rounding fix."),
        )!!
        assertEquals(fullSha, full.oid)
        assertEquals("Includes rounding fix.", full.body)

        val (compare, err) = CommitCompare.parse(
            JSONObject()
                .put("summary", JSONObject().put("commitOid", fullSha).put("parentOid", JSONObject.NULL).put("changedFiles", 2).put("status", "ready"))
                .put(
                    "entries",
                    JSONArray()
                        .put(JSONObject().put("path", "src/tax.ts").put("status", "added").put("added", 18).put("removed", 0))
                        .put(JSONObject().put("path", "src/old.ts").put("status", "deleted").put("added", 0).put("removed", 5)),
                ),
        )
        assertNull(err)
        assertEquals(listOf("A" to "tax.ts", "D" to "old.ts"), compare!!.files.map { it.tag to it.name })
        assertNull(compare.parentOid)

        val (branchCmp, branchErr) = BranchCompare.parse(
            JSONObject()
                .put(
                    "summary",
                    JSONObject()
                        .put("baseRef", "origin/main")
                        .put("baseOid", fullSha)
                        .put("headOid", fullSha)
                        .put("mergeBase", fullSha)
                        .put("changedFiles", 1)
                        .put("commitsAhead", 3)
                        .put("commitsBehind", 1)
                        .put("status", "ready"),
                )
                .put("entries", JSONArray().put(JSONObject().put("path", "src/Checkout.tsx").put("status", "modified").put("added", 10).put("removed", 2))),
        )
        assertNull(branchErr)
        assertEquals("origin/main", branchCmp!!.baseRef)
        assertEquals(3, branchCmp.commitsAhead)
        assertEquals(1, branchCmp.commitsBehind)
        assertEquals(listOf("M" to "Checkout.tsx"), branchCmp.files.map { it.tag to it.name })
    }

    @Test
    fun parsesPullRequestsChecksAndGitConflicts() {
        val pr = PullRequest.parseInfo(
            JSONObject()
                .put("number", 42)
                .put("title", "Add tax")
                .put("state", "open")
                .put("checksStatus", "failure")
                .put("checksSummary", JSONObject().put("total", 3).put("passed", 1).put("failed", 1).put("pending", 1))
                .put("reviewDecision", "APPROVED")
                .put("mergeable", "CONFLICTING")
                .put("viewerCanMerge", false)
                .put("autoMergeAllowed", true)
                .put("autoMergeEnabled", true)
                .put("mergeMethodSettings", JSONObject().put("defaultMethod", "rebase"))
                .put("headSha", "abc123"),
        )!!
        assertEquals("Open", pr.stateLabel)
        assertEquals("Approved", pr.reviewLabel)
        assertEquals("1 failing", pr.checksLabel)
        assertEquals("Conflicts · 1 failing · Approved", pr.summaryLine)
        assertTrue(pr.conflicting)
        assertFalse(pr.canMerge)
        assertTrue(pr.autoMergeAllowed)
        assertTrue(pr.autoMergeEnabled)
        assertEquals("Rebase & merge", pr.mergeLabel)

        val checks = listOf(
            PrCheck.parse(JSONObject().put("name", "lint").put("status", "completed").put("conclusion", "success"))!!,
            PrCheck.parse(JSONObject().put("name", "build").put("status", "in_progress"))!!,
            PrCheck.parse(JSONObject().put("name", "tests").put("status", "completed").put("conclusion", "failure"))!!,
        ).sortedBy { it.sortOrder }
        assertEquals(listOf("tests", "build", "lint"), checks.map { it.name })
        assertEquals(listOf("Failed", "Running", "Passed"), checks.map { it.statusLabel })

        val conflict = GitSummary.parse(JSONObject().put("conflictOperation", "rebase").put("entries", JSONArray()))!!
        assertEquals("Rebase conflict — resolve in Orca", conflict.conflictLabel)

        val wait = Automation.parse(
            JSONObject().put(
                "automation",
                JSONObject().put("id", "w1").put("name", "Check deploy").put("enabled", true).put("once", JSONObject().put("by", 9999L)),
            ),
        )
        assertEquals(9999L, wait.nextRunAt)
        assertEquals("Check deploy", wait.name)

        val details = PrCheckDetails.parse(
            JSONObject()
                .put("title", "1 test failed")
                .put("summary", "Assertion failed")
                .put("annotations", JSONArray().put(JSONObject().put("path", "src/Foo.test.ts").put("startLine", 14).put("message", "bad value")))
                .put(
                    "jobs",
                    JSONArray().put(
                        JSONObject()
                            .put("logTail", "line 1\n\nFAIL Foo.test.ts")
                            .put(
                                "steps",
                                JSONArray()
                                    .put(JSONObject().put("name", "Setup").put("conclusion", "success"))
                                    .put(JSONObject().put("name", "Test").put("conclusion", "failure")),
                            ),
                    ),
                ),
        )
        assertEquals(listOf("Foo.test.ts:14 — bad value"), details.annotations)
        assertEquals(listOf("Test"), details.failingSteps)
        assertEquals("line 1\nFAIL Foo.test.ts", details.logTail)

        val inline = PrComment.parse(
            JSONObject()
                .put("id", 701L)
                .put("author", "alice")
                .put("body", "Round to 2 decimals")
                .put("path", "src/Checkout.tsx")
                .put("line", 18)
                .put("threadId", "PRRT_701")
                .put("isResolved", true),
        )!!
        assertEquals("alice · Checkout.tsx:18 · Resolved", inline.header)
        assertEquals("PRRT_701", inline.threadId)

        val issue = GitHubIssue.parse(
            JSONObject()
                .put("number", 18)
                .put("title", "Tax rounding bug")
                .put("state", "open")
                .put("labels", JSONArray().put("bug").put("checkout"))
                .put("description", "Round half-up."),
        )!!
        assertEquals("Open", issue.stateLabel)
        assertEquals(listOf("bug", "checkout"), issue.labels)
        assertEquals("Round half-up.", issue.description)

        val local = LocalBranches.parse(
            JSONObject()
                .put("current", "main")
                .put("branches", JSONArray().put("main").put("feat-a").put("other"))
                .put("worktreePaths", JSONObject().put("main", "/repo").put("other", "/repo-other")),
        )
        assertEquals("main", local.current)
        assertEquals(setOf("other"), local.busyElsewhere)

        val working = Coder.parse(
            JSONObject()
                .put("address", "orca_session_id:s9")
                .put("state", "working")
                .put("agentType", "claude")
                .put("conversationName", "Fix tax")
                .put("toolName", "Edit")
                .put("toolInput", "/shop/src/Checkout.tsx"),
            "Checkout",
            this.local,
        )!!
        assertEquals("Editing Checkout.tsx", working.doing)

        val monitoring = Coder.parse(
            JSONObject()
                .put("address", "orca_session_id:s10")
                .put("state", "working")
                .put("workingMode", "monitoring")
                .put("agentType", "claude")
                .put("conversationName", "Watch CI"),
            "Checkout",
            this.local,
        )!!
        assertEquals("Monitoring", monitoring.doing)
    }

    @Test
    fun parsesMemoryFactFencesDateSeparatorsSourcesAndNonFacts() {
        val md = listOf(
            "# Memory",
            "~~~markdown",
            "- hidden in tilde fence",
            "~~~",
            "````text",
            "- hidden before inner fence",
            "```",
            "- hidden after inner fence",
            "```` still open",
            "- hidden after fence line with trailing text",
            "````",
            "- 2026-12-28: Colon fact",
            "- 2026-12-27 - Hyphen fact",
            "- 2026-12-26 – En dash fact",
            "- 2026-12-25 — Em dash fact",
            "- 2026-12-24   Space fact",
            "- 2026-12-23 One line per fact, newest first. Longer notes go in memory/<topic>.md.",
            "- 2026-12-22:",
            "- 2026-12-22 - ",
            "- 2026-12-21",
            "- Empty source · from:   ",
            "- Multi source · from: Slack · from: Email",
            "-  · from: Leading",
            "- ### Heading",
            "- | col | col |",
            "- <!-- comment -->",
            "- ---",
            "- ***",
            "-   ",
            "-",
            "  - Indented dash",
            "    * Indented star",
            "~~~",
            "- hidden by unclosed fence at EOF",
        ).joinToString("\r\n")

        assertEquals(
            listOf(
                MemoryFact("Colon fact", "2026-12-28", null),
                MemoryFact("Hyphen fact", "2026-12-27", null),
                MemoryFact("En dash fact", "2026-12-26", null),
                MemoryFact("Em dash fact", "2026-12-25", null),
                MemoryFact("Space fact", "2026-12-24", null),
                MemoryFact("2026-12-21", null, null),
                // Trimming the bullet removes the trailing space of " · from: ", so no source is split.
                MemoryFact("Empty source · from:", null, null),
                MemoryFact("Multi source · from: Slack", null, "Email"),
                MemoryFact("· from: Leading", null, null),
                MemoryFact("Indented dash", null, null),
                MemoryFact("Indented star", null, null),
            ),
            MemoryFact.parseAll(md),
        )
    }

    @Test
    fun parsesGitSummaryConflictsDeduplicationTagsAndUpstream() {
        val mergeReady = GitSummary.parse(JSONObject().put("conflictOperation", "merge").put("entries", JSONArray()))!!
        assertEquals("Merge ready to complete", mergeReady.conflictLabel)
        assertNull(mergeReady.lineStats)

        val mergeOne = GitSummary.parse(
            JSONObject()
                .put("conflictOperation", "merge")
                .put(
                    "entries",
                    JSONArray()
                        .put(JSONObject().put("path", "src/A.kt").put("status", "conflicted").put("area", "unstaged"))
                        .put(JSONObject().put("path", "src/A.kt").put("status", "conflicted").put("area", "staged")),
                ),
        )!!
        assertEquals(1, mergeOne.conflictedFiles)
        assertEquals("Merge conflict (1) — resolve in Orca", mergeOne.conflictLabel)
        assertEquals("!", mergeOne.files.single().tag)
        assertTrue(mergeOne.files.single().staged)

        val mergeTwo = GitSummary.parse(
            JSONObject()
                .put("conflictOperation", "merge")
                .put(
                    "entries",
                    JSONArray()
                        .put(JSONObject().put("path", "src/A.kt").put("status", "conflicted"))
                        .put(JSONObject().put("path", "src/B.kt").put("status", "conflicted")),
                ),
        )!!
        assertEquals(2, mergeTwo.conflictedFiles)
        assertEquals("Merge conflict (2) — resolve in Orca", mergeTwo.conflictLabel)

        assertEquals(
            "Cherry-pick conflict — resolve in Orca",
            GitSummary.parse(JSONObject().put("conflictOperation", "cherry-pick"))!!.conflictLabel,
        )
        assertEquals(
            "Revert conflict — resolve in Orca",
            GitSummary.parse(JSONObject().put("conflictOperation", "revert"))!!.conflictLabel,
        )
        val unknownConflict = GitSummary.parse(JSONObject().put("conflictOperation", "unknown"))!!
        assertNull(unknownConflict.conflictOperation)
        assertNull(unknownConflict.conflictLabel)

        val fifteen = JSONArray()
        for (i in 1..15) fifteen.put(JSONObject().put("path", "src/File$i.kt").put("status", "modified"))
        val counted = GitSummary.parse(JSONObject().put("didHitLimit", false).put("entries", fifteen))!!
        assertEquals(15, counted.count)
        assertEquals(12, counted.files.size)

        val dupStaged = GitSummary.parse(
            JSONObject().put(
                "entries",
                JSONArray()
                    .put(JSONObject().put("path", "src/Dup.kt").put("status", "modified").put("area", "unstaged"))
                    .put(JSONObject().put("path", "src/Dup.kt").put("status", "modified").put("area", "staged")),
            ),
        )!!
        assertEquals(1, dupStaged.count)
        assertEquals(1, dupStaged.files.size)
        assertTrue(dupStaged.files.single().staged)

        val allTags = GitSummary.parse(
            JSONObject()
                .put("upstreamStatus", JSONObject().put("hasUpstream", false).put("ahead", 4).put("behind", 2))
                .put(
                    "entries",
                    JSONArray()
                        .put(JSONObject().put("status", "modified").put("added", 9))
                        .put(JSONObject().put("path", "a").put("status", "added").put("added", JSONObject.NULL).put("removed", JSONObject.NULL))
                        .put(JSONObject().put("path", "d").put("status", "deleted"))
                        .put(JSONObject().put("path", "r").put("status", "renamed"))
                        .put(JSONObject().put("path", "u").put("status", "untracked"))
                        .put(JSONObject().put("path", "c").put("status", "conflicted"))
                        .put(JSONObject().put("path", "m").put("status", "modified")),
                ),
        )!!
        assertEquals(6, allTags.count)
        assertEquals(listOf("A", "D", "R", "?", "!", "M"), allTags.files.map { it.tag })
        assertNull(allTags.files.first().added)
        assertNull(allTags.files.first().removed)
        assertEquals(0, allTags.ahead)
        assertEquals(0, allTags.behind)
        assertNull(allTags.lineStats)
    }

    @Test
    fun parsesPullRequestWorkItemDetailsOverridesFlagsAndLabels() {
        val wrapped = PullRequest.parseWorkItemDetails(
            JSONObject()
                .put("headSha", "top-sha")
                .put(
                    "item",
                    JSONObject()
                        .put("number", 7)
                        .put("title", "Ship feature")
                        .put("state", "draft")
                        .put("headSha", "item-sha")
                        .put("mergeMethodSettings", JSONObject().put("defaultMethod", "fast-forward"))
                        .put("viewerCanMerge", JSONObject.NULL)
                        .put(
                            "reviewRequests",
                            JSONArray()
                                .put("alice")
                                .put(JSONObject().put("login", "bob"))
                                .put(JSONObject().put("name", "core-team"))
                                .put(JSONObject.NULL),
                        ),
                ),
        )!!
        assertEquals("top-sha", wrapped.headSha)
        assertEquals("Draft", wrapped.stateLabel)
        assertTrue(wrapped.canMerge)
        assertEquals("squash", wrapped.mergeMethod)
        assertEquals("Squash & merge", wrapped.mergeLabel)
        assertEquals(listOf("alice", "bob"), wrapped.requestedReviewers)

        val retainedSha = PullRequest.parseWorkItemDetails(
            JSONObject()
                .put("headSha", "   ")
                .put("item", JSONObject().put("number", 8).put("state", "merged").put("headSha", "item-sha")),
        )!!
        assertEquals("item-sha", retainedSha.headSha)
        assertEquals("Merged", retainedSha.stateLabel)
        assertTrue(retainedSha.canMerge)

        val flat = PullRequest.parseWorkItemDetails(
            JSONObject()
                .put("number", 9)
                .put("state", "closed")
                .put("headSha", "flat-sha")
                .put("mergeQueueRequired", true)
                .put("viewerCanMerge", true)
                .put("mergeMethodSettings", JSONObject().put("defaultMethod", "merge")),
        )!!
        assertEquals("flat-sha", flat.headSha)
        assertEquals("Closed", flat.stateLabel)
        assertFalse(flat.canMerge)
        assertEquals("Merge PR", flat.mergeLabel)

        val unknownState = PullRequest.parseWorkItemDetails(JSONObject().put("number", 10).put("state", "mystery"))!!
        assertEquals("PR", unknownState.stateLabel)

        assertNull(PullRequest.parseWorkItemDetails(JSONObject().put("number", 0)))
        assertNull(PullRequest.parseWorkItemDetails(JSONObject().put("title", "Missing number")))

        fun checks(status: String?, total: Int = 0, passed: Int = 0, failed: Int = 0, pending: Int = 0) =
            PullRequest.parseInfo(
                JSONObject()
                    .put("number", 11)
                    .put("checksStatus", status)
                    .put("checksSummary", JSONObject().put("total", total).put("passed", passed).put("failed", failed).put("pending", pending)),
            )!!.checksLabel

        assertEquals("2 failing", checks("success", total = 4, passed = 1, failed = 2, pending = 1))
        assertEquals("1 running", checks("success", total = 3, passed = 2, failed = 0, pending = 1))
        assertEquals("3/3 passing", checks("failure", total = 3, passed = 3, failed = 0, pending = 0))
        assertEquals("Checks failing", checks("failure"))
        assertEquals("Checks running", checks("pending"))
        assertEquals("Checks passing", checks("success"))
        assertNull(checks(null))
    }

    @Test
    fun parsesGitHubIssueWorkItemDetailsAndFallbacks() {
        val wrapped = GitHubIssue.parseWorkItemDetails(
            JSONObject()
                .put("body", "Top body")
                .put(
                    "assignees",
                    JSONArray()
                        .put("alice")
                        .put(JSONObject().put("login", "bob"))
                        .put(JSONObject().put("login", "alice")),
                )
                .put(
                    "comments",
                    JSONArray()
                        .put(JSONObject().put("id", 1L).put("author", "alice").put("body", "Valid"))
                        .put(JSONObject().put("id", 2L).put("author", "bob")),
                )
                .put(
                    "item",
                    JSONObject()
                        .put("number", 21)
                        .put("title", "Bug")
                        .put("description", "Item desc")
                        .put("assignees", JSONArray().put("old"))
                        .put("labels", JSONArray().put("bug").put(JSONObject.NULL).put("  ").put(JSONObject().put("name", "ui"))),
                ),
        )!!
        assertEquals("Open", wrapped.stateLabel)
        assertEquals("open", wrapped.state)
        assertEquals("Top body", wrapped.description)
        assertEquals(listOf("alice", "bob"), wrapped.assignees)
        assertEquals(listOf("Valid"), wrapped.comments.map { it.body })
        assertEquals(listOf("bug"), wrapped.labels)

        val blankFallback = GitHubIssue.parseWorkItemDetails(
            JSONObject()
                .put("body", "   ")
                .put("assignees", JSONArray())
                .put(
                    "item",
                    JSONObject()
                        .put("number", 22)
                        .put("title", "Keep item")
                        .put("body", "From item body")
                        .put("assignees", JSONArray().put("carol")),
                ),
        )!!
        assertEquals("From item body", blankFallback.description)
        assertEquals(listOf("carol"), blankFallback.assignees)

        val flatWithComments = GitHubIssue.parseWorkItemDetails(
            JSONObject()
                .put("number", 23)
                .put("title", "Flat issue")
                .put("body", "Flat body")
                .put("comments", JSONArray().put(JSONObject().put("id", 9L).put("body", "Flat comment"))),
        )!!
        assertEquals("Flat body", flatWithComments.description)
        assertEquals(listOf("Flat comment"), flatWithComments.comments.map { it.body })

        assertNull(GitHubIssue.parseWorkItemDetails(JSONObject().put("number", 0).put("title", "Bad")))
        assertNull(GitHubIssue.parseWorkItemDetails(JSONObject().put("number", 5).put("title", "  ")))
    }

    @Test
    fun parsesGitHubUsers() {
        assertEquals(
            GitHubUser("alice", "Alice Smith"),
            GitHubUser.parse(JSONObject().put("login", "alice").put("name", "Alice Smith")),
        )
        assertEquals(
            GitHubUser("Alice", null),
            GitHubUser.parse(JSONObject().put("login", "Alice").put("name", "alice")),
        )
        assertEquals(
            GitHubUser("bob", null),
            GitHubUser.parse(JSONObject().put("login", "bob").put("name", "   ")),
        )
        assertEquals(
            GitHubUser("carol", null),
            GitHubUser.parse(JSONObject().put("login", "carol")),
        )
        assertNull(GitHubUser.parse(JSONObject().put("login", "  ").put("name", "Nobody")))
        assertNull(GitHubUser.parse(JSONObject().put("name", "No Login")))
    }

    @Test
    fun parsesPrCommentVariantsAndTrailingSlash() {
        val plain = PrComment.parse(JSONObject().put("author", "alice").put("body", "LGTM"))!!
        assertEquals(0L, plain.id)
        assertNull(plain.location)
        assertEquals("alice", plain.header)
        assertNull(plain.rawPath)

        val pathOnly = PrComment.parse(JSONObject().put("path", "src/Foo.kt").put("body", "Check"))!!
        assertEquals("Reviewer", pathOnly.author)
        assertEquals("src/Foo.kt", pathOnly.rawPath)
        assertEquals("Foo.kt", pathOnly.location)
        assertEquals("Reviewer · Foo.kt", pathOnly.header)

        val lineOnly = PrComment.parse(JSONObject().put("author", "bob").put("line", 42).put("body", "Here"))!!
        assertEquals("42", lineOnly.location)
        assertEquals("bob · 42", lineOnly.header)

        val trailingSlash = PrComment.parse(JSONObject().put("author", "bob").put("path", "src/dir/").put("body", "Dir"))!!
        assertEquals("src/dir/", trailingSlash.rawPath)
        assertNull(trailingSlash.location)

        assertNull(PrComment.parse(JSONObject().put("author", "alice")))
    }

    @Test
    fun capsCodeMatchesAt25AndSkipsNonPositiveLines() {
        val matches = JSONArray()
            .put(JSONObject().put("line", 0).put("lineContent", "zero"))
            .put(JSONObject().put("line", -3).put("lineContent", "negative"))
        for (i in 1..30) matches.put(JSONObject().put("line", i).put("lineContent", "  hit $i  "))
        val parsed = CodeMatch.parseAll(
            JSONObject().put(
                "files",
                JSONArray()
                    .put(JSONObject().put("matches", JSONArray().put(JSONObject().put("line", 1).put("lineContent", "no path"))))
                    .put(JSONObject().put("relativePath", "src/Main.kt").put("matches", matches)),
            ),
        )
        assertEquals(25, parsed.size)
        assertEquals(1, parsed.first().line)
        assertEquals("hit 1", parsed.first().preview)
        assertEquals(25, parsed.last().line)
    }

    @Test
    fun parses64CharCommitOidAndEmptyBodyWhenMessageMatchesSubject() {
        val sha256 = "0123456789abcdef".repeat(4)
        val commit = GitCommit.parse(
            JSONObject()
                .put("id", sha256)
                .put("subject", "Initial commit")
                .put("message", "Initial commit"),
        )!!
        assertEquals(sha256, commit.oid)
        assertEquals("0123456", commit.shortId)
        assertNull(commit.body)
    }

    @Test
    fun parsesImageAndBoundedFocusLineFilePreviews() {
        val img = FilePreview.parse(JSONObject().put("isBinary", true).put("isImage", true).put("content", "base64data"))
        assertTrue(img.isBinary)
        assertNull(img.text)
        assertEquals("base64data", img.imageBase64)
        assertFalse(img.truncated)

        val emptyImg = FilePreview.parse(JSONObject().put("isBinary", true).put("isImage", true).put("content", ""))
        assertNull(emptyImg.imageBase64)

        val longText = (1..100).joinToString("\n") { "line $it" }
        val nearStart = FilePreview.parse(JSONObject().put("content", longText), focusLine = 10)
        assertEquals(1, nearStart.startLine)
        assertTrue(nearStart.truncated)

        val nearEnd = FilePreview.parse(JSONObject().put("content", longText), focusLine = 98)
        assertEquals(21, nearEnd.startLine)
        assertTrue(nearEnd.truncated)
        assertTrue("line 100" in nearEnd.text!!)
    }

    @Test
    fun gitCommitParseTreatsNullInsertionsAndDeletionsAsNull() {
        val commit = GitCommit.parse(
            JSONObject()
                .put("id", "abcdef1234567890")
                .put("subject", "Refactor")
                .put(
                    "statistics",
                    JSONObject()
                        .put("insertions", JSONObject.NULL)
                        .put("deletions", JSONObject.NULL),
                ),
        )!!
        assertNull(commit.added)
        assertNull(commit.removed)
    }

    @Test
    fun optionalLongRejectsFractionalDoublesAndTwoToThe63() {
        assertNull(GitLabTodo.parse(JSONObject().put("id", 1.9).put("targetTitle", "Fractional")))
        assertNull(GitLabTodo.parse(JSONObject().put("id", 9223372036854775808.0).put("targetTitle", "Too big")))
        assertEquals(42L, GitLabTodo.parse(JSONObject().put("id", 42L).put("targetTitle", "Valid"))?.id)

        val pr = PullRequest.parseLinked(
            JSONObject()
                .put("number", 5)
                .put(
                    "checksSummary",
                    JSONObject()
                        .put("passed", 1.9)
                        .put("failed", 9223372036854775808.0),
                ),
        )!!
        assertEquals(0, pr.checksPassed)
        assertEquals(0, pr.checksFailed)
    }

    @Test
    fun pullRequestParseLinkedClampsOversizedCheckCountsToIntMax() {
        val overMax = Int.MAX_VALUE.toLong() + 100L
        val pr = PullRequest.parseLinked(
            JSONObject()
                .put("number", 9)
                .put(
                    "checksSummary",
                    JSONObject()
                        .put("passed", overMax)
                        .put("failed", overMax)
                        .put("pending", overMax)
                        .put("total", overMax),
                ),
        )!!
        assertEquals(Int.MAX_VALUE, pr.checksPassed)
        assertEquals(Int.MAX_VALUE, pr.checksFailed)
        assertEquals(Int.MAX_VALUE, pr.checksPending)
        assertEquals(Int.MAX_VALUE, pr.checksTotal)
    }

    @Test
    fun parseOrNullReturnsNullOnMalformedObjectsAndParsesValidModels() {
        assertNull(Bot.parseOrNull(JSONObject().put("name", "No Id"), local))
        assertNull(Bot.parseOrNull(JSONObject().put("id", "   ").put("name", "Blank Id"), local))
        assertNull(Bot.parseOrNull(JSONObject().put("id", "b1"), local))
        val bot = Bot.parseOrNull(
            JSONObject()
                .put("id", "b1")
                .put("name", "Helper")
                .put("paused", true)
                .put("permissionMode", "ask"),
            local,
        )!!
        assertEquals(local, bot.host)
        assertEquals("b1", bot.id)
        assertEquals("Helper", bot.name)
        assertTrue(bot.paused)
        assertTrue(bot.asksBeforeActing)

        assertNull(Chat.parseOrNull(JSONObject().put("title", "No Id")))
        assertNull(Chat.parseOrNull(JSONObject().put("chatId", "   ")))
        val minimalChat = Chat.parseOrNull(JSONObject().put("chatId", "c1"))!!
        assertEquals("c1", minimalChat.sessionId)
        assertEquals("Chat", minimalChat.title)
        val liveChat = Chat.parseOrNull(
            JSONObject()
                .put("chatId", "c-old")
                .put("liveSessionId", "s-live")
                .put("title", "Triage")
                .put("live", "needs-you")
                .put(
                    "running",
                    JSONArray()
                        .put(JSONObject().put("state", "running").put("title", "Build"))
                        .put(JSONObject().put("state", "needs-you").put("title", "Deploy")),
                ),
        )!!
        assertEquals("s-live", liveChat.sessionId)
        assertEquals("Triage", liveChat.title)
        assertTrue(liveChat.needsYou)
        assertEquals(listOf("Build"), liveChat.busyWith)
        assertEquals(listOf("Deploy"), liveChat.waitingWorkers)

        assertNull(Item.parseOrNull(JSONObject().put("number", 1).put("title", "T").put("status", "open")))
        assertNull(Item.parseOrNull(JSONObject().put("uid", "i-1").put("title", "T").put("status", "open")))
        assertNull(Item.parseOrNull(JSONObject().put("uid", "i-1").put("number", 1.5).put("title", "T").put("status", "open")))
        assertNull(Item.parseOrNull(JSONObject().put("uid", "i-1").put("number", 1).put("status", "open")))
        assertNull(Item.parseOrNull(JSONObject().put("uid", "i-1").put("number", 1).put("title", "T")))
        val item = Item.parseOrNull(
            JSONObject()
                .put("uid", "i-1")
                .put("number", 7)
                .put("title", "Deploy?")
                .put("status", "needs_you")
                .put(
                    "question",
                    JSONObject()
                        .put("eventId", "e-9")
                        .put(
                            "decisions",
                            JSONArray().put(
                                JSONObject()
                                    .put("question", "Ship now?")
                                    .put(
                                        "replies",
                                        JSONArray()
                                            .put(JSONObject().put("label", "Yes"))
                                            .put(JSONObject().put("label", "Later")),
                                    ),
                            ),
                        ),
                ),
        )!!
        assertEquals("i-1", item.uid)
        assertEquals(7, item.number)
        assertEquals("Deploy?", item.title)
        assertEquals("needs_you", item.status)
        assertEquals("Ship now?", item.gist)
        assertEquals("e-9", item.askedIn)
        assertEquals(listOf("Yes", "Later"), item.choices)
        assertTrue(item.simple)

        assertNull(Automation.parseOrNull(JSONObject()))
        assertNull(Automation.parseOrNull(JSONObject().put("automation", JSONObject().put("name", "No Id"))))
        val auto = Automation.parseOrNull(
            JSONObject()
                .put(
                    "automation",
                    JSONObject()
                        .put("id", "a-1")
                        .put("name", "Nightly")
                        .put("enabled", true)
                        .put("nextRunAt", 1234L),
                )
                .put("lastRun", JSONObject().put("status", "completed").put("at", 1000L)),
        )!!
        assertEquals("a-1", auto.id)
        assertEquals("Nightly", auto.name)
        assertTrue(auto.enabled)
        assertEquals(1234L, auto.nextRunAt)
        assertEquals("completed", auto.lastStatus)
        assertEquals(1000L, auto.lastRunAt)
    }

    @Test
    fun itemQuestionOfEventOrNullRejectsMalformedEventsAndItemDetailFallsBack() {
        assertNull(ItemQuestion.ofEventOrNull(JSONObject().put("data", JSONObject()), partlyAnswered = false))
        assertNull(ItemQuestion.ofEventOrNull(JSONObject().put("id", "ev-1"), partlyAnswered = false))
        assertNull(
            ItemQuestion.ofEventOrNull(
                JSONObject()
                    .put("id", "ev-2")
                    .put(
                        "data",
                        JSONObject().put(
                            "ask",
                            JSONObject().put("questions", JSONArray().put(JSONObject().put("options", JSONArray()))),
                        ),
                    ),
                partlyAnswered = false,
            ),
        )
        assertNull(
            ItemQuestion.ofEventOrNull(
                JSONObject()
                    .put("id", "ev-3")
                    .put(
                        "data",
                        JSONObject().put(
                            "ask",
                            JSONObject().put(
                                "questions",
                                JSONArray().put(
                                    JSONObject()
                                        .put("prompt", "Proceed?")
                                        .put("options", JSONArray().put(JSONObject().put("detail", "No label"))),
                                ),
                            ),
                        ),
                    ),
                partlyAnswered = false,
            ),
        )

        val valid = ItemQuestion.ofEventOrNull(
            JSONObject()
                .put("id", "ev-ok")
                .put(
                    "data",
                    JSONObject().put(
                        "ask",
                        JSONObject()
                            .put("context", "Release check")
                            .put(
                                "questions",
                                JSONArray().put(
                                    JSONObject()
                                        .put("prompt", "Proceed?")
                                        .put("recommended", 1)
                                        .put("multi", false)
                                        .put(
                                            "options",
                                            JSONArray()
                                                .put(JSONObject().put("label", "Wait"))
                                                .put(JSONObject().put("label", "Ship").put("detail", "Now")),
                                        ),
                                ),
                            ),
                    ),
                ),
            partlyAnswered = true,
        )!!
        assertEquals("ev-ok", valid.eventId)
        assertEquals("Release check", valid.context)
        assertTrue(valid.partlyAnswered)
        assertEquals(1, valid.asks.size)
        assertEquals("Proceed?", valid.asks[0].prompt)
        assertEquals(listOf("Wait" to false, "Ship" to true), valid.asks[0].options.map { it.label to it.recommended })
        assertEquals("Now", valid.asks[0].options[1].detail)

        val detail = ItemDetail.parse(
            JSONObject()
                .put(
                    "item",
                    JSONObject()
                        .put("uid", "i-bad")
                        .put("number", 3)
                        .put("title", "Needs input")
                        .put("status", "needs_you")
                        .put("waitingAsk", "ev-bad"),
                )
                .put(
                    "events",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "ev-bad")
                            .put(
                                "data",
                                JSONObject().put(
                                    "ask",
                                    JSONObject().put("questions", JSONArray().put(JSONObject())),
                                ),
                            ),
                    ),
                ),
            botName = "Helper",
        )
        assertNull(detail.question)
        assertTrue(detail.questionInOrca)
    }

    @Test
    fun launchResultAndItemDetailParseOrNullRejectMalformedObjects() {
        assertNull(LaunchResult.parseOrNull(JSONObject()))
        assertNull(LaunchResult.parseOrNull(JSONObject().put("prompt", JSONObject().put("outcome", "journaled"))))
        val structured = LaunchResult.parseOrNull(
            JSONObject()
                .put("outcome", JSONObject().put("kind", "structured").put("sessionId", "s-1"))
                .put("prompt", JSONObject().put("outcome", "journaled").put("messageId", "m-1"))
                .put("warning", "Heads up"),
        )!!
        assertEquals("s-1", structured.sessionId)
        assertTrue(structured.promptSent)
        assertEquals("m-1", structured.messageId)
        assertEquals("Heads up", structured.warning)
        assertNull(structured.terminalDetail)

        val terminal = LaunchResult.parseOrNull(
            JSONObject()
                .put("outcome", JSONObject().put("kind", "terminal"))
                .put("prompt", JSONObject().put("outcome", "not-delivered"))
                .put("receipt", JSONObject().put("detail", "Started in terminal")),
        )!!
        assertNull(terminal.sessionId)
        assertFalse(terminal.promptSent)
        assertNull(terminal.messageId)
        assertEquals("Started in terminal", terminal.terminalDetail)

        assertNull(ItemDetail.parseOrNull(JSONObject(), botName = "Helper"))
        assertNull(
            ItemDetail.parseOrNull(
                JSONObject().put("item", JSONObject().put("number", 4).put("title", "No uid").put("status", "open")),
                botName = "Helper",
            ),
        )
        val detail = ItemDetail.parseOrNull(
            JSONObject()
                .put(
                    "item",
                    JSONObject()
                        .put("uid", "i-4")
                        .put("number", 4)
                        .put("title", "Ship release")
                        .put("status", "open")
                        .put("description", "Verify watch build"),
                ),
            botName = "Helper",
        )!!
        assertEquals("i-4", detail.item.uid)
        assertEquals("Ship release", detail.item.title)
        assertEquals(listOf(Line("About", "Verify watch build")), detail.about)
    }

    @Test
    fun filePreviewPropagatesUpstreamTruncatedFlagForBinaryAndText() {
        val binary = FilePreview.parse(JSONObject().put("isBinary", true).put("content", "").put("truncated", true))
        assertTrue(binary.isBinary)
        assertNull(binary.text)
        assertNull(binary.imageBase64)
        assertTrue(binary.truncated)

        val binaryImage = FilePreview.parse(
            JSONObject().put("isBinary", true).put("isImage", true).put("content", "AAAA").put("truncated", true),
        )
        assertTrue(binaryImage.isBinary)
        assertEquals("AAAA", binaryImage.imageBase64)
        assertTrue(binaryImage.truncated)

        val shortTextTruncated = FilePreview.parse(JSONObject().put("isBinary", false).put("content", "line 1").put("truncated", true))
        assertFalse(shortTextTruncated.isBinary)
        assertEquals("line 1", shortTextTruncated.text)
        assertTrue(shortTextTruncated.truncated)

        val shortTextComplete = FilePreview.parse(JSONObject().put("isBinary", false).put("content", "line 1").put("truncated", false))
        assertFalse(shortTextComplete.truncated)
    }
}
