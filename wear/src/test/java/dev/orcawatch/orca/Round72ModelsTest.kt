package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round72ModelsTest {
    @Test
    fun accountsOverviewHandlesEmptySnapshot() {
        val overview = AccountsOverview.parse(JSONObject())
        assertTrue(overview.accounts.isEmpty())
        assertNull(overview.activeClaude)
        assertNull(overview.activeCodex)
        assertNull(overview.claudeNeedsSignIn)
        assertNull(overview.codexNeedsSignIn)
    }

    @Test
    fun accountsOverviewResolvesClaudeAndCodexActiveAccountsAndQuotas() {
        val json = JSONObject()
            .put(
                "claude",
                JSONObject()
                    .put(
                        "accounts",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("id", "cl-1")
                                    .put("email", "alice@work.com")
                                    .put("displayName", "Work Claude")
                                    .put("authMethod", "subscription-oauth"),
                            )
                            .put(
                                JSONObject()
                                    .put("id", "cl-2")
                                    .put("email", "alice@personal.com")
                                    .put("authMethod", "subscription-oauth"),
                            ),
                    )
                    .put("activeAccountId", "cl-1")
                    .put("systemDefaultEmail", "sys@example.com"),
            )
            .put(
                "codex",
                JSONObject()
                    .put(
                        "accounts",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "cx-1")
                                .put("email", "codex@work.com"),
                        ),
                    )
                    .put("activeAccountId", JSONObject.NULL)
                    .put(
                        "systemDefault",
                        JSONObject()
                            .put("hasAuth", true)
                            .put("authKind", "oauth")
                            .put("email", "default@openai.com"),
                    ),
            )
            .put(
                "rateLimits",
                JSONObject()
                    .put(
                        "claude",
                        JSONObject()
                            .put("provider", "claude")
                            .put("status", "ok")
                            .put("session", JSONObject().put("usedPercent", 42.4).put("windowMinutes", 300))
                            .put("weekly", JSONObject().put("usedPercent", 18.0).put("windowMinutes", 10080)),
                    )
                    .put(
                        "codex",
                        JSONObject()
                            .put("provider", "codex")
                            .put("status", "ok")
                            .put("session", JSONObject().put("usedPercent", 75))
                            .put("weekly", JSONObject().put("usedPercent", 30)),
                    ),
            )

        val overview = AccountsOverview.parse(json)
        assertEquals("Work Claude", overview.activeClaude)
        assertEquals("default@openai.com", overview.activeCodex)
        assertNull(overview.claudeNeedsSignIn)
        assertNull(overview.codexNeedsSignIn)
        assertEquals(2, overview.accounts.size)
        assertEquals(
            AccountOverviewItem("claude", "Work Claude", needsSignIn = null, quotaSummary = "5h 42% · 7d 18%"),
            overview.accounts[0],
        )
        assertEquals(
            AccountOverviewItem("codex", "default@openai.com", needsSignIn = null, quotaSummary = "5h 75% · 7d 30%"),
            overview.accounts[1],
        )
    }

    @Test
    fun accountsOverviewSurfacesClaudeSystemDefaultNeedsSignInAndCodexMissingAuth() {
        val systemDefaultActive = AccountsOverview.parse(
            JSONObject()
                .put(
                    "claude",
                    JSONObject()
                        .put("accounts", JSONArray())
                        .put("activeAccountId", JSONObject.NULL)
                        .put("systemDefaultEmail", "owner@example.com")
                        .put("systemDefaultNeedsSignIn", "expired"),
                )
                .put(
                    "codex",
                    JSONObject()
                        .put("accounts", JSONArray())
                        .put("activeAccountId", JSONObject.NULL)
                        .put(
                            "systemDefault",
                            JSONObject()
                                .put("hasAuth", false)
                                .put("authKind", "none")
                                .put("email", JSONObject.NULL),
                        ),
                ),
        )
        assertEquals("owner@example.com", systemDefaultActive.activeClaude)
        assertEquals("expired", systemDefaultActive.claudeNeedsSignIn)
        assertNull(systemDefaultActive.activeCodex)
        assertEquals("missing", systemDefaultActive.codexNeedsSignIn)
        assertEquals(
            listOf(
                AccountOverviewItem("claude", "owner@example.com", needsSignIn = "expired", quotaSummary = null),
                AccountOverviewItem("codex", "Codex", needsSignIn = "missing", quotaSummary = null),
            ),
            systemDefaultActive.accounts,
        )

        val managedActiveWithExpiredDefault = AccountsOverview.parse(
            JSONObject().put(
                "claude",
                JSONObject()
                    .put(
                        "accounts",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "cl-1")
                                .put("email", "work@example.com"),
                        ),
                    )
                    .put("activeAccountId", "cl-1")
                    .put("systemDefaultNeedsSignIn", "missing"),
            ),
        )
        assertEquals("work@example.com", managedActiveWithExpiredDefault.activeClaude)
        assertEquals("missing", managedActiveWithExpiredDefault.claudeNeedsSignIn)
        assertNull(managedActiveWithExpiredDefault.accounts.single().needsSignIn)
    }

    @Test
    fun accountsOverviewParsesOpenCodeDevinAndAllRateLimitProvidersSkippingNulls() {
        val json = JSONObject()
            .put(
                "opencode",
                JSONObject()
                    .put(
                        "accounts",
                        JSONArray()
                            .put(JSONObject().put("id", "oc-1").put("label", "Work OpenCode"))
                            .put(JSONObject().put("id", "oc-2").put("label", "Personal")),
                    )
                    .put("activeAccountId", "oc-1"),
            )
            .put(
                "devin",
                JSONObject()
                    .put(
                        "accounts",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "dv-1")
                                .put("label", "Main Devin")
                                .put("signedOutAt", 1_700_000_000_000L),
                        ),
                    )
                    .put("activeAccountId", "dv-1"),
            )
            .put(
                "rateLimits",
                JSONObject()
                    .put("gemini", JSONObject.NULL)
                    .put(
                        "opencodeGo",
                        JSONObject()
                            .put("provider", "opencode-go")
                            .put("status", "ok")
                            .put("monthly", JSONObject().put("usedPercent", 61.6).put("windowMinutes", 43200)),
                    )
                    .put(
                        "kimi",
                        JSONObject()
                            .put("provider", "kimi")
                            .put("status", "error")
                            .put("error", "Token expired")
                            .put("session", JSONObject().put("usedPercent", 10)),
                    )
                    .put("minimax", JSONObject.NULL)
                    .put(
                        "grok",
                        JSONObject()
                            .put("provider", "grok")
                            .put("status", "ok")
                            .put("session", JSONObject().put("usedPercent", 25))
                            .put("weekly", JSONObject().put("usedPercent", 50)),
                    )
                    .put(
                        "antigravity",
                        JSONObject()
                            .put("provider", "antigravity")
                            .put("status", "ok")
                            .put("fableWeekly", JSONObject().put("usedPercent", 33))
                            .put(
                                "usageMetadata",
                                JSONObject().put(
                                    "account",
                                    JSONObject().put("id", "ag-1").put("email", "ag@example.com"),
                                ),
                            ),
                    )
                    .put(
                        "cursor",
                        JSONObject()
                            .put("provider", "cursor")
                            .put("status", "ok")
                            .put(
                                "buckets",
                                JSONArray()
                                    .put(JSONObject().put("name", "Auto").put("usedPercent", 34.2))
                                    .put(JSONObject().put("name", "Composer").put("usedPercent", 12.0)),
                            ),
                    )
                    .put("copilot", JSONObject.NULL)
                    .put("zcode", JSONObject.NULL)
                    .put("muse", JSONObject.NULL)
                    .put(
                        "deepseek",
                        JSONObject()
                            .put("provider", "deepseek")
                            .put("status", "ok")
                            .put(
                                "prepaidBalance",
                                JSONObject()
                                    .put("available", true)
                                    .put(
                                        "entries",
                                        JSONArray().put(
                                            JSONObject()
                                                .put("currencyCode", "USD")
                                                .put("total", 12.5)
                                                .put("granted", 0)
                                                .put("toppedUp", 12.5),
                                        ),
                                    ),
                            ),
                    )
                    .put(
                        "mistralVibe",
                        JSONObject()
                            .put("provider", "mistral-vibe")
                            .put("status", "ok")
                            .put(
                                "extraUsage",
                                JSONObject()
                                    .put("enabled", true)
                                    .put("unit", "currency")
                                    .put("spentPercent", 78.0)
                                    .put("currencyCode", "USD"),
                            ),
                    ),
            )

        val overview = AccountsOverview.parse(json)
        assertEquals(
            listOf(
                AccountOverviewItem("opencode", "Work OpenCode", needsSignIn = null, quotaSummary = null),
                AccountOverviewItem("devin", "Main Devin", needsSignIn = "expired", quotaSummary = null),
                AccountOverviewItem("opencode-go", "OpenCode Go", quotaSummary = "30d 62%"),
                AccountOverviewItem("grok", "Grok", quotaSummary = "5h 25% · 7d 50%"),
                AccountOverviewItem("antigravity", "ag@example.com", quotaSummary = "7d 33%"),
                AccountOverviewItem("cursor", "Cursor", quotaSummary = "Auto 34% · Composer 12%"),
                AccountOverviewItem("deepseek", "DeepSeek", quotaSummary = "$12.50"),
                AccountOverviewItem("mistral-vibe", "Mistral Vibe", quotaSummary = "78% used"),
            ),
            overview.accounts,
        )
    }

    @Test
    fun hostedReviewSummaryReturnsNullForEmptyNullOrInvalidNumber() {
        assertNull(HostedReviewSummary.parse(JSONObject()))
        assertNull(
            HostedReviewSummary.parse(
                JSONObject()
                    .put("review", JSONObject.NULL)
                    .put("readOutcome", "cached"),
            ),
        )
        assertNull(
            HostedReviewSummary.parse(
                JSONObject()
                    .put("provider", "github")
                    .put("number", 0)
                    .put("title", "Invalid PR"),
            ),
        )
        assertNull(
            HostedReviewSummary.parse(
                JSONObject()
                    .put("readOutcome", "provider")
                    .put(
                        "review",
                        JSONObject()
                            .put("provider", "github")
                            .put("number", -5)
                            .put("title", "Negative PR"),
                    ),
            ),
        )
    }

    @Test
    fun hostedReviewSummaryParsesWrappedGitHubPrWithChecksSummaryAndConvertsToPullRequest() {
        val wrapped = JSONObject()
            .put("readOutcome", "provider")
            .put(
                "review",
                JSONObject()
                    .put("provider", "github")
                    .put("number", 42)
                    .put("title", "Add watch accounts screen")
                    .put("state", "open")
                    .put("url", "https://github.com/org/repo/pull/42")
                    .put("status", "success")
                    .put(
                        "checksSummary",
                        JSONObject()
                            .put("state", "success")
                            .put("total", 5)
                            .put("passed", 4)
                            .put("failed", 0)
                            .put("pending", 1)
                            .put("neutral", 0),
                    )
                    .put("mergeable", "MERGEABLE")
                    .put("reviewDecision", "APPROVED")
                    .put("baseRefName", "main"),
            )

        val review = HostedReviewSummary.parse(wrapped)
        assertNotNull(review)
        review!!
        assertEquals("github", review.provider)
        assertEquals("PR", review.providerLabel)
        assertEquals(42, review.number)
        assertEquals("Add watch accounts screen", review.title)
        assertEquals("open", review.state)
        assertTrue(review.isOpenOrDraft)
        assertEquals("https://github.com/org/repo/pull/42", review.url)
        assertEquals("success", review.status)
        assertEquals(4, review.passedChecks)
        assertEquals(0, review.failedChecks)
        assertEquals(1, review.pendingChecks)
        assertEquals(5, review.totalChecks)
        assertEquals("MERGEABLE", review.mergeable)
        assertEquals("APPROVED", review.reviewDecision)
        assertEquals("main", review.baseRefName)
        assertEquals("provider", review.readOutcome)

        val pr = review.toPullRequest()
        assertEquals(42, pr.number)
        assertEquals("Add watch accounts screen", pr.title)
        assertEquals("open", pr.state)
        assertEquals("success", pr.checksStatus)
        assertEquals(4, pr.checksPassed)
        assertEquals(0, pr.checksFailed)
        assertEquals(1, pr.checksPending)
        assertEquals(5, pr.checksTotal)
        assertEquals("APPROVED", pr.reviewDecision)
        assertFalse(pr.conflicting)
        assertEquals("main", pr.baseRef)
    }

    @Test
    fun hostedReviewSummaryParsesUnwrappedGitLabMrConflictingAndChangesRequested() {
        val mrJson = JSONObject()
            .put("provider", "gitlab")
            .put("number", 17)
            .put("title", "Refactor review pipeline")
            .put("state", "draft")
            .put("url", "https://gitlab.com/org/repo/-/merge_requests/17")
            .put("status", "failure")
            .put(
                "checksSummary",
                JSONObject()
                    .put("state", "failure")
                    .put("total", 3)
                    .put("passed", 1)
                    .put("failed", 2)
                    .put("pending", 0)
                    .put("neutral", 0)
                    .put("scope", "pipeline"),
            )
            .put("mergeable", "CONFLICTING")
            .put("reviewDecision", "CHANGES_REQUESTED")
            .put("baseRefName", "develop")

        val mr = HostedReviewSummary.parse(mrJson)!!
        assertEquals("gitlab", mr.provider)
        assertEquals("MR", mr.providerLabel)
        assertTrue(mr.isOpenOrDraft)
        assertNull(mr.readOutcome)
        assertEquals(2, mr.failedChecks)
        assertEquals("CONFLICTING", mr.mergeable)
        assertEquals("CHANGES_REQUESTED", mr.reviewDecision)

        val pr = mr.toPullRequest()
        assertEquals(17, pr.number)
        assertEquals("draft", pr.state)
        assertEquals("failure", pr.checksStatus)
        assertEquals(1, pr.checksPassed)
        assertEquals(2, pr.checksFailed)
        assertEquals(0, pr.checksPending)
        assertEquals(3, pr.checksTotal)
        assertTrue(pr.conflicting)
        assertEquals("CHANGES_REQUESTED", pr.reviewDecision)
        assertEquals("develop", pr.baseRef)

        assertEquals("PR", mr.copy(provider = "bitbucket").providerLabel)
        assertEquals("PR", mr.copy(provider = "azure-devops").providerLabel)
        assertEquals("PR", mr.copy(provider = "gitea").providerLabel)
        assertEquals("Review", mr.copy(provider = "unsupported").providerLabel)
        assertFalse(mr.copy(state = "merged").isOpenOrDraft)
        assertFalse(mr.copy(state = "closed").isOpenOrDraft)
    }
}
