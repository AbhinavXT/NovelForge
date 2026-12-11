package com.abhinavxt.novelforge.data.sync

import android.util.Base64
import com.google.gson.JsonObject
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The `enc` object of sync.json (design section 3). Byte fields are raw; JSON carries them as Base64. */
class FolderEnc(
    val v: Int,
    val kdf: String,
    val iter: Int,
    val salt: ByteArray,
    val keyId: ByteArray,
    val wrap: ByteArray,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        addProperty("v", v)
        addProperty("kdf", kdf)
        addProperty("iter", iter)
        addProperty("salt", b64(salt))
        addProperty("keyId", b64(keyId))
        addProperty("wrap", b64(wrap))
    }

    sealed class Parsed {
        data class Ok(val enc: FolderEnc) : Parsed()
        /** Unknown `v` or `kdf`: a newer app wrote it (maps to ServerFormatTooNew). */
        object Newer : Parsed()
        /** Missing fields, bad Base64, wrong lengths or iteration count out of range. */
        object Invalid : Parsed()
    }

    companion object {
        const val VERSION = 1
        const val KDF = "pbkdf2-sha256"
        const val ITER_DEFAULT = 600_000
        const val ITER_MIN = 100_000
        const val ITER_MAX = 10_000_000

        fun parse(o: JsonObject): Parsed = try {
            // BigDecimal so huge values can't wrap through asInt (4294967297 would read as 1).
            val vBig = o.get("v").asBigDecimal
            val kdf = o.get("kdf").asString
            if (vBig < java.math.BigDecimal.ONE || vBig > java.math.BigDecimal(Int.MAX_VALUE) || vBig.stripTrailingZeros().scale() > 0) Parsed.Invalid
            else if (vBig != java.math.BigDecimal(VERSION) || kdf != KDF) Parsed.Newer else {
                val v = VERSION
                val iter = o.get("iter").asInt
                val salt = unb64(o.get("salt").asString)
                val keyId = unb64(o.get("keyId").asString)
                val wrap = unb64(o.get("wrap").asString)
                if (iter !in ITER_MIN..ITER_MAX || salt.size != SyncCrypto.SALT_LEN ||
                    keyId.size != SyncCrypto.KEY_ID_LEN || wrap.size != SyncCrypto.WRAP_LEN
                ) Parsed.Invalid else Parsed.Ok(FolderEnc(v, kdf, iter, salt, keyId, wrap))
            }
        } catch (e: Exception) {
            Parsed.Invalid
        }

        private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
        private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
    }
}

/** Key derivation, data-key wrapping and the device-file envelope (design sections 3 and 4). No logging of key material. */
object SyncCrypto {
    const val MIN_PASSPHRASE_CHARS = 12
    const val SALT_LEN = 16
    const val KEY_ID_LEN = 16
    const val KEY_LEN = 32
    private const val NONCE_LEN = 12
    private const val TAG_BYTES = 16
    const val WRAP_LEN = NONCE_LEN + KEY_LEN + TAG_BYTES
    private const val ENVELOPE_VERSION = 1
    private val MAGIC = "NFE1".toByteArray(Charsets.US_ASCII)
    private const val HEADER_LEN = 4 + 1 + KEY_ID_LEN + NONCE_LEN
    private val WRAP_AAD_PREFIX = "NFK1".toByteArray(Charsets.US_ASCII)
    private val rng = SecureRandom()

    sealed class OpenResult {
        class Ok(val plain: ByteArray) : OpenResult()
        /** Sealed under another data key (reset elsewhere). */
        object KeyMismatch : OpenResult()
        /** Envelope version newer than this app understands. */
        object NewerVersion : OpenResult()
    }

    fun isValidPassphrase(pass: CharArray): Boolean = 
        Normalizer.normalize(String(pass), Normalizer.Form.NFC).trim().let {
            it.codePointCount(0, it.length) >= MIN_PASSPHRASE_CHARS
        }

    fun newDataKey(): ByteArray = random(KEY_LEN)
    fun newKeyId(): ByteArray = random(KEY_ID_LEN)
    fun newSalt(): ByteArray = random(SALT_LEN)
    private fun random(n: Int) = ByteArray(n).also { rng.nextBytes(it) }

    /** PBKDF2-HMAC-SHA256 over javax.crypto.Mac, because SecretKeyFactory's variant needs API 26 (minSdk 24). */
    fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iter: Int, len: Int = KEY_LEN): ByteArray {
        require(password.isNotEmpty() && iter >= 1 && len >= 1)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        val out = ByteArray(len)
        var pos = 0
        var block = 1
        while (pos < len) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (i in 1 until iter) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            val n = minOf(t.size, len - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            block++
        }
        return out
    }

    /** KEK from a passphrase: UTF-8 of the NFC-normalised text. Wipes the intermediate bytes. */
    fun deriveKek(pass: CharArray, salt: ByteArray, iter: Int): ByteArray {
        val bytes = Normalizer.normalize(String(pass), Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        try {
            return pbkdf2Sha256(bytes, salt, iter)
        } finally {
            bytes.fill(0)
        }
    }

    /** nonce(12) || AES-GCM(KEK, DK) || tag, with AAD "NFK1" || keyId. */
    fun wrap(kek: ByteArray, dk: ByteArray, keyId: ByteArray): ByteArray {
        require(dk.size == KEY_LEN && keyId.size == KEY_ID_LEN)
        val nonce = random(NONCE_LEN)
        return nonce + gcm(Cipher.ENCRYPT_MODE, kek, nonce, WRAP_AAD_PREFIX + keyId, dk)
    }

    /** The data key, or null when the passphrase (KEK) or keyId is wrong. Touches no device file. */
    fun unwrap(kek: ByteArray, wrap: ByteArray, keyId: ByteArray): ByteArray? {
        if (wrap.size != WRAP_LEN) return null
        return try {
            gcm(Cipher.DECRYPT_MODE, kek, wrap.copyOfRange(0, NONCE_LEN), WRAP_AAD_PREFIX + keyId, wrap.copyOfRange(NONCE_LEN, wrap.size))
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    /** Envelope: "NFE1" | version | keyId | nonce | GCM(DK, plain)+tag; AAD = header || UTF-8 deviceId. */
    fun seal(dk: ByteArray, keyId: ByteArray, deviceId: String, plain: ByteArray): ByteArray {
        require(keyId.size == KEY_ID_LEN)
        val header = MAGIC + byteArrayOf(ENVELOPE_VERSION.toByte()) + keyId + random(NONCE_LEN)
        val nonce = header.copyOfRange(HEADER_LEN - NONCE_LEN, HEADER_LEN)
        return header + gcm(Cipher.ENCRYPT_MODE, dk, nonce, header + deviceId.toByteArray(Charsets.UTF_8), plain)
    }

    /** Throws [SyncFileCorruptException] for a bad magic, short file or failed tag. */
    fun open(dk: ByteArray, expectedKeyId: ByteArray, deviceId: String, bytes: ByteArray): OpenResult {
        if (bytes.size < HEADER_LEN + TAG_BYTES || !bytes.copyOfRange(0, 4).contentEquals(MAGIC)) {
            throw SyncFileCorruptException("not an encrypted sync file")
        }
        if (bytes[4].toInt() and 0xFF > ENVELOPE_VERSION) return OpenResult.NewerVersion
        if (bytes[4].toInt() != ENVELOPE_VERSION) throw SyncFileCorruptException("bad envelope version")
        if (!MessageDigest.isEqual(bytes.copyOfRange(5, 5 + KEY_ID_LEN), expectedKeyId)) return OpenResult.KeyMismatch
        val header = bytes.copyOfRange(0, HEADER_LEN)
        return try {
            OpenResult.Ok(gcm(Cipher.DECRYPT_MODE, dk, header.copyOfRange(HEADER_LEN - NONCE_LEN, HEADER_LEN),
                header + deviceId.toByteArray(Charsets.UTF_8), bytes.copyOfRange(HEADER_LEN, bytes.size)))
        } catch (e: GeneralSecurityException) {
            throw SyncFileCorruptException("encrypted file failed authentication", e)
        }
    }

    private fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        c.updateAAD(aad)
        return c.doFinal(data)
    }
}
