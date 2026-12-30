package dev.orcawatch.orca

import java.net.URI
import java.util.Base64
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** What an `orca://pair?code=…` link carries. [deviceToken] is a secret: never log or show it. */
class PairingOffer(val endpoint: String, val deviceToken: String, hostPublicKey: ByteArray) {
    private val keyBytes = hostPublicKey.copyOf()
    val hostPublicKey: ByteArray get() = keyBytes.copyOf()

    /** The same computer and secret at another address. */
    fun at(endpoint: String) = PairingOffer(endpoint, deviceToken, keyBytes.copyOf())

    override fun toString() = "PairingOffer($endpoint)"

    companion object {
        private const val MAX_LINK_LENGTH = 128 * 1024
        private const val MAX_DEVICE_TOKEN_LENGTH = 512
        private val CANONICAL_PUBLIC_KEY_B64 = Regex("^[A-Za-z0-9+/]{43}=$")

        fun parse(link: String): PairingOffer {
            val trimmed = link.trim()
            if (trimmed.length > MAX_LINK_LENGTH) throw OrcaProtocolException("This pairing link is too large")
            val code = trimmed.removePrefix("orca://pair?code=")
            if (code == trimmed || code.isEmpty()) throw OrcaProtocolException("That is not an Orca pairing link")
            try {
                val json = JSONObject(String(decodePairingCode(code), Charsets.UTF_8))
                val version = json.opt("v") as? Int
                    ?: throw OrcaProtocolException("This pairing link is incomplete")
                if (version != 2) throw OrcaProtocolException("This pairing link is from an unsupported Orca version")
                if (json.opt("scope") == "runtime") {
                    throw OrcaProtocolException("This pairing link is not supported on the watch")
                }
                val endpoint = json.opt("endpoint") as? String
                    ?: throw OrcaProtocolException("This pairing link is incomplete")
                val uri = URI(endpoint)
                val host = uri.host
                if (
                    uri.scheme?.lowercase(Locale.ROOT) !in setOf("ws", "wss") ||
                    host.isNullOrBlank() ||
                    '%' in host ||
                    isUnspecifiedHost(host) ||
                    uri.rawUserInfo != null ||
                    uri.rawFragment != null ||
                    (uri.port != -1 && uri.port !in 1..65535)
                ) {
                    throw OrcaProtocolException("This pairing link has a bad address")
                }
                val deviceToken = json.opt("deviceToken") as? String
                    ?: throw OrcaProtocolException("This pairing link is incomplete")
                if (deviceToken.isBlank() || deviceToken.length > MAX_DEVICE_TOKEN_LENGTH) {
                    throw OrcaProtocolException("This pairing link is incomplete")
                }
                val publicKeyB64 = json.opt("publicKeyB64") as? String
                    ?: throw OrcaProtocolException("This pairing link is incomplete")
                if (!CANONICAL_PUBLIC_KEY_B64.matches(publicKeyB64)) {
                    throw OrcaProtocolException("This pairing link has a bad key")
                }
                val key = Base64.getDecoder().decode(publicKeyB64)
                if (
                    key.size != 32 ||
                    key.all { it == 0.toByte() } ||
                    Base64.getEncoder().encodeToString(key) != publicKeyB64
                ) {
                    throw OrcaProtocolException("This pairing link has a bad key")
                }
                return PairingOffer(endpoint, deviceToken, key)
            } catch (_: JSONException) {
                throw OrcaProtocolException("This pairing link is incomplete")
            } catch (_: IllegalArgumentException) {
                throw OrcaProtocolException("This pairing link is incomplete")
            } catch (_: java.net.URISyntaxException) {
                throw OrcaProtocolException("This pairing link has a bad address")
            }
        }

        private fun decodePairingCode(code: String): ByteArray {
            val eqAt = code.indexOf('=')
            val unpadded = if (eqAt == -1) {
                code
            } else {
                val padLen = code.length - eqAt
                if (eqAt == 0 || padLen > 2 || (eqAt + padLen) % 4 != 0) {
                    throw OrcaProtocolException("This pairing link is incomplete")
                }
                for (i in eqAt until code.length) {
                    if (code[i] != '=') throw OrcaProtocolException("This pairing link is incomplete")
                }
                code.substring(0, eqAt)
            }
            if (unpadded.isEmpty() || unpadded.length % 4 == 1) {
                throw OrcaProtocolException("This pairing link is incomplete")
            }
            for (ch in unpadded) {
                val ok = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_'
                if (!ok) throw OrcaProtocolException("This pairing link is incomplete")
            }
            val decoded = Base64.getUrlDecoder().decode(unpadded)
            if (Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) != unpadded) {
                throw OrcaProtocolException("This pairing link is incomplete")
            }
            return decoded
        }

        private fun isUnspecifiedHost(host: String): Boolean {
            val bare = if (host.startsWith('[') && host.endsWith(']')) {
                host.substring(1, host.length - 1)
            } else {
                host
            }.lowercase(Locale.ROOT)
            if (bare == "0.0.0.0" || bare == "::" || bare == "::ffff:0.0.0.0") return true
            if (':' in bare && bare.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) {
                val bytes = parseIpv6Bytes(bare) ?: return false
                val allZero = bytes.all { it == 0.toByte() }
                val v4MappedZero = (0 until 10).all { bytes[it] == 0.toByte() } &&
                    bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte() &&
                    (12 until 16).all { bytes[it] == 0.toByte() }
                return allZero || v4MappedZero
            }
            return false
        }

        private fun parseIpv6Bytes(text: String): ByteArray? {
            val doubleColon = text.indexOf("::")
            if (doubleColon != -1 && text.indexOf("::", doubleColon + 2) != -1) return null
            fun parsePart(part: String, allowIpv4Tail: Boolean): List<Int>? {
                if (part.isEmpty()) return emptyList()
                val tokens = part.split(':')
                val out = ArrayList<Int>(tokens.size + 1)
                for (idx in tokens.indices) {
                    val tok = tokens[idx]
                    if ('.' in tok) {
                        if (!allowIpv4Tail || idx != tokens.lastIndex) return null
                        val octets = tok.split('.')
                        if (octets.size != 4) return null
                        val v = octets.map { o ->
                            if (o.isEmpty() || !o.all { it in '0'..'9' }) return null
                            o.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
                        }
                        out.add((v[0] shl 8) or v[1])
                        out.add((v[2] shl 8) or v[3])
                    } else {
                        if (tok.isEmpty() || tok.length > 4) return null
                        out.add(tok.toIntOrNull(16) ?: return null)
                    }
                }
                return out
            }
            val groups = if (doubleColon == -1) {
                parsePart(text, allowIpv4Tail = true)?.takeIf { it.size == 8 } ?: return null
            } else {
                val left = parsePart(text.substring(0, doubleColon), allowIpv4Tail = false) ?: return null
                val right = parsePart(text.substring(doubleColon + 2), allowIpv4Tail = true) ?: return null
                val missing = 8 - left.size - right.size
                if (missing < 1) return null
                buildList(8) {
                    addAll(left)
                    repeat(missing) { add(0) }
                    addAll(right)
                }
            }
            return ByteArray(16).also { bytes ->
                for (i in 0 until 8) {
                    bytes[i * 2] = (groups[i] ushr 8).toByte()
                    bytes[i * 2 + 1] = groups[i].toByte()
                }
            }
        }
    }
}
