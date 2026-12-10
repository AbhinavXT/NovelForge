package com.abhinavxt.novelforge.data.audiobook

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.manga.NaturalOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class AudioTrack(val uri: String, val title: String)
data class AudioChapter(val trackIndex: Int, val startMs: Long, val title: String)
data class ResolvedBook(val tracks: List<AudioTrack>, val chapters: List<AudioChapter>)

/** Turns a stored audiobook root (file, tree or path) into playable tracks and chapters. */
object AudiobookSource {

    val AUDIO_EXTENSIONS = setOf("m4b", "m4a", "mp4", "mp3", "aac", "ogg", "opus", "wav", "flac")
    private val MP4_FAMILY = setOf("m4b", "m4a", "mp4")

    // ── Pure parts ──────────────────────────────────────────────

    fun isAudioFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS

    fun isMp4Family(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in MP4_FAMILY

    /** "01_intro.mp3" -> "01 intro". */
    fun titleFromFileName(name: String): String =
        name.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { name }

    /** Audio names only, in human order. */
    fun orderedAudioNames(names: List<String>): List<String> =
        names.filter(::isAudioFile).sortedWith(NaturalOrder)

    /** Folder book: one chapter per track, at 0 ms. */
    fun chaptersFromTracks(tracks: List<AudioTrack>): List<AudioChapter> =
        tracks.mapIndexed { i, t -> AudioChapter(i, 0, t.title) }

    /** Single-file book: the file's chapter marks, or one chapter titled [fallbackTitle] when it has none. */
    fun chaptersFromMarks(marks: List<ChapterMark>, fallbackTitle: String): List<AudioChapter> {
        if (marks.isEmpty()) return listOf(AudioChapter(0, 0, fallbackTitle))
        return marks.sortedBy { it.startMs }.mapIndexed { i, m ->
            AudioChapter(0, m.startMs.coerceAtLeast(0), m.title.ifBlank { "Chapter ${i + 1}" })
        }
    }

    // ── Android parts ───────────────────────────────────────────

    /** Audio files directly inside [treeUri], naturally ordered, as (display name, document uri). */
    fun listFolder(context: Context, treeUri: Uri): List<Pair<String, Uri>> {
        if (context.contentResolver.persistedUriPermissions.none { it.uri == treeUri && it.isReadPermission }) {
            throw UserFacingException("NovelForge no longer has access to this folder. Remove it and add it again.")
        }
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val found = mutableMapOf<String, Uri>()
        try {
            context.contentResolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    if (isAudioFile(name)) {
                        found[name] = DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                    }
                }
            }
        } catch (e: Exception) {
            throw UserFacingException("Couldn't read this folder. It may have been moved or deleted.", e)
        }
        return orderedAudioNames(found.keys.toList()).map { it to found.getValue(it) }
    }

    fun displayName(context: Context, uri: Uri): String? =
        if (uri.scheme == "file") uri.lastPathSegment
        else runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()

    /** Throws [UserFacingException] when access is gone, the file is missing, or no audio is found. */
    suspend fun resolve(context: Context, rootUri: String, isFolder: Boolean): ResolvedBook =
        withContext(Dispatchers.IO) {
            try {
                if (isFolder) resolveFolder(context, rootUri) else resolveFile(context, rootUri)
            } catch (e: UserFacingException) {
                throw e
            } catch (e: Exception) {
                throw UserFacingException(
                    "Couldn't open this audiobook. The file may have been moved, deleted or its access revoked.", e
                )
            }
        }

    private fun resolveFolder(context: Context, root: String): ResolvedBook {
        val tracks = if (root.startsWith("content:")) {
            listFolder(context, Uri.parse(root)).map { (name, uri) -> AudioTrack(uri.toString(), titleFromFileName(name)) }
        } else {
            val files = File(root).listFiles()?.filter { it.isFile }.orEmpty().associateBy { it.name }
            orderedAudioNames(files.keys.toList()).map { AudioTrack(files.getValue(it).absolutePath, titleFromFileName(it)) }
        }
        if (tracks.isEmpty()) throw UserFacingException("This folder has no audio files.")
        return ResolvedBook(tracks, chaptersFromTracks(tracks))
    }

    private fun resolveFile(context: Context, root: String): ResolvedBook {
        val isContent = root.startsWith("content:")
        val name = if (isContent) displayName(context, Uri.parse(root)) ?: "Audiobook" else File(root).name
        val title = titleFromFileName(name)
        val marks = if (!isMp4Family(name)) emptyList() else if (isContent) {
            val pfd = context.contentResolver.openFileDescriptor(Uri.parse(root), "r")
                ?: throw UserFacingException("Couldn't open this audio file.")
            pfd.use { FileInputStream(it.fileDescriptor).use { s -> Mp4Chapters.read(s.channel) } }
        } else {
            FileInputStream(File(root)).use { Mp4Chapters.read(it.channel) }
        }
        return ResolvedBook(listOf(AudioTrack(root, title)), chaptersFromMarks(marks, title))
    }
}
