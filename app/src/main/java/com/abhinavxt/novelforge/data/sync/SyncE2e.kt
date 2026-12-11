package com.abhinavxt.novelforge.data.sync

import android.util.Base64
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Result of an encryption flow. [Stopped] carries the outcome the UI already knows how to show. */
sealed class E2eResult {
    /** [sync] is the sync that ran after the change (null when none ran). */
    data class Done(val sync: SyncOutcome? = null) : E2eResult()
    data class Stopped(val outcome: SyncOutcome) : E2eResult()
    object WeakPassphrase : E2eResult()
    /** Join: nothing was written. */
    object WrongPassphrase : E2eResult()
    /** Enable: another device encrypted the folder first; join instead. */
    object AlreadyEncrypted : E2eResult()
    /** Join: the folder is not encrypted. */
    object NotEncrypted : E2eResult()
}

/**
 * The encryption flows (docs/state/E2E_SYNC_DESIGN.md section 6). Each holds the sync mutex, runs key
 * derivation on [Dispatchers.Default], wipes the passphrase array it is given and every KEK, and never
 * logs key material. A header that does not match ([FolderEnc.Parsed.Newer], a key mismatch) is never a
 * reason to re-key, wipe or delete: it only stops the flow.
 */
class SyncE2e(
    private val engine: SyncEngine,
    private val dav: WebDavClient,
    private val settings: SyncSettings,
    private val now: () -> Long = System::currentTimeMillis,
    /** Iteration count written by enable, reset and change (tests lower it). */
    private val iter: Int = FolderEnc.ITER_DEFAULT,
) {
    private sealed class Folder {
        class Stop(val outcome: SyncOutcome) : Folder()
        object Missing : Folder()
        class Plain(val created: Long, val seen: Seen) : Folder()
        class Enc(val enc: FolderEnc, val created: Long, val seen: Seen) : Folder()
    }

    /** What a flow read of sync.json: its ETag (may be absent or weak) and its exact bytes. */
    private class Seen(val etag: String?, val raw: ByteArray)

    /** The folder's enc, our data key (caller wipes it) and the sync.json read with them. */
    private data class Own(val enc: FolderEnc, val created: Long, val dk: ByteArray, val seen: Seen)

    suspend fun enable(pass: CharArray): E2eResult = flow(pass) {
        if (!SyncCrypto.isValidPassphrase(pass)) return@flow E2eResult.WeakPassphrase
        when (settings.e2eState) {
            E2eState.ON, E2eState.DISABLING -> return@flow failed("Encryption is already on")
            E2eState.ENABLING -> {
                // A half-finished enable: if the folder already holds our key, finish it; else start over.
                when (val f = readFolder()) {
                    is Folder.Stop -> return@flow E2eResult.Stopped(f.outcome)
                    is Folder.Enc -> if (settings.keyId == b64(f.enc.keyId) && settings.dataKey != null) {
                        settings.e2eState = E2eState.ON
                        val o = engine.syncLocked()
                        return@flow if (o is SyncOutcome.Success) E2eResult.Done(o) else E2eResult.Stopped(o)
                    }
                    else -> {}
                }
                clearKey()
            }
            E2eState.OFF -> {}
        }
        // The merged state of every readable device must be in our file before it is encrypted.
        val first = engine.syncLocked()
        if (first !is SyncOutcome.Success) return@flow E2eResult.Stopped(first)
        val created = when (val f = readFolder()) {
            is Folder.Plain -> f.created
            is Folder.Enc -> return@flow E2eResult.AlreadyEncrypted
            is Folder.Stop -> return@flow E2eResult.Stopped(f.outcome)
            Folder.Missing -> return@flow failed("The server folder is missing")
        }
        val (dk, enc) = newEnc(pass)
        try {
            settings.e2eState = E2eState.ENABLING
            settings.storeKey(dk, b64(enc.keyId))
            settings.resetSyncCaches()
        } finally { dk.fill(0) }
        // Another device may have won the race while we derived the key.
        val seen = when (val f = readFolder()) {
            is Folder.Plain -> f.seen
            is Folder.Enc -> { clearKey(); return@flow E2eResult.AlreadyEncrypted }
            else -> { clearKey(); return@flow failed("The server folder changed, try again") }
        }
        try {
            writeMeta(created, enc, seen)
        } catch (e: WebDavException) {
            if (e.status != 412) throw e
            // Lost the race between the read and the write: nothing of ours is on the server.
            clearKey()
            return@flow if (readFolder() is Folder.Enc) E2eResult.AlreadyEncrypted else failed("The server folder changed, try again")
        }
        val o = engine.syncLocked()
        if (o is SyncOutcome.Success) settings.e2eState = E2eState.ON
        // Not Success: state stays ENABLING over an encrypted folder with our key; the next sync treats it as ON.
        if (o is SyncOutcome.Success) E2eResult.Done(o) else E2eResult.Stopped(o)
    }

    suspend fun join(pass: CharArray): E2eResult = flow(pass) {
        // Also from DISABLING: a turn-off that the folder outran (re-keyed elsewhere) can only end by joining.
        val wasDisabling = settings.e2eState == E2eState.DISABLING
        val f = readFolder()
        val enc = when (f) {
            is Folder.Enc -> f.enc
            is Folder.Stop -> return@flow E2eResult.Stopped(f.outcome)
            else -> return@flow E2eResult.NotEncrypted
        }
        val dk = unlock(pass, enc) ?: return@flow E2eResult.WrongPassphrase
        try {
            settings.storeKey(dk, b64(enc.keyId))
            settings.e2eState = E2eState.ON
            settings.resetSyncCaches()
            settings.lastNeed = null
        } finally { dk.fill(0) }
        // The plaintext copy an interrupted turn-off published has no business next to encrypted files.
        if (wasDisabling) deleteQuietly("${settings.deviceId}$PLAIN_SUFFIX")
        E2eResult.Done(engine.syncLocked())
    }

    /** Re-wraps the same data key under a new passphrase; device files are untouched. */
    suspend fun changePassphrase(newPass: CharArray): E2eResult = flow(newPass) {
        if (!SyncCrypto.isValidPassphrase(newPass)) return@flow E2eResult.WeakPassphrase
        // After a join/enable whose sync failed our file is absent. Syncing would seal it with whatever key we hold,
        // so first require proof from the folder (a peer file that opens with the key), then sync, then verify.
        if (dav.get("$DEVICES/${settings.deviceId}$ENC_SUFFIX", null, SyncFileCodec.MAX_COMPRESSED_BYTES) == DavGet.Missing) {
            val f = readFolder()
            val held = settings.dataKey
            if (f is Folder.Enc && held != null && settings.keyId == b64(f.enc.keyId)) {
                val proven = try { peerFileOpens(held, f.enc.keyId) } finally { held.fill(0) }
                if (!proven) return@flow E2eResult.Stopped(SyncOutcome.PassphraseNeeded(keyChanged = false))
                val first = engine.syncLocked()
                if (first !is SyncOutcome.Success) return@flow E2eResult.Stopped(first)
            } else held?.fill(0)
        }
        val own = ownKeyedFolder(verify = true) ?: return@flow lastStop
        val (enc, created, dk) = own
        try {
            val salt = SyncCrypto.newSalt()
            val kek = kekOf(newPass, salt, iter)
            val wrap = try { SyncCrypto.wrap(kek, dk, enc.keyId) } finally { kek.fill(0) }
            writeMeta(created, FolderEnc(FolderEnc.VERSION, FolderEnc.KDF, iter, salt, enc.keyId, wrap), own.seen)
        } finally { dk.fill(0) }
        E2eResult.Done()
    }

    /** New data key and key id. Other devices must enter the passphrase again; their old files are removed. */
    suspend fun resetKey(pass: CharArray): E2eResult = flow(pass) {
        if (!SyncCrypto.isValidPassphrase(pass)) return@flow E2eResult.WeakPassphrase
        // Our file first holds everything the other devices had.
        val first = engine.syncLocked()
        if (first !is SyncOutcome.Success) return@flow E2eResult.Stopped(first)
        val own = ownKeyedFolder(verify = true) ?: return@flow lastStop
        own.dk.fill(0)
        val created = own.created
        val (dk, enc) = newEnc(pass)
        try {
            // sync.json first: a crash before the local store leaves this device asking for the passphrase.
            writeMeta(created, enc, own.seen)
            settings.storeKey(dk, b64(enc.keyId))
            settings.e2eState = E2eState.ON
            settings.resetSyncCaches()
        } finally { dk.fill(0) }
        val ownName = "${settings.deviceId}$ENC_SUFFIX"
        for (e in dav.list(DEVICES)) {
            if (!e.isCollection && e.name.endsWith(ENC_SUFFIX) && e.name != ownName) deleteQuietly(e.name)
        }
        val o = engine.syncLocked()
        if (o is SyncOutcome.Success) E2eResult.Done(o) else E2eResult.Stopped(o)
    }

    /** Back to plaintext sync. Resumes a turn-off that was interrupted (state DISABLING). */
    suspend fun turnOff(): E2eResult = flow(null) {
        val st = settings.e2eState
        if (st != E2eState.ON && st != E2eState.DISABLING) return@flow failed("Encryption is not on")
        when (val f = readFolder()) {
            is Folder.Stop -> return@flow E2eResult.Stopped(f.outcome)
            // We never see a plain folder as our own doing unless a turn-off was under way.
            is Folder.Plain -> return@flow if (st == E2eState.DISABLING) {
                finishOff(); E2eResult.Done()
            } else E2eResult.Stopped(SyncOutcome.EncryptionTurnedOffElsewhere)
            Folder.Missing -> return@flow E2eResult.Stopped(
                if (st == E2eState.DISABLING) SyncOutcome.EncryptionChangeInterrupted else SyncOutcome.EncryptionTurnedOffElsewhere,
            )
            is Folder.Enc -> {}
        }
        val own = ownKeyedFolder() ?: return@flow lastStop
        val (enc, created, dk) = own
        try {
            val o = engine.syncLocked()
            if (o !is SyncOutcome.Success) return@flow E2eResult.Stopped(o)
            // Our own file, decrypted, is the merged state: publish exactly that as plaintext.
            val id = settings.deviceId
            val got = dav.get("$DEVICES/$id$ENC_SUFFIX", null, SyncFileCodec.MAX_COMPRESSED_BYTES) as? DavGet.Body
                ?: return@flow failed("Could not read this device's file")
            val plain = (SyncCrypto.open(dk, enc.keyId, id, got.bytes) as? SyncCrypto.OpenResult.Ok)?.plain
                ?: return@flow failed("This device's file could not be read")
            // Never leave our plaintext next to an encrypted folder: check first, and undo if the claim fails.
            requireUnchanged(own.seen)
            settings.e2eState = E2eState.DISABLING
            engine.upload(id, PLAIN_SUFFIX, plain)
            try {
                writeMeta(created, null, own.seen)
            } catch (e: WebDavException) {
                // Another device turned encryption off first: the folder is plain, so our copy belongs there.
                val plainNow = try { readFolder() is Folder.Plain } catch (_: IOException) { false } catch (_: WebDavException) { false }
                if (!plainNow) {
                    deleteQuietly("$id$PLAIN_SUFFIX")
                    throw e
                }
                // The winner's sync may have removed our copy as stray; put it back.
                engine.upload(id, PLAIN_SUFFIX, plain)
                // Re-enabled meanwhile? Then our plaintext has no place there and finishOff must not run.
                val stillPlain = try { readFolder() is Folder.Plain } catch (_: IOException) { false } catch (_: WebDavException) { false }
                if (!stillPlain) {
                    deleteQuietly("$id$PLAIN_SUFFIX")
                    return@flow E2eResult.Stopped(SyncOutcome.EncryptionChangeInterrupted)
                }
            }
        } finally { dk.fill(0) }
        finishOff()
        E2eResult.Done()
    }

    /**
     * Leaves encryption on this device without touching the server: for a folder that is plain (turned
     * off elsewhere, or an enable that never reached sync.json). Refuses while the folder is encrypted.
     */
    suspend fun dropKey(): E2eResult = flow(null) {
        when (val f = readFolder()) {
            is Folder.Stop -> E2eResult.Stopped(f.outcome)
            is Folder.Enc -> failed("The folder is encrypted")
            else -> {
                // An interrupted turn-off may have left our encrypted file behind: it is of no use to anyone now.
                if (f is Folder.Plain && settings.e2eState == E2eState.DISABLING) {
                    dav.delete("$DEVICES/${settings.deviceId}$ENC_SUFFIX")
                }
                clearKey(); E2eResult.Done()
            }
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    private var lastStop: E2eResult = E2eResult.Done()

    /** The folder's enc, its created time and our data key, when we hold the key it is wrapped for. Else sets [lastStop]. */
    private suspend fun ownKeyedFolder(verify: Boolean = false): Own? {
        val f = readFolder()
        val e = when (f) {
            is Folder.Enc -> f
            is Folder.Stop -> { lastStop = E2eResult.Stopped(f.outcome); return null }
            else -> { lastStop = E2eResult.Stopped(SyncOutcome.EncryptionTurnedOffElsewhere); return null }
        }
        val dk = settings.dataKey
        val kid = settings.keyId
        if (dk == null || kid == null) { lastStop = E2eResult.Stopped(SyncOutcome.PassphraseNeeded()); return null }
        if (kid != b64(e.enc.keyId)) {
            dk.fill(0)
            lastStop = E2eResult.Stopped(SyncOutcome.PassphraseNeeded(keyChanged = true)); return null
        }
        // Never wrap a key that does not open our own file.
        if (verify && !engine.ownKeyOpens(settings.deviceId, dk, e.enc.keyId)) {
            dk.fill(0)
            lastStop = E2eResult.Stopped(SyncOutcome.PassphraseNeeded(keyChanged = true)); return null
        }
        return Own(e.enc, e.created, dk, e.seen)
    }

    /** True when some peer file opens with [dk] and no peer file belongs to another key. Absent peers prove nothing. */
    private suspend fun peerFileOpens(dk: ByteArray, keyId: ByteArray): Boolean {
        val ownName = "${settings.deviceId}$ENC_SUFFIX"
        var proven = false
        for (e in dav.list(DEVICES)) {
            if (e.isCollection || !e.name.endsWith(ENC_SUFFIX) || e.name == ownName || e.name.contains(".tmp-")) continue
            val g = dav.get("$DEVICES/${e.name}", null, SyncFileCodec.MAX_COMPRESSED_BYTES) as? DavGet.Body ?: continue
            try {
                when (SyncCrypto.open(dk, keyId, e.name.removeSuffix(ENC_SUFFIX), g.bytes)) {
                    is SyncCrypto.OpenResult.Ok -> proven = true
                    SyncCrypto.OpenResult.KeyMismatch -> return false
                    SyncCrypto.OpenResult.NewerVersion -> {}
                }
            } catch (_: SyncFileCorruptException) {}
        }
        return proven
    }

    private fun failed(msg: String) = E2eResult.Stopped(SyncOutcome.Failed(msg))

    /** Common frame: mutex, error mapping like the engine, passphrase wiped at the end. */
    private suspend fun flow(pass: CharArray?, block: suspend () -> E2eResult): E2eResult {
        try {
            if (!settings.isConfigured) return E2eResult.Stopped(SyncOutcome.NotConfigured)
            return try {
                engine.exclusive { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WebDavException) {
                E2eResult.Stopped(
                    when (e.status) {
                        401, 403 -> SyncOutcome.AuthFailed
                        // sync.json changed under us (conditional write refused): nothing was overwritten.
                        412 -> SyncOutcome.Failed("The server folder changed, try again")
                        else -> SyncOutcome.ServerError(e.status)
                    },
                )
            } catch (e: IOException) {
                E2eResult.Stopped(SyncOutcome.ServerUnreachable("Could not reach the server (${e.javaClass.simpleName})"))
            } catch (e: Exception) {
                failed("Encryption change failed (${e.javaClass.simpleName})")
            }
        } finally {
            pass?.fill('\u0000')
        }
    }

    private fun clearKey() {
        settings.clearKey()
        settings.e2eState = E2eState.OFF
        settings.lastNeed = null
        settings.resetSyncCaches()
    }

    private suspend fun finishOff() {
        // Not quiet: a failure leaves state DISABLING so turnOff() can be run again.
        for (e in dav.list(DEVICES)) {
            if (!e.isCollection && e.name.endsWith(ENC_SUFFIX)) dav.delete("$DEVICES/${e.name}")
        }
        clearKey()
    }

    private suspend fun deleteQuietly(name: String) {
        try { dav.delete("$DEVICES/$name") } catch (_: IOException) {} catch (_: WebDavException) {}
    }

    private suspend fun kekOf(pass: CharArray, salt: ByteArray, iter: Int): ByteArray =
        withContext(Dispatchers.Default) { SyncCrypto.deriveKek(pass, salt, iter) }

    /** The data key the passphrase unwraps, or null. Never returns without wiping the KEK. */
    private suspend fun unlock(pass: CharArray, enc: FolderEnc): ByteArray? {
        val kek = kekOf(pass, enc.salt, enc.iter)
        return try { SyncCrypto.unwrap(kek, enc.wrap, enc.keyId) } finally { kek.fill(0) }
    }

    /** A new data key (caller wipes it) and the FolderEnc that wraps it. */
    private suspend fun newEnc(pass: CharArray): Pair<ByteArray, FolderEnc> {
        val dk = SyncCrypto.newDataKey()
        val keyId = SyncCrypto.newKeyId()
        val salt = SyncCrypto.newSalt()
        val kek = kekOf(pass, salt, iter)
        try {
            return dk to FolderEnc(FolderEnc.VERSION, FolderEnc.KDF, iter, salt, keyId, SyncCrypto.wrap(kek, dk, keyId))
        } finally { kek.fill(0) }
    }

    private suspend fun readFolder(): Folder {
        val stopBad = Folder.Stop(SyncOutcome.Failed("The server's sync.json cannot be read"))
        return when (val g = dav.get("$ROOT/sync.json", null, 1024L * 1024)) {
            DavGet.Missing -> Folder.Missing
            DavGet.TooLarge -> stopBad
            DavGet.NotModified -> Folder.Stop(SyncOutcome.Failed("The server answered unexpectedly, try again"))
            is DavGet.Body -> {
                val meta = runCatching { JsonParser.parseString(String(g.bytes, Charsets.UTF_8)).asJsonObject }.getOrNull()
                val format = runCatching { meta!!.get("format").asInt }.getOrNull() ?: return stopBad
                val created = runCatching { meta!!.get("created").asLong }.getOrDefault(now())
                if (format > SyncFormat.FOLDER_MAX) return Folder.Stop(SyncOutcome.ServerFormatTooNew(format))
                val enc = meta!!.get("enc")
                if (format < 2 && (enc == null || enc.isJsonNull)) return Folder.Plain(created, Seen(g.etag, g.bytes))
                if (enc == null || !enc.isJsonObject) return Folder.Stop(SyncOutcome.ServerFormatTooNew(format))
                when (val p = FolderEnc.parse(enc.asJsonObject)) {
                    is FolderEnc.Parsed.Ok -> Folder.Enc(p.enc, created, Seen(g.etag, g.bytes))
                    FolderEnc.Parsed.Newer -> Folder.Stop(SyncOutcome.ServerFormatTooNew(format))
                    FolderEnc.Parsed.Invalid -> stopBad
                }
            }
        }
    }

    /** Throws a 412 unless the server's sync.json still has the bytes [seen] read. */
    private suspend fun requireUnchanged(seen: Seen) {
        val g = dav.get("$ROOT/sync.json", null, 1024L * 1024) as? DavGet.Body
        if (g == null || !g.bytes.contentEquals(seen.raw)) throw WebDavException(412, "sync.json changed")
    }

    /**
     * Conditional on the strong ETag we read. A weak ETag, none, or one the server rewrites (gzip) cannot
     * be matched, so the condition is replaced by "the bytes are still what we read".
     */
    private suspend fun writeMeta(created: Long, enc: FolderEnc?, seen: Seen) {
        val meta = JsonObject().apply {
            addProperty("format", if (enc != null) 2 else SyncFormat.CURRENT)
            addProperty("created", created)
            add("enc", enc?.toJson() ?: JsonNull.INSTANCE)
        }
        val body = meta.toString().toByteArray(Charsets.UTF_8)
        val strong = seen.etag?.takeIf { !it.startsWith("W/") }
        if (strong != null) {
            try {
                dav.put("$ROOT/sync.json", body, "application/json", ifMatch = strong); return
            } catch (e: WebDavException) {
                if (e.status != 412) throw e
            }
        }
        // shortcut: a writer slipping in between this check and the PUT is not caught, only possible without a usable ETag.
        requireUnchanged(seen)
        dav.put("$ROOT/sync.json", body, "application/json")
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    private companion object {
        const val ROOT = "NovelForge"
        const val DEVICES = "NovelForge/devices"
        const val ENC_SUFFIX = ".nfe"
        const val PLAIN_SUFFIX = ".json.gz"
    }
}
