package com.abhinavxt.novelforge.data.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One audiobook export (a whole book or a set of chapters), queued and resumable.
 * No foreign key to novels: deleting a book leaves its job behind as FAILED("Book removed").
 */
@Entity(
    tableName = "audio_export_jobs",
    indices = [Index(value = ["status", "position"]), Index(value = ["novelId"])]
)
data class AudioExportJobEntity(
    @PrimaryKey val id: String,
    val novelId: String,
    /** Snapshot of the book title for notifications. */
    val title: String,
    /** [KIND_MANUAL] or [KIND_AUTO_NEW_CHAPTERS]. */
    val kind: String,
    /** One of the STATUS_* constants. */
    val status: String,
    /** One of the WAIT_* constants, set while the job is paused or waiting. */
    val waitReason: String? = null,
    /** Queue order; gaps allowed. Reordering rewrites positions in one transaction. */
    val position: Int,
    /** Versioned ExportSpec JSON. */
    val specJson: String,
    val totalChapters: Int = 0,
    val doneChapters: Int = 0,
    val totalChars: Long = 0,
    val doneChars: Long = 0,
    val audioMsDone: Long = 0,
    val synthMsSpent: Long = 0,
    /** Final outputs: [{uri, volume, firstOrd, lastOrd, bytes}]. */
    val outputsJson: String? = null,
    val error: String? = null,
    val createdAt: Long = 0,
    val startedAt: Long? = null,
    val finishedAt: Long? = null
) {
    companion object {
        const val KIND_MANUAL = "MANUAL"
        const val KIND_AUTO_NEW_CHAPTERS = "AUTO_NEW_CHAPTERS"
        /** A user-started export of the chapters an existing audiobook lacks; its last volume is appended to. */
        const val KIND_APPEND_CHAPTERS = "APPEND_CHAPTERS"

        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_WAITING = "WAITING"
        const val STATUS_ASSEMBLING = "ASSEMBLING"
        const val STATUS_DONE = "DONE"
        /** A finished job the user cleared from the queue: kept so what it exported is still known; never run or shown. */
        const val STATUS_ARCHIVED = "ARCHIVED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_CANCELLED = "CANCELLED"

        const val WAIT_USER = "USER"
        const val WAIT_TIME_LIMIT = "TIME_LIMIT"
        const val WAIT_STORAGE_FULL = "STORAGE_FULL"
        const val WAIT_LOW_MEMORY = "LOW_MEMORY"
        const val WAIT_CONTENT = "CONTENT"
        const val WAIT_CONSTRAINTS = "CONSTRAINTS"
        const val WAIT_VOICE_MISSING = "VOICE_MISSING"
        const val WAIT_NETWORK = "NETWORK"

        /** Statuses that still occupy the queue (not finished, not dead). */
        val ACTIVE_STATUSES = listOf(
            STATUS_QUEUED, STATUS_RUNNING, STATUS_PAUSED, STATUS_WAITING, STATUS_ASSEMBLING
        )
    }
}

/** Checkpoint for one chapter of a job; lets an interrupted export resume where it stopped. */
@Entity(
    tableName = "audio_export_chapters",
    primaryKeys = ["jobId", "chapterId"],
    foreignKeys = [
        ForeignKey(
            entity = AudioExportJobEntity::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["jobId", "ord"])]
)
data class AudioExportChapterEntity(
    val jobId: String,
    val chapterId: String,
    /** Reading order within the job. */
    val ord: Int,
    /** Real chapter title, used for markers and tags. */
    val title: String,
    /** One of the CHAPTER_* constants. */
    val status: String = CHAPTER_PENDING,
    /** Chapter output (chapter formats) or segment path (M4B). */
    val fileUri: String? = null,
    val durationMs: Long? = null,
    val sampleRate: Int? = null,
    val bytes: Long? = null,
    /** hash(cleaned text + voice + format); a mismatch means the chapter must be redone. */
    val specHash: String? = null,
    val error: String? = null
) {
    companion object {
        const val CHAPTER_PENDING = "PENDING"
        const val CHAPTER_DONE = "DONE"
        const val CHAPTER_FAILED = "FAILED"
        const val CHAPTER_SKIPPED_EMPTY = "SKIPPED_EMPTY"
        const val CHAPTER_WAITING_CONTENT = "WAITING_CONTENT"
    }
}

/** Per-book memory of the last export settings and whether new chapters are exported automatically. */
@Entity(tableName = "audio_book_settings")
data class AudioBookSettingsEntity(
    @PrimaryKey val novelId: String,
    /** Last ExportSpec JSON used for this book. */
    val specJson: String,
    @ColumnInfo(defaultValue = "0") val autoExport: Boolean = false,
    /** Where this book's M4B volumes / chapter files are. */
    val lastOutputsJson: String? = null,
    val updatedAt: Long = 0
)
