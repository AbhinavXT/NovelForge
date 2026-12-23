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

    private val MP4_MIMES = setOf("audio/mp4", "audio/x-m4b", "audio/m4b", "audio/m4a", "audio/x-m4a", "video/mp4")

    /** True when the name's extension or, failing that, the provider's MIME type says MP4 family. */
    fun isMp4Family(name: String?, mime: String?): Boolean =
        (name != null && isMp4Family(name)) || mime?.lowercase()?.substringBefore(';')?.trim() in MP4_MIMES

    /** Audio entries in human order; equal names keep every entry, tie-broken by [key]. */
    fun <T> orderedAudioEntries(entries: List<Pair<String, T>>, generated: Boolean = false, key: (T) -> String): List<Pair<String, T>> =
        entries.filter { isAudioFile(it.first) }
            .sortedWith(compareBy<Pair<String, T>, String>(if (generated) com.abhinavxt.novelforge.data.tts.ChapterFileOrder else NaturalOrder) { it.first }.thenBy { key(it.second) })

    /** True for a folder the app itself exported chapter audio to (Music/NovelForge/<novel>). */
    fun isGeneratedFolder(path: String): Boolean =
        path.replace('\\', '/').contains("/Music/${com.abhinavxt.novelforge.data.tts.AudioExporter.SUBFOLDER}/")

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
        val found = mutableListOf<Pair<String, Uri>>()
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
                        found += name to DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                    }
                }
            }
        } catch (e: Exception) {
            throw UserFacingException("Couldn't read this folder. It may have been moved or deleted.", e)
        }
        return orderedAudioEntries(found) { it.toString() }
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

    /** One file of a parts book. [volume] is 0 for a chapter file, the 1-based volume number for an M4B volume. */
    data class Part(val uri: String, val volume: Int = 0, val firstOrd: Int = 0, val lastOrd: Int = 0)

    /** A parts book: the files plus the audio [fingerprint] of the export that made them (null when unknown). */
    data class PartsRoot(
        val fingerprint: String?, val parts: List<Part>,
        /** The library book this export belongs to (for its cover), and the voice that read it; null on older entries. */
        val novelId: String? = null, val voice: String? = null
    )

    /** Root of a book made of an explicit list of files (an audiobook export: several M4B volumes or chapter files). */
    const val PARTS_PREFIX = "novelforge-parts:"

    fun partsRoot(parts: PartsRoot): String = PARTS_PREFIX + com.google.gson.Gson().toJson(parts)

    fun partsRoot(uris: List<String>): String = partsRoot(PartsRoot(null, uris.map { Part(it) }))

    /** Tolerant: also reads the older plain list of URIs; malformed input gives an empty book. */
    fun readParts(root: String): PartsRoot {
        val json = root.removePrefix(PARTS_PREFIX)
        return try {
            val el = com.google.gson.JsonParser.parseString(json)
            if (el.isJsonArray) {
                PartsRoot(null, el.asJsonArray.mapNotNull { runCatching { it.asString }.getOrNull() }.map { Part(it) })
            } else {
                val gson = com.google.gson.Gson()
                val raw = gson.fromJson(el, PartsRoot::class.java)
                val parts: List<Part?>? = raw?.parts
                PartsRoot(
                    raw?.fingerprint, parts.orEmpty().filterNotNull().filter { (it.uri as String?) != null },
                    raw?.novelId, raw?.voice
                )
            }
        } catch (_: Exception) {
            PartsRoot(null, emptyList())
        }
    }

    fun partsFromRoot(root: String): List<String> = readParts(root).parts.map { it.uri }

    private fun partPath(uri: String): String =
        if (uri.startsWith("file:")) Uri.parse(uri).path.orEmpty() else uri

    private fun resolveParts(context: Context, root: String): ResolvedBook {
        val tracks = mutableListOf<AudioTrack>()
        val chapters = mutableListOf<AudioChapter>()
        for (part in readParts(root).parts) {
            val uri = part.uri
            val isContent = uri.startsWith("content:")
            val path = partPath(uri)
            val name = if (isContent) displayName(context, Uri.parse(uri)) else File(path).name
            val title = titleFromFileName(name ?: "Audiobook")
            val marks = try {
                if (isContent) {
                    // Opening proves the file is still there, for every format.
                    val pfd = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r") ?: continue
                    pfd.use {
                        if (name != null && isMp4Family(name)) FileInputStream(it.fileDescriptor).use { s -> Mp4Chapters.read(s.channel) }
                        else emptyList()
                    }
                } else {
                    val f = File(path)
                    if (!f.isFile) continue
                    if (isMp4Family(f.name)) FileInputStream(f).use { Mp4Chapters.read(it.channel) } else emptyList()
                }
            } catch (e: Exception) {
                continue // moved or deleted part: the rest of the book still plays
            }
            val index = tracks.size
            tracks += AudioTrack(uri, title)
            chapters += chaptersFromMarks(marks, title).map { it.copy(trackIndex = index) }
        }
        if (tracks.isEmpty()) throw UserFacingException("This audiobook's files have been moved or deleted.")
        return ResolvedBook(tracks, chapters)
    }

    private fun resolveFolder(context: Context, root: String): ResolvedBook {
        if (root.startsWith(PARTS_PREFIX)) return resolveParts(context, root)
        val tracks = if (root.startsWith("content:")) {
            listFolder(context, Uri.parse(root)).map { (name, uri) -> AudioTrack(uri.toString(), titleFromFileName(name)) }
        } else {
            val files = File(root).listFiles()?.filter { it.isFile && !com.abhinavxt.novelforge.data.tts.MergedAudiobook.isOutputName(it.name) }.orEmpty().map { it.name to it.absolutePath }
            orderedAudioEntries(files, isGeneratedFolder(root)) { it }.map { (name, path) -> AudioTrack(path, titleFromFileName(name)) }
        }
        if (tracks.isEmpty()) throw UserFacingException("This folder has no audio files.")
        return ResolvedBook(tracks, chaptersFromTracks(tracks))
    }

    private fun resolveFile(context: Context, root: String): ResolvedBook {
        val isContent = root.startsWith("content:")
        val rawName = if (isContent) displayName(context, Uri.parse(root)) else File(root).name
        val mime = if (isContent) runCatching { context.contentResolver.getType(Uri.parse(root)) }.getOrNull() else null
        val title = titleFromFileName(rawName ?: "Audiobook")
        val marks = if (!isMp4Family(rawName, mime)) emptyList() else if (isContent) {
            val pfd = context.contentResolver.openFileDescriptor(Uri.parse(root), "r")
                ?: throw UserFacingException("Couldn't open this audio file.")
            pfd.use { FileInputStream(it.fileDescriptor).use { s -> Mp4Chapters.read(s.channel) } }
        } else {
            FileInputStream(File(root)).use { Mp4Chapters.read(it.channel) }
        }
        return ResolvedBook(listOf(AudioTrack(root, title)), chaptersFromMarks(marks, title))
    }
}
