package dev.orcawatch

import dev.orcawatch.orca.BotGroup
import dev.orcawatch.orca.BotOwnedShare
import dev.orcawatch.orca.GitLabJobTraceResult
import dev.orcawatch.orca.RelayMemory
import dev.orcawatch.orca.RelayPass
import dev.orcawatch.orca.RelayRoute
import dev.orcawatch.orca.TextAttachmentChunkResult
import dev.orcawatch.orca.WorkspaceFileChunkResult
import dev.orcawatch.orca.isStaleRelayHashError
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round113HardeningTest {
    // ------------------------------------------------------------------
    // 1. PageView.kt computeRowTouchBounds & buttonTextInk
    // ------------------------------------------------------------------

    @Test
    fun computeRowTouchBoundsHandlesEmptyRtlMidpointsClampingAndZeroSizeChildren() {
        val sampleChild = Bounds(20, 20, 60, 60)
        assertEquals(emptyList<Bounds>(), computeRowTouchBounds(0, 100, 96, listOf(sampleChild)))
        assertEquals(emptyList<Bounds>(), computeRowTouchBounds(-10, 100, 96, listOf(sampleChild)))
        assertEquals(emptyList<Bounds>(), computeRowTouchBounds(100, 0, 96, listOf(sampleChild)))
        assertEquals(emptyList<Bounds>(), computeRowTouchBounds(100, -5, 96, listOf(sampleChild)))
        assertEquals(emptyList<Bounds>(), computeRowTouchBounds(200, 100, 96, emptyList()))

        // Unsorted RTL order splits at the midpoint while preserving input order.
        val rightChild = Bounds(120, 30, 160, 70) // centerX = 140
        val leftChild = Bounds(40, 30, 80, 70) // centerX = 60
        assertEquals(
            listOf(
                Bounds(100, 2, 188, 98),
                Bounds(12, 2, 100, 98),
            ),
            computeRowTouchBounds(200, 100, 96, listOf(rightChild, leftChild)),
        )

        // Clamps expansion to row bounds and handles negative minTap safely.
        assertEquals(
            listOf(Bounds(0, 0, 60, 60)),
            computeRowTouchBounds(100, 60, 120, listOf(Bounds(-10, -5, 10, 15))),
        )
        assertEquals(
            listOf(Bounds(60, 20, 100, 60)),
            computeRowTouchBounds(100, 60, 120, listOf(Bounds(110, 70, 130, 90))),
        )
        assertEquals(
            listOf(Bounds(20, 10, 40, 30)),
            computeRowTouchBounds(100, 60, -20, listOf(Bounds(20, 10, 40, 30))),
        )

        // Out-of-bounds right sibling midpoint clamps cleanly to rowWidth.
        assertEquals(
            listOf(
                Bounds(0, 0, 90, 60),
                Bounds(100, 0, 100, 60),
            ),
            computeRowTouchBounds(
                100,
                60,
                120,
                listOf(Bounds(20, 20, 40, 40), Bounds(190, 20, 210, 40)),
            ),
        )

        // Zero-size and inverted children expand cleanly with minTap > 0 and stay empty with minTap == 0.
        assertEquals(
            listOf(Bounds(26, 26, 74, 74)),
            computeRowTouchBounds(200, 100, 48, listOf(Bounds(50, 50, 50, 50))),
        )
        val zeroNoPad = computeRowTouchBounds(200, 100, 0, listOf(Bounds(50, 50, 50, 50))).single()
        assertEquals(Bounds(50, 50, 50, 50), zeroNoPad)
        assertTrue(zeroNoPad.isEmpty)
        val invertedNoPad = computeRowTouchBounds(200, 100, 0, listOf(Bounds(60, 60, 40, 40))).single()
        assertEquals(Bounds(60, 60, 60, 60), invertedNoPad)
        assertTrue(invertedNoPad.isEmpty)
    }

    @Test
    fun buttonTextInkMutesOnlyDisabledCardButtons() {
        assertEquals(WATCH_INK_MUTED, buttonTextInk(isCard = false, ink = WATCH_INK_DARK, enabled = false))
        assertEquals(WATCH_INK_DARK, buttonTextInk(isCard = false, ink = WATCH_INK_DARK, enabled = true))
        assertEquals(WATCH_INK_MUTED, buttonTextInk(isCard = true, ink = WATCH_INK_DARK, enabled = false))
        assertEquals(WATCH_INK_MUTED, buttonTextInk(isCard = true, ink = 0xFFFFFFFF.toInt(), enabled = false))
        assertEquals(0xFFFFFFFF.toInt(), buttonTextInk(isCard = true, ink = 0xFFFFFFFF.toInt(), enabled = true))
    }

    // ------------------------------------------------------------------
    // 2. Background.kt & Hub.kt helpers and constants
    // ------------------------------------------------------------------

    @Test
    fun rebuildNotSentTagsOrdersOldestFirstDedupesFiltersAndCaps() {
        val empty = rebuildNotSentTags(emptyList())
        assertEquals(emptyList<Pair<String, String?>>(), empty.tracked.entries.map { it.key to it.value })
        assertEquals(emptyList<String>(), empty.evictedTags)

        val sample = listOf(ActiveAlertRecord("a", "s1", 10L, isNotSent = true))
        val capZero = rebuildNotSentTags(sample, maxTracked = 0)
        assertEquals(emptyList<Pair<String, String?>>(), capZero.tracked.entries.map { it.key to it.value })
        assertEquals(listOf("a"), capZero.evictedTags)
        val capNeg = rebuildNotSentTags(sample, maxTracked = -1)
        assertEquals(emptyList<Pair<String, String?>>(), capNeg.tracked.entries.map { it.key to it.value })
        assertEquals(listOf("a"), capNeg.evictedTags)

        val mixed = listOf(
            ActiveAlertRecord("t-mid", "s-mid-old", 200L, isNotSent = true),
            ActiveAlertRecord("t-skip-sent", "s-sent", 500L, isNotSent = false),
            ActiveAlertRecord("t-null-said", null, 600L, isNotSent = true),
            ActiveAlertRecord("t-old", "s-old", 100L, isNotSent = true),
            ActiveAlertRecord("t-mid", "s-mid-new", 300L, isNotSent = true),
            ActiveAlertRecord("t-mid", "s-mid-stale", 150L, isNotSent = true),
            ActiveAlertRecord("t-mid", null, 400L, isNotSent = true),
            ActiveAlertRecord("t-tie", "s-tie-1", 250L, isNotSent = true),
            ActiveAlertRecord("t-tie", "s-tie-2", 250L, isNotSent = true),
        )
        val rebuiltMixed = rebuildNotSentTags(mixed)
        assertEquals(
            listOf(
                "t-old" to "s-old",
                "t-tie" to "s-tie-2",
                "t-mid" to null,
                "t-null-said" to null,
            ),
            rebuiltMixed.tracked.entries.map { it.key to it.value },
        )
        assertEquals(emptyList<String>(), rebuiltMixed.evictedTags)

        // Default maxTracked keeps the newest Alerts.MAX_NOT_SENT records oldest-first.
        val many = (1..13).reversed().map { i ->
            ActiveAlertRecord("tag-$i", "said-$i", i * 100L, isNotSent = true)
        }
        val rebuiltDefault = rebuildNotSentTags(many)
        assertEquals(
            (4..13).map { i -> "tag-$i" to "said-$i" },
            rebuiltDefault.tracked.entries.map { it.key to it.value },
        )
        assertEquals(listOf("tag-1", "tag-2", "tag-3"), rebuiltDefault.evictedTags)

        // Custom maxTracked overrides the default cap.
        val rebuiltCapped = rebuildNotSentTags(many, maxTracked = 3)
        assertEquals(
            (11..13).map { i -> "tag-$i" to "said-$i" },
            rebuiltCapped.tracked.entries.map { it.key to it.value },
        )
        assertEquals((1..10).map { i -> "tag-$i" }, rebuiltCapped.evictedTags)
    }

    @Test
    fun effectiveManyActiveAndConstantsMatchExpectedContracts() {
        // Snapshot failure preserves cached state regardless of hasManyTag.
        assertFalse(effectiveManyActive(cachedManyPosted = false, snapshotSucceeded = false, hasManyTag = false))
        assertFalse(effectiveManyActive(cachedManyPosted = false, snapshotSucceeded = false, hasManyTag = true))
        assertTrue(effectiveManyActive(cachedManyPosted = true, snapshotSucceeded = false, hasManyTag = false))
        assertTrue(effectiveManyActive(cachedManyPosted = true, snapshotSucceeded = false, hasManyTag = true))

        // Snapshot success overrides cached state with hasManyTag.
        assertFalse(effectiveManyActive(cachedManyPosted = false, snapshotSucceeded = true, hasManyTag = false))
        assertTrue(effectiveManyActive(cachedManyPosted = false, snapshotSucceeded = true, hasManyTag = true))
        assertFalse(effectiveManyActive(cachedManyPosted = true, snapshotSucceeded = true, hasManyTag = false))
        assertTrue(effectiveManyActive(cachedManyPosted = true, snapshotSucceeded = true, hasManyTag = true))

        assertEquals(30_000L, RESUME_SLOT_TIMEOUT_MS)
        assertEquals(10, Alerts.MAX_NOT_SENT)
        assertEquals("orcawatch.said", Alerts.EXTRA_SAID)
        assertEquals("orcawatch.notSent", Alerts.EXTRA_NOT_SENT)
    }

    // ------------------------------------------------------------------
    // 3. Relay.kt RelayMemory.parse lastHash & isStaleRelayHashError
    // ------------------------------------------------------------------

    @Test
    fun relayMemoryParseEnforcesExact43CharBase64UrlLastHash() {
        val routeJson = RelayRoute(
            directorUrl = "https://director.example.com",
            cellUrl = "https://cell.example.com",
            hostId = "host_id_12345678",
        ).toJson()

        fun memoryJson(lastHash: String): String =
            """{"route":$routeJson,"token":"tok-1","expiresAt":1750000000000,"lastHash":${JSONObject.quote(lastHash)}}"""

        val validHashes = listOf(
            "aB0_-".repeat(8) + "xYz",
            RelayPass.hashOf("tok-valid"),
        )
        for (hash in validHashes) {
            val parsed = RelayMemory.parse(memoryJson(hash), plain = false)
            assertNotNull(parsed.pass)
            assertEquals(hash, parsed.lastHash)
        }

        val invalidHashes = listOf(
            "a".repeat(42),
            "a".repeat(44),
            " " + "a".repeat(42),
            "a".repeat(42) + " ",
            " " + "a".repeat(43),
            "a".repeat(43) + " ",
            "\n" + "a".repeat(43),
            "a".repeat(43) + "\t",
            "a".repeat(42) + "+",
            "a".repeat(42) + "/",
            "a".repeat(42) + "=",
        )
        for (badHash in invalidHashes) {
            val parsed = RelayMemory.parse(memoryJson(badHash), plain = false)
            assertNotNull(parsed.pass)
            assertNull("Expected lastHash rejected for '$badHash'", parsed.lastHash)
        }
    }

    @Test
    fun isStaleRelayHashErrorRejectsValidationErrorsAndAcceptsMismatches() {
        val rejected = listOf(
            "Invalid expectedCurrentHash",
            "expectedCurrentHash must be a string",
            "expectedCurrentHash failed regex",
            "expectedCurrentHash: Expected a string",
            "expectedCurrentHash",
        )
        for (error in rejected) {
            assertFalse("Expected false for '$error'", isStaleRelayHashError(error))
        }

        val accepted = listOf(
            "expectedCurrentHash mismatch",
            "current_hash_mismatch",
        )
        for (error in accepted) {
            assertTrue("Expected true for '$error'", isStaleRelayHashError(error))
        }
    }

    // ------------------------------------------------------------------
    // 4. Round98Models.kt parsers and numeric/timestamp helpers
    // ------------------------------------------------------------------

    @Test
    fun workspaceFileChunkResultParsesCtimeFractionalEpochsAndRejectsInvalidValues() {
        fun baseJson(): JSONObject = JSONObject()
            .put("contentBase64", "aGVsbG8=")
            .put("bytesRead", 5)
            .put("eof", true)

        val omitted = checkNotNull(WorkspaceFileChunkResult.parse(baseJson()))
        assertNull(omitted.mtime)
        assertNull(omitted.ctime)

        val ctimeFallback = checkNotNull(WorkspaceFileChunkResult.parse(baseJson().put("ctimeMs", 1_700_000_000_500L)))
        assertEquals(1_700_000_000_500L, ctimeFallback.ctime)

        val ctimePrecedence = checkNotNull(
            WorkspaceFileChunkResult.parse(baseJson().put("ctime", 100L).put("ctimeMs", 200L)),
        )
        assertEquals(100L, ctimePrecedence.ctime)

        val fractional = checkNotNull(
            WorkspaceFileChunkResult.parse(
                baseJson()
                    .put("mtime", 1_700_000_000_123.75)
                    .put("ctime", BigDecimal("1700000000456.99")),
            ),
        )
        assertEquals(1_700_000_000_123L, fractional.mtime)
        assertEquals(1_700_000_000_456L, fractional.ctime)

        val fractionalAlias = checkNotNull(
            WorkspaceFileChunkResult.parse(
                baseJson()
                    .put("mtimeMs", BigDecimal("0.9"))
                    .put("ctimeMs", 0.75),
            ),
        )
        assertEquals(0L, fractionalAlias.mtime)
        assertEquals(0L, fractionalAlias.ctime)

        val badEpochs = listOf<Any>(
            -1L,
            -0.5,
            BigDecimal("-0.1"),
            BigInteger("9223372036854775808"),
            BigDecimal("9223372036854775808"),
            9_223_372_036_854_775_808.0,
            BigDecimal("1e1000000"),
            BigDecimal("1." + "0".repeat(101)),
        )
        for (bad in badEpochs) {
            val parsed = checkNotNull(
                WorkspaceFileChunkResult.parse(
                    baseJson()
                        .put("mtime", bad)
                        .put("ctime", bad),
                ),
            )
            assertNull("Expected mtime rejected for $bad", parsed.mtime)
            assertNull("Expected ctime rejected for $bad", parsed.ctime)
        }

        val maxLong = checkNotNull(
            WorkspaceFileChunkResult.parse(
                baseJson()
                    .put("mtime", Long.MAX_VALUE)
                    .put("ctimeMs", BigDecimal("9223372036854775807.9")),
            ),
        )
        assertEquals(Long.MAX_VALUE, maxLong.mtime)
        assertEquals(Long.MAX_VALUE, maxLong.ctime)
    }

    @Test
    fun textAttachmentChunkResultEnforcesSnapshotFormatAndRangeLimits() {
        val validSnapshot = "a".repeat(64)
        val maxBytes = 256 * 1024
        val maxBase64Len = ((maxBytes + 2) / 3) * 4

        fun makeJson(
            snapshot: String = validSnapshot,
            bytesRead: Int = 5,
            contentBase64: String = "aGVsbG8=",
        ): JSONObject = JSONObject()
            .put("snapshot", snapshot)
            .put("size", 5L)
            .put("contentBase64", contentBase64)
            .put("bytesRead", bytesRead)
            .put("eof", true)

        assertNotNull(TextAttachmentChunkResult.parse(makeJson()))
        assertNotNull(TextAttachmentChunkResult.parse(makeJson(bytesRead = maxBytes, contentBase64 = "A".repeat(maxBase64Len))))

        val badSnapshots = listOf(
            "A".repeat(64),
            "a".repeat(63) + "F",
            "a".repeat(63),
            " " + validSnapshot,
            validSnapshot + " ",
            " " + "a".repeat(62) + " ",
        )
        for (bad in badSnapshots) {
            assertNull("Expected snapshot rejected for '$bad'", TextAttachmentChunkResult.parse(makeJson(snapshot = bad)))
        }

        assertNull(TextAttachmentChunkResult.parse(makeJson(bytesRead = maxBytes + 1)))
        assertNull(TextAttachmentChunkResult.parse(makeJson(contentBase64 = "A".repeat(maxBase64Len + 1))))
    }

    @Test
    fun botOwnedShareParsesNewMetadataFieldsAndLegacyOmissions() {
        val full = checkNotNull(
            BotOwnedShare.parse(
                JSONObject()
                    .put("id", "share-1")
                    .put("url", "https://example.com/share/1")
                    .put("name", "Helper")
                    .put("canonical", true)
                    .put("packageId", "  pkg-123  ")
                    .put("pinnedVersionId", "  ver-456  ")
                    .put("displayName", "  Helper Display  ")
                    .put("pinnedDigest", "  sha256:abc  "),
            ),
        )
        assertEquals("pkg-123", full.packageId)
        assertEquals("ver-456", full.pinnedVersionId)
        assertEquals("Helper Display", full.displayName)
        assertEquals("sha256:abc", full.pinnedDigest)

        val legacy = checkNotNull(
            BotOwnedShare.parse(
                JSONObject()
                    .put("id", "share-2")
                    .put("url", "https://example.com/share/2")
                    .put("name", "Legacy"),
            ),
        )
        assertNull(legacy.packageId)
        assertNull(legacy.pinnedVersionId)
        assertNull(legacy.displayName)
        assertNull(legacy.pinnedDigest)

        val blanked = checkNotNull(
            BotOwnedShare.parse(
                JSONObject()
                    .put("id", "share-3")
                    .put("url", "https://example.com/share/3")
                    .put("name", "Blanked")
                    .put("packageId", "   ")
                    .put("pinnedVersionId", JSONObject.NULL)
                    .put("displayName", "")
                    .put("pinnedDigest", "  "),
            ),
        )
        assertNull(blanked.packageId)
        assertNull(blanked.pinnedVersionId)
        assertNull(blanked.displayName)
        assertNull(blanked.pinnedDigest)
    }

    @Test
    fun round98ExactNonNegativeLongValueOrNullEnforcesSafeDoubleAndFloatBounds() {
        assertNull(invokeRound98ExactNonNegativeLongValue(9_007_199_254_740_992.0))
        assertNull(invokeRound98ExactNonNegativeLongValue(20_000_000f))
        assertEquals(9_007_199_254_740_991L, invokeRound98ExactNonNegativeLongValue(9_007_199_254_740_991.0))
        assertEquals(16_777_216L, invokeRound98ExactNonNegativeLongValue(16_777_216f))
        assertNull(invokeRound98ExactNonNegativeLongValue(-1.0))
        assertNull(invokeRound98ExactNonNegativeLongValue(1.5))
        assertNull(invokeRound98ExactNonNegativeLongValue(Double.NaN))
        assertNull(invokeRound98ExactNonNegativeLongValue(Double.POSITIVE_INFINITY))
        assertNull(invokeRound98ExactNonNegativeLongValue(Float.NaN))
    }

    @Test
    fun round98OptionalTimestampMillisAcceptsOffsetsAndRejectsPreEpoch() {
        assertEquals(0L, invokeRound98OptionalTimestampMillis("1970-01-01T00:00:00+00:00"))
        assertEquals(0L, invokeRound98OptionalTimestampMillis("1970-01-01T02:00:00+02:00"))
        assertEquals(1_250L, invokeRound98OptionalTimestampMillis("1970-01-01T02:00:01.250+02:00"))
        assertEquals(
            Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(),
            invokeRound98OptionalTimestampMillis("2026-01-01T02:00:00+02:00"),
        )
        assertNull(invokeRound98OptionalTimestampMillis("1969-12-31T23:59:59.999+00:00"))
        assertNull(invokeRound98OptionalTimestampMillis("1970-01-01T01:59:59.999+02:00"))
        assertNull(invokeRound98OptionalTimestampMillis(-1L))
    }

    // ------------------------------------------------------------------
    // 5. Bots.kt optionalLong, BotGroup.createdAt, tailSurrogateSafe
    // ------------------------------------------------------------------

    @Test
    fun botsOptionalLongEnforcesSafeDoubleAndFloatBounds() {
        assertNull(invokeBotsOptionalLong(9_007_199_254_740_992.0))
        assertNull(invokeBotsOptionalLong(20_000_000f))
        assertEquals(9_007_199_254_740_991L, invokeBotsOptionalLong(9_007_199_254_740_991.0))
        assertEquals(16_777_216L, invokeBotsOptionalLong(16_777_216f))
        assertNull(invokeBotsOptionalLong(-9_007_199_254_740_992.0))
        assertNull(invokeBotsOptionalLong(-20_000_000f))
        assertEquals(-9_007_199_254_740_991L, invokeBotsOptionalLong(-9_007_199_254_740_991.0))
        assertEquals(-16_777_216L, invokeBotsOptionalLong(-16_777_216f))
    }

    @Test
    fun botGroupParseClampsNegativeCreatedAtToZero() {
        fun makeGroupJson(createdAt: Long? = null): JSONObject = JSONObject()
            .put("id", "g1")
            .put("name", "Team")
            .apply { if (createdAt != null) put("createdAt", createdAt) }

        assertEquals(0L, checkNotNull(BotGroup.parse(makeGroupJson(-1L))).createdAt)
        assertEquals(0L, checkNotNull(BotGroup.parse(makeGroupJson(-5_000L))).createdAt)
        assertEquals(0L, checkNotNull(BotGroup.parse(makeGroupJson(0L))).createdAt)
        assertEquals(0L, checkNotNull(BotGroup.parse(makeGroupJson())).createdAt)
        assertEquals(1_700_000_000_000L, checkNotNull(BotGroup.parse(makeGroupJson(1_700_000_000_000L))).createdAt)
    }

    @Test
    fun tailSurrogateSafeReturnsEmptyForNonPositiveMaxChars() {
        assertEquals("", invokeTailSurrogateSafe("hello", 0))
        assertEquals("", invokeTailSurrogateSafe("hello", -1))
        assertEquals("", invokeTailSurrogateSafe("hello", Int.MIN_VALUE))
        assertEquals("", invokeTailSurrogateSafe("", 0))
        assertEquals("llo", invokeTailSurrogateSafe("hello", 3))
        assertEquals("b", invokeTailSurrogateSafe("a\uD83D\uDE00b", 2))
    }

    // ------------------------------------------------------------------
    // Reflection helpers
    // ------------------------------------------------------------------

    private fun invokeRound98ExactNonNegativeLongValue(raw: Number): Long? {
        val method = Class.forName("dev.orcawatch.orca.Round98ModelsKt")
            .getDeclaredMethod("exactNonNegativeLongValueOrNull", Number::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, raw) as Long?
    }

    private fun invokeRound98OptionalTimestampMillis(value: Any?): Long? {
        val method = Class.forName("dev.orcawatch.orca.Round98ModelsKt")
            .getDeclaredMethod("optionalTimestampMillis", JSONObject::class.java, String::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, JSONObject().put("ts", value), "ts") as Long?
    }

    private fun invokeBotsOptionalLong(value: Any?): Long? {
        val method = Class.forName("dev.orcawatch.orca.BotsKt")
            .getDeclaredMethod("optionalLong", JSONObject::class.java, String::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, JSONObject().put("value", value), "value") as Long?
    }

    private fun invokeTailSurrogateSafe(text: String, maxChars: Int): String {
        val companion = GitLabJobTraceResult.Companion
        val method = GitLabJobTraceResult.Companion::class.java
            .getDeclaredMethod("tailSurrogateSafe", String::class.java, Int::class.java)
            .apply { isAccessible = true }
        return method.invoke(companion, text, maxChars) as String
    }
}
