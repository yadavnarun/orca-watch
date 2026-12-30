package dev.orcawatch

import dev.orcawatch.critter.Look
import dev.orcawatch.critter.crossedRepeatWindow
import dev.orcawatch.critter.crossedTime
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.ChatState
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.Mutations
import dev.orcawatch.orca.RewindSupport
import dev.orcawatch.orca.ThreadGoal
import dev.orcawatch.orca.ThreadGoalOptionReport
import dev.orcawatch.orca.agentJournalSubmissionKey
import dev.orcawatch.orca.parseContextPercent
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round115HardeningTest {
    // ------------------------------------------------------------------
    // 1. BotChat.parseContextPercent
    // ------------------------------------------------------------------

    @Test
    fun parseContextPercentHandlesReportAndPercentageModes() {
        assertEquals(0, parseContextPercent(reportContextOptions("report", 0)))
        assertEquals(24, parseContextPercent(reportContextOptions("report", 24.4)))
        assertEquals(25, parseContextPercent(reportContextOptions("report", 24.5)))
        assertEquals(100, parseContextPercent(reportContextOptions("percentage", 100)))
        assertEquals(112, parseContextPercent(reportContextOptions("percentage", 112)))
        assertEquals(112, parseContextPercent(reportContextOptions("report", 112.4)))
        assertEquals(113, parseContextPercent(reportContextOptions("report", 112.6)))
        assertEquals(73, parseContextPercent(reportContextOptions("report", BigInteger.valueOf(73L))))
        assertEquals(Int.MAX_VALUE, parseContextPercent(reportContextOptions("percentage", BigInteger.valueOf(Int.MAX_VALUE.toLong()))))
        assertEquals(42, parseContextPercent(reportContextOptions("report", BigDecimal("42.0"))))
        assertEquals(Int.MAX_VALUE, parseContextPercent(reportContextOptions("report", BigDecimal(Int.MAX_VALUE))))
        assertEquals(Int.MAX_VALUE, parseContextPercent(reportContextOptions("report", BigDecimal("2147483646.6"))))
    }

    @Test
    fun parseContextPercentHandlesEstimateModeAndPreventsOverflow() {
        assertEquals(
            25,
            parseContextPercent(
                estimateContextOptions(
                    windowTokens = 400,
                    inputTokens = 30,
                    cacheCreationTokens = 20,
                    cacheReadTokens = 50,
                    outputTokens = 9_999,
                ),
            ),
        )
        assertEquals(
            112,
            parseContextPercent(
                estimateContextOptions(
                    windowTokens = 100,
                    inputTokens = 100,
                    cacheCreationTokens = 7,
                    cacheReadTokens = 5,
                    outputTokens = "ignored",
                ),
            ),
        )
        // usedTokens * 100.0 overflows Double (2e309), so parseContextPercent divides first.
        assertEquals(
            50,
            parseContextPercent(
                estimateContextOptions(
                    windowTokens = 4e307,
                    inputTokens = 1e307,
                    cacheCreationTokens = 1e307,
                    cacheReadTokens = 0,
                ),
            ),
        )
        // usedTokens itself overflows Double -> rejected.
        assertNull(
            parseContextPercent(
                estimateContextOptions(
                    windowTokens = 1e308,
                    inputTokens = 1e308,
                    cacheCreationTokens = 1e308,
                    cacheReadTokens = 0,
                ),
            ),
        )
        assertNull(
            parseContextPercent(
                estimateContextOptions(
                    windowTokens = 0,
                    inputTokens = 10,
                    cacheCreationTokens = 0,
                    cacheReadTokens = 0,
                ),
            ),
        )
        assertNull(
            parseContextPercent(
                estimateContextOptions(
                    windowTokens = -100,
                    inputTokens = 10,
                    cacheCreationTokens = 0,
                    cacheReadTokens = 0,
                ),
            ),
        )
        val missingUsage = JSONObject().put(
            "contextUsage",
            JSONObject().put(
                "current",
                JSONObject()
                    .put("window", JSONObject().put("tokens", 100))
                    .put("used", JSONObject().put("kind", "estimate")),
            ),
        )
        assertNull(parseContextPercent(missingUsage))
        val missingCacheRead = JSONObject().put(
            "contextUsage",
            JSONObject().put(
                "current",
                JSONObject()
                    .put("window", JSONObject().put("tokens", 100))
                    .put(
                        "used",
                        JSONObject()
                            .put("kind", "estimate")
                            .put(
                                "usage",
                                JSONObject()
                                    .put("inputTokens", 10)
                                    .put("cacheCreationInputTokens", 5),
                            ),
                    ),
            ),
        )
        assertNull(parseContextPercent(missingCacheRead))
    }

    @Test
    fun parseContextPercentRejectsUnknownOldShapesAndInvalidNumbers() {
        assertNull(parseContextPercent(JSONObject()))
        assertNull(parseContextPercent(JSONObject().put("contextUsage", JSONObject().put("current", JSONObject().put("percentage", 24)))))
        assertNull(parseContextPercent(reportContextOptions("unknown", 24)))
        assertNull(
            parseContextPercent(
                JSONObject().put("contextUsage", JSONObject().put("current", JSONObject().put("used", JSONObject().put("kind", "report")))),
            ),
        )

        val rejected = listOf<Any?>(
            true,
            false,
            "42",
            null,
            JSONObject.NULL,
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            -1,
            -0.1,
            -1f,
            BigInteger.valueOf(-1L),
            BigDecimal("-0.1"),
            Int.MAX_VALUE.toLong() + 1L,
            Int.MAX_VALUE.toDouble() + 1.0,
            Float.MAX_VALUE,
            BigInteger.valueOf(Int.MAX_VALUE.toLong() + 1L),
            BigDecimal("2147483647.0000000000000001"),
            BigDecimal("2147483647.1"),
            BigDecimal("2147483648"),
            BigDecimal("1e1000000"),
        )
        for (bad in rejected) {
            assertNull("Expected report null for $bad", parseContextPercent(reportContextOptions("report", bad)))
            assertNull("Expected percentage null for $bad", parseContextPercent(reportContextOptions("percentage", bad)))
        }
    }

    // ------------------------------------------------------------------
    // 2. ChatState.rewindTargetIds & agentJournalSubmissionKey
    // ------------------------------------------------------------------

    @Test
    fun rewindTargetIdsFiltersHandoverRecordedPendingWithoutHandedOverAt() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "items":[
                            ${userItem("u-pending-absent", 1)},
                            ${userItem("u-pending-null", 2)},
                            ${userItem("claude:sess:handed", 3)},
                            ${userItem("local-handed", 4)},
                            ${userItem("local-not-recorded", 5)}
                        ],
                        "submissions":[
                            {"clientMessageId":"u-pending-absent","handoverRecorded":true,"dispatchState":"pending"},
                            {"clientMessageId":"u-pending-null","handoverRecorded":true,"dispatchState":"pending","handedOverAt":null},
                            {"clientMessageId":"claude:sess:handed","handoverRecorded":true,"dispatchState":"pending","handedOverAt":1700000000000},
                            {"clientMessageId":"local-handed","handoverRecorded":true,"dispatchState":"pending","handedOverAt":1700000000000},
                            {"clientMessageId":"local-not-recorded","handoverRecorded":false,"dispatchState":"pending"}
                        ]
                    }
                }""",
            ),
        )

        val portable = RewindSupport(supported = true, portable = true, contextFloorEpoch = "e1", contextFloorSequence = 0L)
        assertEquals(
            setOf("claude:sess:handed", "local-handed", "local-not-recorded"),
            state.rewindTargetIds(portable),
        )
        assertEquals(
            setOf("claude:sess:handed"),
            state.rewindTargetIds(portable.copy(portable = false)),
        )
    }

    @Test
    fun rewindTargetIdsMatchesPreEchoKeysAndAgentJournalSubmissionKeyHandlesAllShapes() {
        val delimId = "a/b?c#d:e f%g+h=i&j~k-l_m.n!o*p'q(r)"
        assertEquals(
            "orca:a%2Fb%3Fc%23d%3Ae%20f%25g%2Bh%3Di%26j~k-l_m.n!o*p'q(r)",
            agentJournalSubmissionKey(delimId),
        )

        val nonAsciiId = "café🚀"
        assertEquals("orca:caf%C3%A9%F0%9F%9A%80", agentJournalSubmissionKey(nonAsciiId))

        val maxExact = "a".repeat(1024)
        assertEquals("orca:$maxExact", agentJournalSubmissionKey(maxExact))

        val overA = "a".repeat(1025)
        val overB = "a".repeat(1024) + "b"
        val expectedOverA = "orca:${"a".repeat(40)}~orca-oversized~1025~${expectedHashPair(overA)}"
        assertEquals(expectedOverA, agentJournalSubmissionKey(overA))
        assertNotEquals(agentJournalSubmissionKey(overA), agentJournalSubmissionKey(overB))

        // Surrogate pair straddling the 40-code-unit boundary is dropped cleanly instead of splitting.
        val pairBoundary = "a".repeat(39) + "🚀" + "b".repeat(984)
        assertEquals(1025, pairBoundary.length)
        assertEquals(
            "orca:${"a".repeat(39)}~orca-oversized~1025~${expectedHashPair(pairBoundary)}",
            agentJournalSubmissionKey(pairBoundary),
        )

        val loneHigh = "x\uD83Dy"
        assertEquals(
            "orca:x%EF%BF%BDy~orca-oversized~3~${expectedHashPair(loneHigh)}",
            agentJournalSubmissionKey(loneHigh),
        )
        val loneLow = "\uDC00z"
        assertEquals(
            "orca:%EF%BF%BDz~orca-oversized~2~${expectedHashPair(loneLow)}",
            agentJournalSubmissionKey(loneLow),
        )

        val literalBounded = "head~orca-oversized~1025~0123456789abcdef"
        assertEquals("orca:%FF$literalBounded", agentJournalSubmissionKey(literalBounded))

        // Near-misses that do not match BOUNDED_COMPONENT_PATTERN are not tagged with %FF.
        val leadingZero = "head~orca-oversized~0125~0123456789abcdef"
        assertEquals("orca:$leadingZero", agentJournalSubmissionKey(leadingZero))
        val upperHex = "head~orca-oversized~1025~0123456789ABCDEF"
        assertEquals("orca:$upperHex", agentJournalSubmissionKey(upperHex))

        val preEchoIds = listOf(delimId, nonAsciiId, overA, loneHigh, literalBounded)
        val items = JSONArray()
        val submissions = JSONArray()
        preEchoIds.forEachIndexed { idx, clientMessageId ->
            val key = agentJournalSubmissionKey(clientMessageId)
            items.put(
                JSONObject()
                    .put("itemId", key)
                    .put("revision", 1)
                    .put("sequence", idx + 1)
                    .put("body", JSONObject().put("kind", "message").put("role", "user")),
            )
            submissions.put(
                JSONObject()
                    .put("clientMessageId", clientMessageId)
                    .put("handoverRecorded", true)
                    .put("dispatchState", "pending"),
            )
        }
        items.put(
            JSONObject()
                .put("itemId", agentJournalSubmissionKey("allowed-after-handover"))
                .put("revision", 1)
                .put("sequence", 99)
                .put("body", JSONObject().put("kind", "message").put("role", "user")),
        )
        submissions.put(
            JSONObject()
                .put("clientMessageId", "allowed-after-handover")
                .put("handoverRecorded", true)
                .put("dispatchState", "pending")
                .put("handedOverAt", 1700000000000L),
        )

        val state = ChatState()
        state.apply(
            JSONObject()
                .put("type", "snapshot")
                .put("page", JSONObject().put("epoch", "e1").put("items", items).put("submissions", submissions)),
        )
        assertEquals(
            setOf(agentJournalSubmissionKey("allowed-after-handover")),
            state.rewindTargetIds(RewindSupport(supported = true, portable = true, contextFloorEpoch = "e1", contextFloorSequence = 0L)),
        )
    }

    // ------------------------------------------------------------------
    // 3. ChatState optionalInt / nonNegLong & threadGoal
    // ------------------------------------------------------------------

    @Test
    fun chatStateOptionalIntAndNonNegLongHandleBigNumbersAndPrecisionEdges() {
        assertEquals(0, invokeChatStateOptionalInt(BigInteger.ZERO))
        assertEquals(Int.MIN_VALUE, invokeChatStateOptionalInt(BigInteger.valueOf(Int.MIN_VALUE.toLong())))
        assertEquals(Int.MAX_VALUE, invokeChatStateOptionalInt(BigInteger.valueOf(Int.MAX_VALUE.toLong())))
        assertNull(invokeChatStateOptionalInt(BigInteger.valueOf(Int.MAX_VALUE.toLong() + 1L)))
        assertNull(invokeChatStateOptionalInt(BigInteger.valueOf(Int.MIN_VALUE.toLong() - 1L)))

        assertEquals(0, invokeChatStateOptionalInt(BigDecimal.ZERO))
        assertEquals(42, invokeChatStateOptionalInt(BigDecimal("42.0")))
        assertEquals(-42, invokeChatStateOptionalInt(BigDecimal("-42.0")))
        assertEquals(Int.MIN_VALUE, invokeChatStateOptionalInt(BigDecimal(Int.MIN_VALUE)))
        assertEquals(Int.MAX_VALUE, invokeChatStateOptionalInt(BigDecimal(Int.MAX_VALUE)))
        assertNull(invokeChatStateOptionalInt(BigDecimal("42.000000000000001")))
        assertNull(invokeChatStateOptionalInt(BigDecimal("2147483648")))
        assertNull(invokeChatStateOptionalInt(BigDecimal("-2147483649")))
        assertNull(invokeChatStateOptionalInt(BigDecimal("1e1000000000")))
        assertNull(invokeChatStateOptionalInt(BigDecimal("1e-1000000000")))

        assertEquals(42, invokeChatStateOptionalInt(42.0))
        assertEquals(42, invokeChatStateOptionalInt(42f))
        assertNull(invokeChatStateOptionalInt(42.5))
        assertNull(invokeChatStateOptionalInt(2_147_483_648.0))
        assertNull(invokeChatStateOptionalInt(2_147_483_648f))
        assertNull(invokeChatStateOptionalInt(Double.NaN))
        assertNull(invokeChatStateOptionalInt(Float.POSITIVE_INFINITY))
        assertNull(invokeChatStateOptionalInt("42"))
        assertNull(invokeChatStateOptionalInt(true))
        assertNull(invokeChatStateOptionalInt(null))
        assertNull(invokeChatStateOptionalInt(JSONObject.NULL))

        assertEquals(0L, invokeChatStateNonNegLong(BigInteger.ZERO))
        assertEquals(Long.MAX_VALUE, invokeChatStateNonNegLong(BigInteger.valueOf(Long.MAX_VALUE)))
        assertNull(invokeChatStateNonNegLong(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)))
        assertNull(invokeChatStateNonNegLong(BigInteger.valueOf(-1L)))

        assertEquals(0L, invokeChatStateNonNegLong(BigDecimal.ZERO))
        assertEquals(42L, invokeChatStateNonNegLong(BigDecimal("42.0")))
        assertEquals(Long.MAX_VALUE, invokeChatStateNonNegLong(BigDecimal("9223372036854775807")))
        assertEquals(Long.MAX_VALUE, invokeChatStateNonNegLong(BigDecimal("9223372036854775807.0")))
        assertNull(invokeChatStateNonNegLong(BigDecimal("42.000000000000001")))
        assertNull(invokeChatStateNonNegLong(BigDecimal("9223372036854775808")))
        assertNull(invokeChatStateNonNegLong(BigDecimal("-1")))
        assertNull(invokeChatStateNonNegLong(BigDecimal("1e1000000000")))
        assertNull(invokeChatStateNonNegLong(BigDecimal("1e-1000000000")))

        // Double/Float 2^63 (9223372036854775808) must be rejected; nextDown Double is exact.
        val twoPow63Double = 9_223_372_036_854_775_808.0
        assertNull(invokeChatStateNonNegLong(twoPow63Double))
        assertNull(invokeChatStateNonNegLong(9_223_372_036_854_775_808f))
        assertEquals(9_223_372_036_854_774_784L, invokeChatStateNonNegLong(Math.nextDown(twoPow63Double)))
        assertEquals(16_777_216L, invokeChatStateNonNegLong(16_777_216f))
        assertNull(invokeChatStateNonNegLong(42.5f))
        assertNull(invokeChatStateNonNegLong(Double.NaN))
        assertNull(invokeChatStateNonNegLong(Double.POSITIVE_INFINITY))
        assertNull(invokeChatStateNonNegLong(Float.NaN))
        assertNull(invokeChatStateNonNegLong(-1f))
        assertNull(invokeChatStateNonNegLong("42"))
        assertNull(invokeChatStateNonNegLong(true))
    }

    @Test
    fun threadGoalSkipsItemsMissingOrInvalidSequenceWhenFloorIsZero() {
        val state = ChatState()
        state.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "items":[
                            {"itemId":"bad-missing","revision":1,"sequenceIndex":10,"body":{"kind":"status","presentation":"goal-check","text":"Stop hook feedback: missing seq"}},
                            {"itemId":"goal-row","revision":1,"sequence":1,"body":{"kind":"status","threadGoal":{"state":"set","goal":{"objective":"Ship v1","status":"active","tokensUsed":10,"timeUsedSeconds":5,"createdAt":100,"updatedAt":100}}}},
                            {"itemId":"good-check","revision":1,"sequence":2,"body":{"kind":"status","presentation":"goal-check","text":"Stop hook feedback: Check ok"}},
                            {"itemId":"bad-frac","revision":1,"sequence":4.5,"body":{"kind":"status","presentation":"goal-check","text":"Stop hook feedback: fractional"}},
                            {"itemId":"bad-str","revision":1,"sequence":"5","body":{"kind":"status","contextClear":{"operationId":"op-1","afterFence":1,"clearedAt":100}}}
                        ],
                        "submissions":[]
                    }
                }""",
            ),
        )

        val goal = checkNotNull(state.threadGoal(null))
        assertEquals("Ship v1", goal.objective)
        assertEquals(1, goal.checks)
        assertEquals("Check ok", goal.lastCheck)

        // When no valid goal row exists, invalid/missing-sequence items still skip cleanly to report fallback.
        val fallbackState = ChatState()
        fallbackState.apply(
            JSONObject(
                """{
                    "type":"snapshot",
                    "page":{
                        "epoch":"e1",
                        "items":[
                            {"itemId":"bad-missing","revision":1,"sequenceIndex":10,"body":{"kind":"status","presentation":"goal-check","text":"Stop hook feedback: missing"}},
                            {"itemId":"bad-str","revision":1,"sequence":"5","body":{"kind":"status","contextClear":{"operationId":"op-2","afterFence":1,"clearedAt":100}}}
                        ],
                        "submissions":[]
                    }
                }""",
            ),
        )
        val fallback = ThreadGoal(
            objective = "Fallback",
            status = "active",
            tokenBudget = null,
            tokensUsed = 0L,
            timeUsedSeconds = 0L,
            createdAt = 1L,
            updatedAt = 2L,
        )
        val report = ThreadGoalOptionReport(
            current = fallback,
            contextFloorEpoch = "e1",
            contextFloorSequence = 0L,
            hostChanges = true,
        )
        assertEquals(fallback, fallbackState.threadGoal(report))
    }

    // ------------------------------------------------------------------
    // 4. Mutations.wrapWithFence / queuedMessagesSendAll
    // ------------------------------------------------------------------

    @Test
    fun mutationsQueuedMessagesSendAllEmitsExplicitNullExpectedRuntimeFence() {
        val nullFenceReq = Mutations.queuedMessagesSendAll(
            sessionId = "s-1",
            operationId = "op-1",
            expectedFence = null,
            revision = "rev-1",
            messageIds = listOf("m1", "m2"),
        )
        val nullEnv = nullFenceReq.getJSONObject("envelope")
        assertTrue(nullEnv.has("expectedRuntimeFence"))
        assertTrue(nullEnv.isNull("expectedRuntimeFence"))
        assertEquals(JSONObject.NULL, nullEnv.get("expectedRuntimeFence"))
        assertTrue("\"expectedRuntimeFence\":null" in nullEnv.toString())
        assertEquals("s-1", nullEnv.getString("sessionId"))
        assertEquals("op-1", nullEnv.getString("clientOperationId"))
        val nullBatch = nullFenceReq.getJSONObject("batch")
        assertFalse(nullBatch.has("liveTurnId"))
        assertEquals(
            Mutations.fingerprint("agentSession.queuedMessagesSendAll", "s-1", JSONObject().put("batch", nullBatch)),
            nullEnv.getString("payloadFingerprint"),
        )

        val fencedReq = Mutations.queuedMessagesSendAll(
            sessionId = "s-1",
            operationId = "op-2",
            expectedFence = 7L,
            revision = "rev-2",
            messageIds = listOf("m3"),
            liveTurnId = "turn-9",
        )
        assertEquals(7L, fencedReq.getJSONObject("envelope").getLong("expectedRuntimeFence"))
        assertEquals("turn-9", fencedReq.getJSONObject("batch").getString("liveTurnId"))
    }

    // ------------------------------------------------------------------
    // 5. Background.matchesCheckJobNetwork
    // ------------------------------------------------------------------

    @Test
    fun matchesCheckJobNetworkRequiresOnlyInternetCapability() {
        val flags = listOf(false, true)
        var trueCount = 0
        for (hasInternet in flags) {
            for (hasValidated in flags) {
                for (hasNotMetered in flags) {
                    for (hasNotRoaming in flags) {
                        for (hasNotCongested in flags) {
                            val expected = hasInternet && !hasValidated && !hasNotMetered && !hasNotRoaming && !hasNotCongested
                            val actual = matchesCheckJobNetwork(
                                hasInternet = hasInternet,
                                hasValidated = hasValidated,
                                hasNotMetered = hasNotMetered,
                                hasNotRoaming = hasNotRoaming,
                                hasNotCongested = hasNotCongested,
                            )
                            if (actual) trueCount++
                            assertEquals(
                                "internet=$hasInternet validated=$hasValidated notMetered=$hasNotMetered notRoaming=$hasNotRoaming notCongested=$hasNotCongested",
                                expected,
                                actual,
                            )
                        }
                    }
                }
            }
        }
        assertEquals(1, trueCount)
    }

    // ------------------------------------------------------------------
    // 6. Hub.shouldCloseIdleAfterCheck
    // ------------------------------------------------------------------

    @Test
    fun shouldCloseIdleAfterCheckCoversAllEightCombinations() {
        val flags = listOf(false, true)
        var trueCount = 0
        for (screenOpen in flags) {
            for (following in flags) {
                for (standing in flags) {
                    val expected = !screenOpen && !following && !standing
                    val actual = shouldCloseIdleAfterCheck(
                        screenOpen = screenOpen,
                        following = following,
                        standing = standing,
                    )
                    if (actual) trueCount++
                    assertEquals(
                        "screenOpen=$screenOpen following=$following standing=$standing",
                        expected,
                        actual,
                    )
                }
            }
        }
        assertEquals(1, trueCount)
    }

    // ------------------------------------------------------------------
    // 7. MainActivity pure helpers
    // ------------------------------------------------------------------

    @Test
    fun mainActivityDraftMergeAndSurvivingQueueEditCancelHelpers() {
        assertEquals("rescued", mergeDraftText(null, "rescued"))
        assertEquals("rescued", mergeDraftText("", "rescued"))
        assertEquals("rescued", mergeDraftText("   \t\n", "rescued"))
        assertEquals("draft\nrescued", mergeDraftText("draft", "rescued"))
        assertEquals("line 1\nline 2\n", mergeDraftText("line 1\nline 2", ""))
        assertEquals("", mergeDraftText(null, ""))

        for (editId in listOf(null, "", "edit-1")) {
            for (saving in listOf(false, true)) {
                for (popped in listOf(false, true)) {
                    val expected = editId != null && !saving && popped
                    assertEquals(
                        "editId=$editId saving=$saving popped=$popped",
                        expected,
                        shouldCancelSurvivingQueueEdit(editId, saving, popped),
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 8. Critter hop helpers
    // ------------------------------------------------------------------

    @Test
    fun critterHopHelpersCrossWindowAndTargetOnceAcrossEightAndTenFps() {
        for (dt in listOf(0.125f, 0.1f)) {
            val steps = kotlin.math.round(10f / dt).toInt()
            var since = 0f
            val alertHits = ArrayList<Int>()
            val happyHits = ArrayList<Float>()
            repeat(steps) {
                val prev = since
                since += dt
                if (crossedRepeatWindow(prev, since, 3f)) {
                    alertHits += kotlin.math.floor(since.toDouble() / 3.0).toInt()
                }
                if (crossedTime(prev, since, 0.7f)) {
                    happyHits += since
                }
            }
            assertEquals("dt=$dt ALERT windows", listOf(1, 2, 3), alertHits)
            assertEquals("dt=$dt HAPPY hits", 1, happyHits.size)
            assertTrue("dt=$dt HAPPY hit at ${happyHits.single()}", happyHits.single() >= 0.7f)
        }

        val badFloats = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (bad in badFloats) {
            assertFalse(crossedRepeatWindow(bad, 3.1f, 3f))
            assertFalse(crossedRepeatWindow(2.9f, bad, 3f))
            assertFalse(crossedRepeatWindow(2.9f, 3.1f, bad))
            assertFalse(crossedTime(bad, 1f, 0.7f))
            assertFalse(crossedTime(0f, bad, 0.7f))
            assertFalse(crossedTime(0f, 1f, bad))
        }
        assertFalse(crossedRepeatWindow(2.9f, 3.1f, 0f))
        assertFalse(crossedRepeatWindow(2.9f, 3.1f, -3f))
        assertFalse(crossedRepeatWindow(-0.1f, 0.1f, 3f))
        assertFalse(crossedRepeatWindow(3f, 3f, 3f))
        assertFalse(crossedRepeatWindow(3.1f, 2.9f, 3f))

        assertFalse(crossedTime(0.7f, 0.7f, 0.7f))
        assertFalse(crossedTime(0.8f, 0.7f, 0.7f))
        assertFalse(crossedTime(0.7f, 0.8f, 0.7f))
        assertTrue(crossedTime(0.6f, 0.7f, 0.7f))
        assertTrue(crossedTime(-1f, 0f, -0.5f))
    }

    // ------------------------------------------------------------------
    // 9. Glance age & status note
    // ------------------------------------------------------------------

    @Test
    fun glanceAgeAndStatusNoteHandleUnderflowClockSkewFreshAndStale() {
        assertNull(formatGlanceAge(0L, 10_000L))
        assertNull(formatGlanceAge(-1L, 10_000L))
        assertNull(formatGlanceAge(1_000L, Long.MIN_VALUE))
        assertNull(formatGlanceAge(Long.MAX_VALUE, Long.MIN_VALUE))
        assertNull(formatGlanceAge(1_000L, 999L))
        assertNull(formatGlanceAge(1_000L, 1_000L + GLANCE_STALE_MS - 1L))
        assertEquals("30m ago", formatGlanceAge(1_000L, 1_000L + GLANCE_STALE_MS))
        assertEquals("2h ago", formatGlanceAge(1_000L, 1_000L + 2 * 3_600_000L))
        assertEquals("3d ago", formatGlanceAge(1_000L, 1_000L + 3 * 24 * 3_600_000L))

        val failFormat: (Long) -> String = { throw AssertionError("formatTime must not be called for $it") }
        assertNull(formatGlanceStatusNote(hasLines = true, updatedAt = 0L, nowMs = 10_000L, formatTime = failFormat))
        assertNull(formatGlanceStatusNote(hasLines = false, updatedAt = -5L, nowMs = 10_000L, formatTime = failFormat))
        assertNull(formatGlanceStatusNote(hasLines = true, updatedAt = 1_000L, nowMs = Long.MIN_VALUE, formatTime = failFormat))
        assertEquals(
            "Updated recently",
            formatGlanceStatusNote(hasLines = false, updatedAt = 1_000L, nowMs = Long.MIN_VALUE, formatTime = failFormat),
        )
        assertNull(formatGlanceStatusNote(hasLines = true, updatedAt = 10_000L, nowMs = 9_999L, formatTime = failFormat))
        assertEquals(
            "Updated recently",
            formatGlanceStatusNote(hasLines = false, updatedAt = 10_000L, nowMs = 9_999L, formatTime = failFormat),
        )

        var formatCalls = 0
        val recordFormat: (Long) -> String = { ts ->
            formatCalls++
            assertEquals(10_000L, ts)
            "12:00"
        }
        assertNull(formatGlanceStatusNote(hasLines = true, updatedAt = 10_000L, nowMs = 10_000L + 5 * 60_000L, formatTime = failFormat))
        assertEquals(
            "Checked 12:00",
            formatGlanceStatusNote(hasLines = false, updatedAt = 10_000L, nowMs = 10_000L + 5 * 60_000L, formatTime = recordFormat),
        )
        assertEquals(1, formatCalls)
        assertEquals(
            "Updated 45m ago",
            formatGlanceStatusNote(hasLines = true, updatedAt = 10_000L, nowMs = 10_000L + 45 * 60_000L, formatTime = failFormat),
        )
        assertEquals(
            "Checked 45m ago",
            formatGlanceStatusNote(hasLines = false, updatedAt = 10_000L, nowMs = 10_000L + 45 * 60_000L, formatTime = failFormat),
        )
    }

    // ------------------------------------------------------------------
    // 10. PageView disabled contrast across all 7 Look palettes
    // ------------------------------------------------------------------

    @Test
    fun pageViewDisabledContrastMeetsWcagAcrossAllSevenLookPalettes() {
        val host = Host(id = "h", name = "Host")
        val bots = (0 until 7).map { Bot(host, "bot-$it", "Bot $it", paused = false, asksBeforeActing = false) }
        val looks = Look.of(bots).values.toList()
        assertEquals(7, looks.size)
        assertEquals(7, looks.map { it.fur }.toSet().size)

        val mutedRatio = srgbContrastRatio(WATCH_INK_MUTED, WATCH_CARD_DIM)
        assertTrue("Expected >= 4.5, got $mutedRatio", mutedRatio >= 4.5)
        assertEquals(7.41, mutedRatio, 0.05)
        assertEquals(0xFF, WATCH_CARD_DIM ushr 24)
        assertEquals(0xFF, WATCH_INK_MUTED ushr 24)

        for (look in looks) {
            val activeDisabledInk = pillTextInk(active = true, enabled = false)
            val inactiveDisabledInk = pillTextInk(active = false, enabled = false)
            assertEquals(WATCH_INK_MUTED, activeDisabledInk)
            assertEquals(WATCH_INK_MUTED, inactiveDisabledInk)
            assertEquals(WATCH_INK_MUTED, buttonTextInk(isCard = false, ink = look.accent, enabled = false))
            assertEquals(WATCH_INK_MUTED, buttonTextInk(isCard = false, ink = WATCH_INK_DARK, enabled = false))
            assertEquals(WATCH_INK_MUTED, buttonTextInk(isCard = true, ink = look.accent, enabled = false))
            assertEquals(WATCH_INK_MUTED, buttonTextInk(isCard = true, ink = WATCH_INK_DARK, enabled = false))
            assertEquals(1f, disabledViewAlpha(isCard = false, enabled = false), 0f)
            assertEquals(1f, disabledViewAlpha(isCard = true, enabled = false), 0f)
            assertTrue(srgbContrastRatio(activeDisabledInk, WATCH_CARD_DIM) >= 4.5)
            assertTrue(srgbContrastRatio(look.accent, WATCH_CARD_DIM) >= 4.5)
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun reportContextOptions(kind: String, percentage: Any?): JSONObject =
        JSONObject().put(
            "contextUsage",
            JSONObject().put(
                "current",
                JSONObject().put("used", rawJson(mapOf("kind" to kind, "percentage" to percentage))),
            ),
        )

    private fun estimateContextOptions(
        windowTokens: Any?,
        inputTokens: Any?,
        cacheCreationTokens: Any?,
        cacheReadTokens: Any?,
        outputTokens: Any? = null,
    ): JSONObject {
        val usageEntries = LinkedHashMap<String, Any?>()
        usageEntries["inputTokens"] = inputTokens
        usageEntries["cacheCreationInputTokens"] = cacheCreationTokens
        usageEntries["cacheReadInputTokens"] = cacheReadTokens
        if (outputTokens != null) usageEntries["outputTokens"] = outputTokens
        return JSONObject().put(
            "contextUsage",
            JSONObject().put(
                "current",
                JSONObject()
                    .put("window", rawJson(mapOf("tokens" to windowTokens)))
                    .put("used", JSONObject().put("kind", "estimate").put("usage", rawJson(usageEntries))),
            ),
        )
    }

    private fun userItem(itemId: String, sequence: Long): String =
        """{"itemId":"$itemId","revision":1,"sequence":$sequence,"body":{"kind":"message","role":"user"}}"""

    private fun expectedHashPair(value: String): String {
        val h1 = Integer.toUnsignedString(expectedFnv1a32(value, 0x811c9dc5.toInt()), 16).padStart(8, '0')
        val h2 = Integer.toUnsignedString(expectedFnv1a32(value, 0x01000193), 16).padStart(8, '0')
        return "$h1$h2"
    }

    private fun expectedFnv1a32(value: String, seed: Int): Int {
        var hash = seed
        for (i in value.indices) {
            hash = (hash xor value[i].code) * 0x01000193
        }
        return hash
    }

    private fun rawJson(entries: Map<String, Any?>): JSONObject = object : JSONObject() {
        override fun has(key: String?): Boolean = entries.containsKey(key) || super.has(key)
        override fun isNull(key: String?): Boolean =
            if (entries.containsKey(key)) {
                val value = entries[key]
                value == null || value === JSONObject.NULL
            } else {
                super.isNull(key)
            }
        override fun opt(key: String?): Any? = if (entries.containsKey(key)) entries[key] else super.opt(key)
    }

    private fun invokeChatStateOptionalInt(raw: Any?): Int? {
        val method = Class.forName("dev.orcawatch.orca.ChatStateKt")
            .getDeclaredMethod("optionalInt", JSONObject::class.java, String::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, rawJson(mapOf("v" to raw)), "v") as Int?
    }

    private fun invokeChatStateNonNegLong(raw: Any?): Long? {
        val method = Class.forName("dev.orcawatch.orca.ChatStateKt")
            .getDeclaredMethod("nonNegLong", JSONObject::class.java, String::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, rawJson(mapOf("v" to raw)), "v") as Long?
    }

    private fun srgbContrastRatio(fg: Int, bg: Int): Double {
        fun linearChannel(c: Int): Double {
            val s = (c and 0xFF) / 255.0
            return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        fun luminance(color: Int): Double =
            0.2126 * linearChannel(color ushr 16) +
                0.7152 * linearChannel(color ushr 8) +
                0.0722 * linearChannel(color)
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }
}
