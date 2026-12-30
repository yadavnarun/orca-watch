package dev.orcawatch

import dev.orcawatch.orca.GitLabJobTraceResult
import dev.orcawatch.orca.OrcaClient
import dev.orcawatch.orca.OrcaProtocolException
import dev.orcawatch.orca.PairingOffer
import dev.orcawatch.orca.RelayMemory
import dev.orcawatch.orca.RelayRoute
import dev.orcawatch.orca.extractVisualImageSrcs
import dev.orcawatch.orca.isStaleRelayHashError
import dev.orcawatch.orca.stripHtmlIgnoredBlocks
import java.io.File
import java.math.BigInteger
import java.util.Base64
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Round111HardeningTest {
    // ------------------------------------------------------------------
    // 1. PageView.kt filterUtf8Bytes (P2 #4)
    // ------------------------------------------------------------------

    @Test
    fun filterUtf8BytesHandlesAsciiMultiByteSurrogatesAndBoundaries() {
        val high = "\uD83D"
        val low = "\uDE00"
        val emoji = "\uD83D\uDE00" // 😀 (4 UTF-8 bytes)

        // ASCII fit, truncation, empty replacement, and non-positive cap
        assertNull(filterUtf8Bytes("abc", 0, 3, "", 0, 0, 3))
        assertEquals("abc", filterUtf8Bytes("abcd", 0, 4, "", 0, 0, 3)?.toString())
        assertEquals("", filterUtf8Bytes("a", 0, 1, "bc", 2, 2, 2)?.toString())
        assertEquals("", filterUtf8Bytes("a", 0, 1, "bc", 2, 2, 0)?.toString())
        assertNull(filterUtf8Bytes("", 0, 0, "abc", 0, 3, 2))

        // 2-byte UTF-8 ('é')
        assertNull(filterUtf8Bytes("é", 0, 1, "", 0, 0, 2))
        assertEquals("", filterUtf8Bytes("é", 0, 1, "", 0, 0, 1)?.toString())
        assertEquals("a", filterUtf8Bytes("aé", 0, 2, "", 0, 0, 2)?.toString())
        assertNull(filterUtf8Bytes("aé", 0, 2, "", 0, 0, 3))

        // 3-byte UTF-8 ('€')
        assertNull(filterUtf8Bytes("€", 0, 1, "", 0, 0, 3))
        assertEquals("", filterUtf8Bytes("€", 0, 1, "", 0, 0, 2)?.toString())
        assertEquals("a", filterUtf8Bytes("a€", 0, 2, "", 0, 0, 3)?.toString())

        // 4-byte surrogate pair ('😀') never split
        assertNull(filterUtf8Bytes(emoji, 0, 2, "", 0, 0, 4))
        assertEquals("", filterUtf8Bytes(emoji, 0, 2, "", 0, 0, 3)?.toString())
        assertEquals("a", filterUtf8Bytes("a${emoji}b", 0, 4, "", 0, 0, 4)?.toString())
        assertEquals("a$emoji", filterUtf8Bytes("a${emoji}b", 0, 4, "", 0, 0, 5)?.toString())
        assertNull(filterUtf8Bytes("a${emoji}b", 0, 4, "", 0, 0, 6))

        // Unpaired surrogates count as 3 UTF-8 bytes each
        assertNull(filterUtf8Bytes(high, 0, 1, "", 0, 0, 3))
        assertEquals("", filterUtf8Bytes(high, 0, 1, "", 0, 0, 2)?.toString())
        assertNull(filterUtf8Bytes(low, 0, 1, "", 0, 0, 3))
        assertEquals("", filterUtf8Bytes(low, 0, 1, "", 0, 0, 2)?.toString())
        assertEquals(high, filterUtf8Bytes("${high}a", 0, 2, "", 0, 0, 3)?.toString())
        assertNull(filterUtf8Bytes("${high}a", 0, 2, "", 0, 0, 4))

        // Mid-string paste truncation (including sub-slice) without splitting surrogate pair
        assertEquals("", filterUtf8Bytes("${emoji}z", 0, 3, "xy", 1, 1, 5)?.toString())
        assertEquals("a", filterUtf8Bytes("a${emoji}b", 0, 4, "xy", 1, 1, 6)?.toString())
        assertEquals("a$emoji", filterUtf8Bytes("a${emoji}b", 0, 4, "xy", 1, 1, 7)?.toString())
        assertEquals("a$emoji", filterUtf8Bytes("ZZa${emoji}bZZ", 2, 6, "xy", 1, 1, 7)?.toString())

        // Surrogate pair formed across dest[dstart - 1] / source[start]
        assertNull(filterUtf8Bytes(low, 0, 1, high, 1, 1, 4))
        assertEquals("", filterUtf8Bytes(low, 0, 1, high, 1, 1, 3)?.toString())
        assertEquals("${low}a", filterUtf8Bytes("${low}ab", 0, 3, high, 1, 1, 5)?.toString())

        // Surrogate pair formed across source[end - 1] / dest[dend]
        assertNull(filterUtf8Bytes(high, 0, 1, low, 0, 0, 4))
        assertEquals("", filterUtf8Bytes(high, 0, 1, low, 0, 0, 3)?.toString())
        assertEquals("a$high", filterUtf8Bytes("a${high}z", 0, 3, low, 0, 0, 5)?.toString())
    }

    // ------------------------------------------------------------------
    // 2. PageView.kt editableByteLength (P2 #9)
    // ------------------------------------------------------------------

    @Test
    fun editableByteLengthPreservesNegativeStatFallbackAndMax() {
        assertEquals(-1L, editableByteLength(-1, 10L))
        assertEquals(40_000L, editableByteLength(null, 40_000L))
        assertEquals(40_000L, editableByteLength(0, 40_000L))
        assertEquals(500L, editableByteLength(500, 100L))
        assertEquals(500L, editableByteLength(100, 500L))
        assertNull(editableByteLength(null, null))
        assertEquals(500L, editableByteLength(500, -1L))
        assertEquals(500L, editableByteLength(500, null))
    }

    // ------------------------------------------------------------------
    // 3. PageView.kt heroRowClearsText (P2 #7)
    // ------------------------------------------------------------------

    @Test
    fun heroRowClearsTextAcrossWatchSizesAndDensities() {
        val tapHeightDp = 48
        val screens = listOf(384, 396, 416, 450, 480)
        val densities = listOf(2.0f, 2.125f)
        for (screen in screens) {
            val bigSize = (screen * 0.165f).toInt()
            val smallSize = (screen * 0.135f).toInt()
            val gap = bigSize / 9 + smallSize / 9
            val rowBottomMargin = heroButtonBottomMargin(screen, smallSize, bigSize, gap)
            for (density in densities) {
                val minTap = (tapHeightDp * density).toInt()
                val baseGapPx = (6 * density).toInt()
                val rowHeight = maxOf(bigSize, minTap)
                val extraBottom = ((maxOf(bigSize, minTap) - bigSize) + 1) / 2
                val floorExtraBottom = (rowHeight - bigSize) / 2
                val rowTop = screen - rowBottomMargin - bigSize - extraBottom
                val actualRowTop = screen - (rowBottomMargin - floorExtraBottom).coerceAtLeast(0) - rowHeight
                val clearance = heroRowClearsText(bigSize, minTap, baseGapPx)
                val textBottom = screen - (rowBottomMargin + bigSize + clearance)
                assertTrue(
                    "rowTop=$rowTop must be >= textBottom=$textBottom for screen=$screen density=$density",
                    rowTop >= textBottom,
                )
                assertTrue(
                    "actualRowTop=$actualRowTop must be >= textBottom=$textBottom for screen=$screen density=$density",
                    actualRowTop >= textBottom,
                )
                assertTrue(clearance >= baseGapPx)
            }
        }
        assertEquals(12, heroRowClearsText(bigSize = 80, minTap = 96, baseGapPx = 12))
        assertEquals(20, heroRowClearsText(bigSize = 63, minTap = 102, baseGapPx = 12))
    }

    // ------------------------------------------------------------------
    // 4. Shaders.kt star() zero-vector guard (P3 #15)
    // ------------------------------------------------------------------

    @Test
    fun shadersStarGuardsZeroVectorAtan() {
        val shadersFile = File("src/main/java/dev/orcawatch/critter/Shaders.kt")
            .takeIf { it.exists() }
            ?: File("wear/src/main/java/dev/orcawatch/critter/Shaders.kt")
        assertTrue("Expected Shaders.kt to exist", shadersFile.exists())
        val source = shadersFile.readText()
        val starStart = source.indexOf("float star(vec2 p) {")
        assertTrue("Expected star() in Shaders.kt", starStart >= 0)
        val starEnd = source.indexOf('}', starStart)
        assertTrue("Expected closing brace for star() in Shaders.kt", starEnd > starStart)
        val starBody = source.substring(starStart, starEnd)
        assertTrue(
            "Missing dot(p, p) < 1e-6 ? 0.0 : atan(p.x, p.y) in star()",
            starBody.contains("dot(p, p) < 1e-6 ? 0.0 : atan(p.x, p.y)"),
        )
    }

    // ------------------------------------------------------------------
    // 5. Hub.kt pure helpers (P1 #2/#3, P2 #12/#13)
    // ------------------------------------------------------------------

    @Test
    fun hubPureHelpersGatePendingSendLeaveChatRetryAndManyAlert() {
        // shouldAcceptPendingSend
        assertFalse(
            shouldAcceptPendingSend(
                recordedTask = false,
                acceptedQueued = false,
                finishedNewTurn = false,
                clearedMessage = false,
            ),
        )
        assertTrue(shouldAcceptPendingSend(true, false, false, false))
        assertTrue(shouldAcceptPendingSend(false, true, false, false))
        assertTrue(shouldAcceptPendingSend(false, false, true, false))
        assertTrue(shouldAcceptPendingSend(false, false, false, true))

        // shouldLeaveChat
        assertTrue(
            shouldLeaveChat(
                unsentNull = true,
                working = false,
                pendingSend = false,
                hasActiveEditHold = false,
                awaitingCurrentRequests = false,
                hasSessionDeed = false,
            ),
        )
        assertFalse(shouldLeaveChat(false, false, false, false, false, false))
        assertFalse(shouldLeaveChat(true, true, false, false, false, false))
        assertFalse(shouldLeaveChat(true, false, true, false, false, false))
        assertFalse(shouldLeaveChat(true, false, false, true, false, false))
        assertFalse(shouldLeaveChat(true, false, false, false, true, false))
        assertFalse(shouldLeaveChat(true, false, false, false, false, true))

        // shouldRetryLink
        assertFalse(shouldRetryLink(isPaired = false, problem = "Lost the connection"))
        assertFalse(shouldRetryLink(isPaired = false, problem = null))
        assertFalse(shouldRetryLink(isPaired = true, problem = "Update Orca to keep using the watch"))
        assertFalse(shouldRetryLink(isPaired = true, problem = "This computer no longer accepts this watch"))
        assertFalse(shouldRetryLink(isPaired = true, problem = "The watch's away access has ended."))
        assertTrue(shouldRetryLink(isPaired = true, problem = "Lost the connection"))
        assertTrue(shouldRetryLink(isPaired = true, problem = null))

        // shouldCancelManyAlert
        assertTrue(shouldCancelManyAlert(waitingCount = 2, problemsEmpty = true))
        assertTrue(shouldCancelManyAlert(waitingCount = 3, problemsEmpty = true))
        assertFalse(shouldCancelManyAlert(waitingCount = 4, problemsEmpty = true))
        assertFalse(shouldCancelManyAlert(waitingCount = 2, problemsEmpty = false))
    }

    // ------------------------------------------------------------------
    // 6. Background.kt duplicate choice labels (P3 #25)
    // ------------------------------------------------------------------

    @Test
    fun alertsDuplicateChoiceLabelsProduceDistinctKeysAndPreserveLegacyFormat() {
        val deed = Deed(
            target = Target(
                botKey = "bot-1",
                title = "Bot",
                session = "sess-1",
                uid = "uid-1",
                number = 1,
                said = "said-1",
            ),
            requestId = "req-1",
        )
        val key0 = Alerts.answerDataKey(deed, "Yes", choiceIndex = 0)
        val key1 = Alerts.answerDataKey(deed, "Yes", choiceIndex = 1)
        assertNotEquals(key0, key1)
        assertEquals("answer-choice:6:said-1:0:Yes", key0)
        assertEquals("answer-choice:6:said-1:1:Yes", key1)

        val code0 = Alerts.answerRequestCode(deed, "Yes", choiceIndex = 0)
        val code1 = Alerts.answerRequestCode(deed, "Yes", choiceIndex = 1)
        assertNotEquals(code0, code1)
        assertEquals("said-1 0 Yes".hashCode(), code0)
        assertEquals("said-1 1 Yes".hashCode(), code1)

        // Legacy format when choiceIndex is null (and default)
        assertEquals("answer:6:said-1:Yes", Alerts.answerDataKey(deed, "Yes"))
        assertEquals("answer:6:said-1:Yes", Alerts.answerDataKey(deed, "Yes", choiceIndex = null))
        assertEquals("said-1 Yes".hashCode(), Alerts.answerRequestCode(deed, "Yes"))
        assertEquals("said-1 Yes".hashCode(), Alerts.answerRequestCode(deed, "Yes", choiceIndex = null))

        // Falls back to requestId when said is null
        val noSaid = deed.copy(target = deed.target.copy(said = null))
        assertEquals("answer-choice:5:req-1:0:Yes", Alerts.answerDataKey(noSaid, "Yes", choiceIndex = 0))
        assertEquals("answer:5:req-1:Yes", Alerts.answerDataKey(noSaid, "Yes", choiceIndex = null))
    }

    // ------------------------------------------------------------------
    // 7. Round98Models.kt stripHtmlIgnoredBlocks & extractVisualImageSrcs (P1 #1, P2 #2/#3)
    // ------------------------------------------------------------------

    @Test
    fun stripHtmlIgnoredBlocksScalesLinearlyAndRejectsUnclosedClosingQuotes() {
        val repeatedOpen = "<script ".repeat(20_000) + "\">"
        val repeatedClose = "<script>" + "</script ".repeat(20_000) + "\">"

        // Warm up once before timing
        stripHtmlIgnoredBlocks("<script \">")
        stripHtmlIgnoredBlocks("<script></script \">")

        val openStart = System.nanoTime()
        stripHtmlIgnoredBlocks(repeatedOpen)
        val openMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - openStart)
        assertTrue("repeated open <script took ${openMs}ms (limit 200ms)", openMs < 200L)

        val closeStart = System.nanoTime()
        stripHtmlIgnoredBlocks(repeatedClose)
        val closeMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closeStart)
        assertTrue("repeated close </script took ${closeMs}ms (limit 200ms)", closeMs < 200L)

        assertEquals(
            emptyList<String>(),
            extractVisualImageSrcs("<script>a</script \"></script><img src='evil.png'>"),
        )
        assertEquals(
            listOf("a.png", "b.png"),
            extractVisualImageSrcs("<!--><img src='a.png'><!---><img src='b.png'>"),
        )
    }

    // ------------------------------------------------------------------
    // 8. Relay.kt (P2 #4, P3 #7)
    // ------------------------------------------------------------------

    @Test
    fun relayStaleHashCheckAndMemoryParseEnforceStrictTypesAndSafeHashes() {
        assertFalse(isStaleRelayHashError("Unexpected relay error"))
        assertTrue(isStaleRelayHashError("expected current hash"))
        assertTrue(isStaleRelayHashError("expectedCurrentHash mismatch"))

        val routeJson = RelayRoute(
            directorUrl = "https://director.example.com",
            cellUrl = "https://cell.example.com",
            hostId = "host_id_12345678",
        ).toJson()

        val validLastHash = "prev-hash".padEnd(43, 'A')
        fun memoryJson(expiresAtLiteral: String, lastHash: String = validLastHash): String =
            """{"route":$routeJson,"token":"tok-1","expiresAt":$expiresAtLiteral,"lastHash":${JSONObject.quote(lastHash)}}"""

        // Valid baseline
        val valid = RelayMemory.parse(memoryJson("1750000000000"), plain = false)
        assertNotNull(valid.pass)
        assertEquals(1_750_000_000_000L, valid.pass?.expiresAt)
        assertEquals(validLastHash, valid.lastHash)

        // Rejected expiresAt literals
        for (badExpiry in listOf("-1", "\"123\"", "123.5", "9223372036854775808")) {
            val parsed = RelayMemory.parse(memoryJson(badExpiry), plain = false)
            assertNull("Expected pass rejected for expiresAt=$badExpiry", parsed.pass)
            assertEquals(validLastHash, parsed.lastHash)
        }

        // org.json:json:20261213 parses decimal JSON text as BigDecimal (accepted by Relay.kt's
        // BigDecimal.longValueExact() branch), whereas Android's org.json parses it as Double.
        // Verify exactNonNegativeLong directly rejects Double 9_007_199_254_740_992.0.
        assertEquals(9_007_199_254_740_991L, invokeRelayExactNonNegativeLong(9_007_199_254_740_991.0))
        assertNull(invokeRelayExactNonNegativeLong(9_007_199_254_740_992.0))

        // Rejected whitespace / control / format characters in lastHash
        val badHashes = listOf(
            "prev hash",
            "prev\thash",
            "prev\nhash",
            "prev\u0000hash",
            "prev\u007Fhash",
            "prev\u200Bhash",
        )
        for (badHash in badHashes) {
            val parsed = RelayMemory.parse(memoryJson("1750000000000", lastHash = badHash), plain = false)
            assertNotNull(parsed.pass)
            assertNull("Expected lastHash rejected for ${badHash.encodeToByteArray().toList()}", parsed.lastHash)
        }
    }

    // ------------------------------------------------------------------
    // 9. Bots.kt optionalLong & GitLabJobTraceResult.parse (P3 #13)
    // ------------------------------------------------------------------

    @Test
    fun botsOptionalLongPreservesExactBigIntegerAndRejectsOverflow() {
        assertEquals(9_223_372_036_854_775_806L, invokeBotsOptionalLong(BigInteger("9223372036854775806")))
        assertEquals(Long.MAX_VALUE, invokeBotsOptionalLong(BigInteger.valueOf(Long.MAX_VALUE)))
        assertNull(invokeBotsOptionalLong(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)))
        assertEquals(Long.MIN_VALUE, invokeBotsOptionalLong(BigInteger.valueOf(Long.MIN_VALUE)))
        assertNull(invokeBotsOptionalLong(BigInteger.valueOf(Long.MIN_VALUE).subtract(BigInteger.ONE)))
    }

    @Test
    fun gitLabJobTraceResultTailTruncatesLongAnsiTraceAndPreservesTail() {
        val raw = "START_ONLY_MARKER\n" +
            "log-\u001b[31merr\u001b[0m\n".repeat(7_500) +
            "FINAL-\u001b[32mTAIL_OK\u001b[0m_END"
        assertTrue("Expected trace > 100_000 chars, got ${raw.length}", raw.length > 100_000)
        val parsed = GitLabJobTraceResult.parse(JSONObject().put("ok", true).put("trace", raw))
        assertTrue(parsed.ok)
        val trace = checkNotNull(parsed.trace)
        assertTrue("Expected trace <= 16_000 chars, got ${trace.length}", trace.length <= 16_000)
        assertFalse("Expected ANSI escapes stripped", '\u001b' in trace)
        assertFalse("Expected head truncated away", "START_ONLY_MARKER" in trace)
        assertTrue("Expected clean tail preserved", trace.endsWith("FINAL-TAIL_OK_END"))

        // Surrogate-boundary truncation (cut index lands on a low surrogate)
        val emojiRaw = "\uD83D\uDE00".repeat(60_000) + "\n\u001b[32mTAIL_OK\u001b[0m_END"
        assertTrue(emojiRaw.length > 100_000)
        val emojiParsed = GitLabJobTraceResult.parse(JSONObject().put("ok", true).put("trace", emojiRaw))
        val emojiTrace = checkNotNull(emojiParsed.trace)
        assertTrue(emojiTrace.length <= 16_000)
        assertFalse('\u001b' in emojiTrace)
        assertTrue(emojiTrace.endsWith("TAIL_OK_END"))
    }

    // ------------------------------------------------------------------
    // 10. PairingOffer.kt (P3 #14)
    // ------------------------------------------------------------------

    @Test
    fun pairingOfferRejectsPercentInHost() {
        val keyB64 = Base64.getEncoder().encodeToString(ByteArray(32) { 7 })
        fun makeLink(endpoint: String): String {
            val payload = JSONObject()
                .put("v", 2)
                .put("endpoint", endpoint)
                .put("deviceToken", "secret-token")
                .put("publicKeyB64", keyB64)
                .toString()
            return "orca://pair?code=" + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray())
        }

        // Control: valid endpoint succeeds
        assertEquals("ws://10.0.0.2:6768", PairingOffer.parse(makeLink("ws://10.0.0.2:6768")).endpoint)

        // IPv6 zone ID keeps literal '%' inside java.net.URI.host
        assertThrows(OrcaProtocolException::class.java) {
            PairingOffer.parse(makeLink("ws://[fe80::1%25eth0]:6768"))
        }
        assertThrows(OrcaProtocolException::class.java) {
            PairingOffer.parse(makeLink("ws://bad%20host:6768"))
        }
    }

    // ------------------------------------------------------------------
    // 11. OrcaClient.exceedsUtf8Limit (P3 #10)
    // ------------------------------------------------------------------

    @Test
    fun exceedsUtf8LimitHandlesIntMaxValueWithoutOverflow() {
        assertFalse(OrcaClient.exceedsUtf8Limit("hello", Int.MAX_VALUE))
        assertFalse(OrcaClient.exceedsUtf8Limit("hi é € 😀", Int.MAX_VALUE))
        assertFalse(OrcaClient.exceedsUtf8Limit("\uD83D\uDE00", Int.MAX_VALUE))
        assertFalse(OrcaClient.exceedsUtf8Limit("\uD83D\uDE00", 4))
        assertTrue(OrcaClient.exceedsUtf8Limit("\uD83D\uDE00", 3))
        assertFalse(OrcaClient.exceedsUtf8Limit("", 0))
        assertTrue(OrcaClient.exceedsUtf8Limit("a", 0))
    }

    // ------------------------------------------------------------------
    // Reflection helpers
    // ------------------------------------------------------------------

    private fun invokeBotsOptionalLong(value: Any?): Long? {
        val method = Class.forName("dev.orcawatch.orca.BotsKt")
            .getDeclaredMethod("optionalLong", JSONObject::class.java, String::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, JSONObject().put("value", value), "value") as Long?
    }

    private fun invokeRelayExactNonNegativeLong(value: Any?): Long? {
        val method = Class.forName("dev.orcawatch.orca.RelayKt")
            .getDeclaredMethod("exactNonNegativeLong", JSONObject::class.java, String::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, JSONObject().put("expiresAt", value), "expiresAt") as Long?
    }
}
