package dev.orcawatch.orca

import java.lang.reflect.Proxy
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrcaClientTimeoutTest {
    @Test
    fun isStreamingRecognizesAvailabilityAndStatusStreams() {
        assertTrue(OrcaClient.isStreaming("agentSession.subscribeAvailability"))
        assertTrue(OrcaClient.isStreaming("agentSession.subscribeStatus"))
        assertTrue(OrcaClient.isStreaming("session.tabs.subscribeAll"))
        assertTrue(OrcaClient.isStreaming("worktree.subscribe"))
        assertTrue(OrcaClient.isStreaming("orchestration.workerDockSubscribe"))
        assertTrue(OrcaClient.isStreaming("fooSubscribe"))
        assertFalse(OrcaClient.isStreaming("agentSession.agents"))
        assertFalse(OrcaClient.isStreaming("preflight.check"))
    }

    @Test
    fun preflightMethodsUseExpectedTimeouts() {
        assertEquals(90_000L, timeoutForMethod("preflight.refreshAgents"))
        assertEquals(60_000L, timeoutForMethod("preflight.check"))
        assertEquals(60_000L, timeoutForMethod("preflight.detectAgents"))
        assertEquals(60_000L, timeoutForMethod("preflight.detectRemoteAgents"))
    }

    @Test
    fun longGitAndRestartMethodsUse600sTimeout() {
        val methods = listOf(
            "git.commit",
            "git.completeMerge",
            "git.fetch",
            "git.pull",
            "git.fastForward",
            "git.push",
            "git.rebaseFromBase",
            "git.forkSync",
            "agentSession.restartContinue",
            "agentSession.restartLaunchSettled",
            "worktree.create",
        )
        methods.forEach { method ->
            assertEquals(method, 600_000L, timeoutForMethod(method))
        }
    }

    @Test
    fun commandAndWorktreeMethodsUse195sAnd180sTimeouts() {
        assertEquals(195_000L, timeoutForMethod("agentSession.conversationCommand"))
        assertEquals(195_000L, timeoutForMethod("agentSession.rewind"))
        assertEquals(180_000L, timeoutForMethod("worktree.set"))
    }

    @Test
    fun mediumSlowAndSlowMethodsUse120sAnd90sTimeouts() {
        listOf(
            "bots.tools.problems",
            "mcpServers.problems",
            "agentSession.delete",
        ).forEach { method ->
            assertEquals(method, 120_000L, timeoutForMethod(method))
        }
        listOf(
            "aiVault.listSessions",
            "aiVault.searchSessions",
            "files.search",
            "git.generateCommitMessage",
            "git.generatePullRequestFields",
            "hostedReview.create",
            "hostedReview.createStacked",
            "agentSession.accountUsage",
            "agentSession.mcp",
        ).forEach { method ->
            assertEquals(method, 90_000L, timeoutForMethod(method))
        }
    }

    @Test
    fun prActionsUse60sAndUnknownMethodsUse30sDefault() {
        assertEquals(60_000L, timeoutForMethod("github.mergePR"))
        assertEquals(60_000L, timeoutForMethod("github.rerunPRChecks"))
        assertEquals(60_000L, timeoutForMethod("github.prFileContents"))
        assertEquals(60_000L, timeoutForMethod("github.project.listAccessible"))
        assertEquals(60_000L, timeoutForMethod("github.project.viewTable"))
        assertEquals(60_000L, timeoutForMethod("github.project.resolveRef"))
        assertEquals(60_000L, timeoutForMethod("github.project.listLabelsBySlug"))
        assertEquals(60_000L, timeoutForMethod("github.project.listAssignableUsersBySlug"))
        assertEquals(60_000L, timeoutForMethod("github.project.updateItemField"))
        assertEquals(60_000L, timeoutForMethod("github.project.clearItemField"))
        assertEquals(60_000L, timeoutForMethod("github.project.updateIssueBySlug"))
        assertEquals(60_000L, timeoutForMethod("github.project.addIssueCommentBySlug"))
        assertEquals(60_000L, timeoutForMethod("github.project.updatePullRequestBySlug"))
        assertEquals(60_000L, timeoutForMethod("git.discoverCommitMessageModels"))
        assertEquals(60_000L, timeoutForMethod("mcpServers.sessions.restart"))
        assertEquals(60_000L, timeoutForMethod("worktree.resolvePrBase"))
        assertEquals(60_000L, timeoutForMethod("worktree.resolveMrBase"))
        assertEquals(60_000L, timeoutForMethod("agentSession.modelCatalog"))
        assertEquals(60_000L, timeoutForMethod("aiVault.prepareSessionHandoffPrompt"))
        assertEquals(60_000L, timeoutForMethod("bots.sendRunAgain"))
        assertEquals(60_000L, timeoutForMethod("github.project.listIssueTypesBySlug"))
        assertEquals(60_000L, timeoutForMethod("github.project.updateIssueTypeBySlug"))
        assertEquals(60_000L, timeoutForMethod("github.project.updateIssueCommentBySlug"))
        assertEquals(60_000L, timeoutForMethod("github.updatePR"))
        assertEquals(60_000L, timeoutForMethod("github.addPRReviewComment"))
        assertEquals(60_000L, timeoutForMethod("aiVault.prepareSessionResume"))
        listOf(
            "github.addPRReviewCommentReply",
            "bots.share.status",
            "markdown.saveTab",
            "agentSession.create",
            "agentSession.ensure",
            "agentSession.close",
            "session.tabs.createTerminal",
            "session.tabs.close",
            "orcaAccount.selectOrg",
            "google.status",
            "bots.github.state",
            "bots.github.users",
            "bots.github.setDefaultBot",
            "bots.linear.state",
            "bots.linear.members",
            "bots.linear.setDefaultBot",
            "bots.slack.state",
            "bots.slack.members",
            "bots.composio.status",
            "bots.composio.apps",
            "bots.composio.app",
            "bots.composio.connections",
            "bots.composio.eventsStatus",
            "bots.composio.checkLimit",
            "bots.share.view",
            "bots.share.review",
            "mcpServers.copy",
            "browser.back",
            "browser.forward",
            "browser.reload",
            "browser.goto",
            "browser.tabCreate",
            "repo.create",
            "terminal.wait",
        ).forEach { method ->
            assertEquals(method, 60_000L, timeoutForMethod(method))
        }
        assertEquals(30_000L, timeoutForMethod("status.get"))
        assertEquals(30_000L, timeoutForMethod("git.status"))
        assertEquals(30_000L, timeoutForMethod("unknown.method"))
    }

    @Test
    fun customTimeoutOverridePreservedForAllBuckets() {
        val custom = 12_500L
        listOf(
            "git.push",
            "agentSession.conversationCommand",
            "worktree.set",
            "bots.tools.problems",
            "aiVault.listSessions",
            "github.mergePR",
            "status.get",
        ).forEach { method ->
            assertEquals(method, custom, timeoutForMethod(method, defaultMs = custom))
        }
    }

    @Test
    fun closeReasonMapsKnownCodesAndReturnsNullForOthers() {
        assertEquals("Message was too large for Orca", closeReason(1009))
        assertEquals("Orca is restarting. Try again in a moment.", closeReason(1012))
        assertEquals("Orca is busy. Try again.", closeReason(1013))
        assertEquals("Orca moved to another relay. Reconnecting…", closeReason(4409))
        assertEquals("Orca closed this connection cleanly. Try again.", closeReason(4410))
        assertNull(closeReason(1000))
        assertNull(closeReason(1006))
        assertNull(closeReason(4401))
        assertNull(closeReason(4404))
    }

    @Test
    fun humanizesRound99RpcErrorCodes() {
        val expected = mapOf(
            "target_group_not_found" to "Tab group changed — refresh and try again",
            "bot_offer_already_answered" to "That offer was already answered",
            "binary_file" to "Can't preview a binary file on the watch",
            "terminal_not_found" to "That terminal is no longer open",
            "conflict" to "File changed on computer — refresh and try again",
            "not_utf8" to "File isn't UTF-8 text",
            "unsupported_preview" to "This markdown tab is read-only",
            "unsupported_untitled" to "This markdown tab is read-only",
            "unsupported_tab" to "This markdown tab is read-only",
            "session_tab_close_canceled" to "Couldn't close that tab",
            "session_tab_close_failed" to "Couldn't close that tab",
            "session_tab_close_timeout" to "Couldn't close that tab",
            "session_tabs_inventory_unstable" to "Tabs are still loading. Try again.",
            "pairing_context_unavailable" to "Direct endpoints aren't available here",
            "googleAccountsChanged" to "Google accounts changed — refresh and try again",
        )
        expected.forEach { (code, message) ->
            assertEquals(code, message, humanizeRpcError(JSONObject().put("code", code)))
            assertEquals(code, message, humanizeRpcError(JSONObject().put("message", code)))
        }
    }

    @Test
    fun humanizesRound101RpcErrorCodes() {
        val expected = mapOf(
            "browser_unavailable" to "Browser isn't available on this computer",
            "browser_no_tab" to "No browser tab open",
            "browser_tab_not_found" to "Browser tab is closed",
            "browser_tab_closed" to "Browser tab is closed",
            "browser_expected_url_mismatch" to "Page changed — refresh and try again",
            "browser_navigation_failed" to "Couldn't load that page",
            "browser_timeout" to "Browser took too long to answer",
            "file_write_refused" to "File write wasn't allowed",
            "terminal_handle_stale" to "Terminal restarted — reopen it",
            "terminal_exited" to "Terminal already exited",
            "voice_model_unknown" to "Speech model not found",
            "voice_dictation_unavailable" to "Dictation isn't available on this computer",
        )
        expected.forEach { (code, message) ->
            assertEquals(code, message, humanizeRpcError(JSONObject().put("code", code)))
            assertEquals(code, message, humanizeRpcError(JSONObject().put("message", code)))
        }
    }

    @Test
    fun closeAbruptCancelsWhileGracefulClosesReadySocket() {
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 })

        fun fakeSocket(): Pair<WebSocket, MutableList<String>> {
            val calls = mutableListOf<String>()
            val ws = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "close" -> {
                        calls += "close:${args?.getOrNull(0)}"
                        true
                    }
                    "cancel" -> {
                        calls += "cancel"
                        Unit
                    }
                    "send" -> false
                    "queueSize" -> 0L
                    else -> null
                }
            } as WebSocket
            return ws to calls
        }

        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val stageConstants = checkNotNull(stageClass.enumConstants)
        val readyStage = stageConstants.first { (it as Enum<*>).name == "READY" }
        val helloStage = stageConstants.first { (it as Enum<*>).name == "HELLO" }
        val socketField = OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }
        val stageField = OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }

        // 1. Fresh client close(abrupt = true) and repeat close() are safe no-ops.
        val fresh = OrcaClient(offer, post = { it() }, onFailure = {})
        fresh.close(abrupt = true)
        fresh.close()

        // 2. READY socket + close(abrupt = true) calls cancel(), not close(1000).
        val abruptClient = OrcaClient(offer, post = { it() }, onFailure = {})
        val (abruptWs, abruptCalls) = fakeSocket()
        socketField.set(abruptClient, abruptWs)
        stageField.set(abruptClient, readyStage)
        abruptClient.close(abrupt = true)
        assertEquals(listOf("cancel"), abruptCalls)

        // 3. READY socket + close() calls close(1000), not cancel().
        val gracefulClient = OrcaClient(offer, post = { it() }, onFailure = {})
        val (gracefulWs, gracefulCalls) = fakeSocket()
        socketField.set(gracefulClient, gracefulWs)
        stageField.set(gracefulClient, readyStage)
        gracefulClient.close()
        assertEquals(listOf("close:1000"), gracefulCalls)

        // 4. Non-READY socket + close() calls cancel(), not close(1000).
        val connectingClient = OrcaClient(offer, post = { it() }, onFailure = {})
        val (connectingWs, connectingCalls) = fakeSocket()
        socketField.set(connectingClient, connectingWs)
        stageField.set(connectingClient, helloStage)
        connectingClient.close()
        assertEquals(listOf("cancel"), connectingCalls)
    }

    @Test
    fun cancelPendingSubscriptionHandlesUnknownIdReadyResultAndSentinel() {
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 })
        val posted = mutableListOf<() -> Unit>()
        val client = OrcaClient(offer, post = { posted += it }, onFailure = {})
        try {
            val repliesField = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }
            val replies = repliesField.get(client) as MutableMap<*, *>
            val replyClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Reply" }
            val replyCtor = replyClass.declaredConstructors.first { it.parameterCount == 4 }.apply { isAccessible = true }
            val noopError: (RpcError) -> Unit = {}
            val noopResult: (JSONObject) -> Unit = {}
            val invokeOne = Class.forName("kotlin.jvm.functions.Function1").getMethod("invoke", Any::class.java)
            val onResultField = replyClass.getDeclaredField("onResult").apply { isAccessible = true }
            val onErrorField = replyClass.getDeclaredField("onError").apply { isAccessible = true }
            val putReply = MutableMap::class.java.getMethod("put", Any::class.java, Any::class.java)

            // 1. Unknown/null-absent id is a safe no-op.
            val unsubscribed = mutableListOf<String>()
            client.cancelPendingSubscription("missing-id") { unsubscribed += it.optString("subscriptionId") }
            assertTrue(replies.isEmpty())
            assertTrue(posted.isEmpty())

            // 2. When readyResult already arrived before queued delivery ran, no sentinel is installed and it posts once.
            val readyPayload = JSONObject().put("subscriptionId", "sub-42")
            val pendingWithReady = replyCtor.newInstance(noopError, noopResult, null, readyPayload)
            putReply.invoke(replies, "watch-7", pendingWithReady)
            client.cancelPendingSubscription("watch-7") { unsubscribed += it.optString("subscriptionId") }
            assertNull(replies["watch-7"])
            assertEquals(1, posted.size)
            assertTrue(unsubscribed.isEmpty())
            posted.removeAt(0).invoke()
            assertEquals(listOf("sub-42"), unsubscribed)
            client.cancelPendingSubscription("watch-7") { unsubscribed += it.optString("subscriptionId") }
            assertEquals(listOf("sub-42"), unsubscribed)

            // 3. When readyResult is null, a one-shot sentinel waits for a non-blank subscriptionId.
            val pendingEmpty = replyCtor.newInstance(noopError, noopResult, null, null)
            putReply.invoke(replies, "watch-8", pendingEmpty)
            client.cancelPendingSubscription("watch-8") { unsubscribed += it.optString("subscriptionId") }
            val sentinel = replies["watch-8"]
            assertNotNull(sentinel)
            val sentinelOnResult = onResultField.get(sentinel)!!
            invokeOne.invoke(sentinelOnResult, JSONObject().put("type", "event"))
            assertNotNull(replies["watch-8"])
            invokeOne.invoke(sentinelOnResult, JSONObject().put("subscriptionId", "   "))
            assertNotNull(replies["watch-8"])
            invokeOne.invoke(sentinelOnResult, JSONObject().put("subscriptionId", "sub-8"))
            assertNull(replies["watch-8"])
            assertEquals(listOf("sub-42", "sub-8"), unsubscribed)
            invokeOne.invoke(sentinelOnResult, JSONObject().put("subscriptionId", "sub-8"))
            assertEquals(listOf("sub-42", "sub-8"), unsubscribed)

            // 4. Sentinel cleans up on "end" frame and onError.
            putReply.invoke(replies, "watch-9", replyCtor.newInstance(noopError, noopResult, null, null))
            client.cancelPendingSubscription("watch-9") { unsubscribed += it.optString("subscriptionId") }
            invokeOne.invoke(onResultField.get(replies["watch-9"])!!, JSONObject().put("type", "end"))
            assertNull(replies["watch-9"])

            putReply.invoke(replies, "watch-10", replyCtor.newInstance(noopError, noopResult, null, null))
            client.cancelPendingSubscription("watch-10") { unsubscribed += it.optString("subscriptionId") }
            invokeOne.invoke(onErrorField.get(replies["watch-10"])!!, RpcError.transport("boom"))
            assertNull(replies["watch-10"])

            // 5. Posted readyResult callback is skipped if client closed before execution.
            putReply.invoke(replies, "watch-11", replyCtor.newInstance(noopError, noopResult, null, JSONObject().put("subscriptionId", "sub-11")))
            client.cancelPendingSubscription("watch-11") { unsubscribed += it.optString("subscriptionId") }
            client.close(abrupt = true)
            posted.removeAt(0).invoke()
            assertEquals(listOf("sub-42", "sub-8"), unsubscribed)
        } finally {
            client.close(abrupt = true)
        }
    }

    @Test
    fun callDetailedRejectsWhenOutboundQueueIsFullWithoutSending() {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = { it() }, onFailure = {}, callTimeoutMs = 0L)
        try {
            val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }
                .get(client) as E2eeSession
            val hello = JSONObject(session.hello())
            val ready = JSONObject()
                .put("type", "e2ee_ready")
                .put("v", 2)
                .put("desktopPublicKeyB64", E2eeSession.b64(hostKey.publicKey))
                .put("clientNonceB64", hello.getString("clientNonceB64"))
                .put("desktopNonceB64", E2eeSession.b64(ByteArray(32) { 9 }))
                .put(
                    "selection",
                    JSONObject()
                        .put("framing", 2)
                        .put("payloadKinds", JSONArray(listOf("text", "binary")))
                        .put("cipher", E2eeSession.CIPHER),
                )
                .put(
                    "context",
                    JSONObject()
                        .put("protocol", "orca-mobile-e2ee")
                        .put("initiator", "mobile")
                        .put("responder", "desktop")
                        .put("transport", "direct"),
                )
            session.acceptReady(ready.toString())

            var sendCalls = 0
            val fullWs = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "queueSize" -> 4L * 1024 * 1024
                    "send" -> {
                        sendCalls++
                        true
                    }
                    "close" -> true
                    "cancel" -> Unit
                    else -> null
                }
            } as WebSocket
            val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
            val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
            OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, fullWs)
            OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)

            val errors = mutableListOf<RpcError>()
            val results = mutableListOf<JSONObject>()
            client.callDetailed(
                "status.get",
                onError = { errors += it },
                onResult = { results += it },
            )
            assertEquals(0, sendCalls)
            assertTrue(results.isEmpty())
            assertEquals(1, errors.size)
            assertEquals("Connection is busy. Try again.", errors.single().message)
            val replies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }
                .get(client) as Map<*, *>
            assertTrue(replies.isEmpty())
        } finally {
            client.close(abrupt = true)
        }
    }
}
