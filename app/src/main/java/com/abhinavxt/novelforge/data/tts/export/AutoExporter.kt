package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import java.util.UUID

/** One chapter of a book in reading order, as far as auto-export needs to know it. */
data class AutoChapter(val id: String, val title: String, val isDownloaded: Boolean)

/**
 * Auto-export of new chapters (P7). Called after an update check found chapters, and after downloads landed.
 *
 * Owner rule: "download, then export". New chapters that are not downloaded yet are downloaded (through [download], which
 * honours the app's Wi-Fi-only setting) and the job waits as WAITING(CONTENT) until they are there.
 * One AUTO job per book is active at a time: later checks merge their chapters into the queued / waiting / paused one.
 * The job carries the book's saved spec, so it matches earlier volumes by audio fingerprint and output target
 * ([ExportWiring.appendableVolume]); a voice changed since then simply builds new volumes.
 */
class AutoExporter(
    private val dao: AudioExportDao,
    /** The book's chapters in reading order. */
    private val chapters: suspend (novelId: String) -> List<AutoChapter>,
    /** Starts downloading [ids] of the book. */
    private val download: suspend (novelId: String, title: String, ids: List<String>) -> Unit,
    /** Wakes the export worker. */
    private val kick: suspend () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** A new chapter was merged into a job that waits for a missing voice; called once per such merge. */
    private val notifyVoiceNeeded: suspend (jobId: String, title: String) -> Unit = { _, _ -> },
) {
    /** [newIds] were just found for [novelId]. Does nothing unless the book has auto-export on with a saved spec. */
    suspend fun onNewChapters(novelId: String, title: String, newIds: Collection<String>) {
        if (newIds.isEmpty()) return
        val settings = dao.getBookSettings(novelId)?.takeIf { it.autoExport } ?: return
        val saved = ExportSpec.fromJson(settings.specJson) ?: return
        val all = chapters(novelId)
        val wanted = newIds.toSet()
        val fresh = all.withIndex().filter { it.value.id in wanted }
        if (fresh.isEmpty()) return

        val existing = dao.getJobsForNovel(novelId).firstOrNull { it.kind == AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS && it.status in MERGEABLE }
        val have = existing?.let { dao.getChapters(it.id) }.orEmpty()
        val haveIds = have.mapTo(HashSet()) { it.chapterId }
        val rows = fresh.filter { it.value.id !in haveIds }
            .map { (i, c) -> AudioExportChapterEntity(jobId = existing?.id.orEmpty(), chapterId = c.id, ord = i + 1, title = c.title) }
        if (rows.isEmpty()) return

        val byId = all.associateBy { it.id }
        fun missingOf(ids: List<String>) = ids.filter { byId[it]?.isDownloaded != true }

        // The merge is column-only and conditional on the job still being unclaimed (see AudioExportDao.mergeAuto): a
        // job that started running meanwhile is left alone and the chapters get a job of their own.
        var waiting = false
        var missing: List<String> = emptyList()
        var merged = false
        if (existing != null) {
            val ids = have.map { it.chapterId } + rows.map { it.chapterId }
            missing = missingOf(ids)
            waiting = missing.isNotEmpty()
            val spec = saved.copy(chapters = ChapterSelection(SelectionMode.IDS, ids = ids))
            merged = dao.mergeAuto(existing.id, spec.toJson(), rows.map { it.copy(jobId = existing.id) }, waiting)
            if (merged && existing.status == AudioExportJobEntity.STATUS_WAITING &&
                existing.waitReason == AudioExportJobEntity.WAIT_VOICE_MISSING
            ) notifyVoiceNeeded(existing.id, title)
        }
        if (!merged) {
            val ids = rows.map { it.chapterId }
            missing = missingOf(ids)
            waiting = missing.isNotEmpty()
            val spec = saved.copy(chapters = ChapterSelection(SelectionMode.IDS, ids = ids))
            val id = newId()
            dao.upsertJob(
                AudioExportJobEntity(
                    id = id, novelId = novelId, title = title, kind = AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS,
                    status = if (waiting) AudioExportJobEntity.STATUS_WAITING else AudioExportJobEntity.STATUS_QUEUED,
                    waitReason = if (waiting) AudioExportJobEntity.WAIT_CONTENT else null,
                    position = dao.maxPosition() + 1, specJson = spec.toJson(), totalChapters = ids.size, createdAt = clock(),
                ),
            )
            dao.upsertChapters(rows.map { it.copy(jobId = id) })
        }
        if (waiting) download(novelId, title, missing) else kick()
    }

    /**
     * Downloads landed: WAITING(CONTENT) auto jobs whose chapters are all downloaded go back to the queue.
     * (Chapters that failed to download keep their job waiting; Resume in the queue screen tries again.)
     */
    suspend fun onContentLanded() {
        var any = false
        for (job in dao.getAutoJobsWaitingForContent()) {
            val rows = dao.getChapters(job.id).filter { it.status == AudioExportChapterEntity.CHAPTER_PENDING || it.status == AudioExportChapterEntity.CHAPTER_WAITING_CONTENT }
            val book = chapters(job.novelId).associateBy { it.id }
            if (rows.all { book[it.chapterId]?.isDownloaded == true }) {
                dao.setStatus(job.id, AudioExportJobEntity.STATUS_QUEUED, null, null)
                any = true
            }
        }
        if (any) kick()
    }

    private companion object {
        val MERGEABLE = setOf(
            AudioExportJobEntity.STATUS_QUEUED, AudioExportJobEntity.STATUS_WAITING, AudioExportJobEntity.STATUS_PAUSED,
        )
    }
}
