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
    suspend fun getJobsForNovel(novelId: String): List<AudioExportJobEntity>

    /** Auto-export jobs parked until their new chapters are downloaded. */
    @Query("SELECT * FROM audio_export_jobs WHERE kind = 'AUTO_NEW_CHAPTERS' AND status = 'WAITING' AND waitReason = 'CONTENT'")
    suspend fun getAutoJobsWaitingForContent(): List<AudioExportJobEntity>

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

    @Query("DELETE FROM audio_export_jobs WHERE status IN ('DONE', 'FAILED', 'CANCELLED')")
    suspend fun deleteFinishedJobs()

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
