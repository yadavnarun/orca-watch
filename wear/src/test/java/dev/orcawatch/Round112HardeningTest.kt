package dev.orcawatch

import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.GitLabJobTraceResult
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.RelayMemory
import dev.orcawatch.orca.RelayRoute
import dev.orcawatch.orca.extractVisualImageSrcs
import dev.orcawatch.orca.isStaleRelayHashError
import java.io.File
import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round112HardeningTest {
    // ------------------------------------------------------------------
    // 1. PageView.kt nextWriteErrorState
    // ------------------------------------------------------------------

    @Test
    fun nextWriteErrorStateTracksVisibilityAndScrollTop() {
        assertEquals(false to false, nextWriteErrorState(null, null))
        assertEquals(false to false, nextWriteErrorState(null, ""))
        assertEquals(true to true, nextWriteErrorState(null, "err"))
        assertEquals(true to false, nextWriteErrorState("err", "err"))
        assertEquals(true to true, nextWriteErrorState("err", "err2"))
        assertEquals(false to false, nextWriteErrorState("err", null))
        assertEquals(false to false, nextWriteErrorState("err", ""))
    }

    // ------------------------------------------------------------------
    // 2. Hub.kt selectTasksToResume
    // ------------------------------------------------------------------

    @Test
    fun selectTasksToResumeOrdersNewestFirstWithStableTiebreakAndCap() {
        assertEquals(6, MAX_CONCURRENT_RESUMES)
        val host = Host(id = "h1", name = "Host")
        val bot = Bot(host = host, id = "b1", name = "Bot", paused = false, asksBeforeActing = false)
        fun makeTask(session: String, createdAt: Long) = Task(
            bot = bot,
            title = "Task $session",
            asked = null,
            session = session,
            message = "msg",
            createdAt = createdAt,
        )

        val (emptyActive, emptyDeferred) = selectTasksToResume(emptyList())
        assertEquals(emptyList<Task>(), emptyActive)
        assertEquals(emptyList<Task>(), emptyDeferred)

        val tasks = listOf(
            makeTask("t1", 100L),
            makeTask("t2", 500L),
            makeTask("t3", 300L),
            makeTask("t4", 300L),
            makeTask("t5", 500L),
            makeTask("t6", 200L),
            makeTask("t7", 400L),
            makeTask("t8", 300L),
            makeTask("t9", 50L),
        )
        val (active, deferred) = selectTasksToResume(tasks)
        assertEquals(listOf("t2", "t5", "t7", "t3", "t4", "t8"), active.map { it.session })
        assertEquals(listOf("t6", "t1", "t9"), deferred.map { it.session })

        val small = tasks.take(4)
        val (smallActive, smallDeferred) = selectTasksToResume(small)
        assertEquals(listOf("t2", "t3", "t4", "t1"), smallActive.map { it.session })
        assertEquals(emptyList<Task>(), smallDeferred)
    }

    // ------------------------------------------------------------------
    // 3. Hub.kt nextDeedExpiryDelayMs & expiredDeeds
    // ------------------------------------------------------------------

    @Test
    fun deedExpiryHelpersTrackIndependentDeadlinesAndHandleEmptyList() {
        assertNull(nextDeedExpiryDelayMs(emptyList(), emptyMap(), 0L))
        assertEquals(emptyList<Deed>(), expiredDeeds(emptyList(), emptyMap(), 0L))

        fun makeDeed(requestId: String) = Deed(
            target = Target(
                botKey = "h1/b1",
                title = "Bot",
                session = "s-$requestId",
                uid = "u-$requestId",
                number = 1,
                said = "said-$requestId",
            ),
            text = "hi",
            requestId = requestId,
        )

        val deedA = makeDeed("req-a")
        val deedB = makeDeed("req-b")
        val untracked = makeDeed("req-untracked")

        assertNull(nextDeedExpiryDelayMs(listOf(untracked), emptyMap(), 0L))
        assertEquals(emptyList<Deed>(), expiredDeeds(listOf(untracked), emptyMap(), 0L))

        val deedWindowMs = 90_000L
        val deadlines = linkedMapOf(
            deedA.requestId to 0L + deedWindowMs,
            deedB.requestId to 80_000L + deedWindowMs,
        )

        assertEquals(90_000L, nextDeedExpiryDelayMs(listOf(deedA), deadlines, now = 0L))
        assertEquals(emptyList<Deed>(), expiredDeeds(listOf(deedA), deadlines, now = 0L))

        // Deed B arriving at t=80s must not push back Deed A's t=90s expiry.
        assertEquals(10_000L, nextDeedExpiryDelayMs(listOf(deedA, deedB), deadlines, now = 80_000L))
        assertEquals(emptyList<Deed>(), expiredDeeds(listOf(deedA, deedB), deadlines, now = 80_000L))
        assertEquals(1L, nextDeedExpiryDelayMs(listOf(deedA, deedB), deadlines, now = 89_999L))
        assertEquals(emptyList<Deed>(), expiredDeeds(listOf(deedA, deedB), deadlines, now = 89_999L))
        assertEquals(0L, nextDeedExpiryDelayMs(listOf(deedA, deedB), deadlines, now = 90_000L))
        assertEquals(listOf(deedA), expiredDeeds(listOf(deedA, deedB), deadlines, now = 90_000L))

        // After Deed A expires and is dropped, Deed B stays queued until t=170s.
        assertEquals(80_000L, nextDeedExpiryDelayMs(listOf(deedB), deadlines, now = 90_000L))
        assertEquals(emptyList<Deed>(), expiredDeeds(listOf(deedB), deadlines, now = 90_000L))
        assertEquals(1L, nextDeedExpiryDelayMs(listOf(deedB), deadlines, now = 169_999L))
        assertEquals(emptyList<Deed>(), expiredDeeds(listOf(deedB), deadlines, now = 169_999L))
        assertEquals(0L, nextDeedExpiryDelayMs(listOf(deedB), deadlines, now = 170_000L))
        assertEquals(listOf(deedB), expiredDeeds(listOf(deedB), deadlines, now = 170_000L))
    }

    // ------------------------------------------------------------------
    // 4. Hub.kt pendingSendFailureReason
    // ------------------------------------------------------------------

    @Test
    fun pendingSendFailureReasonRewritesOnlyDispatchedDisconnects() {
        val rewritten = "Connection lost before confirming — check Orca"
        val disconnectReasons = listOf(
            "Lost connection before sending",
            "  Before sending  ",
            "Connection lost",
            "Connection lost while waiting",
            "Connection closed by host",
            "Chat was closed",
        )
        for (reason in disconnectReasons) {
            assertEquals(rewritten, pendingSendFailureReason(alreadyDispatched = true, baseReason = reason))
            assertEquals(reason, pendingSendFailureReason(alreadyDispatched = false, baseReason = reason))
        }

        val preservedReasons = listOf(
            "Rate limit exceeded on host",
            "Superseded by another answer",
            "Orca could not run that command",
        )
        for (reason in preservedReasons) {
            assertEquals(reason, pendingSendFailureReason(alreadyDispatched = true, baseReason = reason))
            assertEquals(reason, pendingSendFailureReason(alreadyDispatched = false, baseReason = reason))
        }
    }

    // ------------------------------------------------------------------
    // 5. Background.kt shouldPostManyAlert
    // ------------------------------------------------------------------

    @Test
    fun shouldPostManyAlertFollowsNewCountAndActiveManyThresholds() {
        assertTrue(shouldPostManyAlert(newCount = 4, totalWaiting = 4, manyActive = false))
        assertTrue(shouldPostManyAlert(newCount = 4, totalWaiting = 4, manyActive = true))
        assertTrue(shouldPostManyAlert(newCount = 1, totalWaiting = 4, manyActive = true))
        assertFalse(shouldPostManyAlert(newCount = 1, totalWaiting = 4, manyActive = false))
        assertFalse(shouldPostManyAlert(newCount = 1, totalWaiting = 2, manyActive = true))
        assertFalse(shouldPostManyAlert(newCount = 3, totalWaiting = 3, manyActive = true))
        assertFalse(shouldPostManyAlert(newCount = 3, totalWaiting = 3, manyActive = false))
    }

    // ------------------------------------------------------------------
    // 6. Bots.kt GitLabJobTraceResult.parse surrogate-safe second cut
    // ------------------------------------------------------------------

    @Test
    fun gitLabJobTraceResultSecondCutAvoidsSplittingSurrogatePair() {
        // After ANSI stripping, clean = "a" + "\uD83D\uDE00" + "b".repeat(15_999) (length 16_002),
        // so index clean.length - 16_000 (2) is the low surrogate '\uDE00'.
        val singleCutRaw = "\u001b[31ma\u001b[0m\uD83D\uDE00" +
            "b".repeat(10_000) + "\u001b[32m" + "b".repeat(5_999)
        assertTrue("Expected raw length <= 64_000 so only second cut runs", singleCutRaw.length <= 64_000)
        val singleParsed = GitLabJobTraceResult.parse(JSONObject().put("ok", true).put("trace", singleCutRaw))
        assertTrue(singleParsed.ok)
        val singleTrace = checkNotNull(singleParsed.trace)
        assertFalse("First char must not be a low surrogate", Character.isLowSurrogate(singleTrace.first()))
        assertEquals(15_999, singleTrace.length)
        assertEquals("b".repeat(15_999), singleTrace)
        assertFalse("Expected ANSI escapes stripped", '\u001b' in singleTrace)

        // Also exercise the second cut after the 64_000-char raw cut has already trimmed the prefix.
        val doubleCutRaw = "x".repeat(48_000) + "\u001b[31ma\u001b[0m\uD83D\uDE00" + "b".repeat(15_999)
        assertEquals(64_011, doubleCutRaw.length)
        val doubleParsed = GitLabJobTraceResult.parse(JSONObject().put("ok", true).put("trace", doubleCutRaw))
        val doubleTrace = checkNotNull(doubleParsed.trace)
        assertFalse("First char must not be a low surrogate", Character.isLowSurrogate(doubleTrace.first()))
        assertEquals(15_999, doubleTrace.length)
        assertEquals("b".repeat(15_999), doubleTrace)
    }

    // ------------------------------------------------------------------
    // 7. Bots.kt optionalLong BigDecimal branch
    // ------------------------------------------------------------------

    @Test
    fun botsOptionalLongHandlesBigDecimalExactnessAndOverflow() {
        assertEquals(9_007_199_254_740_993L, invokeBotsOptionalLong(BigDecimal("9007199254740993.0")))
        assertNull(invokeBotsOptionalLong(BigDecimal("9007199254740992.5")))
        assertEquals(Long.MAX_VALUE, invokeBotsOptionalLong(BigDecimal("9223372036854775807.0")))
        assertNull(invokeBotsOptionalLong(BigDecimal("9223372036854775808.0")))
    }

    // ------------------------------------------------------------------
    // 8. Round98Models.kt IGNORED_HTML_TAGS (iframe, template)
    // ------------------------------------------------------------------

    @Test
    fun extractVisualImageSrcsIgnoresIframeAndTemplateBlocks() {
        assertEquals(
            listOf("ok.png"),
            extractVisualImageSrcs("""<iframe src="x"><img src="evil.png"></iframe><img src="ok.png">"""),
        )
        assertEquals(
            listOf("ok2.png"),
            extractVisualImageSrcs("""<template><img src="evil2.png"></template><img src="ok2.png">"""),
        )
    }

    // ------------------------------------------------------------------
    // 9. Relay.kt safe integers & isStaleRelayHashError
    // ------------------------------------------------------------------

    @Test
    fun relayMemoryParseAndExactNonNegativeLongEnforceSafeIntegers() {
        val routeJson = RelayRoute(
            directorUrl = "https://director.example.com",
            cellUrl = "https://cell.example.com",
            hostId = "host_id_12345678",
        ).toJson()

        fun memoryJson(expiresAtLiteral: String): String =
            """{"route":$routeJson,"token":"tok-1","expiresAt":$expiresAtLiteral}"""

        // Rejected unsafe integer literals (including BigDecimal from org.json on decimal JSON text)
        assertNull(RelayMemory.parse(memoryJson("9007199254740993.0"), plain = false).pass)
        assertNull(RelayMemory.parse(memoryJson("9007199254740992"), plain = false).pass)

        // Accepted max safe integer as Long and as decimal literal
        val safeLong = RelayMemory.parse(memoryJson("9007199254740991"), plain = false).pass
        assertNotNull(safeLong)
        assertEquals(9_007_199_254_740_991L, safeLong?.expiresAt)

        val safeDecimal = RelayMemory.parse(memoryJson("9007199254740991.0"), plain = false).pass
        assertNotNull(safeDecimal)
        assertEquals(9_007_199_254_740_991L, safeDecimal?.expiresAt)

        // Direct reflection checks for BigInteger and Float boundaries
        assertNull(invokeRelayExactNonNegativeLong(BigInteger("9007199254740992")))
        assertNull(invokeRelayExactNonNegativeLong(20_000_000f))
        assertEquals(16_777_216L, invokeRelayExactNonNegativeLong(16_777_216f))
    }

    @Test
    fun isStaleRelayHashErrorMatchesOnlyStaleHashErrors() {
        val nonStaleErrors = listOf(
            "host_identity_mismatch",
            "relay_assignment_origin_mismatch",
            "confirmation_tuple_mismatch",
            "invalid_new_resume_token_hash",
            "stale_relay_region_refresh",
            "Expected a string",
        )
        for (error in nonStaleErrors) {
            assertFalse("Expected false for '$error'", isStaleRelayHashError(error))
        }

        val staleErrors = listOf(
            "current_hash_mismatch",
            "Current hash mismatch",
            "expected hash",
        )
        for (error in staleErrors) {
            assertTrue("Expected true for '$error'", isStaleRelayHashError(error))
        }
    }

    // ------------------------------------------------------------------
    // 10. Stage.kt uniform-cache static check
    // ------------------------------------------------------------------

    @Test
    fun stageUniformLookupsStayInsideUniformCaches() {
        val stageFile = File("src/main/java/dev/orcawatch/critter/Stage.kt")
            .takeIf { it.exists() }
            ?: File("wear/src/main/java/dev/orcawatch/critter/Stage.kt")
        assertTrue("Expected Stage.kt to exist", stageFile.exists())

        val allowedClasses = setOf("FurUniforms", "FaceUniforms", "FlatUniforms")
        val classHeader = Regex("""^\s*private class (FurUniforms|FaceUniforms|FlatUniforms)\b.*\{$""")
        var activeCache: String? = null
        var braceDepth = 0
        val seenLookupCounts = mutableMapOf<String, Int>()

        stageFile.readLines().forEachIndexed { idx, line ->
            val lineNumber = idx + 1
            if (activeCache == null) {
                val match = classHeader.find(line)
                if (match != null) {
                    activeCache = match.groupValues[1]
                    braceDepth = line.count { it == '{' } - line.count { it == '}' }
                } else {
                    assertFalse(
                        "Found .at( outside uniform cache classes at Stage.kt:$lineNumber: $line",
                        line.contains(".at("),
                    )
                }
            } else {
                if (line.contains(".at(")) {
                    val cache = activeCache!!
                    seenLookupCounts[cache] = (seenLookupCounts[cache] ?: 0) + 1
                }
                braceDepth += line.count { it == '{' } - line.count { it == '}' }
                if (braceDepth <= 0) {
                    activeCache = null
                    braceDepth = 0
                }
            }
        }

        assertEquals(allowedClasses, seenLookupCounts.keys)
        for (cache in allowedClasses) {
            assertTrue("Expected at least one .at( in $cache", (seenLookupCounts[cache] ?: 0) > 0)
        }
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
