package com.abhinavxt.novelforge.data.audiobook

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.database.AudiobookDao
import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.data.epub.BookFileAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

class AudiobookRepository(private val dao: AudiobookDao, private val context: Context) {

    companion object {
        // AudiobookDao.observeImported hardcodes 'imported'; keep it in step with this.
        const val ORIGIN_IMPORTED = "imported"
        const val ORIGIN_GENERATED = "generated"

        fun idFor(rootUri: String): String =
            MessageDigest.getInstance("SHA-1").digest(rootUri.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }

    fun observeImported(): Flow<List<AudiobookEntity>> = dao.observeImported()

    suspend fun get(id: String): AudiobookEntity? = dao.get(id)

    suspend fun addFile(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!BookFileAccess.hold(context, uri)) {
                throw UserFacingException(
                    "Could not keep access to this file. Try adding its folder instead."
                )
            }
            val name = AudiobookSource.displayName(context, uri)
            if (name != null && !AudiobookSource.isAudioFile(name)) {
                throw UserFacingException("This doesn't look like an audio file.")
            }
            val (title, author) = readTags(uri)
            store(
                uri.toString(), isFolder = false, ORIGIN_IMPORTED,
                title ?: AudiobookSource.titleFromFileName(name ?: "Audiobook"), author
            )
        }.recoverUi()
    }

    suspend fun addFolder(treeUri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!BookFileAccess.hold(context, treeUri)) {
                throw UserFacingException(
                    "Could not keep access to this folder. Remove an old library folder or book and try again."
                )
            }
            try {
                if (AudiobookSource.listFolder(context, treeUri).isEmpty()) {
                    throw UserFacingException("This folder has no audio files.")
                }
            } catch (e: Exception) {
                BookFileAccess.release(context, treeUri)
                throw e
            }
            val folderName = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
                .substringAfterLast('/').substringAfterLast(':').ifBlank { "Audiobook" }
            store(treeUri.toString(), isFolder = true, ORIGIN_IMPORTED, folderName, null)
        }.recoverUi()
    }

    suspend fun openGenerated(pathOrFolder: String, isFolder: Boolean): String =
        store(pathOrFolder, isFolder, ORIGIN_GENERATED, AudiobookSource.titleFromFileName(File(pathOrFolder).name), null)

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        val book = dao.get(id)
        dao.delete(id)
        if (book != null && book.origin == ORIGIN_IMPORTED) {
            BookFileAccess.release(context, Uri.parse(book.rootUri))
        }
    }

    /** Never throws: a book removed mid-play just has no row to update. */
    suspend fun savePosition(id: String, trackUri: String?, positionMs: Long, speed: Float) {
        runCatching { dao.savePosition(id, trackUri, positionMs, speed, System.currentTimeMillis()) }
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
