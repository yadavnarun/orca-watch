package dev.orcawatch

import android.media.AudioManager
import dev.orcawatch.critter.Critter
import dev.orcawatch.critter.Look
import dev.orcawatch.critter.Mood
import dev.orcawatch.critter.Spot
import dev.orcawatch.critter.computeRawPace
import dev.orcawatch.critter.isSpotVisible
import dev.orcawatch.orca.AgentAvailabilityEntry
import dev.orcawatch.orca.AgentAvailabilityFeed
import dev.orcawatch.orca.ClientKey
import dev.orcawatch.orca.E2eeSession
import dev.orcawatch.orca.NewsFilter
import dev.orcawatch.orca.OrcaClient
import dev.orcawatch.orca.OrcaProtocolException
import dev.orcawatch.orca.PairingOffer
import dev.orcawatch.orca.RegisteredAgentCapabilities
import dev.orcawatch.orca.RegisteredAgentInfo
import dev.orcawatch.orca.RelayMemory
import dev.orcawatch.orca.RelayPass
import dev.orcawatch.orca.RelayRoute
import dev.orcawatch.orca.RelaySetup
import dev.orcawatch.orca.SessionKeys
import dev.orcawatch.orca.SessionStatusFeed
import dev.orcawatch.orca.isTransientRelayError
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Round114HardeningTest {
    private val hostId = "AbCdEfGh_12345-6"
    private val httpsRoute = RelayRoute(
        directorUrl = "https://director.example.com",
        cellUrl = "https://cell.example.com:8443",
        hostId = hostId,
    )

    // ------------------------------------------------------------------
    // 1. E2eeSession
    // ------------------------------------------------------------------

    @Test
    fun estimateSealedTextLengthMatchesExactFormulaAndActualSealedOutput() {
        assertEquals(40, E2eeSession.estimateSealedTextLength(0))
        assertEquals(1_048_444, E2eeSession.estimateSealedTextLength(786_304))
        assertThrows(IllegalArgumentException::class.java) { E2eeSession.estimateSealedTextLength(-1) }
        assertThrows(IllegalArgumentException::class.java) { E2eeSession.estimateSealedTextLength(Int.MAX_VALUE) }

        val (session, _) = establishDirectSession()
        val samples = listOf("", "a", "hello", "héllo", "日本語", "😀", "aé中😀", "x".repeat(257))
        for (sample in samples) {
            val expected = E2eeSession.estimateSealedTextLength(sample.toByteArray(Charsets.UTF_8).size)
            assertEquals(sample, expected, session.sealText(sample).length)
        }
    }

    @Test
    fun e2eeAcceptReadyRequiresExactIntegerV2AndFraming2() {
        val host = ClientKey.generate()
        val badValues: List<Any> = listOf("2", 2.9, 2.0, true)

        for (bad in badValues) {
            val vSession = E2eeSession(host.publicKey)
            val vNonce = JSONObject(vSession.hello()).getString("clientNonceB64")
            // JSONObject.toString() normalizes Double(2.0) to integer `2`, so inject literal `2.0`
            // to verify acceptReady rejects non-integer JSON numbers as well.
            val vText = if (bad == 2.0) {
                val base = readyJson(host.publicKey, vNonce).toString()
                base.replaceFirst("\"v\":2", "\"v\":2.0").also { assertTrue("\"v\":2.0" in it) }
            } else {
                readyJson(host.publicKey, vNonce).put("v", bad).toString()
            }
            assertThrows("v=$bad", OrcaProtocolException::class.java) { vSession.acceptReady(vText) }

            val fSession = E2eeSession(host.publicKey)
            val fNonce = JSONObject(fSession.hello()).getString("clientNonceB64")
            val fText = if (bad == 2.0) {
                val base = readyJson(host.publicKey, fNonce).toString()
                base.replaceFirst("\"framing\":2", "\"framing\":2.0").also { assertTrue("\"framing\":2.0" in it) }
            } else {
                val fReady = readyJson(host.publicKey, fNonce)
                fReady.getJSONObject("selection").put("framing", bad)
                fReady.toString()
            }
            assertThrows("framing=$bad", OrcaProtocolException::class.java) { fSession.acceptReady(fText) }
        }
    }

    // ------------------------------------------------------------------
    // 2. OrcaClient
    // ------------------------------------------------------------------

    @Test
    fun orcaClientUtf8ByteCountCountsLoneSurrogatesAndUpperBoundsSealedLength() {
        assertEquals(0, OrcaClient.utf8ByteCount(""))
        assertEquals(3, OrcaClient.utf8ByteCount("abc"))
        assertEquals(2, OrcaClient.utf8ByteCount("é"))
        assertEquals(3, OrcaClient.utf8ByteCount("中"))
        assertEquals(4, OrcaClient.utf8ByteCount("\uD83D\uDE00"))
        assertEquals(3, OrcaClient.utf8ByteCount("\uD83D"))
        assertEquals(3, OrcaClient.utf8ByteCount("\uDE00"))
        assertEquals(4, OrcaClient.utf8ByteCount("\uD83Da"))
        assertEquals(6, OrcaClient.utf8ByteCount("\uDE00\uD83D"))

        val (session, _) = establishDirectSession()
        val samples = listOf("", "ascii", "é", "中", "\uD83D\uDE00", "\uD83D", "\uDE00", "pre\uD83Dpost\uDE00")
        for (sample in samples) {
            val estimate = OrcaClient.estimateSealedFrameLength(sample)
            val actual = session.sealText(sample).length
            assertTrue("Expected estimate=$estimate >= actual=$actual for '$sample'", estimate >= actual)
        }
    }

    @Test
    fun orcaClientAuthResolveAndRefusalMessagesMatchContracts() {
        assertEquals(OrcaClient.AUTH_REGISTRY_UNAVAILABLE, OrcaClient.authFailureMessage("registry_unavailable"))
        assertEquals(OrcaClient.AUTH_REJECTED, OrcaClient.authFailureMessage("other"))
        assertEquals(OrcaClient.AUTH_REJECTED, OrcaClient.authFailureMessage(null))
        assertTrue(shouldRetryHomeOrScan(OrcaClient.AUTH_REGISTRY_UNAVAILABLE))
        assertFalse(shouldRetryHomeOrScan(OrcaClient.AUTH_REJECTED))

        val passEnded = "The watch's away access has ended. Open the app at home to renew it."
        val notOnRelay = "Your computer isn't on Orca's relay now. Is it awake, and signed in to Orca?"
        assertEquals(passEnded, OrcaClient.resolveFailureMessage(401))
        assertEquals(notOnRelay, OrcaClient.resolveFailureMessage(403))
        assertEquals(OrcaClient.RELAY_MOVED, OrcaClient.refusal(4409))
    }

    // ------------------------------------------------------------------
    // 3. OrcaLink
    // ------------------------------------------------------------------

    @Test
    fun awayFailureActionHandlesNonMovedAwayOffBackoffAndExhaustion() {
        assertEquals(
            AwayFailureAction.Stop("Lost the connection"),
            awayFailureAction("Lost the connection", awayAllowed = true, cellRetries = 0),
        )
        assertEquals(
            AwayFailureAction.Stop("Away access is off"),
            awayFailureAction(OrcaClient.RELAY_MOVED, awayAllowed = false, cellRetries = 0),
        )
        assertEquals(
            AwayFailureAction.RetryCell(nextAttempt = 1, delayMs = 500L),
            awayFailureAction(OrcaClient.RELAY_MOVED, awayAllowed = true, cellRetries = 0),
        )
        assertEquals(
            AwayFailureAction.RetryCell(nextAttempt = 2, delayMs = 1500L),
            awayFailureAction(OrcaClient.RELAY_MOVED, awayAllowed = true, cellRetries = 1),
        )
        assertEquals(
            AwayFailureAction.Stop(RELAY_MOVED_EXHAUSTED),
            awayFailureAction(OrcaClient.RELAY_MOVED, awayAllowed = true, cellRetries = 2),
        )
        assertEquals(
            AwayFailureAction.Stop(RELAY_MOVED_EXHAUSTED),
            awayFailureAction(OrcaClient.RELAY_MOVED, awayAllowed = true, cellRetries = 5),
        )
    }

    // ------------------------------------------------------------------
    // 4. News.kt
    // ------------------------------------------------------------------

    @Test
    fun newsFilterTreatsEmptyKindsArrayAsUnscoped() {
        val filter = NewsFilter()
        val omittedNeedsYou = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray())
        assertTrue(filter.concernsItems(omittedNeedsYou))
        assertTrue(filter.concernsItems(omittedNeedsYou))

        val firstNeeds = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray())
            .put(
                "needsYou",
                JSONObject()
                    .put("counts", JSONObject().put("a", 1).put("b", 2))
                    .put("othersLast", "ev-1"),
            )
        assertTrue(filter.concernsItems(firstNeeds))

        val sameReordered = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray())
            .put(
                "needsYou",
                JSONObject()
                    .put("counts", JSONObject().put("b", 2).put("a", 1))
                    .put("othersLast", "ev-1"),
            )
        assertFalse(filter.concernsItems(sameReordered))

        val changedNeeds = JSONObject()
            .put("type", "botsChanged")
            .put("kinds", JSONArray())
            .put(
                "needsYou",
                JSONObject()
                    .put("counts", JSONObject().put("a", 2).put("b", 2))
                    .put("othersLast", "ev-1"),
            )
        assertTrue(filter.concernsItems(changedNeeds))
        assertFalse(filter.concernsItems(changedNeeds))
    }

    @Test
    fun optNotificationSeqAcceptsExactSafeNonNegativeNumbersAndRejectsInvalidValues() {
        assertEquals(0L, invokeOptNotificationSeq(0.0))
        assertEquals(42L, invokeOptNotificationSeq(42.0))
        assertEquals(9_007_199_254_740_991L, invokeOptNotificationSeq(9_007_199_254_740_991.0))
        assertEquals(0L, invokeOptNotificationSeq(0f))
        assertEquals(42L, invokeOptNotificationSeq(42f))
        assertEquals(16_777_216L, invokeOptNotificationSeq(16_777_216f))
        assertEquals(0L, invokeOptNotificationSeq(BigInteger.ZERO))
        assertEquals(9_007_199_254_740_991L, invokeOptNotificationSeq(BigInteger.valueOf(9_007_199_254_740_991L)))
        assertEquals(0L, invokeOptNotificationSeq(BigDecimal.ZERO))
        assertEquals(42L, invokeOptNotificationSeq(BigDecimal("42.00")))
        assertEquals(9_007_199_254_740_991L, invokeOptNotificationSeq(BigDecimal("9007199254740991")))

        val rejected: List<Any?> = listOf(
            -1,
            -1L,
            -0.5,
            -1.0,
            -1f,
            BigInteger.valueOf(-1),
            BigDecimal("-1"),
            1.5,
            1.25f,
            BigDecimal("1.5"),
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            Double.MAX_VALUE,
            BigInteger("9223372036854775808"),
            BigDecimal("1e100"),
            9_007_199_254_740_992L,
            9_007_199_254_740_992.0,
            BigInteger.valueOf(9_007_199_254_740_992L),
            BigDecimal("9007199254740992"),
            20_000_000f,
            "42",
            true,
            null,
        )
        for (bad in rejected) {
            assertNull("Expected optNotificationSeq rejected for $bad", invokeOptNotificationSeq(bad))
        }
    }

    // ------------------------------------------------------------------
    // 5. Relay.kt
    // ------------------------------------------------------------------

    @Test
    fun relayRouteIsOriginRejectsOversizedUppercaseHostAndExplicitDefaultPorts() {
        val overMax = "https://" + "a".repeat(2037) + ".com"
        assertEquals(2049, overMax.length)
        assertFalse(RelayRoute.isOrigin(overMax, plain = false))
        assertFalse(RelayRoute.isOrigin(overMax, plain = true))
        assertFalse(RelayRoute.isOrigin("https://Relay.example.com", plain = false))
        assertFalse(RelayRoute.isOrigin("https://Relay.example.com", plain = true))
        assertFalse(RelayRoute.isOrigin("https://relay.example.com:443", plain = false))
        assertFalse(RelayRoute.isOrigin("https://relay.example.com:443", plain = true))
        assertFalse(RelayRoute.isOrigin("http://relay.example.com:80", plain = false))
        assertFalse(RelayRoute.isOrigin("http://relay.example.com:80", plain = true))
    }

    @Test
    fun isTransientRelayErrorMatchesBusyAndRestartingMessagesCaseInsensitively() {
        val messages = listOf(
            "Connection is busy. Try again.",
            "CONNECTION IS BUSY. TRY AGAIN.",
            "Orca is busy. Try again.",
            "orca is busy. try again.",
            "Orca's relay is busy. Try again.",
            "ORCA'S RELAY IS BUSY. TRY AGAIN.",
            "Orca is restarting. Try again in a moment.",
            "orca is restarting. try again in a moment.",
        )
        for (why in messages) {
            assertTrue(why, isTransientRelayError(why))
        }
    }

    @Test
    fun relaySetupRenewRejectsMismatchedReqIdAndCanCommitFalse() {
        val fake = createReadyFakeClient()
        try {
            val initialPass = RelayPass(httpsRoute, "tok-away", 1_800_000_000_000L)
            var current = RelayMemory(pass = initialPass, lastHash = "initial-hash")
            val saved = ArrayList<RelayMemory>()
            var allowCommit = true
            val setup = RelaySetup(
                client = fake.client,
                memoryProvider = { current },
                plain = false,
                save = { next ->
                    saved += next
                    current = next
                },
                canCommit = { allowCommit },
            )
            val renewedRoute = RelayRoute(
                directorUrl = "https://director2.example.com",
                cellUrl = "https://cell2.example.com:8443",
                hostId = hostId,
            )

            // 1. Mismatched reqId is ignored.
            var doneCount = 0
            val errors = ArrayList<String>()
            setup.renew(direct = false, now = 0L, onError = { errors += it }, onDone = { doneCount++ })
            val firstReqId = JSONObject(fake.sentPlaintext(0)).getJSONObject("params").getString("resumeConfirmReqId")
            fake.deliver(
                "watch-0",
                JSONObject()
                    .put("relay", renewedRoute.toJson())
                    .put(
                        "resumeConfirmation",
                        JSONObject()
                            .put("reqId", "$firstReqId-wrong")
                            .put("acceptedAs", "current")
                            .put("resumeExpiresAt", 1_900_000_000_000L),
                    ),
            )
            assertEquals(0, doneCount)
            assertTrue(errors.isEmpty())
            assertTrue(saved.isEmpty())
            assertEquals(httpsRoute, current.pass?.route)

            // 2. canCommit() == false prevents committing even with matching reqId.
            allowCommit = false
            setup.renew(direct = false, now = 0L, onError = { errors += it }, onDone = { doneCount++ })
            val secondReqId = JSONObject(fake.sentPlaintext(1)).getJSONObject("params").getString("resumeConfirmReqId")
            fake.deliver(
                "watch-1",
                JSONObject()
                    .put("relay", renewedRoute.toJson())
                    .put(
                        "resumeConfirmation",
                        JSONObject()
                            .put("reqId", secondReqId)
                            .put("acceptedAs", "current")
                            .put("resumeExpiresAt", 1_900_000_000_000L),
                    ),
            )
            assertEquals(0, doneCount)
            assertTrue(errors.isEmpty())
            assertTrue(saved.isEmpty())
            assertEquals(httpsRoute, current.pass?.route)

            // 3. Matching reqId with canCommit() == true commits the renewed route and expiry.
            allowCommit = true
            setup.renew(direct = false, now = 0L, onError = { errors += it }, onDone = { doneCount++ })
            val thirdReqId = JSONObject(fake.sentPlaintext(2)).getJSONObject("params").getString("resumeConfirmReqId")
            fake.deliver(
                "watch-2",
                JSONObject()
                    .put("relay", renewedRoute.toJson())
                    .put(
                        "resumeConfirmation",
                        JSONObject()
                            .put("reqId", thirdReqId)
                            .put("acceptedAs", "current")
                            .put("resumeExpiresAt", 1_950_000_000_000L),
                    ),
            )
            assertEquals(1, doneCount)
            assertTrue(errors.isEmpty())
            assertEquals(1, saved.size)
            assertEquals(renewedRoute, current.pass?.route)
            assertEquals(1_950_000_000_000L, current.pass?.expiresAt)
        } finally {
            fake.client.close()
        }
    }

    @Test
    fun relaySetupEndpointsIgnoresMismatchedInstallStatusReqIdAndHonorsCanCommitFalse() {
        val fake = createReadyFakeClient()
        try {
            var current = RelayMemory(lastHash = "initial-hash")
            var allowCommit = true
            val setup = RelaySetup(
                client = fake.client,
                memoryProvider = { current },
                plain = false,
                save = { next -> current = next },
                canCommit = { allowCommit },
            )

            var doneCount = 0
            val errors = ArrayList<String>()
            setup.turnOn(onError = { errors += it }, onDone = { doneCount++ })
            val installReqId = JSONObject(fake.sentPlaintext(0)).getJSONObject("params").getString("installReqId")
            assertEquals(installReqId, current.pending?.requestId)

            // Mismatched reqId does not commit; turnOn proceeds to pairing.provisionRelay (watch-1).
            fake.deliver(
                "watch-0",
                JSONObject()
                    .put("relay", httpsRoute.toJson())
                    .put(
                        "installStatus",
                        JSONObject()
                            .put("reqId", "$installReqId-mismatch")
                            .put("state", "committed")
                            .put("result", JSONObject().put("resumeExpiresAt", 1_900_000_000_000L)),
                    ),
            )
            assertEquals(0, doneCount)
            assertNull(current.pass)
            assertEquals("pairing.provisionRelay", JSONObject(fake.sentPlaintext(1)).getString("method"))

            // Move to post-provision endpoints call (watch-2) and flip canCommit false before answering.
            fake.deliver("watch-1", JSONObject())
            allowCommit = false
            fake.deliver(
                "watch-2",
                JSONObject()
                    .put("relay", httpsRoute.toJson())
                    .put(
                        "installStatus",
                        JSONObject()
                            .put("reqId", installReqId)
                            .put("state", "committed")
                            .put("result", JSONObject().put("resumeExpiresAt", 1_900_000_000_000L)),
                    ),
            )
            assertEquals(0, doneCount)
            assertEquals(listOf("Away access is off"), errors)
            assertNull(current.pass)
        } finally {
            fake.client.close()
        }
    }

    // ------------------------------------------------------------------
    // 6. PairingOffer.kt
    // ------------------------------------------------------------------

    @Test
    fun pairingOfferRejectsUnspecifiedHostsRuntimeScopeLongTokenBadPaddingAndNonCanonicalBase64() {
        val rawKey = ByteArray(32) { 7 }
        val validKey = Base64.getEncoder().encodeToString(rawKey)
        fun pairLink(json: String): String =
            "orca://pair?code=" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))

        val unspecifiedEndpoints = listOf(
            "ws://0.0.0.0:1234",
            "ws://::",
            "ws://[::]:1234",
            "ws://[::ffff:0.0.0.0]:1234",
            "ws://[0000:0000:0000:0000:0000:0000:0000:0000]:1234",
            "ws://[::ffff:0:0]:1234",
        )
        for (endpoint in unspecifiedEndpoints) {
            val bad = pairLink("""{"v":2,"endpoint":"$endpoint","deviceToken":"secret","publicKeyB64":"$validKey"}""")
            assertThrows(endpoint, OrcaProtocolException::class.java) { PairingOffer.parse(bad) }
        }

        val runtimeScope = pairLink("""{"v":2,"scope":"runtime","endpoint":"ws://10.0.0.2:6768","deviceToken":"secret","publicKeyB64":"$validKey"}""")
        assertThrows("runtime scope", OrcaProtocolException::class.java) { PairingOffer.parse(runtimeScope) }

        val maxToken = "t".repeat(512)
        val accepted = PairingOffer.parse(
            pairLink("""{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"$maxToken","publicKeyB64":"$validKey"}"""),
        )
        assertEquals(512, accepted.deviceToken.length)

        val tooLongToken = "t".repeat(513)
        val rejectedToken = pairLink("""{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"$tooLongToken","publicKeyB64":"$validKey"}""")
        assertThrows("513-char token", OrcaProtocolException::class.java) { PairingOffer.parse(rejectedToken) }

        val baseJson = """{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"secret","publicKeyB64":"$validKey"}"""
        val unpaddedCode = Base64.getUrlEncoder().withoutPadding().encodeToString(baseJson.toByteArray(Charsets.UTF_8))
        assertThrows("===", OrcaProtocolException::class.java) { PairingOffer.parse("orca://pair?code=$unpaddedCode===") }
        assertThrows("====", OrcaProtocolException::class.java) { PairingOffer.parse("orca://pair?code=$unpaddedCode====") }

        // Find a valid JSON payload whose UTF-8 byte length leaves trailing unused bits in base64url.
        val tokenForNonCanonical = listOf("a", "aa", "aaa").first { tok ->
            """{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"$tok","publicKeyB64":"$validKey"}"""
                .toByteArray(Charsets.UTF_8).size % 3 != 0
        }
        val nonCanonicalJson = """{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"$tokenForNonCanonical","publicKeyB64":"$validKey"}"""
        val nonCanonicalBytes = nonCanonicalJson.toByteArray(Charsets.UTF_8)
        val canonicalCode = Base64.getUrlEncoder().withoutPadding().encodeToString(nonCanonicalBytes)
        val urlAlphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val lastIdx = urlAlphabet.indexOf(canonicalCode.last())
        val tamperedCode = canonicalCode.dropLast(1) + urlAlphabet[lastIdx xor 1]
        assertTrue(Base64.getUrlDecoder().decode(tamperedCode).contentEquals(nonCanonicalBytes))
        assertThrows("non-canonical base64url trailing bits", OrcaProtocolException::class.java) {
            PairingOffer.parse("orca://pair?code=$tamperedCode")
        }

        // Flip an unused trailing bit of a 44-char padded standard base64 publicKeyB64.
        val stdAlphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val keyCharIdx = stdAlphabet.indexOf(validKey[42])
        val nonCanonicalKey = validKey.substring(0, 42) + stdAlphabet[keyCharIdx xor 1] + "="
        assertTrue(Base64.getDecoder().decode(nonCanonicalKey).contentEquals(rawKey))
        val badKeyLink = pairLink("""{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"secret","publicKeyB64":"$nonCanonicalKey"}""")
        assertThrows("non-canonical publicKeyB64", OrcaProtocolException::class.java) { PairingOffer.parse(badKeyLink) }
    }

    // ------------------------------------------------------------------
    // 7. AgentAvailability.kt & SessionStatus.kt
    // ------------------------------------------------------------------

    @Test
    fun registeredAgentInfoDegradesUnknownSteeringAndApprovalEnforcementAndFeedsTruncateSurrogateSafely() {
        val json = JSONObject().put(
            "agents",
            JSONArray().put(
                JSONObject()
                    .put("agent", "custom")
                    .put(
                        "capabilities",
                        JSONObject()
                            .put("steering", "future-steering")
                            .put("approvalEnforcement", "future-enforcement"),
                    ),
            ),
        )
        assertEquals(
            listOf(
                RegisteredAgentInfo(
                    agent = "custom",
                    capabilities = RegisteredAgentCapabilities(
                        rewind = false,
                        compact = false,
                        threadGoal = false,
                        mcpServers = false,
                        contextUsage = false,
                        imagePrompts = false,
                        steering = "queue",
                        approvalEnforcement = "orca",
                    ),
                    managedRuntime = false,
                ),
            ),
            RegisteredAgentInfo.parseList(json),
        )

        val client = OrcaClient(
            offer = PairingOffer("ws://127.0.0.1:1", "tok", ByteArray(32) { 1 }),
            post = { it() },
            onFailure = {},
        )
        try {
            val availabilityFeed = AgentAvailabilityFeed(client, onChange = {})
            val reasonBoundary = "r".repeat(63) + "\uD83D\uDE00"
            val reasonFits = "r".repeat(62) + "\uD83D\uDE00"
            availabilityFeed.applyFrame(
                "host-1",
                JSONObject()
                    .put("type", "availability")
                    .put(
                        "agents",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("agent", "split")
                                    .put("state", "refused")
                                    .put("reason", reasonBoundary),
                            )
                            .put(
                                JSONObject()
                                    .put("agent", "fits")
                                    .put("state", "refused")
                                    .put("reason", reasonFits),
                            ),
                    ),
            )
            assertEquals(
                listOf(
                    AgentAvailabilityEntry("split", "refused", reason = "r".repeat(63), chatProgram = null),
                    AgentAvailabilityEntry("fits", "refused", reason = reasonFits, chatProgram = null),
                ),
                availabilityFeed.entriesOf("host-1"),
            )

            val statusFeed = SessionStatusFeed(client, onChange = {})
            val textBoundary = "t".repeat(127) + "\uD83D\uDE00"
            val textFits = "t".repeat(126) + "\uD83D\uDE00"
            statusFeed.applyEvent(
                "host-1",
                JSONObject()
                    .put("type", "snapshot")
                    .put(
                        "sessions",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("sessionId", "s-split")
                                    .put("awaitsQuestion", JSONObject().put("itemId", "q1").put("text", textBoundary))
                                    .put("rewindBlockedReason", textBoundary),
                            )
                            .put(
                                JSONObject()
                                    .put("sessionId", "s-fits")
                                    .put("awaitsQuestion", JSONObject().put("itemId", "q2").put("text", textFits))
                                    .put("rewindBlockedReason", textFits),
                            ),
                    ),
            )
            val splitStatus = checkNotNull(statusFeed.statusOf("host-1", "s-split"))
            assertEquals("t".repeat(127), splitStatus.awaitsQuestion?.text)
            assertEquals("t".repeat(127), splitStatus.rewindBlockedReason)
            val fitsStatus = checkNotNull(statusFeed.statusOf("host-1", "s-fits"))
            assertEquals(textFits, fitsStatus.awaitsQuestion?.text)
            assertEquals(textFits, fitsStatus.rewindBlockedReason)
        } finally {
            client.close()
        }
    }

    // ------------------------------------------------------------------
    // 8. Slice 1A pure helpers
    // ------------------------------------------------------------------

    @Test
    fun pageViewDisabledAlphaAndCardDimMatchContracts() {
        assertEquals(1f, disabledViewAlpha(isCard = true, enabled = false), 0f)
        assertEquals(1f, disabledViewAlpha(isCard = false, enabled = false), 0f)
        assertEquals(1f, disabledViewAlpha(isCard = true, enabled = true), 0f)
        assertEquals(1f, disabledViewAlpha(isCard = false, enabled = true), 0f)
        assertEquals(0xFF131419.toInt(), WATCH_CARD_DIM)
        assertEquals(0xFF, WATCH_CARD_DIM ushr 24)
    }

    @Test
    fun screenCritterCenterAndStrokeHitRespectAsksShift() {
        val w = 400f
        val h = 400f
        assertEquals(200f, critterCenterX(w, dock = 0f, asks = false, listening = false), 0.001f)
        assertEquals(182f, critterCenterX(w, dock = 0f, asks = true, listening = false), 0.001f)
        assertEquals(191f, critterCenterX(w, dock = 0.5f, asks = true, listening = false), 0.001f)
        assertEquals(200f, critterCenterX(w, dock = 1f, asks = true, listening = false), 0.001f)
        assertEquals(200f, critterCenterX(w, dock = 0f, asks = true, listening = true), 0.001f)

        assertEquals(142f, critterCenterY(h, dock = 0f, listening = false), 0.001f)
        assertEquals(160f, critterCenterY(h, dock = 0f, listening = true), 0.001f)
        assertEquals(46f, critterCenterY(h, dock = 1f, listening = false), 0.001f)
        assertEquals(46f, critterCenterY(h, dock = 1f, listening = true), 0.001f)

        assertFalse(isStrokeHit(200f, 142f, width = 0f, height = h, dock = 0f, asks = false))
        assertFalse(isStrokeHit(200f, 142f, width = w, height = 0f, dock = 0f, asks = false))
        assertFalse(isStrokeHit(200f, 142f, width = w, height = h, dock = 0.3f, asks = false))
        assertTrue(isStrokeHit(182f, 142f, width = w, height = h, dock = 0f, asks = true))
        // x=270 is inside unshifted radius (|270-200|=70 < 82) but outside asks-shifted radius (|270-182|=88 >= 82).
        assertTrue(isStrokeHit(270f, 142f, width = w, height = h, dock = 0f, asks = false))
        assertFalse(isStrokeHit(270f, 142f, width = w, height = h, dock = 0f, asks = true))
    }

    @Test
    fun stageVisibilityAndRawPaceIgnoreOffScreenNeighborBots() {
        val idle = Critter(Look.WATCH)
        val livelyNeighbor = Critter(Look.WATCH).apply { mood = Mood.HAPPY }
        assertEquals(6, idle.pace)
        assertEquals(30, livelyNeighbor.pace)

        val visibleIdle = Spot(idle, x = 200f, y = 200f, radius = 80f)
        val offLeft = Spot(livelyNeighbor, x = -128f, y = 200f, radius = 80f) // -80 * 1.6 = -128
        val offRight = Spot(livelyNeighbor, x = 528f, y = 200f, radius = 80f) // 400 + 128 = 528
        val justInsideLeft = Spot(idle, x = -127f, y = 200f, radius = 80f)
        val smallLively = Spot(livelyNeighbor, x = 200f, y = 200f, radius = 50f)

        assertFalse(isSpotVisible(visibleIdle, width = 0f))
        assertTrue(isSpotVisible(visibleIdle, width = 400f))
        assertFalse(isSpotVisible(offLeft, width = 400f))
        assertFalse(isSpotVisible(offRight, width = 400f))
        assertTrue(isSpotVisible(justInsideLeft, width = 400f))

        assertNull(computeRawPace(emptyList(), width = 400f))
        assertNull(computeRawPace(listOf(offLeft, offRight), width = 400f))
        assertEquals(6, computeRawPace(listOf(visibleIdle, offLeft, offRight), width = 400f))
        assertEquals(15, computeRawPace(listOf(smallLively), width = 400f, smallRadius = 70f))
    }

    @Test
    fun voiceTtsRetryCooldownAndAudioFocusGainMatchContracts() {
        val cooldown = Voice.TTS_RETRY_COOLDOWN_MS
        assertTrue(Voice.canRetryTtsInit(lastFailureMs = null, nowMs = 1_000L))
        assertFalse(Voice.canRetryTtsInit(lastFailureMs = 10_000L, nowMs = 10_000L + cooldown - 1L))
        assertTrue(Voice.canRetryTtsInit(lastFailureMs = 10_000L, nowMs = 10_000L + cooldown))
        assertTrue(Voice.canRetryTtsInit(lastFailureMs = 10_000L, nowMs = 10_000L + cooldown + 500L))
        assertTrue(Voice.canRetryTtsInit(lastFailureMs = 10_000L, nowMs = 9_999L))

        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, Voice.audioFocusGainFor(listening = true))
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, Voice.audioFocusGainFor(listening = false))
        assertEquals(4, Voice.audioFocusGainFor(listening = true))
        assertEquals(3, Voice.audioFocusGainFor(listening = false))
    }

    // ------------------------------------------------------------------
    // 9. Slice 1B pure helpers
    // ------------------------------------------------------------------

    @Test
    fun rebuildNotSentTagsPreservesNullSaidDedupesOrdersAndReportsEvicted() {
        val records = listOf(
            ActiveAlertRecord("t-old-null", null, 100L, isNotSent = true),
            ActiveAlertRecord("t-dup", "s-old", 200L, isNotSent = true),
            ActiveAlertRecord("t-dup", "s-new", 400L, isNotSent = true),
            ActiveAlertRecord("t-dup", "s-stale", 150L, isNotSent = true),
            ActiveAlertRecord("t-mid", "s-mid", 300L, isNotSent = true),
            ActiveAlertRecord("t-skip", "s-skip", 500L, isNotSent = false),
            ActiveAlertRecord("t-new-null", null, 600L, isNotSent = true),
        )
        val result = rebuildNotSentTags(records, maxTracked = 3)
        assertEquals(
            listOf(
                "t-mid" to "s-mid",
                "t-dup" to "s-new",
                "t-new-null" to null,
            ),
            result.tracked.entries.map { it.key to it.value },
        )
        assertEquals(listOf("t-old-null"), result.evictedTags)

        val evictAllZero = rebuildNotSentTags(records, maxTracked = 0)
        assertTrue(evictAllZero.tracked.isEmpty())
        assertEquals(listOf("t-old-null", "t-mid", "t-dup", "t-new-null"), evictAllZero.evictedTags)

        val evictAllNeg = rebuildNotSentTags(records, maxTracked = -2)
        assertTrue(evictAllNeg.tracked.isEmpty())
        assertEquals(listOf("t-old-null", "t-mid", "t-dup", "t-new-null"), evictAllNeg.evictedTags)
    }

    @Test
    fun hubResumeHelpersMatchExpectedConditions() {
        assertFalse(shouldRemovePendingResumeOnOpen("b1", "s1", "s1", "b2", "s1", null))
        assertTrue(shouldRemovePendingResumeOnOpen("b1", "s1", "s1", "b1", "s1", null))
        assertTrue(shouldRemovePendingResumeOnOpen("b1", "s-home", "s-home", "b1", null, "s-home"))
        assertTrue(shouldRemovePendingResumeOnOpen("b1", "s-home", null, "b1", null, null))
        assertFalse(shouldRemovePendingResumeOnOpen("b1", "s-side", "s-side", "b1", null, "s-home"))
        assertFalse(shouldRemovePendingResumeOnOpen("b1", "s-other", "s-other", "b1", "s-1", null))

        assertFalse(isDuplicateResumeChat("b1", openFresh = false, openSessionId = "s1", openAsked = "s1", "b2", "s1", "s1"))
        assertTrue(isDuplicateResumeChat("b1", openFresh = false, openSessionId = "s1", openAsked = null, "b1", "s1", null))
        assertTrue(isDuplicateResumeChat("b1", openFresh = false, openSessionId = null, openAsked = "s1", "b1", "s1", "s1"))
        assertTrue(isDuplicateResumeChat("b1", openFresh = false, openSessionId = null, openAsked = null, "b1", "s-home", null))
        assertFalse(isDuplicateResumeChat("b1", openFresh = true, openSessionId = null, openAsked = null, "b1", "s-home", null))
        assertFalse(isDuplicateResumeChat("b1", openFresh = false, openSessionId = "s2", openAsked = "s2", "b1", "s1", "s1"))

        assertTrue(shouldDropTimedOutResume(openBackground = true, shown = false, pendingSend = false, hasSessionDeed = false, unsentNull = true))
        assertFalse(shouldDropTimedOutResume(openBackground = false, shown = false, pendingSend = false, hasSessionDeed = false, unsentNull = true))
        assertFalse(shouldDropTimedOutResume(openBackground = true, shown = true, pendingSend = false, hasSessionDeed = false, unsentNull = true))
        assertFalse(shouldDropTimedOutResume(openBackground = true, shown = false, pendingSend = true, hasSessionDeed = false, unsentNull = true))
        assertFalse(shouldDropTimedOutResume(openBackground = true, shown = false, pendingSend = false, hasSessionDeed = true, unsentNull = true))
        assertFalse(shouldDropTimedOutResume(openBackground = true, shown = false, pendingSend = false, hasSessionDeed = false, unsentNull = false))
    }

    @Test
    fun glanceTileUpdatePolicyAndFreshnessIntervalMatchContracts() {
        val quiet = Glance.QUIET_REFRESH_MS
        assertTrue(shouldRequestTileUpdate(sameContent = true, firstEmpty = false, prevUpdatedAt = 1_000L, effectiveUpdatedAt = 1_000L + quiet))
        assertFalse(shouldRequestTileUpdate(sameContent = true, firstEmpty = false, prevUpdatedAt = 1_000L, effectiveUpdatedAt = 1_000L + quiet - 1L))
        assertTrue(shouldRequestTileUpdate(sameContent = true, firstEmpty = false, prevUpdatedAt = 0L, effectiveUpdatedAt = 1L))
        assertFalse(shouldRequestTileUpdate(sameContent = true, firstEmpty = false, prevUpdatedAt = 1_000L, effectiveUpdatedAt = 0L))
        assertTrue(shouldRequestTileUpdate(sameContent = false, firstEmpty = false, prevUpdatedAt = 1_000L, effectiveUpdatedAt = 1_001L))
        assertTrue(shouldRequestTileUpdate(sameContent = true, firstEmpty = true, prevUpdatedAt = 1_000L, effectiveUpdatedAt = 1_001L))
        assertEquals(15 * 60_000L, AsksTile.FRESHNESS_MS)
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun readyJson(hostKey: ByteArray, clientNonceB64: String, hostNonce: ByteArray = ByteArray(32) { 9 }): JSONObject =
        JSONObject()
            .put("type", "e2ee_ready")
            .put("v", 2)
            .put("desktopPublicKeyB64", E2eeSession.b64(hostKey))
            .put("clientNonceB64", clientNonceB64)
            .put("desktopNonceB64", E2eeSession.b64(hostNonce))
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

    private fun establishDirectSession(): Pair<E2eeSession, SessionKeys> {
        val host = ClientKey.generate()
        val session = E2eeSession(host.publicKey)
        val hello = JSONObject(session.hello())
        val clientPub = E2eeSession.unb64(hello.getString("clientPublicKeyB64"))
        val clientNonceB64 = hello.getString("clientNonceB64")
        val clientNonce = E2eeSession.unb64(clientNonceB64)
        val hostNonce = ByteArray(32) { 42 }
        session.acceptReady(readyJson(host.publicKey, clientNonceB64, hostNonce).toString())
        val transcript = E2eeSession.transcript(
            clientPub,
            clientNonce,
            host.publicKey,
            hostNonce,
            E2eeSession.CIPHER,
            "direct",
            "",
        )
        val hostKeys = E2eeSession.deriveKeys(host.sharedKeyWith(clientPub), transcript, clientNonce, hostNonce)
        return session to hostKeys
    }

    private class FakeReadyClient(
        val client: OrcaClient,
        private val hostKeys: SessionKeys,
        private val replies: Any,
        private val sentFrames: List<String>,
    ) {
        fun sentPlaintext(index: Int): String {
            val frame = E2eeSession.unb64(sentFrames[index])
            val frameIv = ByteBuffer.allocate(12)
                .put(hostKeys.sessionId[0])
                .put(hostKeys.sessionId[1])
                .put(2)
                .put(((E2eeSession.FROM_CLIENT shl 1) or E2eeSession.TEXT).toByte())
                .putLong(index.toLong())
                .array()
            val bodyAt = frameIv.size + E2eeSession.TAG_BYTES
            val javaOrder = frame.copyOfRange(bodyAt, frame.size) + frame.copyOfRange(frameIv.size, bodyAt)
            val aad = ByteBuffer.allocate(42)
                .put(hostKeys.sessionId)
                .put(E2eeSession.FROM_CLIENT.toByte())
                .put(E2eeSession.TEXT.toByte())
                .putLong(index.toLong())
                .array()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(hostKeys.toHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, frameIv))
                updateAAD(aad)
            }
            return String(cipher.doFinal(javaOrder), Charsets.UTF_8)
        }

        fun deliver(callId: String, payload: JSONObject) {
            val removeMethod = replies.javaClass.getMethod("remove", Any::class.java)
            val reply = checkNotNull(removeMethod.invoke(replies, callId)) { "Missing reply for $callId" }
            val onResultField = reply.javaClass.getDeclaredField("onResult").apply { isAccessible = true }
            val onResult = checkNotNull(onResultField.get(reply))
            Class.forName("kotlin.jvm.functions.Function1")
                .getMethod("invoke", Any::class.java)
                .invoke(onResult, payload)
        }
    }

    private fun createReadyFakeClient(): FakeReadyClient {
        val hostKey = ClientKey.generate()
        val offer = PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey)
        val client = OrcaClient(offer, post = { it() }, onFailure = {})
        val session = OrcaClient::class.java.getDeclaredField("session").apply { isAccessible = true }.get(client) as E2eeSession
        val hello = JSONObject(session.hello())
        val clientPub = E2eeSession.unb64(hello.getString("clientPublicKeyB64"))
        val clientNonceB64 = hello.getString("clientNonceB64")
        val clientNonce = E2eeSession.unb64(clientNonceB64)
        val hostNonce = ByteArray(32) { 9 }
        session.acceptReady(readyJson(hostKey.publicKey, clientNonceB64, hostNonce).toString())
        val transcript = E2eeSession.transcript(
            clientPub,
            clientNonce,
            hostKey.publicKey,
            hostNonce,
            E2eeSession.CIPHER,
            "direct",
            "",
        )
        val hostKeys = E2eeSession.deriveKeys(hostKey.sharedKeyWith(clientPub), transcript, clientNonce, hostNonce)
        val sentFrames = ArrayList<String>()
        val ws = Proxy.newProxyInstance(
            WebSocket::class.java.classLoader,
            arrayOf(WebSocket::class.java),
        ) { _, method, args ->
            when (method.name) {
                "send" -> {
                    (args?.firstOrNull() as? String)?.let(sentFrames::add)
                    true
                }
                "close" -> true
                "queueSize" -> 0L
                else -> null
            }
        } as WebSocket
        val stageClass = OrcaClient::class.java.declaredClasses.first { it.simpleName == "Stage" }
        val readyStage = checkNotNull(stageClass.enumConstants).first { (it as Enum<*>).name == "READY" }
        OrcaClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.set(client, ws)
        OrcaClient::class.java.getDeclaredField("stage").apply { isAccessible = true }.set(client, readyStage)
        val replies = checkNotNull(OrcaClient::class.java.getDeclaredField("replies").apply { isAccessible = true }.get(client))
        return FakeReadyClient(client, hostKeys, replies, sentFrames)
    }

    private fun invokeOptNotificationSeq(raw: Any?): Long? {
        val json = object : JSONObject() {
            override fun opt(key: String?): Any? = if (key == "notificationSeq") raw else super.opt(key)
        }
        val method = Class.forName("dev.orcawatch.orca.NewsKt")
            .getDeclaredMethod("optNotificationSeq", JSONObject::class.java)
            .apply { isAccessible = true }
        return method.invoke(null, json) as Long?
    }
}
