package com.abhinavxt.novelforge.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AudioExportDao {

    // ---- jobs ----

    /** Insert or update in place. Not REPLACE: that would delete the row and cascade away its chapter checkpoints. */
    @Upsert
    suspend fun upsertJob(job: AudioExportJobEntity)

    @Update
    suspend fun updateJob(job: AudioExportJobEntity)

    @Query("SELECT * FROM audio_export_jobs WHERE id = :id")
    suspend fun getJob(id: String): AudioExportJobEntity?

    @Query("SELECT * FROM audio_export_jobs ORDER BY position ASC, createdAt ASC")
    fun observeJobs(): Flow<List<AudioExportJobEntity>>

    @Query("SELECT * FROM audio_export_jobs WHERE novelId = :novelId ORDER BY createdAt DESC")
    fun observeJobsForNovel(novelId: String): Flow<List<AudioExportJobEntity>>

    /** Every chapter row of a book's jobs, without the job's spec, so the detail screen can tell what is exported or queued. */
    @Query(
        "SELECT c.jobId AS jobId, c.chapterId AS chapterId, c.status AS chapterStatus, j.status AS jobStatus " +
            "FROM audio_export_chapters c JOIN audio_export_jobs j ON j.id = c.jobId WHERE j.novelId = :novelId"
    )
    fun observeChapterRowsForNovel(novelId: String): Flow<List<NovelExportRow>>

    @Query("SELECT * FROM audio_export_jobs WHERE novelId = :novelId ORDER BY createdAt DESC")
    suspend fun getJobsForNovel(novelId: String): List<AudioExportJobEntity>

    /** Auto-export jobs parked until their new chapters are downloaded. */
    @Query("SELECT * FROM audio_export_jobs WHERE kind = 'AUTO_NEW_CHAPTERS' AND status = 'WAITING' AND waitReason = 'CONTENT'")
    suspend fun getAutoJobsWaitingForContent(): List<AudioExportJobEntity>

    /**
     * Column-only merge of new chapters into an auto job that has not been claimed: never rewrites a whole row, so a job
     * that was claimed (or paused) between the caller's read and this write is left alone. [waiting] says some of the
     * chapters still have no text: a QUEUED job then waits for it, and a job waiting for text with none missing runs.
     * Returns rows changed (0 = the job is no longer mergeable).
     */
    @Query(
        "UPDATE audio_export_jobs SET specJson = :specJson, totalChapters = totalChapters + :added, " +
            "status = CASE WHEN :waiting = 1 AND status = 'QUEUED' THEN 'WAITING' " +
            "WHEN :waiting = 0 AND status = 'WAITING' AND waitReason = 'CONTENT' THEN 'QUEUED' ELSE status END, " +
            "waitReason = CASE WHEN :waiting = 1 AND status = 'QUEUED' THEN 'CONTENT' " +
            "WHEN :waiting = 0 AND status = 'WAITING' AND waitReason = 'CONTENT' THEN NULL ELSE waitReason END " +
            "WHERE id = :id AND status IN ('QUEUED', 'WAITING', 'PAUSED')"
    )
    suspend fun mergeAutoColumns(id: String, specJson: String, added: Int, waiting: Boolean): Int

    /** Merges [rows] into job [id] atomically; false (nothing written) when the job can no longer take them. */
    @Transaction
    suspend fun mergeAuto(id: String, specJson: String, rows: List<AudioExportChapterEntity>, waiting: Boolean): Boolean {
        if (mergeAutoColumns(id, specJson, rows.size, waiting) == 0) return false
        upsertChapters(rows)
        return true
    }

    @Query("UPDATE audio_export_chapters SET jobId = :to WHERE jobId = :from AND chapterId NOT IN (SELECT chapterId FROM audio_export_chapters WHERE jobId = :to)")
    suspend fun moveChapters(from: String, to: String): Int

    @Query("SELECT COUNT(*) FROM audio_export_chapters WHERE jobId = :id")
    suspend fun countChapters(id: String): Int

    @Query("SELECT COUNT(*) FROM audio_export_chapters WHERE jobId = :id AND status = 'PENDING'")
    suspend fun countPendingChapters(id: String): Int

    @Query("UPDATE audio_export_jobs SET totalChapters = :total, status = 'QUEUED', waitReason = NULL, error = NULL WHERE id = :id AND status IN ('QUEUED', 'WAITING', 'PAUSED', 'FAILED')")
    suspend fun reviveForMerge(id: String, total: Int): Int

    /**
     * A follow-up auto job is about to run while an earlier auto job of the same book is not done: its chapters move into
     * the earlier job (so chapters land in order), the follow-up row is deleted and the earlier job is queued.
     * False (nothing changed) when either job is no longer in a state that allows it.
     */
    @Transaction
    suspend fun mergeFollowUp(followUpId: String, earlierId: String): Boolean {
        val follow = getJob(followUpId) ?: return false
        val earlier = getJob(earlierId) ?: return false
        if (follow.status != "QUEUED" || earlier.status !in MERGE_TARGETS) return false
        moveChapters(followUpId, earlierId)
        reviveForMerge(earlierId, countChapters(earlierId))
        deleteJob(followUpId)
        return true
    }

    /** Marks a running job DONE only while it has no PENDING chapter. Returns rows changed. */
    @Query(
        "UPDATE audio_export_jobs SET status = 'DONE', waitReason = NULL, error = NULL, outputsJson = :outputsJson, finishedAt = :finishedAt " +
            "WHERE id = :id AND NOT EXISTS (SELECT 1 FROM audio_export_chapters WHERE jobId = :id AND status = 'PENDING')"
    )
    suspend fun markDoneIfComplete(id: String, outputsJson: String?, finishedAt: Long): Int

    /**
     * The next job the runner should pick up: the lowest queue position among QUEUED jobs only.
     * RUNNING/ASSEMBLING jobs are never returned, so after a process kill the queue owner must reset them to QUEUED.
     */
    @Query("SELECT * FROM audio_export_jobs WHERE status = 'QUEUED' ORDER BY position ASC, createdAt ASC LIMIT 1")
    suspend fun nextRunnable(): AudioExportJobEntity?

    @Query("SELECT COALESCE(MAX(position), 0) FROM audio_export_jobs")
    suspend fun maxPosition(): Int

    @Query("UPDATE audio_export_jobs SET status = :status, waitReason = :waitReason, error = :error WHERE id = :id")
    suspend fun setStatus(id: String, status: String, waitReason: String? = null, error: String? = null)

    /** Atomically takes a QUEUED job for running. Returns rows changed: 1 = claimed, 0 = someone else won (or it was removed). */
    @Query("UPDATE audio_export_jobs SET status = 'RUNNING', waitReason = NULL, error = NULL WHERE id = :id AND status = 'QUEUED'")
    suspend fun claimJob(id: String): Int

    @Query("UPDATE audio_export_jobs SET position = :position WHERE id = :id")
    suspend fun setPosition(id: String, position: Int)

    @Query("SELECT id FROM audio_export_jobs ORDER BY position ASC, createdAt ASC")
    suspend fun allJobIdsInOrder(): List<String>

    /**
     * Rewrites queue positions to match [orderedIds] (0, 1, 2, ...) in a single transaction.
     * Jobs not listed keep their relative order and are placed after the listed ones, so positions stay unique.
     */
    @Transaction
    suspend fun reorder(orderedIds: List<String>) {
        val rest = allJobIdsInOrder().filter { it !in orderedIds.toSet() }
        (orderedIds + rest).forEachIndexed { index, id -> setPosition(id, index) }
    }

    @Query("DELETE FROM audio_export_jobs WHERE id = :id")
    suspend fun deleteJob(id: String)

    @Query("DELETE FROM audio_export_jobs WHERE status IN ('FAILED', 'CANCELLED')")
    suspend fun deleteFailedJobs()

    @Query("UPDATE audio_export_jobs SET status = 'ARCHIVED' WHERE status = 'DONE'")
    suspend fun archiveDoneJobs()

    @Query("UPDATE audio_export_jobs SET status = 'ARCHIVED' WHERE id = :id AND status = 'DONE'")
    suspend fun archiveJob(id: String): Int

    // ---- chapter checkpoints ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChapters(chapters: List<AudioExportChapterEntity>)

    @Update
    suspend fun updateChapter(chapter: AudioExportChapterEntity)

    @Query("SELECT * FROM audio_export_chapters WHERE jobId = :jobId ORDER BY ord ASC")
    suspend fun getChapters(jobId: String): List<AudioExportChapterEntity>

    @Query("SELECT * FROM audio_export_chapters WHERE jobId = :jobId ORDER BY ord ASC")
    fun observeChapters(jobId: String): Flow<List<AudioExportChapterEntity>>

    @Query("SELECT * FROM audio_export_chapters WHERE jobId = :jobId AND status = 'PENDING' ORDER BY ord ASC")
    suspend fun getPendingChapters(jobId: String): List<AudioExportChapterEntity>

    // ---- per-book settings ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookSettings(settings: AudioBookSettingsEntity)

    @Query("SELECT * FROM audio_book_settings WHERE novelId = :novelId")
    suspend fun getBookSettings(novelId: String): AudioBookSettingsEntity?

    @Query("SELECT * FROM audio_book_settings")
    suspend fun getAllBookSettings(): List<AudioBookSettingsEntity>

    @Query("SELECT * FROM audio_book_settings WHERE autoExport = 1")
    suspend fun getAutoExportBooks(): List<AudioBookSettingsEntity>

    @Query("DELETE FROM audio_book_settings WHERE novelId = :novelId")
    suspend fun deleteBookSettings(novelId: String)
}

private val MERGE_TARGETS = setOf("QUEUED", "WAITING", "PAUSED", "FAILED")

/** One chapter of one of a book's export jobs, as the book's detail screen needs it. */
data class NovelExportRow(val jobId: String, val chapterId: String, val chapterStatus: String, val jobStatus: String)
