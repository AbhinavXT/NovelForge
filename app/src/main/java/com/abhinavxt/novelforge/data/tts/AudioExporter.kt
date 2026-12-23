package com.abhinavxt.novelforge.data.tts

import android.os.Environment
import java.io.File

/** Extensions of chapter audio exported by versions before the export queue: WAV, or AAC in an MP4 container. */
internal val CHAPTER_AUDIO_EXTENSIONS = setOf("wav", "m4a")

/**
 * Names and the legacy file scan of audiobook exports. Exporting itself is done by the export queue
 * (`data/tts/export`); what is left here is how folders and files are named, and how chapters exported by
 * older versions (which have no queue record) are recognised.
 */
object AudioExporter {
    /** Public Music subfolder every export reads and writes (exact case matters under scoped storage). */
    internal const val SUBFOLDER = "NovelForge"

    /** The one place that resolves a novel's audio folder; [novelFolder] is already sanitized. */
    internal fun novelAudioDir(novelFolder: String): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "$SUBFOLDER/$novelFolder")

    /** Same sanitization as the exported file and folder names. */
    internal fun sanitizeName(name: String): String =
        name.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").replace(Regex("\\s+"), "_").take(100)

    /**
     * Chapters whose audio file made by an older version is in the book's folder, as `<chapter>_<voice>.wav|m4a`.
     * With a null [voiceName] a file of any voice counts. The folder is listed once.
     */
    fun legacyExportedChapterIds(
        novelTitle: String,
        chapters: List<Pair<String, String>>, // (chapterId, chapterTitle)
        voiceName: String? = null,
    ): Set<String> {
        val names = novelAudioDir(sanitizeName(novelTitle)).takeIf { it.exists() }?.listFiles()
            ?.filter { it.isFile && it.extension in CHAPTER_AUDIO_EXTENSIONS }
            ?.map { it.nameWithoutExtension }?.toSet() ?: return emptySet()
        return legacyMatches(names, chapters, voiceName)
    }

    /** The matching rule of [legacyExportedChapterIds] on a list of file names without extension. */
    internal fun legacyMatches(names: Set<String>, chapters: List<Pair<String, String>>, voiceName: String?): Set<String> {
        val voiceSuffix = voiceName?.let { sanitizeName(it) }
        return chapters.filter { (_, title) ->
            val prefix = sanitizeName(title)
            if (voiceSuffix != null) "${prefix}_$voiceSuffix" in names else names.any { it.startsWith(prefix) }
        }.map { (id, _) -> id }.toSet()
    }
}
