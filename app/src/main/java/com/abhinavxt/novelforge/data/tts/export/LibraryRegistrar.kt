package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.net.Uri
import com.abhinavxt.novelforge.data.audiobook.AudiobookRepository
import com.abhinavxt.novelforge.data.audiobook.AudiobookSource
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Puts a finished export in the Audio tab (F3). Install it as `AudioExportDeps.extraHooks`. Outputs are merged with
 * what the novel's entry already holds, so appending or exporting another range updates the one entry and never
 * duplicates it; files that no longer exist are dropped. A library problem never fails the job.
 */
class LibraryRegistrar(
    private val audiobooks: AudiobookRepository,
    private val jobs: AudioExportDao,
    private val exists: (String) -> Boolean,
) : ExportHooks {

    constructor(context: Context, audiobooks: AudiobookRepository, jobs: AudioExportDao) :
        this(audiobooks, jobs, { defaultExists(context.applicationContext, it) })

    override suspend fun onJobDone(jobId: String, title: String, spec: ExportSpec, outputs: List<ExportOutput>) {
        if (!spec.addToLibrary) return
        try {
            val novelId = jobs.getJob(jobId)?.novelId ?: return
            val id = AudiobookRepository.idForExport(novelId)
            val known = audiobooks.get(id)?.let { e ->
                if (e.rootUri.startsWith(AudiobookSource.PARTS_PREFIX)) AudiobookSource.partsFromRoot(e.rootUri) else listOf(e.rootUri)
            }.orEmpty()
            val fresh = outputs.filter { exists(it.uri) }
            val freshUris = fresh.map { it.uri }.toSet()
            val ordered = if (fresh.any { it.volume == 0 }) {
                // Chapter files accumulate across ranges: older ones that still exist stay, ahead of the new ones.
                val kept = known.filter { it !in freshUris && exists(it) }
                (kept + fresh.sortedBy { it.firstOrd }.map { it.uri }).distinct()
            } else {
                // The job's volumes are the book as it now is (an append rewrites the last one).
                fresh.sortedWith(compareBy({ it.volume }, { it.firstOrd })).map { it.uri }
            }
            audiobooks.registerExport(novelId, spec.meta.title.ifBlank { title }, spec.meta.author, ordered)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("LibraryRegistrar", "Could not add export to the Audio tab", e)
        }
    }

    companion object {
        fun defaultExists(context: Context, uri: String): Boolean = try {
            if (uri.startsWith("content:")) {
                context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
            } else {
                File(if (uri.startsWith("file:")) Uri.parse(uri).path.orEmpty() else uri).exists()
            }
        } catch (_: Exception) {
            false
        }
    }
}
