package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round85ModelsTest {
    @Test
    fun linearStatusParsesHealthyConnectedAndTrimsFields() {
        val status = LinearStatus.parse(
            JSONObject()
                .put("connected", true)
                .put(
                    "viewer",
                    JSONObject()
                        .put("displayName", " Ada Lovelace ")
                        .put("email", " ada@example.com ")
                        .put("organizationName", " Analytical Engine "),
                )
                .put("selectedWorkspaceId", " ws-1 ")
                .put("credentialError", "   ")
                .put("credentialProtection", " safeStorage "),
        )

        assertTrue(status.connected)
        assertEquals("Ada Lovelace", status.viewerName)
        assertEquals("ada@example.com", status.viewerEmail)
        assertEquals("Analytical Engine", status.organizationName)
        assertEquals("ws-1", status.selectedWorkspaceId)
        assertNull(status.credentialError)
        assertEquals("safeStorage", status.credentialProtection)
        assertFalse(status.hasIssue)
        assertNull(status.bannerLabel)
        assertEquals("Analytical Engine", status.scopeLabel)
    }

    @Test
    fun linearStatusHandlesDisconnectedAuthErrorPlaintextAndPriority() {
        val missingConnected = LinearStatus.parse(JSONObject())
        assertFalse(missingConnected.connected)
        assertNull(missingConnected.viewerName)
        assertNull(missingConnected.viewerEmail)
        assertNull(missingConnected.organizationName)
        assertNull(missingConnected.selectedWorkspaceId)
        assertNull(missingConnected.credentialError)
        assertNull(missingConnected.credentialProtection)
        assertTrue(missingConnected.hasIssue)
        assertEquals("Linear disconnected — sign in on desktop", missingConnected.bannerLabel)
        assertNull(missingConnected.scopeLabel)

        val disconnectedWithErrors = LinearStatus.parse(
            JSONObject()
                .put("connected", false)
                .put("viewer", JSONObject.NULL)
                .put("credentialError", "token expired")
                .put("credentialProtection", "plaintext"),
        )
        assertTrue(disconnectedWithErrors.hasIssue)
        assertEquals("Linear disconnected — sign in on desktop", disconnectedWithErrors.bannerLabel)

        val authErrorAndPlaintext = LinearStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("credentialError", " invalid token ")
                .put("credentialProtection", "plaintext"),
        )
        assertTrue(authErrorAndPlaintext.hasIssue)
        assertEquals("Linear auth error: invalid token", authErrorAndPlaintext.bannerLabel)

        val plaintextOnly = LinearStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("credentialError", JSONObject.NULL)
                .put("credentialProtection", "plaintext"),
        )
        assertTrue(plaintextOnly.hasIssue)
        assertEquals("Linear credentials unsealed on desktop", plaintextOnly.bannerLabel)
    }

    @Test
    fun linearStatusScopeLabelUsesAllWorkspacesOrOrganizationName() {
        val allWorkspaces = LinearStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("viewer", JSONObject().put("organizationName", "Acme"))
                .put("selectedWorkspaceId", "all"),
        )
        assertEquals("All workspaces", allWorkspaces.scopeLabel)

        val allWithoutOrg = LinearStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("selectedWorkspaceId", " all "),
        )
        assertEquals("All workspaces", allWithoutOrg.scopeLabel)

        val blankViewer = LinearStatus.parse(
            JSONObject()
                .put(
                    "viewer",
                    JSONObject()
                        .put("displayName", "")
                        .put("email", "   ")
                        .put("organizationName", JSONObject.NULL),
                )
                .put("selectedWorkspaceId", "ws-2"),
        )
        assertNull(blankViewer.viewerName)
        assertNull(blankViewer.viewerEmail)
        assertNull(blankViewer.organizationName)
        assertNull(blankViewer.scopeLabel)
    }

    @Test
    fun jiraStatusParsesHealthyConnectedAndMatchesActiveSiteId() {
        val status = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put(
                    "viewer",
                    JSONObject()
                        .put("displayName", " Grace Hopper ")
                        .put("email", " grace@example.com "),
                )
                .put("activeSiteId", " site-2 ")
                .put("selectedSiteId", " site-2 ")
                .put("credentialProtection", "safeStorage")
                .put(
                    "sites",
                    JSONArray()
                        .put(JSONObject().put("id", "site-1").put("displayName", "First").put("siteUrl", "https://first.example"))
                        .put(JSONObject().put("id", " site-2 ").put("displayName", " Second ").put("siteUrl", "https://second.example")),
                ),
        )

        assertTrue(status.connected)
        assertEquals("Grace Hopper", status.viewerName)
        assertEquals("grace@example.com", status.viewerEmail)
        assertEquals("Second", status.activeSiteName)
        assertEquals("site-2", status.selectedSiteId)
        assertNull(status.credentialError)
        assertEquals("safeStorage", status.credentialProtection)
        assertFalse(status.hasIssue)
        assertNull(status.bannerLabel)
        assertEquals("Second", status.scopeLabel)
    }

    @Test
    fun jiraStatusSiteNameResolutionAndFallbacks() {
        val urlFallback = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", "site-1")
                .put(
                    "sites",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "site-1")
                            .put("displayName", "   ")
                            .put("siteUrl", " https://acme.atlassian.net "),
                    ),
                ),
        )
        assertEquals("https://acme.atlassian.net", urlFallback.activeSiteName)
        assertEquals("https://acme.atlassian.net", urlFallback.scopeLabel)

        val singleSiteWithoutActiveId = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", JSONObject.NULL)
                .put(
                    "sites",
                    JSONArray()
                        .put("ignored-non-object")
                        .put(JSONObject().put("id", "only").put("displayName", "Only Site")),
                ),
        )
        assertEquals("Only Site", singleSiteWithoutActiveId.activeSiteName)

        val singleSiteUrlFallbackWithoutActiveId = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put(
                    "sites",
                    JSONArray().put(JSONObject().put("id", "only").put("siteUrl", "https://only.atlassian.net")),
                ),
        )
        assertEquals("https://only.atlassian.net", singleSiteUrlFallbackWithoutActiveId.activeSiteName)

        val multiSiteWithoutActiveId = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put(
                    "sites",
                    JSONArray()
                        .put(JSONObject().put("id", "s1").put("displayName", "One"))
                        .put(JSONObject().put("id", "s2").put("displayName", "Two")),
                ),
        )
        assertNull(multiSiteWithoutActiveId.activeSiteName)
        assertNull(multiSiteWithoutActiveId.scopeLabel)

        val unmatchedActiveSiteId = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", "missing")
                .put(
                    "sites",
                    JSONArray().put(JSONObject().put("id", "s1").put("displayName", "One")),
                ),
        )
        assertNull(unmatchedActiveSiteId.activeSiteName)
        assertNull(unmatchedActiveSiteId.scopeLabel)

        val nullSites = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("viewer", JSONObject.NULL)
                .put("sites", JSONObject.NULL),
        )
        assertNull(nullSites.viewerName)
        assertNull(nullSites.viewerEmail)
        assertNull(nullSites.activeSiteName)
        assertNull(nullSites.scopeLabel)
    }

    @Test
    fun jiraStatusHandlesDisconnectedAuthErrorPlaintextAndAllSitesScope() {
        val missingConnected = JiraStatus.parse(JSONObject())
        assertFalse(missingConnected.connected)
        assertTrue(missingConnected.hasIssue)
        assertEquals("Jira disconnected — sign in on desktop", missingConnected.bannerLabel)
        assertNull(missingConnected.scopeLabel)

        val disconnectedWithErrors = JiraStatus.parse(
            JSONObject()
                .put("connected", false)
                .put("credentialError", "revoked")
                .put("credentialProtection", "plaintext"),
        )
        assertTrue(disconnectedWithErrors.hasIssue)
        assertEquals("Jira disconnected — sign in on desktop", disconnectedWithErrors.bannerLabel)

        val authErrorAndPlaintext = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("credentialError", " 401 unauthorized ")
                .put("credentialProtection", "plaintext"),
        )
        assertTrue(authErrorAndPlaintext.hasIssue)
        assertEquals("Jira auth error: 401 unauthorized", authErrorAndPlaintext.bannerLabel)

        val plaintextOnly = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("credentialError", " ")
                .put("credentialProtection", "plaintext"),
        )
        assertTrue(plaintextOnly.hasIssue)
        assertEquals("Jira credentials unsealed on desktop", plaintextOnly.bannerLabel)

        val allSites = JiraStatus.parse(
            JSONObject()
                .put("connected", true)
                .put("activeSiteId", "site-1")
                .put("selectedSiteId", " all ")
                .put(
                    "sites",
                    JSONArray().put(JSONObject().put("id", "site-1").put("displayName", "One")),
                ),
        )
        assertEquals("One", allSites.activeSiteName)
        assertEquals("All sites", allSites.scopeLabel)
    }
}
