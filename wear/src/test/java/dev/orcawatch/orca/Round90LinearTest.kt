package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round90LinearTest {
    private fun keysOf(json: JSONObject): Set<String> = json.keys().asSequence().toSet()

    @Test
    fun isConcreteLinearWorkspaceIdRejectsBlankAndAllCaseInsensitively() {
        assertFalse(isConcreteLinearWorkspaceId(null))
        assertFalse(isConcreteLinearWorkspaceId(""))
        assertFalse(isConcreteLinearWorkspaceId("   "))
        assertFalse(isConcreteLinearWorkspaceId("all"))
        assertFalse(isConcreteLinearWorkspaceId("ALL"))
        assertFalse(isConcreteLinearWorkspaceId("All"))
        assertFalse(isConcreteLinearWorkspaceId("  aLl  "))

        assertTrue(isConcreteLinearWorkspaceId("ws-1"))
        assertTrue(isConcreteLinearWorkspaceId("  ws-1  "))
        assertTrue(isConcreteLinearWorkspaceId("allow"))
        assertTrue(isConcreteLinearWorkspaceId("all-teams"))
    }

    @Test
    fun priorityOptionsMatchLinearContract() {
        assertEquals(
            listOf(
                LinearPriorityOption(0, "None"),
                LinearPriorityOption(1, "Urgent"),
                LinearPriorityOption(2, "High"),
                LinearPriorityOption(3, "Medium"),
                LinearPriorityOption(4, "Low"),
            ),
            LINEAR_PRIORITY_OPTIONS,
        )
    }

    @Test
    fun projectSummaryParsesFullOrcaPayloadAndBuildsSubtitle() {
        val json = JSONObject(
            """
            {
              "id": " proj-1 ",
              "slugId": "abc123",
              "workspaceId": "ws-acme",
              "workspaceName": "Acme",
              "name": " Watch Companion ",
              "description": "Ship Linear project browsing on Wear OS.",
              "status": { "id": "st-1", "name": "In Progress", "type": "started", "color": "#f2c94c" },
              "health": "onTrack",
              "priority": 2,
              "priorityLabel": "High",
              "lead": { "id": "u-1", "displayName": "Narun" },
              "teams": [
                { "id": "t-1", "name": "Engineering", "key": "ENG" },
                { "id": "t-2", "name": "", "key": "DES" },
                { "id": "t-3", "name": "   ", "key": "  " }
              ],
              "progress": 0.625,
              "issueCount": 12,
              "completedIssueCount": 7,
              "targetDate": "2026-12-31"
            }
            """.trimIndent(),
        )

        val summary = LinearProjectSummary.parse(json)
        assertNotNull(summary)
        summary!!
        assertEquals("proj-1", summary.id)
        assertEquals("abc123", summary.slugId)
        assertEquals("ws-acme", summary.workspaceId)
        assertEquals("Acme", summary.workspaceName)
        assertEquals("Watch Companion", summary.name)
        assertEquals("Ship Linear project browsing on Wear OS.", summary.description)
        assertEquals("In Progress", summary.status)
        assertEquals("onTrack", summary.health)
        assertEquals(2, summary.priority)
        assertEquals("High", summary.priorityLabel)
        assertEquals("Narun", summary.leadName)
        assertEquals(listOf("Engineering", "DES"), summary.teamNames)
        assertEquals(0.625, summary.progress!!, 0.0001)
        assertEquals(12, summary.issueCount)
        assertEquals(7, summary.completedIssueCount)
        assertEquals("2026-12-31", summary.targetDate)
        assertEquals("In Progress · 63% · 7/12 · Engineering, DES · Acme", summary.subtitle)
        assertEquals("In Progress · 63% · 7/12 · Engineering, DES", summary.detailSubtitle)
    }

    @Test
    fun parseLinearCollectionMetaReadsHasMoreAndFormatsWorkspaceErrors() {
        assertEquals(LinearCollectionMeta(), parseLinearCollectionMeta(JSONObject("{}")))
        assertEquals(
            LinearCollectionMeta(hasMore = false, errors = emptyList()),
            parseLinearCollectionMeta(JSONObject("""{"hasMore":"true","errors":"not-an-array"}""")),
        )

        val meta = parseLinearCollectionMeta(
            JSONObject()
                .put("hasMore", true)
                .put(
                    "errors",
                    JSONArray()
                        .put("  Direct error  ")
                        .put("   ")
                        .put(42)
                        .put(
                            JSONObject()
                                .put("workspaceId", "ws-1")
                                .put("workspaceName", "Acme")
                                .put("type", "auth")
                                .put("message", " Reconnect required "),
                        )
                        .put(
                            JSONObject()
                                .put("workspaceId", "ws-2")
                                .put("workspaceName", "   ")
                                .put("message", "Rate limited"),
                        )
                        .put(JSONObject().put("workspaceName", "Ignored").put("message", "   ")),
                ),
        )
        assertEquals(
            LinearCollectionMeta(
                hasMore = true,
                errors = listOf("Direct error", "Acme: Reconnect required", "Rate limited"),
            ),
            meta,
        )
    }

    @Test
    fun projectSummaryHandlesMinimalFallbacksAndInvalidFields() {
        assertNull(LinearProjectSummary.parse(JSONObject().put("name", "No Id")))
        assertNull(LinearProjectSummary.parse(JSONObject().put("id", "   ").put("name", "Blank Id")))
        assertNull(LinearProjectSummary.parse(JSONObject().put("id", "p1")))
        assertNull(LinearProjectSummary.parse(JSONObject().put("id", "p1").put("name", "  ")))

        val withDerivedLabel = LinearProjectSummary.parse(
            JSONObject()
                .put("id", "p2")
                .put("name", "Backlog Cleanup")
                .put("status", "Planned")
                .put("priority", 1)
                .put("progress", 75.0)
                .put("issueCount", 1)
                .put("completedIssueCount", JSONObject.NULL),
        )!!
        assertEquals("Planned", withDerivedLabel.status)
        assertEquals("Urgent", withDerivedLabel.priorityLabel)
        assertEquals(75.0, withDerivedLabel.progress!!, 0.0001)
        assertEquals(1, withDerivedLabel.issueCount)
        assertNull(withDerivedLabel.completedIssueCount)
        assertEquals("Planned · 75% · 1 issue", withDerivedLabel.subtitle)

        val withBadNumbers = LinearProjectSummary.parse(
            JSONObject()
                .put("id", "p3")
                .put("name", "Edge Cases")
                .put("priority", 2.5)
                .put("progress", "0.5")
                .put("issueCount", -3)
                .put("completedIssueCount", 4.2),
        )!!
        assertNull(withBadNumbers.priority)
        assertNull(withBadNumbers.priorityLabel)
        assertNull(withBadNumbers.progress)
        assertNull(withBadNumbers.issueCount)
        assertNull(withBadNumbers.completedIssueCount)
        assertEquals("", withBadNumbers.subtitle)

        val zeroPriority = LinearProjectSummary.parse(
            JSONObject()
                .put("id", "p4")
                .put("name", "Zero Priority")
                .put("priority", 0)
                .put("issueCount", 3)
                .put("progress", 0.0),
        )!!
        assertEquals(0, zeroPriority.priority)
        assertNull(zeroPriority.priorityLabel)
        assertEquals("0% · 3 issues", zeroPriority.subtitle)

        val floatZeroProgress = LinearProjectSummary(id = "p5", name = "NaN Progress", progress = Double.NaN)
        assertEquals("", floatZeroProgress.subtitle)
        val overHundredProgress = LinearProjectSummary(id = "p6", name = "Over", progress = 140.0)
        assertEquals("100%", overHundredProgress.subtitle)
        val negativeProgress = LinearProjectSummary(id = "p7", name = "Negative", progress = -0.2)
        assertEquals("0%", negativeProgress.subtitle)
    }

    @Test
    fun projectDetailParsesMilestonesAndLatestUpdate() {
        assertNull(LinearProjectDetail.parse(JSONObject().put("name", "Missing id")))

        val json = JSONObject()
            .put("id", "proj-2")
            .put("name", "Q4 Launch")
            .put("workspaceId", "ws-1")
            .put(
                "milestones",
                JSONArray()
                    .put(JSONObject().put("id", "m1").put("name", "Alpha"))
                    .put(JSONObject().put("id", "m2").put("name", "   "))
                    .put(JSONObject().put("id", "m3").put("name", "GA"))
                    .put("ignored-non-object"),
            )
            .put(
                "latestUpdate",
                JSONObject()
                    .put("id", "u1")
                    .put("body", "  On track for Friday.  ")
                    .put("health", "onTrack"),
            )

        val detail = LinearProjectDetail.parse(json)!!
        assertEquals("proj-2", detail.summary.id)
        assertEquals(listOf("Alpha", "GA"), detail.milestones)
        assertEquals("On track for Friday.", detail.latestUpdate)

        val stringUpdate = LinearProjectDetail.parse(
            JSONObject()
                .put("id", "proj-3")
                .put("name", "String Update")
                .put("latestUpdate", " Shipped beta "),
        )!!
        assertTrue(stringUpdate.milestones.isEmpty())
        assertEquals("Shipped beta", stringUpdate.latestUpdate)

        val blankUpdateBody = LinearProjectDetail.parse(
            JSONObject()
                .put("id", "proj-4")
                .put("name", "Blank Update")
                .put("latestUpdate", JSONObject().put("id", "u2").put("body", "  ")),
        )!!
        assertNull(blankUpdateBody.latestUpdate)
    }

    @Test
    fun linearListProjectsParamsClampsLimitAndOmitsBlankOptionalFields() {
        val defaults = linearListProjectsParams()
        assertEquals(setOf("limit"), keysOf(defaults))
        assertEquals(20, defaults.getInt("limit"))

        val blank = linearListProjectsParams(query = "   ", limit = 0, workspaceId = "  ", force = false)
        assertEquals(setOf("limit"), keysOf(blank))
        assertEquals(1, blank.getInt("limit"))

        val allWithForce = linearListProjectsParams(query = " watch ", limit = 999, workspaceId = " all ", force = true)
        assertEquals(setOf("query", "limit", "workspaceId", "force"), keysOf(allWithForce))
        assertEquals("watch", allWithForce.getString("query"))
        assertEquals(50, allWithForce.getInt("limit"))
        assertEquals("all", allWithForce.getString("workspaceId"))
        assertTrue(allWithForce.getBoolean("force"))
    }

    @Test
    fun linearListProjectIssuesParamsEnforcesConcreteWorkspaceAndProjectId() {
        assertNull(linearListProjectIssuesParams("", "ws-1"))
        assertNull(linearListProjectIssuesParams("   ", "ws-1"))
        assertNull(linearListProjectIssuesParams("proj-1", ""))
        assertNull(linearListProjectIssuesParams("proj-1", "   "))
        assertNull(linearListProjectIssuesParams("proj-1", "all"))
        assertNull(linearListProjectIssuesParams("proj-1", " ALL "))

        val defaults = linearListProjectIssuesParams(" proj-1 ", " ws-1 ")!!
        assertEquals(setOf("projectId", "workspaceId", "limit"), keysOf(defaults))
        assertEquals("proj-1", defaults.getString("projectId"))
        assertEquals("ws-1", defaults.getString("workspaceId"))
        assertEquals(30, defaults.getInt("limit"))

        val forced = linearListProjectIssuesParams("proj-1", "ws-1", limit = 100, force = true)!!
        assertEquals(setOf("projectId", "workspaceId", "limit", "force"), keysOf(forced))
        assertEquals(50, forced.getInt("limit"))
        assertTrue(forced.getBoolean("force"))

        val lowLimit = linearListProjectIssuesParams("proj-1", "ws-1", limit = -5)!!
        assertEquals(1, lowLimit.getInt("limit"))
    }

    @Test
    fun linearGetProjectParamsUsesIdKeyAndEnforcesConcreteWorkspace() {
        assertNull(linearGetProjectParams("", "ws-1"))
        assertNull(linearGetProjectParams("  ", "ws-1"))
        assertNull(linearGetProjectParams("proj-1", ""))
        assertNull(linearGetProjectParams("proj-1", "all"))
        assertNull(linearGetProjectParams("proj-1", "All"))

        val defaults = linearGetProjectParams(" proj-1 ", " ws-1 ")!!
        assertEquals(setOf("id", "workspaceId"), keysOf(defaults))
        assertFalse(defaults.has("projectId"))
        assertEquals("proj-1", defaults.getString("id"))
        assertEquals("ws-1", defaults.getString("workspaceId"))

        val forced = linearGetProjectParams("proj-1", "ws-1", force = true)!!
        assertEquals(setOf("id", "workspaceId", "force"), keysOf(forced))
        assertTrue(forced.getBoolean("force"))
    }

    @Test
    fun linearIssuePriorityUpdateParamsValidatesPriorityRangeAndIssueId() {
        assertNull(linearIssuePriorityUpdateParams("", 1))
        assertNull(linearIssuePriorityUpdateParams("   ", 1))
        assertNull(linearIssuePriorityUpdateParams("iss-1", -1))
        assertNull(linearIssuePriorityUpdateParams("iss-1", 5))

        for (priority in 0..4) {
            val params = linearIssuePriorityUpdateParams(" iss-1 ", priority)!!
            assertEquals(setOf("id", "updates"), keysOf(params))
            assertEquals("iss-1", params.getString("id"))
            val updates = params.getJSONObject("updates")
            assertEquals(setOf("priority"), keysOf(updates))
            assertEquals(priority, updates.getInt("priority"))
        }

        val withWorkspace = linearIssuePriorityUpdateParams("iss-1", 2, workspaceId = " ws-2 ")!!
        assertEquals(setOf("id", "updates", "workspaceId"), keysOf(withWorkspace))
        assertEquals("ws-2", withWorkspace.getString("workspaceId"))

        val withBlankWorkspace = linearIssuePriorityUpdateParams("iss-1", 2, workspaceId = "   ")!!
        assertEquals(setOf("id", "updates"), keysOf(withBlankWorkspace))
    }
}
