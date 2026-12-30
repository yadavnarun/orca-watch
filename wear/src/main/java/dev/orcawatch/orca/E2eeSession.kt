package dev.orcawatch.orca

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

class OrcaProtocolException(message: String) : Exception(message)

internal class SessionKeys(val toHost: ByteArray, val fromHost: ByteArray, val sessionId: ByteArray, val transcriptHash: ByteArray)

/**
 * The client side of Orca's encrypted channel, version 2, for one socket: straight to the computer,
 * or through the relay when [relayHostId] is given. Both sides must agree which.
 * Only AES-256-GCM is offered. Frames must arrive in order; each carries the next counter.
 */
class E2eeSession(private val hostPublicKey: ByteArray, private val relayHostId: String? = null) {
    private val clientKey = ClientKey.generate()
    private val clientNonce = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private var keys: SessionKeys? = null
    private var sent = 0L
    private var received = 0L

    init {
        if (hostPublicKey.size != 32 || hostPublicKey.all { it == 0.toByte() }) {
            throw OrcaProtocolException("Invalid host key")
        }
    }

    val transcriptHashB64: String get() = b64(checkNotNull(keys) { "No session yet" }.transcriptHash)

    fun hello(): String =
        JSONObject()
            .put("type", "e2ee_hello")
            .put("v", 2)
            .put("clientPublicKeyB64", b64(clientKey.publicKey))
            .put("clientNonceB64", b64(clientNonce))
            .put(
                "capabilities",
                JSONObject()
                    .put("framing", JSONArray(listOf(2)))
                    .put("payloadKinds", JSONArray(listOf("text", "binary")))
                    .put("ciphers", JSONArray(listOf(CIPHER))),
            )
            .put("context", context())
            .toString()

    /** Checks the host's answer against the key pinned at pairing, then derives this socket's keys. */
    fun acceptReady(text: String) {
        if (keys != null) throw OrcaProtocolException("Handshake already finished")
        val ready = JSONObject(text)
        val selection = ready.optJSONObject("selection")
        val valid = ready.optString("type") == "e2ee_ready" &&
            ready.opt("v") == 2 &&
            ready.optString("clientNonceB64") == b64(clientNonce) &&
            selection?.opt("framing") == 2 &&
            selection.optString("cipher") == CIPHER &&
            selection.optJSONArray("payloadKinds")?.toString() == """["text","binary"]""" &&
            ready.optJSONObject("context")?.let(::sameContext) == true
        if (!valid) throw OrcaProtocolException("This Orca version answered in a way the watch does not understand")
        val hostKey = unb64(ready.optString("desktopPublicKeyB64"))
        if (!MessageDigest.isEqual(hostKey, hostPublicKey)) {
            throw OrcaProtocolException("This is not the Orca the watch was paired with")
        }
        val hostNonce = unb64(ready.optString("desktopNonceB64"))
        if (hostNonce.size != 32) throw OrcaProtocolException("Orca sent a bad nonce")
        val transcript = transcript(clientKey.publicKey, clientNonce, hostKey, hostNonce, CIPHER, if (relayHostId == null) "direct" else "relay", relayHostId.orEmpty())
        val shared = try {
            clientKey.sharedKeyWith(hostKey)
        } catch (_: GeneralSecurityException) {
            throw OrcaProtocolException("Orca sent an invalid key")
        }
        keys = deriveKeys(shared, transcript, clientNonce, hostNonce)
    }

    private fun context() = JSONObject()
        .put("protocol", "orca-mobile-e2ee")
        .put("initiator", "mobile")
        .put("responder", "desktop")
        .put("transport", if (relayHostId == null) "direct" else "relay")
        .put("relayHostId", relayHostId)

    private fun sameContext(other: JSONObject): Boolean {
        val ours = context()
        return other.length() == ours.length() &&
            ours.keys().asSequence().all { other.has(it) && !other.isNull(it) && other.opt(it) == ours.get(it) }
    }

    fun sealText(text: String): String {
        val k = keys ?: throw OrcaProtocolException("No session yet")
        val counter = sent
        val iv = iv(k.sessionId, FROM_CLIENT, TEXT, counter)
        val sealed = try {
            cipher(Cipher.ENCRYPT_MODE, k.toHost, iv, header(k.sessionId, FROM_CLIENT, TEXT, counter))
                .doFinal(text.toByteArray(Charsets.UTF_8))
        } catch (_: GeneralSecurityException) {
            throw OrcaProtocolException("Message failed its security check")
        }
        sent++
        val tagAt = sealed.size - TAG_BYTES
        // Orca puts the tag before the ciphertext; Java puts it after.
        val wire = ByteArray(iv.size + sealed.size)
        System.arraycopy(iv, 0, wire, 0, iv.size)
        System.arraycopy(sealed, tagAt, wire, iv.size, TAG_BYTES)
        System.arraycopy(sealed, 0, wire, iv.size + TAG_BYTES, tagAt)
        return b64(wire)
    }

    fun openText(frameB64: String): String = String(open(unb64(frameB64), TEXT), Charsets.UTF_8)

    fun openBinary(frame: ByteArray): ByteArray = open(frame, BINARY)

    private fun open(frame: ByteArray, kind: Int): ByteArray {
        val k = keys ?: throw OrcaProtocolException("No session yet")
        val iv = iv(k.sessionId, FROM_HOST, kind, received)
        if (frame.size < iv.size + TAG_BYTES) throw OrcaProtocolException("Message arrived out of order")
        for (i in iv.indices) {
            if (frame[i] != iv[i]) throw OrcaProtocolException("Message arrived out of order")
        }
        val bodyAt = iv.size + TAG_BYTES
        val bodyLen = frame.size - bodyAt
        val javaOrder = ByteArray(frame.size - iv.size)
        System.arraycopy(frame, bodyAt, javaOrder, 0, bodyLen)
        System.arraycopy(frame, iv.size, javaOrder, bodyLen, TAG_BYTES)
        val plain = try {
            cipher(Cipher.DECRYPT_MODE, k.fromHost, iv, header(k.sessionId, FROM_HOST, kind, received))
                .doFinal(javaOrder)
        } catch (_: GeneralSecurityException) {
            throw OrcaProtocolException("Message failed its security check")
        }
        received++
        return plain
    }

    internal companion object {
        const val CIPHER = "aes-256-gcm"
        const val FROM_CLIENT = 0
        const val FROM_HOST = 1
        const val TEXT = 0
        const val BINARY = 1
        const val IV_BYTES = 12
        const val TAG_BYTES = 16

        /** Exact base64 character length produced by [sealText] for a plaintext of [utf8Bytes] bytes. */
        internal fun estimateSealedTextLength(utf8Bytes: Int): Int {
            require(utf8Bytes >= 0) { "utf8Bytes must be non-negative" }
            val wireBytes = IV_BYTES.toLong() + utf8Bytes.toLong() + TAG_BYTES.toLong()
            val encoded = ((wireBytes + 2L) / 3L) * 4L
            require(encoded <= Int.MAX_VALUE) { "sealed length overflows Int" }
            return encoded.toInt()
        }

        fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

        fun unb64(text: String): ByteArray =
            try {
                Base64.getDecoder().decode(text)
            } catch (_: IllegalArgumentException) {
                throw OrcaProtocolException("Orca sent unreadable data")
            }

        private fun header(sessionId: ByteArray, direction: Int, kind: Int, counter: Long): ByteArray =
            ByteBuffer.allocate(42).put(sessionId).put(direction.toByte()).put(kind.toByte()).putLong(counter).array()

        private fun iv(sessionId: ByteArray, direction: Int, kind: Int, counter: Long): ByteArray =
            ByteBuffer.allocate(IV_BYTES).put(sessionId[0]).put(sessionId[1]).put(2)
                .put(((direction shl 1) or kind).toByte()).putLong(counter).array()

        private fun cipher(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, iv))
                updateAAD(aad)
            }

        /** Everything both sides said in the open, so neither can be talked into different settings. */
        fun transcript(
            clientKey: ByteArray,
            clientNonce: ByteArray,
            hostKey: ByteArray,
            hostNonce: ByteArray,
            cipher: String?,
            transport: String,
            relayHostId: String,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            fun u32(n: Int) = ByteBuffer.allocate(4).putInt(n).array()
            fun field(name: String, value: ByteArray) {
                val label = name.toByteArray()
                out.write(u32(label.size))
                out.write(label)
                out.write(u32(value.size))
                out.write(value)
            }
            fun list(values: List<String>) =
                values.fold(u32(values.size)) { bytes, v -> bytes + u32(v.toByteArray().size) + v.toByteArray() }
            fun context(side: String) {
                field("$side.context.protocol", "orca-mobile-e2ee".toByteArray())
                field("$side.context.initiator", "mobile".toByteArray())
                field("$side.context.responder", "desktop".toByteArray())
                field("$side.context.transport", transport.toByteArray())
                field("$side.context.relay-host-id", relayHostId.toByteArray())
            }
            val kinds = list(listOf("text", "binary"))
            val up = "mobile-to-desktop"
            val down = "desktop-to-mobile"
            field("domain", "orca-mobile-e2ee/v2/transcript".toByteArray())
            field("$up.type", "e2ee_hello".toByteArray())
            field("$up.version", u32(2))
            field("$up.client-public-key", clientKey)
            field("$up.client-nonce", clientNonce)
            field("$up.capabilities.framing", u32(1) + u32(2))
            field("$up.capabilities.payload-kinds", kinds)
            if (cipher != null) field("$up.capabilities.ciphers", list(listOf(cipher)))
            context(up)
            field("$down.type", "e2ee_ready".toByteArray())
            field("$down.version", u32(2))
            field("$down.desktop-public-key", hostKey)
            field("$down.client-nonce-echo", clientNonce)
            field("$down.desktop-nonce", hostNonce)
            field("$down.selection.framing", u32(2))
            field("$down.selection.payload-kinds", kinds)
            if (cipher != null) field("$down.selection.cipher", cipher.toByteArray())
            context(down)
            return out.toByteArray()
        }

        fun deriveKeys(shared: ByteArray, transcript: ByteArray, clientNonce: ByteArray, hostNonce: ByteArray): SessionKeys {
            fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            fun hmac(key: ByteArray, data: ByteArray) =
                Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
            val hash = sha256(transcript)
            val salt = sha256("orca-mobile-e2ee/v2/salt\u0000".toByteArray() + clientNonce + hostNonce)
            val info = "orca-mobile-e2ee/v2/session\u0000".toByteArray() + hash
            // HKDF-SHA256, 96 bytes: three blocks.
            val prk = hmac(salt, shared)
            val first = hmac(prk, info + 1)
            val second = hmac(prk, first + info + 2)
            val third = hmac(prk, second + info + 3)
            return SessionKeys(toHost = first, fromHost = second, sessionId = third, transcriptHash = hash)
        }
    }
}
