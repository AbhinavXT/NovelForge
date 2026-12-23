package com.abhinavxt.novelforge.data.audiobook

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.database.AudiobookDao
import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.data.epub.BookFileAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

class AudiobookRepository(
    private val dao: AudiobookDao,
    private val context: Context,
    // Seams so tests can observe grant handling without a real document provider.
    private val hold: (Uri) -> Boolean = { BookFileAccess.hold(context, it) },
    private val release: (Uri) -> Unit = { BookFileAccess.release(context, it) },
    private val listFolder: (Uri) -> List<Pair<String, Uri>> = { AudiobookSource.listFolder(context, it) },
    private val displayName: (Uri) -> String? = { AudiobookSource.displayName(context, it) },
) {

    companion object {
        // AudiobookDao.observeImported hardcodes 'imported'; keep it in step with this.
        const val ORIGIN_IMPORTED = "imported"
        const val ORIGIN_GENERATED = "generated"

        /** Id of the Audio-tab entry for a novel's audiobook export; one entry per novel however often it is exported. */
        fun idForExport(novelId: String): String = idFor("novelforge-export:$novelId")

        fun idFor(rootUri: String): String =
            MessageDigest.getInstance("SHA-1").digest(rootUri.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }

    fun observeImported(): Flow<List<AudiobookEntity>> = dao.observeImported()

    suspend fun get(id: String): AudiobookEntity? = dao.get(id)

    suspend fun addFile(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val wasStored = dao.get(idFor(uri.toString())) != null
            if (!hold(uri)) {
                throw UserFacingException(
                    "Could not keep access to this file. Try adding its folder instead."
                )
            }
            releaseUnlessStored(uri, wasStored) {
                val name = displayName(uri)
                if (name != null && !AudiobookSource.isAudioFile(name)) {
                    throw UserFacingException("This doesn't look like an audio file.")
                }
                val (title, author) = readTags(uri)
                store(
                    uri.toString(), isFolder = false, ORIGIN_IMPORTED,
                    title ?: AudiobookSource.titleFromFileName(name ?: "Audiobook"), author
                )
            }
        }.recoverUi()
    }

    suspend fun addFolder(treeUri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val wasStored = dao.get(idFor(treeUri.toString())) != null
            if (!hold(treeUri)) {
                throw UserFacingException(
                    "Could not keep access to this folder. Remove an old library folder or book and try again."
                )
            }
            releaseUnlessStored(treeUri, wasStored) {
                if (listFolder(treeUri).isEmpty()) {
                    throw UserFacingException("This folder has no audio files.")
                }
                val folderName = DocumentsContract.getTreeDocumentId(treeUri)
                    .substringAfterLast('/').substringAfterLast(':').ifBlank { "Audiobook" }
                store(treeUri.toString(), isFolder = true, ORIGIN_IMPORTED, folderName, null)
            }
        }.recoverUi()
    }

    /** Frees a grant taken for a failed add, unless a stored book already relies on it. */
    private suspend fun <T> releaseUnlessStored(uri: Uri, wasStored: Boolean, block: suspend () -> T): T =
        try {
            block()
        } catch (e: Throwable) {
            if (!wasStored) release(uri)
            throw e
        }

    suspend fun openGenerated(pathOrFolder: String, isFolder: Boolean): String =
        store(pathOrFolder, isFolder, ORIGIN_GENERATED, AudiobookSource.titleFromFileName(File(pathOrFolder).name), null)

    /** The parts the novel's export entry holds now, or null when it has none. */
    suspend fun exportParts(novelId: String): AudiobookSource.PartsRoot? =
        dao.get(idForExport(novelId))?.takeIf { it.rootUri.startsWith(AudiobookSource.PARTS_PREFIX) }
            ?.let { AudiobookSource.readParts(it.rootUri) }

    /**
     * Puts a finished export in the Audio tab as an imported book (so the existing list and player handle it).
     * The entry is a parts book: one track per file, carrying the audio [fingerprint] of the edition it holds.
     * Re-registering the same novel updates the entry; the resume position survives while its track still exists.
     */
    suspend fun registerExport(
        novelId: String, title: String, author: String?, parts: List<AudiobookSource.Part>, fingerprint: String?,
        voice: String? = null
    ): String? {
        if (parts.isEmpty()) return null
        val id = idForExport(novelId)
        val old = dao.get(id)
        val uris = parts.map { it.uri }
        val fresh = AudiobookEntity(
            id = id, title = title, author = author?.takeIf { it.isNotBlank() },
            rootUri = AudiobookSource.partsRoot(AudiobookSource.PartsRoot(fingerprint, parts, novelId, voice)), isFolder = true,
            origin = ORIGIN_IMPORTED, trackUri = null, addedAt = System.currentTimeMillis()
        )
        val keep = old?.trackUri != null && old.trackUri in uris
        dao.upsert(
            if (old == null) fresh else fresh.copy(
                trackUri = if (keep) old.trackUri else null, positionMs = if (keep) old.positionMs else 0,
                speed = old.speed, addedAt = old.addedAt, lastPlayedAt = old.lastPlayedAt
            )
        )
        return id
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        val book = dao.get(id)
        dao.delete(id)
        if (book != null && book.origin == ORIGIN_IMPORTED && !book.rootUri.startsWith(AudiobookSource.PARTS_PREFIX)) {
            release(Uri.parse(book.rootUri))
        }
    }

    /** Never throws: a book removed mid-play just has no row to update. */
    suspend fun savePosition(id: String, trackUri: String?, positionMs: Long, speed: Float) {
        try {
            dao.savePosition(id, trackUri, positionMs, speed, System.currentTimeMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Row gone or DB closing: nothing to save.
        }
    }

    /** Re-adding a known book keeps its resume position, speed and last-played time. */
    private suspend fun store(rootUri: String, isFolder: Boolean, origin: String, title: String, author: String?): String {
        val id = idFor(rootUri)
        val fresh = AudiobookEntity(
            id = id, title = title, author = author, rootUri = rootUri, isFolder = isFolder,
            origin = origin, trackUri = null, addedAt = System.currentTimeMillis()
        )
        val old = dao.get(id)
        dao.upsert(
            if (old == null) fresh else fresh.copy(
                trackUri = old.trackUri, positionMs = old.positionMs, speed = old.speed,
                addedAt = old.addedAt, lastPlayedAt = old.lastPlayedAt
            )
        )
        return id
    }

    private fun readTags(uri: Uri): Pair<String?, String?> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } to
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null to null
        } finally {
            runCatching { r.release() }
        }
    }

    private fun <T> Result<T>.recoverUi(): Result<T> = onFailure {
        if (it is kotlinx.coroutines.CancellationException) throw it
    }.let { r ->
        r.exceptionOrNull()?.takeIf { it !is UserFacingException }
            ?.let { Result.failure(UserFacingException("Couldn't add this audiobook.", it)) } ?: r
    }
}
