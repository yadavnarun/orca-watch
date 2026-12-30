package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round75ModelsTest {
    @Test
    fun gitLabProjectRefRoundTripsAndRejectsMissingFields() {
        assertNull(GitLabProjectRef.parse(null))
        assertNull(GitLabProjectRef.parse(JSONObject()))
        assertNull(GitLabProjectRef.parse(JSONObject().put("host", "gitlab.example.com")))
        assertNull(GitLabProjectRef.parse(JSONObject().put("path", "group/sub/repo")))
        assertNull(
            GitLabProjectRef.parse(
                JSONObject().put("host", "   ").put("path", "group/repo"),
            ),
        )

        val withSubfolder = GitLabProjectRef.parse(
            JSONObject()
                .put("host", " git.corp.internal ")
                .put("path", " platform/team/orca ")
                .put("subfolder", " /gitlab "),
        )!!
        assertEquals("git.corp.internal", withSubfolder.host)
        assertEquals("platform/team/orca", withSubfolder.path)
        assertEquals("/gitlab", withSubfolder.subfolder)

        val roundTripped = GitLabProjectRef.parse(withSubfolder.toJson())!!
        assertEquals(withSubfolder, roundTripped)

        val withoutSubfolder = GitLabProjectRef("gitlab.com", "orca/watch")
        val jsonWithoutSubfolder = withoutSubfolder.toJson()
        assertFalse(jsonWithoutSubfolder.has("subfolder"))
        assertEquals(withoutSubfolder, GitLabProjectRef.parse(jsonWithoutSubfolder))
    }

    @Test
    fun gitLabWorkItemParseSupportsProviderCheckSummaryAndLegacyShapes() {
        val mrJson = JSONObject()
            .put("id", "gl-mr-42")
            .put("type", "mr")
            .put("number", 42)
            .put("title", "Add watch CI panel")
            .put("state", "opened")
            .put("labels", JSONArray().put("watch").put("  ").put("ci"))
            .put("author", "alice")
            .put("branchName", "feat/ci-panel")
            .put("baseRefName", "main")
            .put(
                "projectRef",
                JSONObject()
                    .put("host", "gitlab.com")
                    .put("path", "orca/watch"),
            )
            .put(
                "checksSummary",
                JSONObject()
                    .put("state", "failure")
                    .put("total", 5)
                    .put("passed", 3)
                    .put("failed", 2)
                    .put("cancelled", 1)
                    .put("pending", 0)
                    .put("neutral", 0)
                    .put("scope", "pipeline"),
            )
            .put("mergeable", "MERGEABLE")
            .put("reviewDecision", "approved")
            .put("reviewerCount", 2)

        val mr = GitLabWorkItem.parse(mrJson, fallbackRepoId = "repo-1")!!
        assertEquals("gl-mr-42", mr.id)
        assertTrue(mr.isMr)
        assertEquals("MR !42", mr.badgeLabel)
        assertEquals("Open", mr.stateLabel)
        assertEquals(listOf("watch", "ci"), mr.labels)
        assertEquals("alice", mr.author)
        assertEquals("feat/ci-panel", mr.branchName)
        assertEquals("main", mr.baseRefName)
        assertEquals("repo-1", mr.repoId)
        assertEquals(GitLabProjectRef("gitlab.com", "orca/watch"), mr.projectRef)
        assertEquals("failure", mr.checksSummary)
        assertEquals("MERGEABLE", mr.mergeable)
        assertEquals("approved", mr.reviewDecision)
        assertEquals(2, mr.reviewerCount)

        // ProviderCheckSummary with state "none" normalizes to null.
        val noneSummary = GitLabWorkItem.parse(
            JSONObject()
                .put("id", "gl-mr-43")
                .put("type", "mr")
                .put("number", 43)
                .put("title", "No pipeline yet")
                .put(
                    "checksSummary",
                    JSONObject()
                        .put("state", "none")
                        .put("total", 0)
                        .put("passed", 0)
                        .put("failed", 0)
                        .put("pending", 0)
                        .put("neutral", 0),
                ),
        )!!
        assertNull(noneSummary.checksSummary)

        // Alternate object keys (`overall` / `status`) and plain string shape.
        val overallItem = GitLabWorkItem.parse(
            JSONObject()
                .put("type", "mr")
                .put("number", 44)
                .put("title", "Overall checks")
                .put("repoId", "explicit-repo")
                .put("checksSummary", JSONObject().put("overall", "pending")),
            fallbackRepoId = "ignored",
        )!!
        assertEquals("mr-44", overallItem.id)
        assertEquals("explicit-repo", overallItem.repoId)
        assertEquals("pending", overallItem.checksSummary)

        val statusItem = GitLabWorkItem.parse(
            JSONObject()
                .put("id", "gl-mr-45")
                .put("type", "mr")
                .put("number", 45)
                .put("title", "Status checks")
                .put("checksSummary", JSONObject().put("status", "success")),
        )!!
        assertEquals("success", statusItem.checksSummary)

        val stringItem = GitLabWorkItem.parse(
            JSONObject()
                .put("id", "gl-mr-46")
                .put("type", "mr")
                .put("number", 46)
                .put("title", "String checks")
                .put("checksSummary", "neutral"),
        )!!
        assertEquals("neutral", stringItem.checksSummary)
    }

    @Test
    fun gitLabWorkItemStateLabelsAndInvalidRejection() {
        val stateCases = listOf(
            "opened" to "Open",
            "merged" to "Merged",
            "closed" to "Closed",
            "draft" to "Draft",
            "locked" to "Locked",
            "custom" to "Custom",
        )
        for ((raw, expected) in stateCases) {
            val issue = GitLabWorkItem.parse(
                JSONObject()
                    .put("id", "i-7")
                    .put("type", "issue")
                    .put("number", 7)
                    .put("title", "Track bug")
                    .put("state", raw),
            )!!
            assertFalse(issue.isMr)
            assertEquals("Issue #7", issue.badgeLabel)
            assertEquals(expected, issue.stateLabel)
        }

        assertNull(GitLabWorkItem.parse(JSONObject()))
        assertNull(GitLabWorkItem.parse(JSONObject().put("type", "epic").put("number", 1).put("title", "No")))
        assertNull(GitLabWorkItem.parse(JSONObject().put("type", "mr").put("number", 0).put("title", "No")))
        assertNull(GitLabWorkItem.parse(JSONObject().put("type", "mr").put("number", -3).put("title", "No")))
        assertNull(GitLabWorkItem.parse(JSONObject().put("type", "mr").put("number", 5).put("title", "  ")))
    }

    @Test
    fun gitLabPagedWorkItemsPreservesItemsAlongsideInBandErrors() {
        val itemJson = JSONObject()
            .put("id", "gl-mr-10")
            .put("type", "mr")
            .put("number", 10)
            .put("title", "Partial page item")
            .put("state", "opened")

        val withObjectError = GitLabPagedWorkItems.parse(
            JSONObject()
                .put("items", JSONArray().put(itemJson).put(JSONObject()))
                .put("page", 2)
                .put("perPage", 20)
                .put("totalCount", 45)
                .put("totalPages", 3)
                .put(
                    "error",
                    JSONObject()
                        .put("type", "rate_limited")
                        .put("message", "Rate limit reached")
                        .put("code", "rate_limit"),
                ),
            fallbackRepoId = "repo-x",
        )
        assertEquals(1, withObjectError.items.size)
        assertEquals("repo-x", withObjectError.items.first().repoId)
        assertEquals(2, withObjectError.page)
        assertEquals(20, withObjectError.perPage)
        assertEquals(45, withObjectError.totalCount)
        assertEquals(3, withObjectError.totalPages)
        assertEquals("Rate limit reached", withObjectError.errorMessage)

        val withCodeOnlyError = GitLabPagedWorkItems.parse(
            JSONObject()
                .put("items", JSONArray())
                .put("error", JSONObject().put("code", "auth_required")),
        )
        assertTrue(withCodeOnlyError.items.isEmpty())
        assertEquals(1, withCodeOnlyError.page)
        assertEquals("auth_required", withCodeOnlyError.errorMessage)

        val withStringError = GitLabPagedWorkItems.parse(
            JSONObject()
                .put("items", JSONArray().put(itemJson))
                .put("error", "  Offline  "),
        )
        assertEquals(1, withStringError.items.size)
        assertEquals(1, withStringError.totalCount)
        assertEquals("Offline", withStringError.errorMessage)
    }

    @Test
    fun gitLabCommentAndPipelineParseAndCapBody() {
        assertNull(GitLabComment.parse(JSONObject()))
        assertNull(GitLabComment.parse(JSONObject().put("id", 0L)))

        val longBody = "a".repeat(4_500)
        val comment = GitLabComment.parse(
            JSONObject()
                .put("id", 9001L)
                .put("author", "reviewer-bot")
                .put("body", longBody)
                .put("createdAt", "2026-12-29T20:00:00Z")
                .put("isBot", true)
                .put("path", "wear/src/Bots.kt")
                .put("isResolved", false),
        )!!
        assertEquals(9001L, comment.id)
        assertEquals("reviewer-bot", comment.author)
        assertEquals(4_000, comment.body.length)
        assertEquals("2026-12-29T20:00:00Z", comment.createdAt)
        assertTrue(comment.isBot)
        assertEquals("wear/src/Bots.kt", comment.path)
        assertEquals(false, comment.isResolved)

        val minimalComment = GitLabComment.parse(
            JSONObject().put("id", 9002L).put("body", JSONObject.NULL),
        )!!
        assertEquals("Unknown", minimalComment.author)
        assertEquals("", minimalComment.body)
        assertFalse(minimalComment.isBot)
        assertNull(minimalComment.path)
        assertNull(minimalComment.isResolved)

        assertNull(GitLabPipeline.parse(null))
        assertNull(GitLabPipeline.parse(JSONObject().put("id", 1L)))
        assertNull(GitLabPipeline.parse(JSONObject().put("status", "running")))

        val pipeline = GitLabPipeline.parse(
            JSONObject()
                .put("id", 777L)
                .put("status", "failed")
                .put("checkStatus", "failure")
                .put("ref", "refs/merge-requests/42/head"),
        )!!
        assertEquals(777L, pipeline.id)
        assertEquals("failed", pipeline.status)
        assertEquals("failure", pipeline.checkStatus)
        assertEquals("refs/merge-requests/42/head", pipeline.ref)
    }

    @Test
    fun gitLabPipelineJobRetrySortOrderAndDurationLabels() {
        assertNull(GitLabPipelineJob.parse(JSONObject()))
        assertNull(GitLabPipelineJob.parse(JSONObject().put("id", -1L).put("name", "unit")))
        assertNull(GitLabPipelineJob.parse(JSONObject().put("id", 10L).put("name", "  ")))

        val statusAndOrder = listOf(
            "failed" to 0,
            "running" to 1,
            "pending" to 2,
            "preparing" to 2,
            "created" to 2,
            "canceled" to 3,
            "manual" to 4,
            "skipped" to 5,
            "success" to 6,
            "scheduled" to 7,
        )
        for ((status, expectedOrder) in statusAndOrder) {
            val job = GitLabPipelineJob(1L, "job", "test", status, false, null, null)
            assertEquals("status=$status", expectedOrder, job.sortOrder)
            val expectedRetry = status == "failed" || status == "canceled"
            assertEquals("canRetry status=$status", expectedRetry, job.canRetry)
        }

        assertEquals("42s", GitLabPipelineJob(1L, "j", "s", "success", false, 42.5, null).durationLabel)
        assertEquals("1m 35s", GitLabPipelineJob(1L, "j", "s", "success", false, 95.0, null).durationLabel)
        assertEquals("2m", GitLabPipelineJob(1L, "j", "s", "success", false, 120.0, null).durationLabel)
        assertEquals("<1s", GitLabPipelineJob(1L, "j", "s", "success", false, 0.4, null).durationLabel)
        assertNull(GitLabPipelineJob(1L, "j", "s", "success", false, null, null).durationLabel)
        assertNull(GitLabPipelineJob(1L, "j", "s", "success", false, 0.0, null).durationLabel)
        assertNull(GitLabPipelineJob(1L, "j", "s", "success", false, -12.0, null).durationLabel)
        assertNull(GitLabPipelineJob(1L, "j", "s", "success", false, Double.NaN, null).durationLabel)
        assertNull(GitLabPipelineJob(1L, "j", "s", "success", false, Double.POSITIVE_INFINITY, null).durationLabel)

        val parsed = GitLabPipelineJob.parse(
            JSONObject()
                .put("id", 55L)
                .put("name", "lint")
                .put("stage", "verify")
                .put("status", "failed")
                .put("allowFailure", true)
                .put("duration", "42.5")
                .put(
                    "projectRef",
                    JSONObject().put("host", "gitlab.com").put("path", "orca/ci"),
                ),
        )!!
        assertEquals(55L, parsed.id)
        assertTrue(parsed.allowFailure)
        assertTrue(parsed.canRetry)
        assertEquals("42s", parsed.durationLabel)
        assertEquals(GitLabProjectRef("gitlab.com", "orca/ci"), parsed.projectRef)
    }

    @Test
    fun gitLabWorkItemDetailsIgnoresDiffsCapsBodyAndCommentsAndSortsJobs() {
        assertNull(GitLabWorkItemDetails.parse(JSONObject()))
        assertNull(GitLabWorkItemDetails.parse(JSONObject().put("item", JSONObject())))

        val comments = JSONArray()
        for (i in 1..25) {
            comments.put(
                JSONObject()
                    .put("id", i.toLong())
                    .put("author", "user$i")
                    .put("body", "comment $i")
                    .put("createdAt", "2026-12-29T20:00:00Z"),
            )
        }

        val jobs = JSONArray()
            .put(JSONObject().put("id", 1L).put("name", "deploy").put("stage", "deploy").put("status", "success"))
            .put(JSONObject().put("id", 2L).put("name", "zeta").put("stage", "build").put("status", "failed"))
            .put(JSONObject().put("id", 3L).put("name", "alpha").put("stage", "Build").put("status", "failed"))
            .put(JSONObject().put("id", 4L).put("name", "unit").put("stage", "test").put("status", "running"))
            .put(JSONObject().put("id", 5L).put("name", "lint").put("stage", "alpha").put("status", "failed"))
            .put(JSONObject().put("id", 6L).put("name", "smoke").put("stage", "qa").put("status", "pending"))
            .put(JSONObject().put("id", 7L).put("name", "old").put("stage", "qa").put("status", "canceled"))
            .put(JSONObject().put("id", 8L).put("name", "gate").put("stage", "release").put("status", "manual"))
            .put(JSONObject().put("id", 9L).put("name", "docs").put("stage", "build").put("status", "skipped"))
            .put(JSONObject().put("id", 10L).put("name", "misc").put("stage", "other").put("status", "mystery"))

        val details = GitLabWorkItemDetails.parse(
            JSONObject()
                .put(
                    "item",
                    JSONObject()
                        .put("id", "mr-99")
                        .put("type", "mr")
                        .put("number", 99)
                        .put("title", "Big diff MR")
                        .put("state", "draft"),
                )
                .put("body", "x".repeat(7_500))
                .put("comments", comments)
                .put(
                    "files",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "huge.txt")
                            .put("status", "modified")
                            .put("diff", "+".repeat(100_000)),
                    ),
                )
                .put(
                    "pipeline",
                    JSONObject()
                        .put("id", 888L)
                        .put("status", "failed")
                        .put("checkStatus", "failure")
                        .put("ref", "feat/big"),
                )
                .put("pipelineJobs", jobs)
                .put("assignees", JSONArray().put("alice").put("  ").put("bob"))
                .put(
                    "reviewers",
                    JSONArray()
                        .put(JSONObject().put("username", "carol").put("name", "Carol Lee"))
                        .put(JSONObject().put("username", "dan").put("name", JSONObject.NULL)),
                )
                .put("approvalState", JSONObject().put("approvalsLeft", 1)),
            fallbackRepoId = "repo-99",
        )!!

        assertEquals("repo-99", details.item.repoId)
        assertEquals("Draft", details.item.stateLabel)
        assertEquals(6_000, details.body.length)
        assertEquals(20, details.comments.size)
        assertEquals(6L, details.comments.first().id)
        assertEquals(25L, details.comments.last().id)
        assertEquals(888L, details.pipeline?.id)
        assertEquals(
            listOf("lint", "alpha", "zeta", "unit", "smoke", "old", "gate", "docs", "deploy", "misc"),
            details.pipelineJobs.map { it.name },
        )
        assertEquals(listOf("alice", "bob"), details.assignees)
        assertEquals(listOf("Carol Lee", "dan"), details.reviewerNames)
        assertEquals(1, details.approvalsLeft)
    }

    @Test
    fun gitLabJobTraceAndRetryResultsParseAndCapTraceTail() {
        val longTrace = "head-" + "m".repeat(16_000) + "-TAIL"
        val traceOk = GitLabJobTraceResult.parse(
            JSONObject()
                .put("ok", true)
                .put("trace", longTrace),
        )
        assertTrue(traceOk.ok)
        assertEquals(16_000, traceOk.trace?.length)
        assertTrue(traceOk.trace!!.endsWith("-TAIL"))
        assertNull(traceOk.error)

        val traceErr = GitLabJobTraceResult.parse(
            JSONObject()
                .put("ok", false)
                .put("trace", JSONObject.NULL)
                .put("error", "Job trace unavailable"),
        )
        assertFalse(traceErr.ok)
        assertNull(traceErr.trace)
        assertEquals("Job trace unavailable", traceErr.error)

        val emptyTrace = GitLabJobTraceResult.parse(JSONObject().put("ok", true).put("trace", ""))
        assertTrue(emptyTrace.ok)
        assertEquals("", emptyTrace.trace)

        val retryOk = GitLabRetryJobResult.parse(
            JSONObject()
                .put("ok", true)
                .put(
                    "job",
                    JSONObject()
                        .put("id", 56L)
                        .put("name", "lint")
                        .put("stage", "verify")
                        .put("status", "pending"),
                ),
        )
        assertTrue(retryOk.ok)
        assertEquals(56L, retryOk.job?.id)
        assertEquals("pending", retryOk.job?.status)
        assertNull(retryOk.error)

        val retryErr = GitLabRetryJobResult.parse(
            JSONObject()
                .put("ok", false)
                .put("error", "Permission denied"),
        )
        assertFalse(retryErr.ok)
        assertNull(retryErr.job)
        assertEquals("Permission denied", retryErr.error)

        val retryEmpty = GitLabRetryJobResult.parse(JSONObject())
        assertFalse(retryEmpty.ok)
        assertNull(retryEmpty.job)
        assertNull(retryEmpty.error)
    }
}
