package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round92ModelsTest {
    private val host = Host(null, "Mac")

    @Test
    fun botParsesAgentAndStrictOptionalBooleansAndOmitsDefaultsInToJson() {
        val defaultJson = JSONObject()
            .put("id", "b-1")
            .put("name", "Helper")
            .put("paused", false)
            .put("permissionMode", "ask")
            .put("agent", "   ")
            .put("firstRun", "true")
            .put("remoteOfferKickoff", 1)

        val parsedDefault = Bot.parse(defaultJson, host)
        assertNull(parsedDefault.agent)
        assertFalse(parsedDefault.firstRun)
        assertFalse(parsedDefault.remoteOfferKickoff)

        val serializedDefault = parsedDefault.toJson()
        assertFalse(serializedDefault.has("agent"))
        assertFalse(serializedDefault.has("firstRun"))
        assertFalse(serializedDefault.has("remoteOfferKickoff"))

        val explicitFalseJson = JSONObject()
            .put("id", "b-2")
            .put("name", "Older")
            .put("firstRun", false)
            .put("remoteOfferKickoff", false)
        val parsedFalse = Bot.parse(explicitFalseJson, host)
        assertFalse(parsedFalse.firstRun)
        assertFalse(parsedFalse.remoteOfferKickoff)
        assertFalse(parsedFalse.toJson().has("firstRun"))
        assertFalse(parsedFalse.toJson().has("remoteOfferKickoff"))

        val fullJson = JSONObject()
            .put("id", "b-3")
            .put("name", "Setup Bot")
            .put("paused", true)
            .put("agent", "claude")
            .put("firstRun", true)
            .put("remoteOfferKickoff", true)
        val parsedFull = Bot.parse(fullJson, host)
        assertEquals("claude", parsedFull.agent)
        assertTrue(parsedFull.firstRun)
        assertTrue(parsedFull.remoteOfferKickoff)

        val serializedFull = parsedFull.toJson()
        assertEquals("claude", serializedFull.getString("agent"))
        assertEquals(true, serializedFull.get("firstRun"))
        assertEquals(true, serializedFull.get("remoteOfferKickoff"))
        assertEquals(parsedFull, Bot.parse(JSONObject(serializedFull.toString()), host))
    }

    @Test
    fun prCreationEligibilityParsesStackedCreationSupportedStrictly() {
        val supported = PrCreationEligibility.parse(
            JSONObject("""{"provider":"github","canCreate":true,"reviewLookupOutcome":"not_found","stackedCreationSupported":true}"""),
        )
        assertTrue(supported.stackedCreationSupported)

        val falseFlag = PrCreationEligibility.parse(
            JSONObject("""{"provider":"github","canCreate":true,"reviewLookupOutcome":"not_found","stackedCreationSupported":false}"""),
        )
        assertFalse(falseFlag.stackedCreationSupported)

        val stringFlag = PrCreationEligibility.parse(
            JSONObject("""{"provider":"github","canCreate":true,"reviewLookupOutcome":"not_found","stackedCreationSupported":"true"}"""),
        )
        assertFalse(stringFlag.stackedCreationSupported)

        val missingFlag = PrCreationEligibility.parse(
            JSONObject("""{"provider":"gitlab","canCreate":false,"blockedReason":"dirty","reviewLookupOutcome":"not_found"}"""),
        )
        assertFalse(missingFlag.stackedCreationSupported)
    }

    @Test
    fun stackedPrCreatedParsesSuccessAndRejectsFailuresOrBadNumbers() {
        val created = StackedPrCreated.parse(
            JSONObject(
                """
                {
                  "ok": true,
                  "number": 42,
                  "url": "https://github.com/acme/repo/pull/42",
                  "stackNumber": 7,
                  "parentReview": { "number": 41, "url": "https://github.com/acme/repo/pull/41" }
                }
                """.trimIndent(),
            ),
        )
        assertEquals(
            StackedPrCreated(
                number = 42,
                url = "https://github.com/acme/repo/pull/42",
                stackNumber = 7,
                parentReview = 41,
            ),
            created,
        )

        val minimal = StackedPrCreated.parse(
            JSONObject("""{"number":15,"stackNumber":0,"parentReview":{"url":"https://github.com/acme/repo/pull/10"}}"""),
        )
        assertEquals(StackedPrCreated(number = 15, url = null, stackNumber = null, parentReview = null), minimal)

        assertNull(StackedPrCreated.parse(JSONObject("""{"ok":false,"number":42,"reason":"stack_conflict"}""")))
        assertNull(StackedPrCreated.parse(JSONObject("""{"ok":"true","number":42}""")))
        assertNull(StackedPrCreated.parse(JSONObject("""{"ok":true,"number":0}""")))
        assertNull(StackedPrCreated.parse(JSONObject("""{"ok":true}""")))
    }

    @Test
    fun stackedPrFailureMessageMapsAllKnownReasonsAndFallbacks() {
        val cases = mapOf(
            "stack_github_only" to "Stacked pull request creation is available only for GitHub repositories.",
            "stack_github_com_only" to "GitHub stacked pull requests are available only on GitHub.com.",
            "stack_same_parent" to "Choose a different parent branch before creating a stacked pull request.",
            "stack_parent_without_review" to "The parent branch feat/\$parent does not have an open pull request. Create that pull request first.",
            "stack_parent_ambiguous" to "Orca found multiple open pull requests for the parent branch feat/\$parent.",
            "stack_head_ambiguous" to "Orca found multiple open pull requests for the current branch feat/\$head.",
            "stack_parent_multiple_stacks" to "The selected parent pull request belongs to multiple stacks.",
            "stack_parent_closed" to "The selected parent belongs to a closed stack.",
            "stack_parent_not_top" to "Choose the top pull request in the stack as the base branch before adding another layer.",
            "stack_conflict" to "The pull request already belongs to a different GitHub stack.",
            "stacks_unavailable" to "GitHub stacked pull requests are not available for this repository.",
            "stack_parent_unverified" to "Orca could not verify the parent pull request. Retry in a moment.",
            "stack_existing_review_other_base" to "An open pull request already exists for this branch but does not target the selected parent branch.",
            "stack_creation_unconfirmed" to "Pull request creation may have completed. Retry to finish stack registration.",
            "stack_registration_unavailable" to "The pull request was created, but GitHub stacks are not available for this repository.",
            "stack_registration_failed" to "The pull request was created, but GitHub could not add it to the stack. Retry to finish stack registration.",
        )
        for ((reason, expected) in cases) {
            val payload = JSONObject()
                .put("ok", false)
                .put("reason", reason)
                .put("base", "feat/\$parent")
                .put("head", "feat/\$head")
            assertEquals(reason, expected, stackedPrFailureMessage(payload))
        }

        assertEquals(
            "Custom server error",
            stackedPrFailureMessage(JSONObject("""{"ok":false,"reason":"future_reason","error":"Custom server error"}""")),
        )
        assertEquals(
            "Sign in on your computer first.",
            stackedPrFailureMessage(JSONObject("""{"ok":false,"code":"auth_required"}""")),
        )
        assertEquals(
            "Could not create stacked pull request.",
            stackedPrFailureMessage(JSONObject("""{"ok":false}""")),
        )
    }

    @Test
    fun automationDetailAndListViewParseWrappedBareAndOwnerSelectors() {
        val wrappedSsh = AutomationDetail.parse(
            JSONObject(
                """
                {
                  "automation": {
                    "id": "auto-1",
                    "name": "Nightly checks",
                    "prompt": "Run tests",
                    "agentId": "claude",
                    "rrule": "FREQ=DAILY",
                    "timezone": "UTC",
                    "enabled": true
                  },
                  "owner": {
                    "selector": { "kind": "ssh", "targetId": "prod-box", "targetGeneration": 2 }
                  }
                }
                """.trimIndent(),
            ),
        )
        assertEquals(
            AutomationDetail(
                id = "auto-1",
                name = "Nightly checks",
                prompt = "Run tests",
                agentId = "claude",
                rrule = "FREQ=DAILY",
                timezone = "UTC",
                enabled = true,
                ownerLabel = "SSH · prod-box",
            ),
            wrappedSsh,
        )

        val bare = AutomationDetail.parse(
            JSONObject("""{"id":"auto-2","name":"Ping","enabled":"true"}"""),
        )
        assertEquals(
            AutomationDetail(
                id = "auto-2",
                name = "Ping",
                prompt = null,
                agentId = null,
                rrule = null,
                timezone = null,
                enabled = false,
                ownerLabel = null,
            ),
            bare,
        )

        assertNull(AutomationDetail.parse(JSONObject("""{"name":"Missing id"}""")))

        val list = AutomationListView.parse(
            JSONObject(
                """
                {
                  "automations": [
                    { "id": "a1", "name": "Local job", "enabled": true },
                    { "id": "a2", "name": "Remote job", "enabled": false },
                    { "id": "a3", "name": "Broken job", "enabled": true },
                    { "name": "Ignored" }
                  ],
                  "items": [
                    { "automationId": "a1", "selector": { "kind": "self" } },
                    { "automationId": "a2", "selector": { "kind": "ssh", "targetId": "linux-1", "targetGeneration": 1 } },
                    { "automationId": "a3", "selector": { "kind": "orphan", "issue": "Its SSH host is no longer registered." } }
                  ],
                  "orphanCount": 1
                }
                """.trimIndent(),
            ),
        )
        assertEquals(1, list.orphanCount)
        assertEquals(3, list.items.size)
        assertEquals("This computer", list.items[0].ownerLabel)
        assertEquals("SSH · linux-1", list.items[1].ownerLabel)
        assertEquals("Its SSH host is no longer registered.", list.items[2].ownerLabel)

        val noOrphanCount = AutomationListView.parse(
            JSONObject("""{"automations":[],"orphanCount":-2}"""),
        )
        assertEquals(0, noOrphanCount.orphanCount)
        assertTrue(noOrphanCount.items.isEmpty())
    }

    @Test
    fun vaultSearchStatusCoversAllPhasesAndValidation() {
        assertNull(VaultSearchStatus.parse(JSONObject("{}")))
        assertNull(VaultSearchStatus.parse(JSONObject("""{"enabled":"yes","phase":"idle"}""")))
        assertNull(VaultSearchStatus.parse(JSONObject("""{"enabled":true}""")))

        val disabled = VaultSearchStatus.parse(
            JSONObject("""{"enabled":false,"phase":"idle","filesIndexed":0,"filesDue":0,"filesFailed":0,"degradedRoots":[]}"""),
        )!!
        assertFalse(disabled.enabled)
        assertEquals("Search off", disabled.summaryLabel)

        val idle = VaultSearchStatus.parse(
            JSONObject("""{"enabled":true,"phase":"idle","filesIndexed":0,"filesDue":0,"filesFailed":0,"degradedRoots":[]}"""),
        )!!
        assertEquals("Idle", idle.summaryLabel)
        assertNull(idle.messagesIndexed)

        val indexing = VaultSearchStatus.parse(
            JSONObject("""{"enabled":true,"phase":"indexing","filesIndexed":12,"filesDue":5,"filesFailed":0,"degradedRoots":[]}"""),
        )!!
        assertEquals(12, indexing.filesIndexed)
        assertEquals(5, indexing.filesDue)
        assertEquals("Indexing · 5 left", indexing.summaryLabel)

        val currentWithMessages = VaultSearchStatus.parse(
            JSONObject("""{"enabled":true,"phase":"current","filesIndexed":40,"filesDue":0,"filesFailed":0,"messagesIndexed":320,"degradedRoots":[]}"""),
        )!!
        assertEquals(320, currentWithMessages.messagesIndexed)
        assertEquals("Current · 40 files · 320 msgs", currentWithMessages.summaryLabel)

        val currentWithoutMessages = VaultSearchStatus.parse(
            JSONObject("""{"enabled":true,"phase":"current","filesIndexed":40,"filesDue":0,"filesFailed":0,"degradedRoots":[]}"""),
        )!!
        assertNull(currentWithoutMessages.messagesIndexed)
        assertEquals("Current · 40 indexed", currentWithoutMessages.summaryLabel)

        val currentWithFailures = VaultSearchStatus.parse(
            JSONObject("""{"enabled":true,"phase":"current","filesIndexed":38,"filesDue":0,"filesFailed":2,"degradedRoots":[]}"""),
        )!!
        assertEquals("Current · 38 indexed · 2 failed", currentWithFailures.summaryLabel)

        val degraded = VaultSearchStatus.parse(
            JSONObject(
                """
                {
                  "enabled": true,
                  "phase": "degraded",
                  "filesIndexed": 10,
                  "filesDue": 0,
                  "filesFailed": 1,
                  "degradedRoots": [
                    { "reason": "unreadable" },
                    { "reason": "missing" }
                  ]
                }
                """.trimIndent(),
            ),
        )!!
        assertEquals(2, degraded.degradedCount)
        assertEquals("Degraded · 2 issues", degraded.summaryLabel)

        val closed = VaultSearchStatus.parse(
            JSONObject("""{"enabled":true,"phase":"closed","filesIndexed":0,"filesDue":0,"filesFailed":0,"degradedRoots":[]}"""),
        )!!
        assertEquals("Closed", closed.summaryLabel)
    }

    @Test
    fun orcaProjectSummaryAndGroupParseLists() {
        val projects = OrcaProjectSummary.parseList(
            JSONObject(
                """
                {
                  "projects": [
                    {
                      "id": "proj-1",
                      "displayName": "Orca Watch",
                      "shortCode": "OW",
                      "badgeColor": "#3366ff",
                      "kind": "git",
                      "isStandalone": true,
                      "sourceRepoIds": ["repo-1", "  ", "repo-2"]
                    },
                    { "id": "proj-2" }
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(
            listOf(
                OrcaProjectSummary(
                    id = "proj-1",
                    displayName = "Orca Watch",
                    shortCode = "OW",
                    badgeColor = "#3366ff",
                    kind = "git",
                    isStandalone = true,
                    sourceRepoIds = listOf("repo-1", "repo-2"),
                ),
            ),
            projects,
        )

        val groups = OrcaProjectGroup.parseList(
            JSONObject(
                """
                {
                  "groups": [
                    {
                      "id": "grp-1",
                      "name": "Mobile",
                      "parentGroupId": "grp-root",
                      "tabOrder": 3,
                      "isCollapsed": true,
                      "color": "#ff9900"
                    },
                    {
                      "id": "grp-2",
                      "name": "Tools",
                      "parentGroupId": null,
                      "isCollapsed": "true"
                    },
                    { "name": "Missing id" }
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(
            listOf(
                OrcaProjectGroup(
                    id = "grp-1",
                    name = "Mobile",
                    parentGroupId = "grp-root",
                    tabOrder = 3,
                    isCollapsed = true,
                    color = "#ff9900",
                ),
                OrcaProjectGroup(
                    id = "grp-2",
                    name = "Tools",
                    parentGroupId = null,
                    tabOrder = 0,
                    isCollapsed = false,
                    color = null,
                ),
            ),
            groups,
        )
    }

    @Test
    fun skillSummaryParsesBothFullAndCompactDiscoveryResults() {
        val full = SkillSummary.parseList(
            JSONObject(
                """
                {
                  "skills": [
                    {
                      "name": "review-pr",
                      "description": "Review pull requests",
                      "sourceKind": "repo",
                      "sourceLabel": "Project skills",
                      "rootPath": "/repo/.claude/skills"
                    },
                    {
                      "name": "legacy-skill",
                      "description": "Legacy source field",
                      "source": "user"
                    },
                    { "description": "No name" }
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertEquals(2, full.size)
        assertEquals(
            SkillSummary(
                name = "review-pr",
                description = "Review pull requests",
                sourceKind = "repo",
                scope = "Project skills",
                root = "/repo/.claude/skills",
                subtitle = "Repo · Project skills · Review pull requests",
            ),
            full[0],
        )
        assertEquals(
            SkillSummary(
                name = "legacy-skill",
                description = "Legacy source field",
                sourceKind = null,
                scope = "user",
                root = null,
                subtitle = "user · Legacy source field",
            ),
            full[1],
        )

        val compactPayload = JSONObject()
            .put("compact", true)
            .put("roots", JSONArray().put("").put("/Users/dev/.claude/skills"))
            .put(
                "skills",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("name", "commit")
                            .put("description", "Craft clean commits")
                            .put("sourceKind", "home")
                            .put("rootIndex", 1)
                            .put("skillFilePath", "/commit/SKILL.md"),
                    )
                    .put(
                        JSONObject()
                            .put("name", "lint")
                            .put("sourceKind", "plugin")
                            .put("pluginName", "eslint")
                            .put("rootIndex", 1)
                            .put("skillFilePath", "/lint/SKILL.md"),
                    )
                    .put(
                        JSONObject()
                            .put("name", "bad-index")
                            .put("sourceKind", "home")
                            .put("rootIndex", 5)
                            .put("skillFilePath", "/bad/SKILL.md"),
                    )
                    .put(
                        JSONObject()
                            .put("name", "negative-index")
                            .put("sourceKind", "home")
                            .put("rootIndex", -1)
                            .put("skillFilePath", "/neg/SKILL.md"),
                    )
                    .put(
                        JSONObject()
                            .put("name", "no-root")
                            .put("sourceKind", "bundled")
                            .put("skillFilePath", "/builtin/SKILL.md"),
                    ),
            )
        val compact = SkillSummary.parseList(compactPayload)
        assertEquals(3, compact.size)
        assertNotNull(compact.find { it.name == "commit" })
        assertEquals(
            SkillSummary(
                name = "commit",
                description = "Craft clean commits",
                sourceKind = "home",
                scope = "home",
                root = "/Users/dev/.claude/skills",
                subtitle = "Home · Craft clean commits",
            ),
            compact[0],
        )
        assertEquals(
            SkillSummary(
                name = "lint",
                description = null,
                sourceKind = "plugin",
                scope = "eslint",
                root = "/Users/dev/.claude/skills",
                subtitle = "Plugin · eslint",
            ),
            compact[1],
        )
        assertEquals(
            SkillSummary(
                name = "no-root",
                description = null,
                sourceKind = "bundled",
                scope = "bundled",
                root = null,
                subtitle = "Bundled",
            ),
            compact[2],
        )
    }
}
