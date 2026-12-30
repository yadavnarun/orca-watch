package dev.orcawatch.orca

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingOfferTest {
    private val rawKey = ByteArray(32) { 7 }
    private val key = Base64.getEncoder().encodeToString(rawKey)
    private val zeroKey = Base64.getEncoder().encodeToString(ByteArray(32))

    private fun link(json: String) = "orca://pair?code=" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    @Test
    fun readsALinkAndKeepsTheTokenOutOfText() {
        val offer = PairingOffer.parse(link("""{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"secret","publicKeyB64":"$key"}""") + "\n")
        assertEquals("ws://10.0.0.2:6768", offer.endpoint)
        assertEquals("secret", offer.deviceToken)
        assertArrayEquals(rawKey, offer.hostPublicKey)
        assertFalse(offer.toString().contains("secret"))
    }

    @Test
    fun atPreservesSecretAndKeyWhileRedactingToString() {
        val original = PairingOffer.parse(link("""{"v":2,"endpoint":"ws://10.0.0.2:6768","deviceToken":"top-secret","publicKeyB64":"$key"}"""))
        val moved = original.at("wss://relay.example.com:8443/ws")
        assertEquals("ws://10.0.0.2:6768", original.endpoint)
        assertEquals("wss://relay.example.com:8443/ws", moved.endpoint)
        assertEquals("top-secret", moved.deviceToken)
        assertArrayEquals(original.hostPublicKey, moved.hostPublicKey)
        assertEquals("PairingOffer(wss://relay.example.com:8443/ws)", moved.toString())
        assertFalse(moved.toString().contains("top-secret"))
    }

    @Test
    fun acceptsWssAndPaddedBase64Url() {
        val json = """{"v":2,"endpoint":"wss://orca.example.com/pair","deviceToken":"sec","publicKeyB64":"$key"}"""
        val padded = Base64.getUrlEncoder().encodeToString(json.toByteArray())
        assertTrue("Expected padding '=' in $padded", padded.endsWith("="))
        val offer = PairingOffer.parse("orca://pair?code=$padded")
        assertEquals("wss://orca.example.com/pair", offer.endpoint)
        assertEquals("sec", offer.deviceToken)
        assertArrayEquals(rawKey, offer.hostPublicKey)
    }

    @Test
    fun refusesBadLinks() {
        val bad = listOf(
            "https://example.com",
            "orca://pair?code=%%%",
            link("""{"v":3,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"file:///x","deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"AAAA"}"""),
        )
        for (case in bad) assertThrows(case, OrcaProtocolException::class.java) { PairingOffer.parse(case) }
    }

    @Test
    fun refusesEmptyCodeAndMissingOrWrongTypeJsonFields() {
        val bad = listOf(
            "",
            "   ",
            "orca://pair?code=",
            "orca://pair?code=   ",
            link("""[]"""),
            link("""null"""),
            link("""{"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s"}"""),
            link("""{"v":"2","endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2.0,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":true,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":null,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":123,"deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":true,"deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":null,"deviceToken":"s","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":123,"publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":false,"publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":null,"publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":123}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":[]}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":null}"""),
        )
        for (case in bad) assertThrows(case, OrcaProtocolException::class.java) { PairingOffer.parse(case) }
    }

    @Test
    fun refusesBlankTokenZeroKeyAndBadBase64() {
        val shortKey = Base64.getEncoder().encodeToString(ByteArray(31) { 1 })
        val longKey = Base64.getEncoder().encodeToString(ByteArray(33) { 1 })
        val bad = listOf(
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"   ","publicKeyB64":"$key"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$zeroKey"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$shortKey"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"$longKey"}"""),
            link("""{"v":2,"endpoint":"ws://a:1","deviceToken":"s","publicKeyB64":"not!valid!b64"}"""),
        )
        for (case in bad) assertThrows(case, OrcaProtocolException::class.java) { PairingOffer.parse(case) }
    }

    @Test
    fun refusesHostlessAndBadPortUris() {
        val badEndpoints = listOf(
            "",
            "   ",
            "ws://",
            "ws:///x",
            "wss://",
            "wss:///path",
            "ws://a:99999",
            "ws://a:0",
            "ws://a:-1",
            "ws://[bad",
            "http://a:1",
            "https://a:1",
        )
        for (endpoint in badEndpoints) {
            val case = link("""{"v":2,"endpoint":"$endpoint","deviceToken":"s","publicKeyB64":"$key"}""")
            assertThrows(endpoint, OrcaProtocolException::class.java) { PairingOffer.parse(case) }
        }
    }

    @Test
    fun refusesUserInfoAndFragmentEndpoints() {
        for (endpoint in listOf("ws://user:pass@127.0.0.1:1234", "ws://127.0.0.1:1234#frag")) {
            val case = link("""{"v":2,"endpoint":"$endpoint","deviceToken":"s","publicKeyB64":"$key"}""")
            assertThrows(endpoint, OrcaProtocolException::class.java) { PairingOffer.parse(case) }
        }
    }

    @Test
    fun acceptsUppercaseWssScheme() {
        val offer = PairingOffer.parse(
            link("""{"v":2,"endpoint":"WSS://orca.example.com/pair","deviceToken":"sec","publicKeyB64":"$key"}"""),
        )
        assertEquals("WSS://orca.example.com/pair", offer.endpoint)
        assertEquals("sec", offer.deviceToken)
        assertArrayEquals(rawKey, offer.hostPublicKey)
    }

    @Test
    fun defensivelyCopiesHostPublicKeyOnConstructionAndGet() {
        val callerKey = ByteArray(32) { it.toByte() }
        val expected = callerKey.copyOf()
        val offer = PairingOffer("ws://10.0.0.2:6768", "tok", callerKey)
        callerKey[0] = 0x55
        assertArrayEquals(expected, offer.hostPublicKey)

        val returned = offer.hostPublicKey
        returned[1] = 0x66
        assertArrayEquals(expected, offer.hostPublicKey)
    }
}
