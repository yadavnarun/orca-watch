package dev.orcawatch.orca

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class E2eeSessionTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun filled(value: Int) = ByteArray(32) { value.toByte() }

    private fun readyJson(
        hostKey: ByteArray,
        clientNonceB64: String,
        hostNonce: ByteArray = filled(9),
        relayHostId: String? = null,
    ): JSONObject = JSONObject()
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
                .put("transport", if (relayHostId == null) "direct" else "relay")
                .apply { if (relayHostId != null) put("relayHostId", relayHostId) },
        )

    private fun establish(relayHostId: String? = null): Pair<E2eeSession, SessionKeys> {
        val host = ClientKey.generate()
        val session = E2eeSession(host.publicKey, relayHostId)
        val hello = JSONObject(session.hello())
        val clientPub = E2eeSession.unb64(hello.getString("clientPublicKeyB64"))
        val clientNonceB64 = hello.getString("clientNonceB64")
        val clientNonce = E2eeSession.unb64(clientNonceB64)
        val hostNonce = filled(42)
        val ready = readyJson(host.publicKey, clientNonceB64, hostNonce, relayHostId)
        session.acceptReady(ready.toString())
        val transcript = E2eeSession.transcript(
            clientPub,
            clientNonce,
            host.publicKey,
            hostNonce,
            E2eeSession.CIPHER,
            if (relayHostId == null) "direct" else "relay",
            relayHostId.orEmpty(),
        )
        val hostKeys = E2eeSession.deriveKeys(host.sharedKeyWith(clientPub), transcript, clientNonce, hostNonce)
        return session to hostKeys
    }

    private fun header(sessionId: ByteArray, direction: Int, kind: Int, counter: Long): ByteArray =
        ByteBuffer.allocate(42).put(sessionId).put(direction.toByte()).put(kind.toByte()).putLong(counter).array()

    private fun iv(sessionId: ByteArray, direction: Int, kind: Int, counter: Long): ByteArray =
        ByteBuffer.allocate(12).put(sessionId[0]).put(sessionId[1]).put(2)
            .put(((direction shl 1) or kind).toByte()).putLong(counter).array()

    private fun sealFromHost(keys: SessionKeys, kind: Int, counter: Long, plain: ByteArray): ByteArray {
        val frameIv = iv(keys.sessionId, E2eeSession.FROM_HOST, kind, counter)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.fromHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, frameIv))
            updateAAD(header(keys.sessionId, E2eeSession.FROM_HOST, kind, counter))
        }
        val sealed = cipher.doFinal(plain)
        val tagAt = sealed.size - E2eeSession.TAG_BYTES
        return frameIv + sealed.copyOfRange(tagAt, sealed.size) + sealed.copyOf(tagAt)
    }

    private fun openFromClient(keys: SessionKeys, frameB64: String, counter: Long): String {
        val frame = E2eeSession.unb64(frameB64)
        val frameIv = iv(keys.sessionId, E2eeSession.FROM_CLIENT, E2eeSession.TEXT, counter)
        val bodyAt = frameIv.size + E2eeSession.TAG_BYTES
        val javaOrder = frame.copyOfRange(bodyAt, frame.size) + frame.copyOfRange(frameIv.size, bodyAt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.toHost, "AES"), GCMParameterSpec(E2eeSession.TAG_BYTES * 8, frameIv))
            updateAAD(header(keys.sessionId, E2eeSession.FROM_CLIENT, E2eeSession.TEXT, counter))
        }
        return String(cipher.doFinal(javaOrder))
    }

    /** Expected values are Orca's own, from its MOBILE_E2EE_V2_VECTOR. */
    @Test
    fun derivesTheSameKeysAsOrca() {
        val transcript = E2eeSession.transcript(filled(1), filled(2), filled(3), filled(4), null, "relay", "AbCdEf0123_-xyZ9")
        val keys = E2eeSession.deriveKeys(filled(5), transcript, filled(2), filled(4))
        assertEquals(1347, transcript.size)
        assertEquals("ca6385f8bbf64a223fdd59587bfb67e2373891ce9e6d85ab41df8b7a20a168e3", hex(keys.transcriptHash))
        assertEquals("df17ff534df77fd3a30999f4e6200c8fcedefbb15d369301ca62c3cdfea9559a", hex(keys.toHost))
        assertEquals("71365fcf8212a6d63caf909ee28de3c8f689682ef298a374136055e0ab1cde4a", hex(keys.fromHost))
        assertEquals("339ae1f2bdff63481857d2813c2f19dd1f5aa4824705d5e5daeb25dae7b9196e", hex(keys.sessionId))
    }

    /** Vector from the NaCl paper: raw X25519 result to first key. */
    @Test
    fun hsalsa20MatchesNaCl() {
        val shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        val bytes = shared.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertEquals("1b27556473e985d462cd51197a9a46c76009549eac6474f206c4ee0844f68389", hex(hsalsa20(bytes)))
    }

    @Test
    fun initRejectsWrongSizeAndAllZeroHostKeys() {
        for (bad in listOf(ByteArray(0), ByteArray(31) { 1 }, ByteArray(33) { 1 }, ByteArray(32))) {
            assertThrows(OrcaProtocolException::class.java) { E2eeSession(bad) }
        }
    }

    @Test
    fun helloMatchesDirectAndRelayStructure() {
        val host = ClientKey.generate()
        val direct = JSONObject(E2eeSession(host.publicKey).hello())
        assertEquals("e2ee_hello", direct.getString("type"))
        assertEquals(2, direct.getInt("v"))
        assertEquals(32, E2eeSession.unb64(direct.getString("clientPublicKeyB64")).size)
        assertEquals(32, E2eeSession.unb64(direct.getString("clientNonceB64")).size)
        val caps = direct.getJSONObject("capabilities")
        assertEquals("[2]", caps.getJSONArray("framing").toString())
        assertEquals("""["text","binary"]""", caps.getJSONArray("payloadKinds").toString())
        assertEquals("""["aes-256-gcm"]""", caps.getJSONArray("ciphers").toString())
        val directCtx = direct.getJSONObject("context")
        assertEquals(4, directCtx.length())
        assertEquals("orca-mobile-e2ee", directCtx.getString("protocol"))
        assertEquals("mobile", directCtx.getString("initiator"))
        assertEquals("desktop", directCtx.getString("responder"))
        assertEquals("direct", directCtx.getString("transport"))
        assertFalse(directCtx.has("relayHostId"))

        val relay = JSONObject(E2eeSession(host.publicKey, "host-123").hello())
        val relayCtx = relay.getJSONObject("context")
        assertEquals(5, relayCtx.length())
        assertEquals("relay", relayCtx.getString("transport"))
        assertEquals("host-123", relayCtx.getString("relayHostId"))
    }

    @Test
    fun acceptReadyMatchesHostTranscriptForDirectAndRelay() {
        val (directSession, directKeys) = establish(relayHostId = null)
        assertEquals(E2eeSession.b64(directKeys.transcriptHash), directSession.transcriptHashB64)

        val (relaySession, relayKeys) = establish(relayHostId = "AbCdEf0123_-xyZ9")
        assertEquals(E2eeSession.b64(relayKeys.transcriptHash), relaySession.transcriptHashB64)
    }

    @Test
    fun acceptReadyRejectsInvalidResponsesAndDoubleCall() {
        val host = ClientKey.generate()
        val otherHost = ClientKey.generate()

        fun newSession(relayHostId: String? = null): Pair<E2eeSession, JSONObject> {
            val s = E2eeSession(host.publicKey, relayHostId)
            val nonceB64 = JSONObject(s.hello()).getString("clientNonceB64")
            return s to readyJson(host.publicKey, nonceB64, relayHostId = relayHostId)
        }

        val mutators: List<Pair<String, (JSONObject) -> Unit>> = listOf(
            "bad type" to { it.put("type", "e2ee_nope") },
            "bad v" to { it.put("v", 1) },
            "bad client nonce" to { it.put("clientNonceB64", E2eeSession.b64(filled(77))) },
            "bad cipher" to { it.getJSONObject("selection").put("cipher", "chacha20-poly1305") },
            "bad framing" to { it.getJSONObject("selection").put("framing", 1) },
            "bad payloadKinds" to { it.getJSONObject("selection").put("payloadKinds", JSONArray(listOf("text"))) },
            "wrong transport" to { it.getJSONObject("context").put("transport", "relay") },
            "extra context key" to { it.getJSONObject("context").put("extra", "x") },
            "missing context key" to { it.getJSONObject("context").remove("responder") },
            "non-string context value" to { it.getJSONObject("context").put("protocol", 123) },
            "wrong pinned key" to { it.put("desktopPublicKeyB64", E2eeSession.b64(otherHost.publicKey)) },
            "all-zero desktop key" to { it.put("desktopPublicKeyB64", E2eeSession.b64(ByteArray(32))) },
            "short desktop nonce" to { it.put("desktopNonceB64", E2eeSession.b64(ByteArray(31) { 1 })) },
            "long desktop nonce" to { it.put("desktopNonceB64", E2eeSession.b64(ByteArray(33) { 1 })) },
        )
        for ((name, mutate) in mutators) {
            val (s, ready) = newSession()
            mutate(ready)
            assertThrows(name, OrcaProtocolException::class.java) { s.acceptReady(ready.toString()) }
        }

        val (emptyRelay, emptyRelayReady) = newSession(relayHostId = "")
        emptyRelayReady.getJSONObject("context").put("relayHostId", JSONObject.NULL)
        assertThrows("null relayHostId", OrcaProtocolException::class.java) { emptyRelay.acceptReady(emptyRelayReady.toString()) }

        val (accepted, validReady) = newSession()
        accepted.acceptReady(validReady.toString())
        assertThrows("double acceptReady", OrcaProtocolException::class.java) { accepted.acceptReady(validReady.toString()) }
    }

    @Test
    fun sealAndOpenRoundTripAcrossCounters() {
        val (session, hostKeys) = establish()
        val messages = listOf("", "hello", "héllo 🌍 日本語")
        for ((i, message) in messages.withIndex()) {
            assertEquals(message, openFromClient(hostKeys, session.sealText(message), i.toLong()))
        }

        val text0 = E2eeSession.b64(sealFromHost(hostKeys, E2eeSession.TEXT, 0, "".toByteArray()))
        val bin1Data = ByteArray(256) { it.toByte() }
        val bin1 = sealFromHost(hostKeys, E2eeSession.BINARY, 1, bin1Data)
        val text2 = E2eeSession.b64(sealFromHost(hostKeys, E2eeSession.TEXT, 2, "héllo 🌍".toByteArray()))
        val bin3 = sealFromHost(hostKeys, E2eeSession.BINARY, 3, ByteArray(0))

        assertEquals("", session.openText(text0))
        assertArrayEquals(bin1Data, session.openBinary(bin1))
        assertEquals("héllo 🌍", session.openText(text2))
        assertArrayEquals(ByteArray(0), session.openBinary(bin3))
    }

    @Test
    fun openRejectsOutOfOrderReplayWrongKindTruncatedAndTamperedFrames() {
        val (session, hostKeys) = establish()
        val text0 = sealFromHost(hostKeys, E2eeSession.TEXT, 0, "first".toByteArray())
        val bin1 = sealFromHost(hostKeys, E2eeSession.BINARY, 1, byteArrayOf(1, 2, 3))
        val text1 = sealFromHost(hostKeys, E2eeSession.TEXT, 1, "second".toByteArray())
        val text2 = sealFromHost(hostKeys, E2eeSession.TEXT, 2, "third".toByteArray())

        assertEquals("first", session.openText(E2eeSession.b64(text0)))
        assertThrows("replay", OrcaProtocolException::class.java) { session.openText(E2eeSession.b64(text0)) }
        assertThrows("out of order", OrcaProtocolException::class.java) { session.openText(E2eeSession.b64(text2)) }
        assertThrows("wrong kind binary->text", OrcaProtocolException::class.java) { session.openText(E2eeSession.b64(bin1)) }
        assertThrows("wrong kind text->binary", OrcaProtocolException::class.java) { session.openBinary(text1) }
        assertThrows("empty", OrcaProtocolException::class.java) { session.openBinary(ByteArray(0)) }
        assertThrows("truncated iv", OrcaProtocolException::class.java) { session.openBinary(text1.copyOf(11)) }
        assertThrows("truncated tag", OrcaProtocolException::class.java) { session.openBinary(text1.copyOf(12 + E2eeSession.TAG_BYTES - 1)) }

        val badTag = text1.copyOf().also { it[12] = (it[12].toInt() xor 1).toByte() }
        assertThrows("tampered tag", OrcaProtocolException::class.java) { session.openText(E2eeSession.b64(badTag)) }

        val badBody = text1.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        assertThrows("tampered body", OrcaProtocolException::class.java) { session.openText(E2eeSession.b64(badBody)) }

        // None of the rejected frames advanced the receive counter.
        assertEquals("second", session.openText(E2eeSession.b64(text1)))
    }

    @Test
    fun sealAndOpenBeforeHandshakeThrowOrcaProtocolException() {
        val session = E2eeSession(ClientKey.generate().publicKey)
        assertThrows(OrcaProtocolException::class.java) { session.sealText("hi") }
        assertThrows(OrcaProtocolException::class.java) { session.openText(E2eeSession.b64(ByteArray(32))) }
        assertThrows(OrcaProtocolException::class.java) { session.openBinary(ByteArray(32)) }
    }
}
