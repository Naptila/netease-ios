package me.naptila.neteaseios.channel.net

import android.util.Base64
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object ChannelCrypto {
    private val secureRandom = SecureRandom()
    private val hexChars = "0123456789abcdef".toCharArray()
    private const val XXTEA_DELTA = 0x9E3779B9.toInt()

    // ── Digests & MAC ───────────────────────────────────────────────────

    fun md5Hex(input: String): String =
        md5Hex(input.toByteArray(StandardCharsets.UTF_8))

    fun md5Hex(bytes: ByteArray): String =
        digestHex("MD5", bytes)

    fun sha256Hex(input: String): String =
        sha256Hex(input.toByteArray(StandardCharsets.UTF_8))

    fun sha256Hex(bytes: ByteArray): String =
        digestHex("SHA-256", bytes)

    private fun digestHex(algo: String, bytes: ByteArray): String =
        bytesToHex(MessageDigest.getInstance(algo).digest(bytes))

    fun hmacSha256Base64(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return Base64.encodeToString(
            mac.doFinal(data.toByteArray(StandardCharsets.UTF_8)),
            Base64.NO_WRAP,
        )
    }

    fun hmacSha256Hex(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return bytesToHex(mac.doFinal(data.toByteArray(StandardCharsets.UTF_8)))
    }

    fun hmacSha1Base64(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA1"))
        return Base64.encodeToString(
            mac.doFinal(data.toByteArray(StandardCharsets.UTF_8)),
            Base64.NO_WRAP,
        )
    }

    // ── Symmetric Ciphers (AES-128-CBC & XXTEA) ─────────────────────────

    fun generateAes128Key(): ByteArray {
        val kg = KeyGenerator.getInstance("AES")
        kg.init(128)
        return kg.generateKey().encoded
    }

    fun aes128CbcEncrypt(
        plain: ByteArray,
        key: ByteArray,
        iv: ByteArray = key.copyOf(16),
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    fun aes128CbcDecrypt(
        cipherBytes: ByteArray,
        key: ByteArray,
        iv: ByteArray = key.copyOf(16),
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(cipherBytes)
    }

    fun aes128EcbEncrypt(plain: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(plain)
    }

    fun aes128EcbDecrypt(cipherBytes: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(cipherBytes)
    }

    fun aes128CtrCrypt(input: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(input)
    }

    fun xxteaEncrypt(data: ByteArray, key: ByteArray): ByteArray {
        require(key.size == 16) { "XXTEA requires a 16-byte key" }
        val n = data.size
        val paddedLen = ((n + 3) and -4) + 4
        val buf = ByteArray(paddedLen)
        System.arraycopy(data, 0, buf, 0, n)
        val v = bytesToIntArray(buf, paddedLen)
        val k = bytesToIntArray(key, 16)
        val words = v.size
        v[words - 1] = n
        val last = words - 1
        var z = v[last]
        var rounds = 52 / words + 6
        var sum = 0
        while (rounds-- > 0) {
            sum += XXTEA_DELTA
            val e = (sum ushr 2) and 3
            for (p in 0 until last) {
                val y = v[p + 1]
                z = ((((z ushr 5) xor (y shl 2)) + ((y ushr 3) xor (z shl 4))) xor
                    ((y xor sum) + (z xor k[(p and 3) xor e]))) + v[p]
                v[p] = z
            }
            val y = v[0]
            z = ((((z ushr 5) xor (y shl 2)) + ((y ushr 3) xor (z shl 4))) xor
                ((y xor sum) + (z xor k[(last and 3) xor e]))) + v[last]
            v[last] = z
        }
        return intArrayToBytes(v, words shl 2)
    }

    fun xxteaDecrypt(data: ByteArray, key: ByteArray): ByteArray? {
        if (data.isEmpty() || (data.size and 3) != 0 || key.size != 16) return null
        val v = bytesToIntArray(data, data.size)
        val k = bytesToIntArray(key, 16)
        val words = v.size
        if (words < 2) return null
        val last = words - 1
        var y = v[0]
        var sum = (52 / words + 6) * XXTEA_DELTA
        while (sum != 0) {
            val e = (sum ushr 2) and 3
            for (p in last downTo 1) {
                val z = v[p - 1]
                y = v[p] - (((y xor sum) + (z xor k[(p and 3) xor e])) xor
                    (((z ushr 5) xor (y shl 2)) + ((y ushr 3) xor (z shl 4))))
                v[p] = y
            }
            val z = v[last]
            y = v[0] - (((y xor sum) + (z xor k[e])) xor
                (((z ushr 5) xor (y shl 2)) + ((y ushr 3) xor (z shl 4))))
            v[0] = y
            sum -= XXTEA_DELTA
        }
        val outLen = v[last]
        if (outLen < 0 || outLen > (words shl 2)) return null
        return intArrayToBytes(v, outLen)
    }

    // ── Asymmetric Ciphers (RSA/ECB/PKCS1Padding) ───────────────────────

    fun rsaPkcs1v15Encrypt(data: ByteArray, spkiBase64: String): ByteArray {
        val der = Base64.decode(spkiBase64, Base64.DEFAULT)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return cipher.doFinal(data)
    }

    fun rsaOaepSha1Encrypt(data: ByteArray, spkiBase64: String): ByteArray {
        val der = Base64.decode(spkiBase64, Base64.DEFAULT)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return cipher.doFinal(data)
    }

    fun rsaPkcs1v15EncryptModExp(
        data: ByteArray,
        modulusHex: String,
        exponentHex: String = "10001",
    ): ByteArray {
        val spec = RSAPublicKeySpec(BigInteger(modulusHex, 16), BigInteger(exponentHex, 16))
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(spec) as RSAPublicKey
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return cipher.doFinal(data)
    }

    // ── Random & Hex Utilities ──────────────────────────────────────────

    fun randomInt(bound: Int): Int = secureRandom.nextInt(bound)

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { secureRandom.nextBytes(it) }

    fun randomHex(charsCount: Int): String {
        val bytes = randomBytes((charsCount + 1) / 2)
        return bytesToHex(bytes).take(charsCount)
    }

    fun randomDigits(count: Int): String {
        val sb = StringBuilder(count)
        repeat(count) {
            sb.append(secureRandom.nextInt(10))
        }
        return sb.toString()
    }

    fun bytesToHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(out)
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex length: ${clean.length}" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex character at index ${i * 2}" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun bytesToIntArray(data: ByteArray, length: Int): IntArray {
        val out = IntArray(((length + 3) and -4) ushr 2)
        for (i in 0 until length) {
            val idx = i ushr 2
            out[idx] = out[idx] or ((data[i].toInt() and 0xFF) shl ((i and 3) shl 3))
        }
        return out
    }

    private fun intArrayToBytes(arr: IntArray, length: Int): ByteArray {
        val out = ByteArray(length)
        val limit = minOf(arr.size shl 2, length)
        for (i in 0 until limit) {
            out[i] = ((arr[i ushr 2] ushr ((i and 3) shl 3)) and 0xFF).toByte()
        }
        return out
    }
}
