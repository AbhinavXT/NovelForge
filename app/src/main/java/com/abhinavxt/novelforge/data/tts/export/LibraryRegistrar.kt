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
            val fresh = outputs.filter { exists(it.uri) }
                .map { AudiobookSource.Part(it.uri, it.volume, it.firstOrd, it.lastOrd) }
            if (fresh.isEmpty()) return
            val fp = fingerprint(spec)
            val old = audiobooks.exportParts(novelId)
            val merged = if (old != null && old.fingerprint == fp && fresh.all { it.volume == 0 }) {
                // Same edition, chapter files: a new file replaces kept ones it overlaps (same name or same chapters).
                val uris = fresh.map { it.uri }.toSet()
                val kept = old.parts.filter { k ->
                    k.volume == 0 && k.uri !in uris && exists(k.uri) &&
                        fresh.none { f -> k.firstOrd <= f.lastOrd && f.firstOrd <= k.lastOrd }
                }
                (kept + fresh).sortedWith(compareBy({ it.firstOrd }, { it.lastOrd }))
            } else {
                // A different edition, or M4B volumes (which are the book as it now is): the new files are the entry.
                fresh.sortedWith(compareBy({ it.volume }, { it.firstOrd }))
            }
            audiobooks.registerExport(novelId, spec.meta.title.ifBlank { title }, spec.meta.author, merged, fp, spec.voice.label.takeIf { it.isNotBlank() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("LibraryRegistrar", "Could not add export to the Audio tab", e)
        }
    }

    companion object {
        /** What decides whether two exports sound the same: voice, cast, delivery, cleanup, polish, container and bitrate. */
        fun fingerprint(spec: ExportSpec): String {
            val raw = listOf(spec.voice.copy(label = ""), spec.cleanup, spec.polish, spec.format, spec.bitrateKbps).joinToString("|")
            return java.security.MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }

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
