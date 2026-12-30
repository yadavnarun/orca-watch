package dev.orcawatch.orca

import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MutationsCreateAttachTest {
    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun keysOf(json: JSONObject): Set<String> = json.keys().asSequence().toSet()

    @Test
    fun createSessionBareDraftOmitsOptionalKeysAndMatchesOrcaDigest() {
        val request = Mutations.createSession(
            sessionId = "sess-create-1",
            operationId = "op-create-1",
            worktree = "wt-main",
            agent = "claude",
        )
        val withEmptyOptions = Mutations.createSession(
            sessionId = "sess-create-1",
            operationId = "op-create-2",
            worktree = "wt-main",
            agent = "claude",
            options = emptyMap(),
        )

        assertEquals(setOf("envelope", "worktree", "agent"), keysOf(request))
        assertEquals(setOf("envelope", "worktree", "agent"), keysOf(withEmptyOptions))
        assertFalse(request.has("firstMessage"))
        assertFalse(request.has("resumeFrom"))
        assertFalse(request.has("forkFrom"))
        assertFalse(request.has("tabId"))
        assertFalse(request.has("optionsMode"))
        assertFalse(request.has("options"))
        assertEquals("wt-main", request.getString("worktree"))
        assertEquals("claude", request.getString("agent"))

        val envelope = request.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(envelope),
        )
        assertEquals("sess-create-1", envelope.getString("sessionId"))
        assertEquals("op-create-1", envelope.getString("clientOperationId"))
        assertTrue(envelope.isNull("expectedRuntimeFence"))
        assertEquals(JSONObject.NULL, envelope.get("expectedRuntimeFence"))

        val expectedCanonical =
            """{"fields":{"agent":"claude","worktree":"wt-main"},"method":"agentSession.create","sessionId":"sess-create-1"}"""
        val orcaDigest = "699f7c83b6329d334959c06ff8f3b5122dd5b6d4d93aecf187ad9744cc4b53b9"
        assertEquals(orcaDigest, sha256(expectedCanonical))
        assertEquals(orcaDigest, envelope.getString("payloadFingerprint"))
        assertEquals(orcaDigest, withEmptyOptions.getJSONObject("envelope").getString("payloadFingerprint"))
    }

    @Test
    fun createSessionWithOptionsIncludesSortedOptionsAndMatchesOrcaDigest() {
        val first = Mutations.createSession(
            sessionId = "sess-create-2",
            operationId = "op-opts-1",
            worktree = "wt-main",
            agent = "codex",
            options = linkedMapOf("model" to "gpt-5", "effort" to "high"),
        )
        val reordered = Mutations.createSession(
            sessionId = "sess-create-2",
            operationId = "op-opts-2",
            worktree = "wt-main",
            agent = "codex",
            options = linkedMapOf("effort" to "high", "model" to "gpt-5"),
        )

        assertEquals(setOf("envelope", "worktree", "agent", "options"), keysOf(first))
        assertFalse(first.has("firstMessage"))
        assertFalse(first.has("resumeFrom"))
        assertFalse(first.has("forkFrom"))
        assertFalse(first.has("tabId"))
        assertFalse(first.has("optionsMode"))

        val options = first.getJSONObject("options")
        assertEquals(setOf("model", "effort"), keysOf(options))
        assertEquals("gpt-5", options.getString("model"))
        assertEquals("high", options.getString("effort"))

        val envelope = first.getJSONObject("envelope")
        assertTrue(envelope.isNull("expectedRuntimeFence"))
        val expectedCanonical =
            """{"fields":{"agent":"codex","options":{"effort":"high","model":"gpt-5"},"worktree":"wt-main"},"method":"agentSession.create","sessionId":"sess-create-2"}"""
        val orcaDigest = "9bca88674142d015ac0c8289344c407ef38a11db41976c360de950210744c284"
        assertEquals(orcaDigest, sha256(expectedCanonical))
        assertEquals(orcaDigest, envelope.getString("payloadFingerprint"))
        assertEquals(orcaDigest, reordered.getJSONObject("envelope").getString("payloadFingerprint"))
    }

    @Test
    fun ensureSessionWithoutProviderHandleUsesNullFenceAndAttachDigest() {
        val location = JSONObject()
            .put("executionHostId", "host-1")
            .put("wslDistro", JSONObject.NULL)
            .put("workspaceId", "ws-1")
            .put("workspaceKind", "git-worktree")
        val accountHome = JSONObject()
            .put("variable", "CLAUDE_CONFIG_DIR")
            .put("path", "/Users/test/.claude")

        val request = Mutations.ensureSession(
            sessionId = "sess-ens-1",
            expectedRuntimeFence = null,
            operationId = "op-ens-1",
            location = location,
            provider = "claude",
            agent = "claude",
            accountHome = accountHome,
        )

        assertEquals(
            setOf("envelope", "location", "provider", "agent", "accountHome", "runtimeKind"),
            keysOf(request),
        )
        assertFalse(request.has("providerHandle"))
        assertFalse(request.has("adoptedProviderHandle"))
        assertFalse(request.has("expectedRuntimeFence"))
        assertEquals("claude", request.getString("provider"))
        assertEquals("claude", request.getString("agent"))
        assertEquals("native", request.getString("runtimeKind"))

        val envelope = request.getJSONObject("envelope")
        assertEquals(
            setOf("sessionId", "clientOperationId", "expectedRuntimeFence", "payloadFingerprint"),
            keysOf(envelope),
        )
        assertEquals("sess-ens-1", envelope.getString("sessionId"))
        assertEquals("op-ens-1", envelope.getString("clientOperationId"))
        assertTrue(envelope.isNull("expectedRuntimeFence"))
        assertEquals(JSONObject.NULL, envelope.get("expectedRuntimeFence"))

        val expectedCanonical =
            """{"fields":{"accountHome":{"path":"/Users/test/.claude","variable":"CLAUDE_CONFIG_DIR"},"agent":"claude","expectedRuntimeFence":null,"location":{"executionHostId":"host-1","workspaceId":"ws-1","workspaceKind":"git-worktree","wslDistro":null},"provider":"claude","runtimeKind":"native"},"method":"agentSession.attach","sessionId":"sess-ens-1"}"""
        val orcaDigest = "9c7feaef686a7fdea3f51f5526990453b84d6ef8c06723895aebca6e616d7acb"
        assertEquals(orcaDigest, sha256(expectedCanonical))
        assertEquals(orcaDigest, envelope.getString("payloadFingerprint"))
    }

    @Test
    fun ensureSessionWithClaudeHandleAndFenceMatchesOrcaDigest() {
        val location = JSONObject()
            .put("workspaceKind", "git-worktree")
            .put("workspaceId", "ws-1")
            .put("wslDistro", JSONObject.NULL)
            .put("executionHostId", "host-1")
        val accountHome = JSONObject()
            .put("path", "/Users/test/.claude")
            .put("variable", "CLAUDE_CONFIG_DIR")
        val providerHandle = JSONObject()
            .put("leafUuid", JSONObject.NULL)
            .put("sessionId", "prov-1")
            .put("kind", "claude")

        val request = Mutations.ensureSession(
            sessionId = "sess-ens-2",
            expectedRuntimeFence = 42L,
            operationId = "op-ens-2",
            location = location,
            provider = "claude",
            agent = "claude",
            accountHome = accountHome,
            providerHandle = providerHandle,
        )

        assertEquals(
            setOf("envelope", "location", "provider", "agent", "accountHome", "runtimeKind", "providerHandle"),
            keysOf(request),
        )
        assertFalse(request.has("adoptedProviderHandle"))
        assertFalse(request.has("expectedRuntimeFence"))
        assertEquals("native", request.getString("runtimeKind"))
        assertTrue(request.getJSONObject("providerHandle").isNull("leafUuid"))

        val envelope = request.getJSONObject("envelope")
        assertEquals(42L, envelope.getLong("expectedRuntimeFence"))

        val expectedCanonical =
            """{"fields":{"accountHome":{"path":"/Users/test/.claude","variable":"CLAUDE_CONFIG_DIR"},"agent":"claude","expectedRuntimeFence":42,"location":{"executionHostId":"host-1","workspaceId":"ws-1","workspaceKind":"git-worktree","wslDistro":null},"provider":"claude","providerHandle":{"kind":"claude","leafUuid":null,"sessionId":"prov-1"},"runtimeKind":"native"},"method":"agentSession.attach","sessionId":"sess-ens-2"}"""
        val orcaDigest = "7e89afa9221f07e5f7ea92fa8fb5bef5707e1c546ba05ebc201fe203a4b43856"
        assertEquals(orcaDigest, sha256(expectedCanonical))
        assertEquals(orcaDigest, envelope.getString("payloadFingerprint"))
    }

    @Test
    fun ensureSessionWithCodexHandleAndNullFenceMatchesOrcaDigest() {
        val location = JSONObject()
            .put("executionHostId", "local")
            .put("wslDistro", "Ubuntu")
            .put("workspaceId", "ws-2")
            .put("workspaceKind", "folder")
        val accountHome = JSONObject()
            .put("variable", "CODEX_HOME")
            .put("path", "/Users/test/.codex")
        val providerHandle = JSONObject()
            .put("kind", "codex")
            .put("threadId", "thread-9")

        val request = Mutations.ensureSession(
            sessionId = "sess-ens-3",
            expectedRuntimeFence = null,
            operationId = "op-ens-3",
            location = location,
            provider = "codex",
            agent = "codex",
            accountHome = accountHome,
            providerHandle = providerHandle,
        )
        val fenced = Mutations.ensureSession(
            sessionId = "sess-ens-3",
            expectedRuntimeFence = 1L,
            operationId = "op-ens-4",
            location = location,
            provider = "codex",
            agent = "codex",
            accountHome = accountHome,
            providerHandle = providerHandle,
        )

        assertTrue(request.getJSONObject("envelope").isNull("expectedRuntimeFence"))
        val expectedCanonical =
            """{"fields":{"accountHome":{"path":"/Users/test/.codex","variable":"CODEX_HOME"},"agent":"codex","expectedRuntimeFence":null,"location":{"executionHostId":"local","workspaceId":"ws-2","workspaceKind":"folder","wslDistro":"Ubuntu"},"provider":"codex","providerHandle":{"kind":"codex","threadId":"thread-9"},"runtimeKind":"native"},"method":"agentSession.attach","sessionId":"sess-ens-3"}"""
        val orcaDigest = "60fb5c5d13d74dc46f9a9858606e66f8824f16157b5905fc0ef8b3ccbc700401"
        assertEquals(orcaDigest, sha256(expectedCanonical))
        assertEquals(orcaDigest, request.getJSONObject("envelope").getString("payloadFingerprint"))
        assertNotEquals(orcaDigest, fenced.getJSONObject("envelope").getString("payloadFingerprint"))
    }
}
