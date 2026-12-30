package dev.orcawatch

import android.media.AudioManager
import dev.orcawatch.orca.AGENT_AVAILABILITY_PHONE_CAP
import dev.orcawatch.orca.AgentAvailabilityFeed
import dev.orcawatch.orca.BotDirectory
import dev.orcawatch.orca.BotOwnedShare
import dev.orcawatch.orca.ClientKey
import dev.orcawatch.orca.E2eeSession
import dev.orcawatch.orca.Finder
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.HostedReviewSummary
import dev.orcawatch.orca.MAX_DECODE_BASE64_CHARS
import dev.orcawatch.orca.NewsFilter
import dev.orcawatch.orca.OrcaClient
import dev.orcawatch.orca.PairingOffer
import dev.orcawatch.orca.PrCheck
import dev.orcawatch.orca.SessionStatusFeed
import dev.orcawatch.orca.StackedPrCreated
import dev.orcawatch.orca.TextAttachmentChunkResult
import dev.orcawatch.orca.WorkspaceFileChunkResult
import dev.orcawatch.orca.decodeBase64Utf8
import dev.orcawatch.orca.extractVisualFileRefs
import dev.orcawatch.orca.extractVisualImageSrcs
import dev.orcawatch.orca.stripHtmlIgnoredBlocks
import dev.orcawatch.orca.textAttachmentChunkParams
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.net.InetAddress
import java.net.Socket
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Round109HardeningTest {
    private val roundScreens = listOf(384, 396, 416, 450, 480)
    private val watchDensities = listOf(2.0f, 2.125f)

    // ------------------------------------------------------------------
    // 1. PageView.kt bezel math
    // ------------------------------------------------------------------

    @Test
    fun roundPillMarginPxAndBezelFitCoverAllWatchSizesAndDensities() {
        for (screen in roundScreens) {
            val roundMargin = roundPillMarginPx(screen, isRound = true)
            assertEquals((screen * 0.15f).toInt(), roundMargin)
            assertEquals(screen / 10, roundPillMarginPx(screen, isRound = false))

            for (density in watchDensities) {
                val cornerRadiusPx = 48f * density / 2f
                assertTrue(
                    "screen=$screen density=$density margin=$roundMargin should fit at screen/4",
                    pillButtonFitsRoundScreen(screen, roundMargin, cornerRadiusPx, screen / 4f),
                )
            }
        }

        val margin450 = roundPillMarginPx(450, isRound = true)
        for (density in watchDensities) {
            val cornerRadiusPx = 48f * density / 2f
            assertTrue(
                "450px density=$density should fit at bottomDistPx=40f",
                pillButtonFitsRoundScreen(450, margin450, cornerRadiusPx, 40f),
            )
        }

        assertFalse(pillButtonFitsRoundScreen(0, 0, 48f, 40f))
        assertFalse(pillButtonFitsRoundScreen(-384, 57, 48f, 40f))
        assertFalse(pillButtonFitsRoundScreen(450, -1, 48f, 40f))
        assertFalse(pillButtonFitsRoundScreen(450, 225, 48f, 40f))
        assertFalse(pillButtonFitsRoundScreen(450, 226, 48f, 40f))
    }

    // ------------------------------------------------------------------
    // 2. PageView.kt redactUrlForDisplay
    // ------------------------------------------------------------------

    @Test
    fun redactUrlForDisplayScrubsUserinfoQueryFragmentAndUnsafeSchemes() {
        assertEquals(
            "https://example.com/p",
            redactUrlForDisplay("https://user name:pass@example.com/p?t=1"),
        )
        assertEquals(
            "//example.com/p",
            redactUrlForDisplay("//user:pass@example.com/p?t=1"),
        )
        assertEquals(
            "example.com/p",
            redactUrlForDisplay("user:pass@example.com/p?t=1"),
        )
        assertEquals(
            "https://[2001:db8::1]:8080/p",
            redactUrlForDisplay("HTTPS://user:pass@[2001:db8::1]:8080/p?t=1"),
        )
        assertEquals(
            "[unsafe url]",
            redactUrlForDisplay("mailto:user@example.com"),
        )
        assertEquals(
            "postgres://db.internal/app",
            redactUrlForDisplay("postgres://u:p@db.internal/app?sslmode=require"),
        )
    }

    // ------------------------------------------------------------------
    // 3. Bots.kt URL validation
    // ------------------------------------------------------------------

    @Test
    fun botsModelsDropUnsafeUrlsWhileKeepingRecordsValid() {
        val unsafeUrls = listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://user:pass@example.com",
            "https://example.com/a\u0000b",
            "https://example.com/a\nb",
            "https://example.com/a\u202Eb",
        )
        val validUrl = "https://github.com/org/repo/pull/42"

        for (bad in unsafeUrls) {
            val check = PrCheck.parse(
                JSONObject()
                    .put("name", "build")
                    .put("status", "completed")
                    .put("conclusion", "success")
                    .put("url", bad),
            )
            assertNotNull("PrCheck should remain valid for $bad", check)
            assertEquals("build", check?.name)
            assertNull("PrCheck url should be null for $bad", check?.url)

            val review = HostedReviewSummary.parse(
                JSONObject()
                    .put("provider", "github")
                    .put("number", 42)
                    .put("title", "Hardening")
                    .put("state", "open")
                    .put("url", bad),
            )
            assertNotNull("HostedReviewSummary should remain valid for $bad", review)
            assertEquals(42, review?.number)
            assertNull("HostedReviewSummary url should be null for $bad", review?.url)

            val stacked = StackedPrCreated.parse(
                JSONObject()
                    .put("ok", true)
                    .put("number", 101)
                    .put("url", bad),
            )
            assertNotNull("StackedPrCreated should remain valid for $bad", stacked)
            assertEquals(101, stacked?.number)
            assertNull("StackedPrCreated url should be null for $bad", stacked?.url)
        }

        assertEquals(
            validUrl,
            PrCheck.parse(JSONObject().put("name", "build").put("url", validUrl))?.url,
        )
        assertEquals(
            validUrl,
            HostedReviewSummary.parse(JSONObject().put("number", 42).put("url", validUrl))?.url,
        )
        assertEquals(
            validUrl,
            StackedPrCreated.parse(JSONObject().put("ok", true).put("number", 101).put("url", validUrl))?.url,
        )
    }

    // ------------------------------------------------------------------
    // 4. Round98Models.kt
    // ------------------------------------------------------------------

    @Test
    fun botOwnedShareRejectsUnsafeUrlsNegativeIsoAndOverflowDoubleTimestamps() {
        val unsafeUrls = listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://user:pass@example.com",
            "https://example.com/a\u0000b",
            "https://example.com/a\u202Eb",
        )
        for (bad in unsafeUrls) {
            assertNull(
                "BotOwnedShare should reject $bad",
                BotOwnedShare.parse(
                    JSONObject()
                        .put("id", "share-1")
                        .put("name", "Helper")
                        .put("url", bad),
                ),
            )
        }

        val negIso = BotOwnedShare.parse(
            JSONObject()
                .put("id", "share-1")
                .put("name", "Helper")
                .put("url", "https://example.com/share")
                .put("createdAt", "1969-12-31T23:59:59Z")
                .put("pinnedPublishedAt", "1969-12-31T23:59:59Z"),
        )
        assertNotNull(negIso)
        assertNull(negIso?.createdAt)
        assertNull(negIso?.pinnedPublishedAt)

        val overflow = BotOwnedShare.parse(
            JSONObject()
                .put("id", "share-1")
                .put("name", "Helper")
                .put("url", "https://example.com/share")
                .put("createdAt", 9223372036854775808.0),
        )
        assertNotNull(overflow)
        assertNull(overflow?.createdAt)

        val iso = "2026-01-01T00:00:00Z"
        val valid = BotOwnedShare.parse(
            JSONObject()
                .put("id", "share-1")
                .put("name", "Helper")
                .put("url", "https://example.com/share")
                .put("createdAt", iso),
        )
        assertNotNull(valid)
        assertEquals(Instant.parse(iso).toEpochMilli(), valid?.createdAt)
    }

    @Test
    fun chunkResultsRejectLongOverflowDouble() {
        val fileChunk = WorkspaceFileChunkResult.parse(
            JSONObject()
                .put("contentBase64", "aGk=")
                .put("bytesRead", 2)
                .put("eof", true)
                .put("size", 9223372036854775808.0)
                .put("mtime", 9223372036854775808.0),
        )
        assertNotNull(fileChunk)
        assertNull(fileChunk?.size)
        assertNull(fileChunk?.mtime)

        assertNull(
            TextAttachmentChunkResult.parse(
                JSONObject()
                    .put("snapshot", "a".repeat(64))
                    .put("size", 9223372036854775808.0)
                    .put("contentBase64", "aGk=")
                    .put("bytesRead", 2)
                    .put("eof", true),
            ),
        )
    }

    @Test
    fun round98PathDirectiveAndVisualImageHelpersRejectControlAndFormatChars() {
        val badChars = listOf('\u0000', '\u0085', '\u202E')
        for (ch in badChars) {
            assertThrows(IllegalArgumentException::class.java) {
                textAttachmentChunkParams("notes/a${ch}b.txt")
            }
            assertEquals(
                emptyList<Any>(),
                extractVisualFileRefs("""::orca-visual{file="chart.html" title="Bad${ch}Title"}"""),
            )
            assertEquals(
                emptyList<Any>(),
                extractVisualFileRefs("""::orca-visual{file="ch${ch}art.html"}"""),
            )
            assertEquals(
                emptyList<String>(),
                extractVisualImageSrcs("""<img src="img/a${ch}b.png">"""),
            )
        }
    }

    @Test
    fun stripHtmlIgnoredBlocksStripsScriptAndAvoidsQuadraticScan() {
        assertEquals("ok", stripHtmlIgnoredBlocks("<script>bad</script>ok").trim())
        assertEquals(" ok", stripHtmlIgnoredBlocks("<script>bad</script>ok"))

        // Warm up once before timing.
        stripHtmlIgnoredBlocks("<script ".repeat(1_000))
        val adversarial = "<script ".repeat(50_000)
        val startNs = System.nanoTime()
        val result = stripHtmlIgnoredBlocks(adversarial)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
        assertEquals(adversarial, result)
        assertTrue("Expected < 200 ms, got ${elapsedMs}ms", elapsedMs < 200L)
    }

    @Test
    fun decodeBase64Utf8CapsLengthAndDecodesValidUtf8() {
        assertNull(decodeBase64Utf8("A".repeat(MAX_DECODE_BASE64_CHARS + 1)))
        val text = "hello watch 🌍"
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        assertEquals(text, decodeBase64Utf8(encoded))
    }

    // ------------------------------------------------------------------
    // 5. Background.kt shouldCancelGroupSummary
    // ------------------------------------------------------------------

    @Test
    fun shouldCancelGroupSummaryCoversNormalSnapshotFailureAndGuards() {
        assertTrue(shouldCancelGroupSummary(activeChildCount = 0, hasSummary = true, summaryPosted = false, snapshotFailed = false))
        assertTrue(shouldCancelGroupSummary(activeChildCount = 1, hasSummary = true, summaryPosted = false, snapshotFailed = false))
        assertTrue(shouldCancelGroupSummary(activeChildCount = 1, hasSummary = false, summaryPosted = true, snapshotFailed = false))
        assertTrue(shouldCancelGroupSummary(activeChildCount = 0, hasSummary = false, summaryPosted = true, snapshotFailed = true))
        assertTrue(shouldCancelGroupSummary(activeChildCount = 1, hasSummary = false, summaryPosted = true, snapshotFailed = true))
        assertFalse(shouldCancelGroupSummary(activeChildCount = 2, hasSummary = true, summaryPosted = true, snapshotFailed = true))
        assertFalse(shouldCancelGroupSummary(activeChildCount = 0, hasSummary = false, summaryPosted = false, snapshotFailed = false))
        assertFalse(shouldCancelGroupSummary(activeChildCount = 1, hasSummary = false, summaryPosted = false, snapshotFailed = false))
    }

    // ------------------------------------------------------------------
    // 6. SessionStatus.kt SessionStatusFeed cap
    // ------------------------------------------------------------------

    @Test
    fun sessionStatusFeedCapsByHostAtMaxSessionsAcross300StatusEvents() {
        val (client, replies) = createReadyFakeClient()
        var changes = 0
        try {
            val feed = SessionStatusFeed(client, onChange = { changes++ })
            val host = Host("host-1", "Host 1", setOf(SessionStatusFeed.STATUS_FEED))
            feed.start(host)
            val callId = replies.keys.single()

            for (i in 0 until 300) {
                deliverResult(
                    replies,
                    callId,
                    JSONObject()
                        .put("type", "status")
                        .put("session", JSONObject().put("sessionId", "s-$i")),
                )
            }

            assertEquals(300, changes)
            assertEquals(SessionStatusFeed.MAX_SESSIONS, feed.sessionCount(host.id))
            assertEquals(256, feed.sessionCount(host.id))
            assertNull(feed.statusOf(host.id, "s-0"))
            assertNull(feed.statusOf(host.id, "s-43"))
            assertEquals("s-44", feed.statusOf(host.id, "s-44")?.sessionId)
            assertEquals("s-299", feed.statusOf(host.id, "s-299")?.sessionId)
        } finally {
            client.close()
        }
    }

    // ------------------------------------------------------------------
    // 7. AgentAvailability.kt synchronous onError and end
    // ------------------------------------------------------------------

    @Test
    fun agentAvailabilityFeedSyncOnErrorLeavesNoActiveCallSoResubscriptionSucceeds() {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = { it() }, onFailure = {})
        var sendCount = 0
        try {
            val feed = AgentAvailabilityFeed(client, onChange = {})
            val host = Host("host-1", "Host 1", setOf(AGENT_AVAILABILITY_PHONE_CAP))

            // Disconnected client invokes onError synchronously inside client.call(...).
            feed.start(host)
            assertFalse(feed.hasActiveCall(host.id))

            // Once connected, resubscribing succeeds and records the active call.
            makeClientReady(client, hostKey) {
                sendCount++
            }
            feed.start(host)
            assertEquals(1, sendCount)
            assertTrue(feed.hasActiveCall(host.id))
        } finally {
            client.close()
        }
    }

    @Test
    fun agentAvailabilityFeedSyncEndLeavesNoActiveCallSoResubscriptionSucceeds() {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = { it() }, onFailure = {})
        val seenIds = HashSet<Any?>()
        var endSynchronously = true
        var sendCount = 0
        try {
            makeClientReady(client, hostKey) { replies ->
                sendCount++
                val newId = replies.keys.first { it !in seenIds }
                seenIds.add(newId)
                if (endSynchronously) {
                    endSynchronously = false
                    deliverResult(replies, newId, JSONObject().put("type", "end"))
                }
            }
            val feed = AgentAvailabilityFeed(client, onChange = {})
            val host = Host("host-1", "Host 1", setOf(AGENT_AVAILABILITY_PHONE_CAP))

            feed.start(host)
            assertEquals(1, sendCount)
            assertFalse(feed.hasActiveCall(host.id))

            feed.start(host)
            assertEquals(2, sendCount)
            assertTrue(feed.hasActiveCall(host.id))
        } finally {
            client.close()
        }
    }

    // ------------------------------------------------------------------
    // 8. Finder.kt waitMs = 0
    // ------------------------------------------------------------------

    @Test
    fun finderReturnsNullImmediatelyWithoutProbingWhenWaitMsIsZero() {
        val noProbeSockets = object : SocketFactory() {
            override fun createSocket(): Socket =
                throw AssertionError("SocketFactory should not be called when waitMs = 0")

            override fun createSocket(host: String?, port: Int): Socket =
                throw AssertionError("SocketFactory should not be called when waitMs = 0")

            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                throw AssertionError("SocketFactory should not be called when waitMs = 0")

            override fun createSocket(host: InetAddress?, port: Int): Socket =
                throw AssertionError("SocketFactory should not be called when waitMs = 0")

            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
                throw AssertionError("SocketFactory should not be called when waitMs = 0")
        }

        val found = Finder.find(
            places = listOf("192.168.1.10", "192.168.1.11"),
            port = 8443,
            sockets = noProbeSockets,
            waitMs = 0,
        )
        assertNull(found)
    }

    // ------------------------------------------------------------------
    // 9. Voice.kt audio focus loss and speak timeout
    // ------------------------------------------------------------------

    @Test
    fun voiceAudioFocusLossPolicyAndSpeakTimeoutConstant() {
        assertTrue(Voice.shouldStopForAudioFocusLoss(AudioManager.AUDIOFOCUS_LOSS))
        assertTrue(Voice.shouldStopForAudioFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertFalse(Voice.shouldStopForAudioFocusLoss(AudioManager.AUDIOFOCUS_GAIN))
        assertFalse(Voice.shouldStopForAudioFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK))
        assertEquals(30_000L, Voice.SPEAK_TIMEOUT_MS)
    }

    // ------------------------------------------------------------------
    // 10. Glance.kt updatedAt resolution and parseLines null handling
    // ------------------------------------------------------------------

    @Test
    fun glanceResolveUpdatedAtPreservesPreviousAndParseLinesSkipsJsonNull() {
        assertEquals(5_000L, resolveGlanceUpdatedAt(prevUpdatedAt = 5_000L, nextUpdatedAt = 0L, sameContent = false))
        assertEquals(5_000L, resolveGlanceUpdatedAt(prevUpdatedAt = 5_000L, nextUpdatedAt = 1L, sameContent = false))
        assertEquals(5_000L, resolveGlanceUpdatedAt(prevUpdatedAt = 5_000L, nextUpdatedAt = 4_999L, sameContent = true))
        assertEquals(6_000L, resolveGlanceUpdatedAt(prevUpdatedAt = 5_000L, nextUpdatedAt = 6_000L, sameContent = false))
        assertEquals(0L, resolveGlanceUpdatedAt(prevUpdatedAt = 5_000L, nextUpdatedAt = 0L, sameContent = true))

        val encoded = JSONArray()
            .put("First")
            .put(JSONObject.NULL)
            .put("   ")
            .put("Second")
            .toString()
        assertEquals(listOf("First", "Second"), Glance.parseLines(encoded))
    }

    // ------------------------------------------------------------------
    // 11. News.kt NewsFilter.resetLiveEpoch
    // ------------------------------------------------------------------

    @Test
    fun newsFilterResetLiveEpochClearsSawLiveEpoch() {
        val filter = NewsFilter(initialEpoch = "e-1", initialSeq = 1L)
        assertFalse(filter.sawLiveEpoch)

        filter.recordNotification(
            JSONObject()
                .put("type", "ready")
                .put("epoch", "e-1"),
        )
        assertTrue(filter.sawLiveEpoch)

        filter.resetLiveEpoch()
        assertFalse(filter.sawLiveEpoch)

        assertFalse(
            filter.handleMissedNotifications(
                JSONObject()
                    .put("epoch", "e-2")
                    .put("notifications", JSONArray()),
            ),
        )
        assertEquals("e-2", filter.lastEpoch)
    }

    // ------------------------------------------------------------------
    // 12. BotDirectory.Companion.exactNonNegativeInt
    // ------------------------------------------------------------------

    @Test
    fun botDirectoryExactNonNegativeIntAcceptsExactIntegersAndRejectsInvalidValues() {
        assertEquals(0, invokeExactNonNegativeInt(0))
        assertEquals(42, invokeExactNonNegativeInt(42))
        assertEquals(Int.MAX_VALUE, invokeExactNonNegativeInt(Int.MAX_VALUE))
        assertEquals(42, invokeExactNonNegativeInt(42.0))

        assertNull(invokeExactNonNegativeInt(-1))
        assertNull(invokeExactNonNegativeInt(BigDecimal("1.00000000000000001")))
        assertNull(invokeExactNonNegativeInt(1.5))
        assertNull(invokeExactNonNegativeInt(Double.NaN))
        assertNull(invokeExactNonNegativeInt(Int.MAX_VALUE.toLong() + 1L))
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun invokeExactNonNegativeInt(raw: Any?): Int? {
        val method = BotDirectory.Companion::class.java.getDeclaredMethod("exactNonNegativeInt", Any::class.java)
        method.isAccessible = true
        return method.invoke(BotDirectory.Companion, raw) as Int?
    }

    private fun createReadyFakeClient(
        onSend: (MutableMap<Any?, Any?>) -> Unit = {},
    ): Pair<OrcaClient, MutableMap<Any?, Any?>> {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = { it() }, onFailure = {})
        val replies = makeClientReady(client, hostKey, onSend)
        return client to replies
    }

    private fun makeClientReady(
        client: OrcaClient,
        hostKey: ClientKey,
        onSend: (MutableMap<Any?, Any?>) -> Unit = {},
    ): MutableMap<Any?, Any?> {
        val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(client) as E2eeSession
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
        @Suppress("UNCHECKED_CAST")
        val replies = OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(client) as MutableMap<Any?, Any?>
        val ws = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "send" -> {
                    onSend(replies)
                    true
                }
                "close" -> true
                "queueSize" -> 0L
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "FakeWebSocket"
                else -> null
            }
        } as WebSocket
        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
        OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, ws)
        OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)
        return replies
    }

    private fun deliverResult(
        replies: MutableMap<Any?, Any?>,
        callId: Any?,
        payload: JSONObject,
    ) {
        val reply = checkNotNull(replies[callId]) { "Missing reply for $callId" }
        val onResultField = reply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (onResultField.get(reply) as (JSONObject) -> Unit)(payload)
    }
}
