package dev.orcawatch.orca

import java.math.BigInteger
import java.security.InvalidKeyException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/** One connection's Curve25519 key. The platform does the curve maths. */
class ClientKey private constructor(private val privateKey: PrivateKey, val publicKey: ByteArray) {

    /** Same bytes as NaCl's `box.before`: HSalsa20 over the raw X25519 result. */
    fun sharedKeyWith(peerPublicKey: ByteArray): ByteArray {
        require(peerPublicKey.size == KEY_BYTES) { "Orca's public key must be 32 bytes" }
        val peer = KeyFactory.getInstance("XDH").generatePublic(X509EncodedKeySpec(X25519_PREFIX + peerPublicKey))
        val agreement = KeyAgreement.getInstance("XDH")
        agreement.init(privateKey)
        agreement.doPhase(peer, true)
        val secret = agreement.generateSecret()
        return try {
            if (secret.all { it == 0.toByte() }) throw InvalidKeyException("Low-order peer key")
            hsalsa20(secret)
        } finally {
            secret.fill(0)
        }
    }

    companion object {
        private const val KEY_BYTES = 32

        /** Fixed X.509 header before a raw X25519 public key. */
        private val X25519_PREFIX = BigInteger("302a300506032b656e032100", 16).toByteArray()

        fun generate(): ClientKey {
            val pair = KeyPairGenerator.getInstance("XDH").generateKeyPair()
            return ClientKey(pair.private, pair.public.encoded.takeLast(KEY_BYTES).toByteArray())
        }
    }
}

/** HSalsa20 with an all-zero input block, the step NaCl adds after X25519. */
internal fun hsalsa20(key: ByteArray): ByteArray {
    require(key.size == 32)
    fun word(at: Int) =
        (key[at].toInt() and 255) or ((key[at + 1].toInt() and 255) shl 8) or
            ((key[at + 2].toInt() and 255) shl 16) or ((key[at + 3].toInt() and 255) shl 24)
    val x = IntArray(16)
    x[0] = 0x61707865
    x[5] = 0x3320646e
    x[10] = 0x79622d32
    x[15] = 0x6b206574
    for (i in 0 until 4) {
        x[1 + i] = word(i * 4)
        x[11 + i] = word(16 + i * 4)
    }
    fun quarter(a: Int, b: Int, c: Int, d: Int) {
        x[b] = x[b] xor (x[a] + x[d]).rotateLeft(7)
        x[c] = x[c] xor (x[b] + x[a]).rotateLeft(9)
        x[d] = x[d] xor (x[c] + x[b]).rotateLeft(13)
        x[a] = x[a] xor (x[d] + x[c]).rotateLeft(18)
    }
    repeat(10) {
        quarter(0, 4, 8, 12)
        quarter(5, 9, 13, 1)
        quarter(10, 14, 2, 6)
        quarter(15, 3, 7, 11)
        quarter(0, 1, 2, 3)
        quarter(5, 6, 7, 4)
        quarter(10, 11, 8, 9)
        quarter(15, 12, 13, 14)
    }
    val out = ByteArray(32)
    intArrayOf(0, 5, 10, 15, 6, 7, 8, 9).forEachIndexed { i, at ->
        for (b in 0 until 4) out[i * 4 + b] = (x[at] ushr (8 * b)).toByte()
    }
    return out
}
