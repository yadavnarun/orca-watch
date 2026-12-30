package dev.orcawatch.orca

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round89ModelsTest {
    private fun keysOf(json: JSONObject): Set<String> = json.keys().asSequence().toSet()

    @Test
    fun queuedMessageBodyFingerprintMatchesBunGoldenVector() {
        val sessionId = "quiet-chat"
        val expected = "c4f2570243d8a1d2ae1e26c3b93ff33f78f723ebc3ec3d7aacbb763776650a2b"
        val bodyWithMetadata = JSONObject(
            """{"kind":"message","role":"user","blocks":[{"type":"text","text":"Ship café 🚀   "},{"type":"image-ref","path":"/orca/agent-session-attachments/a/plan.png"}],"from":{"kind":"bot","botId":"busy-bot","chatId":"c"},"typedBy":{"kind":"mobile","deviceId":"watch-1"},"quoted":{"itemId":"m-1","text":"Earlier"},"origin":"connector","asker":{"kind":"owner","label":"Narun"},"connectorConversation":{"source":"slack","channel":"C1"},"leaveEligible":true,"connectorDelivery":{"id":"cd-1"},"connectorClaim":{"id":"cc-1"},"carriedCards":[{"id":"card-1"}],"carriedAskers":[{"id":"ask-1"}],"memorySource":{"file":"MEMORY.md"},"triggeredBy":{"kind":"automation","id":"auto-1"},"automationRun":{"runId":"run-1"},"itemOwner":{"botId":"busy-bot","itemUid":"i-one"}}""",
        )
        val bodyStripped = JSONObject(
            """{"kind":"message","role":"user","blocks":[{"type":"text","text":"Ship café 🚀   "},{"type":"image-ref","path":"/orca/agent-session-attachments/a/plan.png"}]}""",
        )

        assertEquals(expected, Mutations.queuedMessageBodyFingerprint(sessionId, bodyWithMetadata))
        assertEquals(expected, Mutations.queuedMessageBodyFingerprint(sessionId, bodyStripped))
        assertTrue(bodyWithMetadata.has("from"))
        assertTrue(bodyWithMetadata.has("itemOwner"))
    }

    @Test
    fun mutationsCanonicalNormalizesDoubles() {
        assertEquals("1", Mutations.canonical(1.0))
        assertEquals("0", Mutations.canonical(-0.0))
        assertEquals("1.5", Mutations.canonical(1.5))
        assertEquals("1", Mutations.canonical(1.0f))
        assertEquals("0", Mutations.canonical(-0.0f))
        assertEquals("9007199254740991", Mutations.canonical(9_007_199_254_740_991.0))
    }

    @Test
    fun queuedMessageUpdateEmitsExplicitNullFenceOmitsAttachmentsAndUsesUpdateMethodFingerprint() {
        val sessionId = "quiet-chat"
        val clientOpId = "op-update-1"
        val messageId = "qm-1"
        val expectedBodyFp = "a".repeat(64)
        val text = "Edited draft   "

        val nullFencePayload = Mutations.queuedMessageUpdate(
            sessionId = sessionId,
            expectedRuntimeFence = null,
            clientOperationId = clientOpId,
            messageId = messageId,
            expectedBodyFingerprint = expectedBodyFp,
            text = text,
        )

        assertEquals(setOf("messageId", "expectedBodyFingerprint", "text", "envelope"), keysOf(nullFencePayload))
        assertFalse(nullFencePayload.has("images"))
        assertFalse(nullFencePayload.has("skills"))
        assertEquals(messageId, nullFencePayload.getString("messageId"))
        assertEquals(expectedBodyFp, nullFencePayload.getString("expectedBodyFingerprint"))
        assertEquals(text, nullFencePayload.getString("text"))

        val envelope = nullFencePayload.getJSONObject("envelope")
        assertTrue(envelope.has("expectedRuntimeFence"))
        assertTrue(envelope.isNull("expectedRuntimeFence"))
        assertEquals(sessionId, envelope.getString("sessionId"))
        assertEquals(clientOpId, envelope.getString("clientOperationId"))
        val expectedFingerprint = Mutations.fingerprint(
            "agentSession.queuedMessageUpdate",
            sessionId,
            JSONObject()
                .put("messageId", messageId)
                .put("expectedBodyFingerprint", expectedBodyFp)
                .put("text", text),
        )
        assertEquals(expectedFingerprint, envelope.getString("payloadFingerprint"))

        val numericFencePayload = Mutations.queuedMessageUpdate(
            sessionId = sessionId,
            expectedRuntimeFence = 7L,
            clientOperationId = clientOpId,
            messageId = messageId,
            expectedBodyFingerprint = expectedBodyFp,
            text = text,
        )
        assertEquals(7L, numericFencePayload.getJSONObject("envelope").getLong("expectedRuntimeFence"))
    }

    @Test
    fun queuedMessageEditHoldBuildersProduceStrictShapes() {
        val acquire = Mutations.queuedMessageEditHoldAcquire(
            sessionId = "quiet-chat",
            messageId = "qm-1",
            editId = "edit-1",
            expectedBodyFingerprint = "b".repeat(64),
        )
        assertEquals(
            setOf("action", "sessionId", "messageId", "editId", "expectedBodyFingerprint"),
            keysOf(acquire),
        )
        assertEquals("acquire", acquire.getString("action"))
        assertEquals("quiet-chat", acquire.getString("sessionId"))
        assertEquals("qm-1", acquire.getString("messageId"))
        assertEquals("edit-1", acquire.getString("editId"))
        assertEquals("b".repeat(64), acquire.getString("expectedBodyFingerprint"))

        val renew = Mutations.queuedMessageEditHoldRenew("quiet-chat", "qm-1", "edit-1")
        assertEquals(setOf("action", "sessionId", "messageId", "editId"), keysOf(renew))
        assertEquals("renew", renew.getString("action"))
        assertEquals("quiet-chat", renew.getString("sessionId"))
        assertEquals("qm-1", renew.getString("messageId"))
        assertEquals("edit-1", renew.getString("editId"))

        val release = Mutations.queuedMessageEditHoldRelease("quiet-chat", "qm-1", "edit-1")
        assertEquals(setOf("action", "sessionId", "messageId", "editId"), keysOf(release))
        assertEquals("release", release.getString("action"))
        assertEquals("quiet-chat", release.getString("sessionId"))
        assertEquals("qm-1", release.getString("messageId"))
        assertEquals("edit-1", release.getString("editId"))
    }

    @Test
    fun queuedMessageComputesEditableTextImageCountAndEditability() {
        val multiBlock = QueuedMessage.parse(
            JSONObject()
                .put("messageId", "qm-multi")
                .put("position", 0)
                .put(
                    "body",
                    JSONObject()
                        .put("kind", "message")
                        .put("role", "user")
                        .put(
                            "blocks",
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", "First line   "))
                                .put(JSONObject().put("type", "image-ref").put("path", "/a.png"))
                                .put(JSONObject().put("type", "text").put("text", "Second line  "))
                                .put(JSONObject().put("type", "image-ref").put("path", "/b.png")),
                        ),
                ),
        )!!
        assertEquals("First line   \nSecond line  ", multiBlock.editableText)
        assertEquals(2, multiBlock.imageCount)
        assertNotNull(multiBlock.rawBody)
        assertTrue(multiBlock.isEditable)

        val commandMsg = QueuedMessage.parse(
            JSONObject()
                .put("messageId", "qm-cmd")
                .put(
                    "body",
                    JSONObject()
                        .put("kind", "message")
                        .put("command", JSONObject().put("name", "compact"))
                        .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", "/compact"))),
                ),
        )!!
        assertNull(commandMsg.editableText)
        assertFalse(commandMsg.isEditable)

        val automationMsg = QueuedMessage.parse(
            JSONObject()
                .put("messageId", "qm-auto")
                .put(
                    "body",
                    JSONObject()
                        .put("kind", "message")
                        .put("origin", "automation-run")
                        .put("blocks", JSONArray().put(JSONObject().put("type", "text").put("text", "Run report"))),
                ),
        )!!
        assertNull(automationMsg.editableText)
        assertFalse(automationMsg.isEditable)

        val unknownBlockMsg = QueuedMessage.parse(
            JSONObject()
                .put("messageId", "qm-unk")
                .put(
                    "body",
                    JSONObject()
                        .put("kind", "message")
                        .put(
                            "blocks",
                            JSONArray()
                                .put(JSONObject().put("type", "text").put("text", "Hi"))
                                .put(JSONObject().put("type", "file-ref").put("path", "/x.txt")),
                        ),
                ),
        )!!
        assertNull(unknownBlockMsg.editableText)
        assertFalse(unknownBlockMsg.isEditable)

        val missingBody = QueuedMessage.parse(JSONObject().put("messageId", "qm-nobody"))!!
        assertNull(missingBody.rawBody)
        assertNull(missingBody.editableText)
        assertFalse(missingBody.isEditable)

        val directNoBody = QueuedMessage(
            messageId = "qm-direct",
            position = 0,
            text = "Hello",
            state = "waiting",
            paused = false,
            pausedReason = null,
            returnedReason = null,
            queuePaused = null,
            unattended = false,
            isCommand = false,
            origin = null,
            rawBody = null,
            editableText = "Hello",
        )
        assertFalse(directNoBody.isEditable)
        assertTrue(directNoBody.copy(rawBody = JSONObject()).isEditable)
    }

    @Test
    fun coderClearableHonorsActivityClearableListedAndStateFallback() {
        val host = Host(null, "local")
        fun parseCoder(state: String, activity: JSONObject? = null): Coder {
            val json = JSONObject()
                .put("address", "orca_session_id:s-1")
                .put("state", state)
                .put("agentType", "claude")
            if (activity != null) json.put("activity", activity)
            return Coder.parse(json, "shop", host)!!
        }

        assertTrue(parseCoder("working", JSONObject().put("clearable", true)).clearable)
        assertFalse(parseCoder("done", JSONObject().put("clearable", false)).clearable)
        assertFalse(parseCoder("done", JSONObject().put("listed", false).put("clearable", true)).clearable)
        assertTrue(parseCoder("done", JSONObject().put("listed", true)).clearable)
        assertFalse(parseCoder("idle", JSONObject().put("listed", true)).clearable)
        assertTrue(parseCoder("done").clearable)
        assertFalse(parseCoder("idle").clearable)
        assertFalse(parseCoder("working").clearable)
    }

    @Test
    fun worktreeActivationResultParseReadsHostWindow() {
        val withWindow = WorktreeActivationResult.parse(
            JSONObject()
                .put("repoId", "r-shop")
                .put("worktreeId", "w1")
                .put("activated", true)
                .put("hostWindow", " main-window "),
        )!!
        assertEquals("main-window", withWindow.hostWindow)

        val blankWindow = WorktreeActivationResult.parse(
            JSONObject()
                .put("repoId", "r-shop")
                .put("worktreeId", "w1")
                .put("activated", true)
                .put("hostWindow", "   "),
        )!!
        assertNull(blankWindow.hostWindow)

        val omittedWindow = WorktreeActivationResult.parse(
            JSONObject()
                .put("repoId", "r-shop")
                .put("worktreeId", "w1")
                .put("activated", true),
        )!!
        assertNull(omittedWindow.hostWindow)
    }

    @Test
    fun gitLabDraftTitlePrefixMatchesExpectedPrefixesAndSkipsHyphenWithoutSpace() {
        val stripped = listOf(
            "Draft: Foo",
            "WIP: Foo",
            "Draft - Foo",
            "[Draft] Foo",
            "[WIP] Foo",
            "(Draft) Foo",
            "(WIP) Foo",
        )
        for (title in stripped) {
            assertEquals("title=$title", "Foo", title.replace(GITLAB_DRAFT_TITLE_PREFIX, ""))
        }
        assertEquals("Draft- Foo", "Draft- Foo".replace(GITLAB_DRAFT_TITLE_PREFIX, ""))
    }

    @Test
    fun linearIssueParsesAssigneeIdAndLabelIds() {
        val full = LinearIssue.parse(
            JSONObject()
                .put("id", "lin-142")
                .put("identifier", "ENG-142")
                .put("title", "Polish checkout")
                .put("assignee", JSONObject().put("id", " mem-maya ").put("displayName", "Maya Chen"))
                .put("labels", JSONArray().put("Bug").put("UX"))
                .put("labelIds", JSONArray().put("lbl-bug").put("lbl-ux")),
        )!!
        assertEquals("mem-maya", full.assigneeId)
        assertEquals(listOf("lbl-bug", "lbl-ux"), full.labelIds)

        val minimal = LinearIssue.parse(
            JSONObject()
                .put("id", "lin-143")
                .put("identifier", "ENG-143")
                .put("title", "Unassigned issue"),
        )!!
        assertNull(minimal.assigneeId)
        assertEquals(emptyList<String>(), minimal.labelIds)
    }

    @Test
    fun gitLabTodoParsesTargetUrlAndTargetHost() {
        val valid = GitLabTodo.parse(
            JSONObject()
                .put("id", 101L)
                .put("targetTitle", "Add timeout retries")
                .put("targetUrl", " https://gitlab.example/dev/shop/-/merge_requests/77 "),
        )!!
        assertEquals("https://gitlab.example/dev/shop/-/merge_requests/77", valid.targetUrl)
        assertEquals("gitlab.example", valid.targetHost)

        val blankUrl = GitLabTodo.parse(
            JSONObject()
                .put("id", 102L)
                .put("targetTitle", "Missing URL")
                .put("targetUrl", "   "),
        )!!
        assertEquals("", blankUrl.targetUrl)
        assertNull(blankUrl.targetHost)

        val malformedUrl = GitLabTodo.parse(
            JSONObject()
                .put("id", 103L)
                .put("targetTitle", "Malformed URL")
                .put("targetUrl", "not a valid uri ://"),
        )!!
        assertNull(malformedUrl.targetHost)

        val noHostUrl = GitLabTodo.parse(
            JSONObject()
                .put("id", 104L)
                .put("targetTitle", "Relative URL")
                .put("targetUrl", "/dev/shop/-/issues/12"),
        )!!
        assertNull(noHostUrl.targetHost)

        val httpsCustomPort = GitLabTodo.parse(
            JSONObject()
                .put("id", 105L)
                .put("targetTitle", "Custom HTTPS port")
                .put("targetUrl", "https://gitlab.example:8443/dev/shop/-/merge_requests/77"),
        )!!
        assertEquals("gitlab.example:8443", httpsCustomPort.targetHost)

        val httpsDefaultPort = GitLabTodo.parse(
            JSONObject()
                .put("id", 106L)
                .put("targetTitle", "Default HTTPS port")
                .put("targetUrl", "https://gitlab.example:443/dev/shop/-/merge_requests/77"),
        )!!
        assertEquals("gitlab.example", httpsDefaultPort.targetHost)

        val httpDefaultPort = GitLabTodo.parse(
            JSONObject()
                .put("id", 107L)
                .put("targetTitle", "Default HTTP port")
                .put("targetUrl", "http://gitlab.example:80/dev/shop/-/merge_requests/77"),
        )!!
        assertEquals("gitlab.example", httpDefaultPort.targetHost)

        val httpMismatchedPort = GitLabTodo.parse(
            JSONObject()
                .put("id", 108L)
                .put("targetTitle", "HTTP on 443")
                .put("targetUrl", "http://gitlab.example:443/dev/shop/-/merge_requests/77"),
        )!!
        assertEquals("gitlab.example:443", httpMismatchedPort.targetHost)

        val httpsMismatchedPort = GitLabTodo.parse(
            JSONObject()
                .put("id", 109L)
                .put("targetTitle", "HTTPS on 80")
                .put("targetUrl", "https://gitlab.example:80/dev/shop/-/merge_requests/77"),
        )!!
        assertEquals("gitlab.example:80", httpsMismatchedPort.targetHost)

        val upperCaseScheme = GitLabTodo.parse(
            JSONObject()
                .put("id", 110L)
                .put("targetTitle", "Uppercase scheme default port")
                .put("targetUrl", "HTTPS://gitlab.example:443/dev/shop/-/merge_requests/77"),
        )!!
        assertEquals("gitlab.example", upperCaseScheme.targetHost)
    }

    @Test
    fun agentCliUpdateCheckUsesMediumSlowTimeout() {
        assertEquals(OrcaClient.MEDIUM_SLOW_CALL_TIMEOUT_MS, timeoutForMethod("agentCliUpdate.check"))
        assertEquals(120_000L, timeoutForMethod("agentCliUpdate.check"))
    }
}
