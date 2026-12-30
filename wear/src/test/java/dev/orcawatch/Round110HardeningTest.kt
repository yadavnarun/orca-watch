package dev.orcawatch

import android.graphics.Color
import dev.orcawatch.orca.AGENT_AVAILABILITY_PHONE_CAP
import dev.orcawatch.orca.AgentAvailabilityFeed
import dev.orcawatch.orca.ClientKey
import dev.orcawatch.orca.E2eeSession
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.News
import dev.orcawatch.orca.OrcaClient
import dev.orcawatch.orca.PairingOffer
import dev.orcawatch.orca.SessionStatusFeed
import dev.orcawatch.orca.extractVisualImageSrcs
import dev.orcawatch.orca.stripHtmlIgnoredBlocks
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round110HardeningTest {
    // ------------------------------------------------------------------
    // 1. PageView.kt canEditFileInWatch & MAX_WATCH_EDIT_UTF8_BYTES
    // ------------------------------------------------------------------

    @Test
    fun canEditFileInWatchEnforcesAllGuardsAndUtf8ByteLimit() {
        assertEquals(32_768, MAX_WATCH_EDIT_UTF8_BYTES)

        assertTrue(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = 5L,
                content = "hello",
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = false,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = 5L,
                content = "hello",
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = true,
                truncated = false,
                artifactGrantId = null,
                byteLength = 5L,
                content = "hello",
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = true,
                artifactGrantId = null,
                byteLength = 5L,
                content = "hello",
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = "grant-1",
                byteLength = 5L,
                content = "hello",
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = 32_769L,
                content = "hello",
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = -1L,
                content = "hello",
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = 5L,
                content = null,
            ),
        )
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = null,
                content = "a".repeat(32_769),
            ),
        )
        // '€' is 3 bytes in UTF-8: 12,000 chars = 36,000 UTF-8 bytes.
        assertFalse(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = null,
                content = "€".repeat(12_000),
            ),
        )
        assertTrue(
            canEditFileInWatch(
                hasCap = true,
                isBinary = false,
                truncated = false,
                artifactGrantId = null,
                byteLength = 32_768L,
                content = "a".repeat(32_768),
            ),
        )
    }

    // ------------------------------------------------------------------
    // 2. PageView.kt pillTextInk & pillPair bezel clearance
    // ------------------------------------------------------------------

    @Test
    fun pillTextInkMatchesActiveAndEnabledStates() {
        assertEquals(WATCH_INK_MUTED, pillTextInk(active = true, enabled = false))
        assertEquals(WATCH_INK_MUTED, pillTextInk(active = false, enabled = false))
        assertEquals(Color.WHITE, pillTextInk(active = false, enabled = true))
        assertEquals(WATCH_INK_DARK, pillTextInk(active = true, enabled = true))
    }

    @Test
    fun pillPairFitsRoundWatchScreensWithRoundPillMargin() {
        val densities = listOf(2.0f, 2.125f)
        for (screen in listOf(384, 396, 416, 450)) {
            val margin = roundPillMarginPx(screen, true)
            for (density in densities) {
                val cornerRadiusPx = 24f * density
                assertTrue(
                    "screen=$screen density=$density margin=$margin should fit at bottomDistPx=40f",
                    pillButtonFitsRoundScreen(screen, margin, cornerRadiusPx, 40f),
                )
            }
        }
        val margin480 = roundPillMarginPx(480, true)
        for (density in densities) {
            val cornerRadiusPx = 24f * density
            assertTrue(
                "screen=480 density=$density margin=$margin480 should fit at bottomDistPx=60f",
                pillButtonFitsRoundScreen(480, margin480, cornerRadiusPx, 60f),
            )
        }
    }

    // ------------------------------------------------------------------
    // 3. PageView.kt redactUrlForDisplay Round 110 cases
    // ------------------------------------------------------------------

    @Test
    fun redactUrlForDisplayHandlesRound110SchemelessUnderscoreAndEmptyHostCases() {
        assertEquals("localhost:3000/api", redactUrlForDisplay("localhost:3000/api?k=1"))
        assertEquals("example.com:8080/p", redactUrlForDisplay("example.com:8080/p#frag"))
        assertEquals(
            "https://my_service.internal/health",
            redactUrlForDisplay("https://user:pass@my_service.internal/health?t=1"),
        )
        assertEquals("[unsafe url]", redactUrlForDisplay("https:///p"))
        assertEquals("[unsafe url]", redactUrlForDisplay("https://my_user:pass@/p"))
        assertEquals("[unsafe url]", redactUrlForDisplay("mailto:user@example.com"))
    }

    // ------------------------------------------------------------------
    // 4. Shaders.kt source hardening check
    // ------------------------------------------------------------------

    @Test
    fun shadersSourceIncludesHardeningGuards() {
        val shadersFile = File("src/main/java/dev/orcawatch/critter/Shaders.kt")
            .takeIf { it.exists() }
            ?: File("wear/src/main/java/dev/orcawatch/critter/Shaders.kt")
        assertTrue("Expected Shaders.kt to exist", shadersFile.exists())
        val source = shadersFile.readText()
        assertTrue("Missing glDeleteShader", source.contains("glDeleteShader"))
        assertTrue("Missing GL_LINK_STATUS", source.contains("GL_LINK_STATUS"))
        assertTrue("Missing max(uMouth.x, 0.001)", source.contains("max(uMouth.x, 0.001)"))
        assertTrue("Missing dot(p, p) < 1e-6", source.contains("dot(p, p) < 1e-6"))
    }

    // ------------------------------------------------------------------
    // 5. Round98Models.kt stripHtmlIgnoredBlocks & extractVisualImageSrcs
    // ------------------------------------------------------------------

    @Test
    fun stripHtmlIgnoredBlocksAndExtractVisualImageSrcsHandleQuotedAndMalformedTags() {
        val quotedClose = """<script data-x=">a</script>"><img src="https://example.com/evil.png"></script>"""
        assertEquals("", stripHtmlIgnoredBlocks(quotedClose).trim())
        assertEquals(emptyList<String>(), extractVisualImageSrcs(quotedClose))
        assertEquals(
            emptyList<String>(),
            extractVisualImageSrcs("""<script data-x=">a</script>"><img src="evil.png"></script>"""),
        )

        val customTag = """<script-widget><img src="https://example.com/ok.png"></script-widget>"""
        assertTrue(stripHtmlIgnoredBlocks(customTag).contains("""<img src="https://example.com/ok.png">"""))
        assertEquals(
            listOf("ok.png"),
            extractVisualImageSrcs("""<script-widget><img src="ok.png"></script-widget>"""),
        )

        val closeWithAttrName = """<script>x</script foo><img src="https://example.com/ok.png"></script>"""
        assertTrue(stripHtmlIgnoredBlocks(closeWithAttrName).contains("""<img src="https://example.com/ok.png">"""))
        assertEquals(
            listOf("ok.png"),
            extractVisualImageSrcs("""<script>x</script foo><img src="ok.png"></script>"""),
        )

        val closeWithQuotedGt = """<script>x</script data="a>b"><img src="https://example.com/ok.png">"""
        assertTrue(stripHtmlIgnoredBlocks(closeWithQuotedGt).contains("""<img src="https://example.com/ok.png">"""))
        assertEquals(
            listOf("ok.png"),
            extractVisualImageSrcs("""<script>x</script data="a>b"><img src="ok.png">"""),
        )

        // An unclosed quote in an earlier <script> tag must not poison later valid tags.
        val unclosedThenText = """<script data="unclosed<script>bad</script><img src='ok.png'>"""
        val stripped = stripHtmlIgnoredBlocks(unclosedThenText)
        assertFalse(stripped.contains("bad"))
        assertTrue(stripped.contains("<img src='ok.png'>"))
        assertEquals(
            listOf("ok.png"),
            extractVisualImageSrcs("""<script data="unclosed<script><img src='bad.png'></script><img src='ok.png'>"""),
        )
    }

    @Test
    fun stripHtmlIgnoredBlocksRunsInLinearTimeOnAdversarialCommentAndScriptInputs() {
        // Warm up once before timing.
        stripHtmlIgnoredBlocks("<!--".repeat(1_000))
        stripHtmlIgnoredBlocks("<script data=\"".repeat(1_000))

        val comments = "<!--".repeat(20_000)
        val commentsStartNs = System.nanoTime()
        val commentsOut = stripHtmlIgnoredBlocks(comments)
        val commentsMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - commentsStartNs)
        assertEquals(" ", commentsOut)
        assertTrue("Expected comments < 200 ms, got ${commentsMs}ms", commentsMs < 200L)

        val scripts = "<script data=\"".repeat(10_000)
        val scriptsStartNs = System.nanoTime()
        val scriptsOut = stripHtmlIgnoredBlocks(scripts)
        val scriptsMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - scriptsStartNs)
        assertEquals(scripts, scriptsOut)
        assertTrue("Expected scripts < 200 ms, got ${scriptsMs}ms", scriptsMs < 200L)
    }

    // ------------------------------------------------------------------
    // 6. Background.kt shouldCancelGroupSummary
    // ------------------------------------------------------------------

    @Test
    fun shouldCancelGroupSummaryChecksTrackedChildCountWhenSnapshotFails() {
        assertFalse(
            shouldCancelGroupSummary(
                activeChildCount = 0,
                hasSummary = true,
                summaryPosted = true,
                snapshotFailed = true,
                trackedChildCount = 2,
            ),
        )
        assertTrue(
            shouldCancelGroupSummary(
                activeChildCount = 0,
                hasSummary = true,
                summaryPosted = true,
                snapshotFailed = true,
                trackedChildCount = 1,
            ),
        )
        assertFalse(
            shouldCancelGroupSummary(
                activeChildCount = 0,
                hasSummary = true,
                summaryPosted = false,
                snapshotFailed = true,
                trackedChildCount = 0,
            ),
        )
    }

    // ------------------------------------------------------------------
    // 7. OrcaClient.exceedsUtf8Limit
    // ------------------------------------------------------------------

    @Test
    fun orcaClientExceedsUtf8LimitHandlesAsciiMultibyteSurrogatePairAndUnpairedSurrogate() {
        // ASCII (1 byte/char)
        assertFalse(OrcaClient.exceedsUtf8Limit("a".repeat(10), maxBytes = 10))
        assertTrue(OrcaClient.exceedsUtf8Limit("a".repeat(11), maxBytes = 10))

        // 2-byte UTF-8 ('é')
        assertFalse(OrcaClient.exceedsUtf8Limit("é".repeat(5), maxBytes = 10))
        assertTrue(OrcaClient.exceedsUtf8Limit("é".repeat(5), maxBytes = 9))
        assertTrue(OrcaClient.exceedsUtf8Limit("é".repeat(6), maxBytes = 10))

        // 3-byte UTF-8 ('€')
        assertFalse(OrcaClient.exceedsUtf8Limit("€".repeat(3), maxBytes = 9))
        assertTrue(OrcaClient.exceedsUtf8Limit("€".repeat(3), maxBytes = 8))
        assertTrue(OrcaClient.exceedsUtf8Limit("€".repeat(4), maxBytes = 9))

        // Surrogate pair (4-byte UTF-8 emoji '😀', UTF-16 length 2)
        assertFalse(OrcaClient.exceedsUtf8Limit("😀".repeat(2), maxBytes = 8))
        assertTrue(OrcaClient.exceedsUtf8Limit("😀".repeat(3), maxBytes = 11))
        assertFalse(OrcaClient.exceedsUtf8Limit("😀".repeat(3), maxBytes = 12))

        // Unpaired surrogate (replaced by 3-byte U+FFFD in UTF-8)
        assertFalse(OrcaClient.exceedsUtf8Limit("\uD800".repeat(3), maxBytes = 9))
        assertTrue(OrcaClient.exceedsUtf8Limit("\uD800".repeat(3), maxBytes = 8))
        assertTrue(OrcaClient.exceedsUtf8Limit("\uD800".repeat(4), maxBytes = 9))
    }

    // ------------------------------------------------------------------
    // 8. News.kt synchronous stop() inside onNews()
    // ------------------------------------------------------------------

    @Test
    fun newsSyncStopInsideOnNewsDuringClientEventsSkipsMissedSinceAndClearsCalls() {
        val seenIds = HashSet<Any?>()
        val issuedIds = ArrayList<Any?>()
        lateinit var news: News
        var onNewsCalls = 0
        val (client, replies) = createReadyFakeClient { map ->
            val newId = map.keys.first { it !in seenIds }
            seenIds.add(newId)
            issuedIds.add(newId)
            if (issuedIds.size == 1) {
                deliverResult(map, newId, JSONObject().put("type", "botsChanged"))
            }
        }
        try {
            news = News(
                client = client,
                onNews = {
                    onNewsCalls++
                    news.stop()
                },
                initialEpoch = "e-1",
                initialSeq = 1L,
            )
            news.start()

            assertEquals(1, onNewsCalls)
            assertEquals(1, issuedIds.size)
            assertTrue(replies.isEmpty())
            assertNull(readNewsField(news, "clientEventsCall"))
            assertNull(readNewsField(news, "notificationsCall"))
            assertNull(readNewsField(news, "missedCall"))
        } finally {
            client.close()
        }
    }

    @Test
    fun newsSyncStopInsideOnNewsDuringNotificationsSkipsMissedSinceAndClearsCalls() {
        val seenIds = HashSet<Any?>()
        val issuedIds = ArrayList<Any?>()
        lateinit var news: News
        var onNewsCalls = 0
        val (client, replies) = createReadyFakeClient { map ->
            val newId = map.keys.first { it !in seenIds }
            seenIds.add(newId)
            issuedIds.add(newId)
            if (issuedIds.size == 2) {
                deliverResult(
                    map,
                    newId,
                    JSONObject().put("type", "notification").put("agentState", "blocked"),
                )
            }
        }
        try {
            news = News(
                client = client,
                onNews = {
                    onNewsCalls++
                    news.stop()
                },
                initialEpoch = "e-1",
                initialSeq = 1L,
            )
            news.start()

            // Only runtime.clientEvents.subscribe and notifications.subscribe are sent; getMissedSince is skipped.
            assertEquals(1, onNewsCalls)
            assertEquals(2, issuedIds.size)
            assertFalse(issuedIds[1] in replies)
            assertNull(readNewsField(news, "clientEventsCall"))
            assertNull(readNewsField(news, "notificationsCall"))
            assertNull(readNewsField(news, "missedCall"))
        } finally {
            client.close()
        }
    }

    // ------------------------------------------------------------------
    // 9. SessionStatusFeed & AgentAvailabilityFeed synchronous removeHost()
    // ------------------------------------------------------------------

    @Test
    fun sessionStatusFeedSyncRemoveHostInsideOnChangeLeavesNoActiveCall() {
        val seenIds = HashSet<Any?>()
        val host = Host("host-1", "Host 1", setOf(SessionStatusFeed.STATUS_FEED))
        lateinit var feed: SessionStatusFeed
        var removed = false
        val (client, replies) = createReadyFakeClient { map ->
            val newId = map.keys.first { it !in seenIds }
            seenIds.add(newId)
            deliverResult(
                map,
                newId,
                JSONObject()
                    .put("type", "status")
                    .put("session", JSONObject().put("sessionId", "s-1")),
            )
        }
        try {
            feed = SessionStatusFeed(client) {
                if (!removed) {
                    removed = true
                    feed.removeHost(host.id)
                }
            }
            feed.start(host)

            assertTrue(removed)
            assertFalse(feed.hasActiveCall(host.id))
            assertNull(feed.statusOf(host.id, "s-1"))
            assertTrue(replies.isEmpty())
        } finally {
            client.close()
        }
    }

    @Test
    fun agentAvailabilityFeedSyncRemoveHostInsideOnChangeLeavesNoActiveCall() {
        val seenIds = HashSet<Any?>()
        val host = Host("host-1", "Host 1", setOf(AGENT_AVAILABILITY_PHONE_CAP))
        lateinit var feed: AgentAvailabilityFeed
        var removed = false
        val (client, replies) = createReadyFakeClient { map ->
            val newId = map.keys.first { it !in seenIds }
            seenIds.add(newId)
            deliverResult(
                map,
                newId,
                JSONObject()
                    .put("type", "availability")
                    .put(
                        "agents",
                        JSONArray().put(
                            JSONObject()
                                .put("agent", "claude")
                                .put("state", "available"),
                        ),
                    ),
            )
        }
        try {
            feed = AgentAvailabilityFeed(client) {
                if (!removed) {
                    removed = true
                    feed.removeHost(host.id)
                }
            }
            feed.start(host)

            assertTrue(removed)
            assertFalse(feed.hasActiveCall(host.id))
            assertTrue(feed.entriesOf(host.id).isEmpty())
            assertTrue(replies.isEmpty())
        } finally {
            client.close()
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun readNewsField(news: News, name: String): Any? =
        News::class.java.getDeclaredField(name).apply { isAccessible = true }.get(news)

    private fun createReadyFakeClient(
        onSend: (MutableMap<Any?, Any?>) -> Unit = {},
    ): Pair<OrcaClient, MutableMap<Any?, Any?>> {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = { it() }, onFailure = {})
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
        return client to replies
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
