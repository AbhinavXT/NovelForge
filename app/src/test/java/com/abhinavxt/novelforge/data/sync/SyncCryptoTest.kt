package com.abhinavxt.novelforge.data.sync

import android.app.Application
import com.abhinavxt.novelforge.data.sync.SyncCrypto.OpenResult
import com.google.gson.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

// Robolectric only for android.util.Base64 in FolderEnc; the crypto itself is plain JVM.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncCryptoTest {

    private val iter = 1000 // production uses FolderEnc.ITER_DEFAULT
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun pbkdf2_matchesRfc7914Vectors() {
        assertArrayEquals(
            hex("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783"),
            SyncCrypto.pbkdf2Sha256("passwd".toByteArray(), "salt".toByteArray(), 1, 64),
        )
        assertArrayEquals(
            hex("4ddcd8f60b98be21830cee5ef22701f9641a4418d04c0414aeff08876b34ab56a1d425a1225833549adb841b51c9b3176a272bdebba1d078478f62b397f33c8d"),
            SyncCrypto.pbkdf2Sha256("Password".toByteArray(), "NaCl".toByteArray(), 80000, 64),
        )
    }

    @Test
    fun pbkdf2_matchesJvmSecretKeyFactory() {
        val salt = ByteArray(16) { it.toByte() }
        for (len in listOf(32, 20, 70)) {
            val ref = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec("correct horse battery".toCharArray(), salt, 5000, len * 8)).encoded
            assertArrayEquals(ref, SyncCrypto.pbkdf2Sha256("correct horse battery".toByteArray(), salt, 5000, len))
        }
    }

    @Test
    fun deriveKek_normalisesUnicode() {
        val salt = SyncCrypto.newSalt()
        val composed = "café passphrase".toCharArray()
        val decomposed = "café passphrase".toCharArray()
        assertArrayEquals(SyncCrypto.deriveKek(composed, salt, iter), SyncCrypto.deriveKek(decomposed, salt, iter))
    }

    @Test
    fun wrapUnwrap_roundTrip_wrongPassphraseAndKeyId() {
        val salt = SyncCrypto.newSalt()
        val dk = SyncCrypto.newDataKey()
        val keyId = SyncCrypto.newKeyId()
        val kek = SyncCrypto.deriveKek("twelve chars+".toCharArray(), salt, iter)
        val wrap = SyncCrypto.wrap(kek, dk, keyId)
        assertEquals(SyncCrypto.WRAP_LEN, wrap.size)
        assertArrayEquals(dk, SyncCrypto.unwrap(kek, wrap, keyId))
        val wrong = SyncCrypto.deriveKek("another phrase!".toCharArray(), salt, iter)
        assertNull(SyncCrypto.unwrap(wrong, wrap, keyId))
        assertNull("keyId is in the AAD", SyncCrypto.unwrap(kek, wrap, SyncCrypto.newKeyId()))
        assertNull(SyncCrypto.unwrap(kek, wrap.copyOf(wrap.size - 1), keyId))
    }

    private val dk = SyncCrypto.newDataKey()
    private val keyId = SyncCrypto.newKeyId()
    private val plain = "gzip json bytes".repeat(20).toByteArray()

    private fun openOk(bytes: ByteArray, device: String = "dev-a") =
        (SyncCrypto.open(dk, keyId, device, bytes) as OpenResult.Ok).plain

    private fun assertCorrupt(bytes: ByteArray, device: String = "dev-a") {
        try {
            SyncCrypto.open(dk, keyId, device, bytes)
            fail("expected SyncFileCorruptException")
        } catch (e: SyncFileCorruptException) {
        }
    }

    @Test
    fun sealOpen_roundTrip_andFreshNonce() {
        val a = SyncCrypto.seal(dk, keyId, "dev-a", plain)
        assertEquals(49 + plain.size, a.size)
        assertArrayEquals(plain, openOk(a))
        assertTrue(!a.contentEquals(SyncCrypto.seal(dk, keyId, "dev-a", plain)))
        assertArrayEquals(ByteArray(0), openOk(SyncCrypto.seal(dk, keyId, "dev-a", ByteArray(0))))
    }

    @Test
    fun open_flippedBitInHeaderNonceBodyOrTag_isCorrupt() {
        val sealed = SyncCrypto.seal(dk, keyId, "dev-a", plain)
        // magic, version 0, nonce, body, tag (keyId bytes are covered by the KeyMismatch test)
        for (i in listOf(0, 4, 21, 33, 40, sealed.size - 1)) {
            val bad = sealed.copyOf().also { it[i] = if (i == 4) 0 else (it[i].toInt() xor 1).toByte() }
            assertCorrupt(bad)
        }
    }

    @Test
    fun open_renamedFile_isCorrupt() = assertCorrupt(SyncCrypto.seal(dk, keyId, "dev-a", plain), "dev-b")

    @Test
    fun open_truncatedOrNotAnEnvelope_isCorrupt() {
        val sealed = SyncCrypto.seal(dk, keyId, "dev-a", plain)
        assertCorrupt(sealed.copyOf(sealed.size - 1))
        assertCorrupt(sealed.copyOf(20))
        assertCorrupt(ByteArray(0))
        assertCorrupt("{\"plain\":true}".repeat(10).toByteArray())
    }

    @Test
    fun open_otherKeyId_isKeyMismatch_wrongKeyIsCorrupt_newerVersionReported() {
        val sealed = SyncCrypto.seal(dk, keyId, "dev-a", plain)
        assertTrue(SyncCrypto.open(dk, SyncCrypto.newKeyId(), "dev-a", sealed) is OpenResult.KeyMismatch)
        try {
            SyncCrypto.open(SyncCrypto.newDataKey(), keyId, "dev-a", sealed)
            fail()
        } catch (e: SyncFileCorruptException) {
        }
        val v2 = sealed.copyOf().also { it[4] = 2 }
        assertTrue(SyncCrypto.open(dk, keyId, "dev-a", v2) is OpenResult.NewerVersion)
    }

    private fun enc() = FolderEnc(1, "pbkdf2-sha256", 600_000, SyncCrypto.newSalt(), keyId, ByteArray(SyncCrypto.WRAP_LEN) { 7 })

    private fun parse(o: JsonObject) = FolderEnc.parse(o)

    @Test
    fun folderEnc_roundTrip() {
        val e = enc()
        val p = parse(e.toJson()) as FolderEnc.Parsed.Ok
        assertEquals(600_000, p.enc.iter)
        assertArrayEquals(e.salt, p.enc.salt)
        assertArrayEquals(e.keyId, p.enc.keyId)
        assertArrayEquals(e.wrap, p.enc.wrap)
        assertNotNull(p.enc)
    }

    @Test
    fun folderEnc_rejectsBadIterSaltAndUnknownKdfOrVersion() {
        fun mutate(f: JsonObject.() -> Unit) = parse(enc().toJson().also(f))
        assertTrue(mutate { addProperty("iter", 1) } is FolderEnc.Parsed.Invalid)
        assertTrue(mutate { addProperty("iter", 1_000_000_000) } is FolderEnc.Parsed.Invalid)
        assertTrue(mutate { addProperty("salt", "AAAA") } is FolderEnc.Parsed.Invalid)
        assertTrue(mutate { addProperty("keyId", "AAAA") } is FolderEnc.Parsed.Invalid)
        assertTrue(mutate { addProperty("wrap", "AAAA") } is FolderEnc.Parsed.Invalid)
        assertTrue(mutate { addProperty("salt", "!!not base64!!") } is FolderEnc.Parsed.Invalid)
        assertTrue(mutate { remove("wrap") } is FolderEnc.Parsed.Invalid)
        assertTrue(mutate { addProperty("kdf", "argon2id") } is FolderEnc.Parsed.Newer)
        assertTrue(mutate { addProperty("v", 2) } is FolderEnc.Parsed.Newer)
    }

    @Test
    fun passphraseMinimum() {
        assertTrue(!SyncCrypto.isValidPassphrase("12345678901".toCharArray()))
        assertTrue(SyncCrypto.isValidPassphrase("123456789012".toCharArray()))
    }

    @Test
    fun passphraseCountsCodePointsAfterTrim() {
        assertTrue(!SyncCrypto.isValidPassphrase("            ".toCharArray()))
        assertTrue(!SyncCrypto.isValidPassphrase("  12345678901  ".toCharArray()))
        val emoji = "\uD83D\uDE00"
        assertTrue(SyncCrypto.isValidPassphrase((emoji.repeat(11) + "a").toCharArray()))
        assertTrue(!SyncCrypto.isValidPassphrase(emoji.repeat(11).toCharArray()))
    }

    @Test
    fun parse_versionZeroAndHugeAreInvalid() {
        for (v in listOf("0", "-1", "4294967297", "1.5", "99999999999999999999")) {
            val r = parse(enc().toJson().also { it.add("v", com.google.gson.JsonParser.parseString(v)) })
            assertTrue("v=$v", r is FolderEnc.Parsed.Invalid)
        }
    }

    @Test
    fun unwrap_flippedBitInWrapFails() {
        val dk = SyncCrypto.newDataKey()
        val keyId = SyncCrypto.newKeyId()
        val kek = SyncCrypto.deriveKek("twelve chars+".toCharArray(), SyncCrypto.newSalt(), iter)
        val wrap = SyncCrypto.wrap(kek, dk, keyId)
        for (i in listOf(0, 12, wrap.size - 1)) {
            val bad = wrap.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i", SyncCrypto.unwrap(kek, bad, keyId))
        }
    }
}
