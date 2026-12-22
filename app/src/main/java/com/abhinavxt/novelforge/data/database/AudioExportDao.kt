package com.abhinavxt.novelforge.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AudioExportDao {

    // ---- jobs ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: AudioExportJobEntity)

    @Update
    suspend fun updateJob(job: AudioExportJobEntity)

    @Query("SELECT * FROM audio_export_jobs WHERE id = :id")
    suspend fun getJob(id: String): AudioExportJobEntity?

    @Query("SELECT * FROM audio_export_jobs ORDER BY position ASC, createdAt ASC")
    fun observeJobs(): Flow<List<AudioExportJobEntity>>

    @Query("SELECT * FROM audio_export_jobs WHERE novelId = :novelId ORDER BY createdAt DESC")
    suspend fun getJobsForNovel(novelId: String): List<AudioExportJobEntity>

    /** The next job the runner should pick up: the lowest queue position among QUEUED jobs. */
    @Query("SELECT * FROM audio_export_jobs WHERE status = 'QUEUED' ORDER BY position ASC, createdAt ASC LIMIT 1")
    suspend fun nextRunnable(): AudioExportJobEntity?

    @Query("SELECT COALESCE(MAX(position), 0) FROM audio_export_jobs")
    suspend fun maxPosition(): Int

    @Query("UPDATE audio_export_jobs SET status = :status, waitReason = :waitReason, error = :error WHERE id = :id")
    suspend fun setStatus(id: String, status: String, waitReason: String? = null, error: String? = null)

    @Query("UPDATE audio_export_jobs SET position = :position WHERE id = :id")
    suspend fun setPosition(id: String, position: Int)

    /** Rewrites queue positions to match [orderedIds] (0, 1, 2, ...) in a single transaction. */
    @Transaction
    suspend fun reorder(orderedIds: List<String>) {
        orderedIds.forEachIndexed { index, id -> setPosition(id, index) }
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
