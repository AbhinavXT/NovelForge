package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.worker.AudioExportWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Global export settings (design: charging / battery rules are global, not per job). */
class ExportQueuePrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    var onlyWhileCharging: Boolean
        get() = sp.getBoolean(KEY_CHARGING, false)
        set(v) = sp.edit().putBoolean(KEY_CHARGING, v).apply()
    var batteryNotLow: Boolean
        get() = sp.getBoolean(KEY_BATTERY, false)
        set(v) = sp.edit().putBoolean(KEY_BATTERY, v).apply()

    companion object {
        const val PREFS = "audio_export_settings"
        const val KEY_CHARGING = "audio_export_only_charging"
        const val KEY_BATTERY = "audio_export_battery_not_low"
    }
}

/**
 * In-process signals between the queue (UI, notification buttons) and the one running worker.
 * The running job's row is only written by the runner and by the worker after the runner returns, so Pause/Remove of
 * the running job go through these flags instead of a DB write the runner could overwrite.
 */
object ExportRunState {
    @Volatile var currentJobId: String? = null
    private val pauseRequests: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val cancelRequests: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun requestPause(id: String) { pauseRequests += id }
    fun requestCancel(id: String) { cancelRequests += id }
    fun clearRequests(id: String) { pauseRequests -= id; cancelRequests -= id }
    fun pauseRequested(id: String) = id in pauseRequests || id in cancelRequests
    fun cancelRequested(id: String) = id in cancelRequests
    fun reset() { currentJobId = null; pauseRequests.clear(); cancelRequests.clear() }
}

/** Process-wide wiring that the worker reads; set once from NovelReaderApplication. */
object ExportServices {
    /** Builds the real [JobRunner] (ExportJobRunner, T8a). Null until wired: the worker then leaves jobs queued. */
    @Volatile var runnerFactory: ((Context) -> JobRunner)? = null

    /** Builds the [ExportMemoryGate] the worker polls; null = never pause for memory. */
    @Volatile var memoryGateFactory: ((Context) -> ExportMemoryGate)? = null

    fun segmentStore(context: Context): SegmentStore {
        val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "audio_export")
        return FileSegmentStore(root)
    }
}

/**
 * Owner of the export queue: enqueue, reorder, pause, resume, remove, and kicking the one worker.
 *
 * WAITING → QUEUED rules (design §4):
 *  - the worker, when it starts, resets stale RUNNING/ASSEMBLING (a killed process) and WAITING(CONSTRAINTS) to QUEUED;
 *  - [onAppStart] additionally resumes WAITING(TIME_LIMIT) (the 6 h budget resets in the foreground) and
 *    WAITING(LOW_MEMORY);
 *  - STORAGE_FULL, VOICE_MISSING, CONTENT and user pauses wait for an explicit [resume].
 */
class AudioExportQueue(
    private val context: Context,
    private val dao: AudioExportDao,
    private val segments: SegmentStore = ExportServices.segmentStore(context),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs get() = ExportQueuePrefs(context)

    /** Adds a job (and its chapter checkpoints) at the end of the queue and wakes the worker. Returns the job id. */
    suspend fun enqueue(job: AudioExportJobEntity, chapters: List<AudioExportChapterEntity>): String {
        val queued = job.copy(
            status = AudioExportJobEntity.STATUS_QUEUED,
            waitReason = null,
            error = null,
            position = dao.maxPosition() + 1,
            createdAt = if (job.createdAt == 0L) clock() else job.createdAt,
        )
        dao.upsertJob(queued) // parent row first: chapters reference it
        if (chapters.isNotEmpty()) dao.upsertChapters(chapters)
        kick()
        return queued.id
    }

    suspend fun reorder(orderedIds: List<String>) = dao.reorder(orderedIds)

    /** Pauses [id]. The running job stops at the next chapter boundary; others are parked right away. */
    suspend fun pause(id: String) {
        val job = dao.getJob(id) ?: return
        if (ExportRunState.currentJobId == id) { ExportRunState.requestPause(id); return }
        if (job.status == AudioExportJobEntity.STATUS_QUEUED || job.status == AudioExportJobEntity.STATUS_WAITING) {
            dao.setStatus(id, AudioExportJobEntity.STATUS_PAUSED, AudioExportJobEntity.WAIT_USER)
        }
    }

    /** Re-queues a paused / waiting / failed job and wakes the worker. */
    suspend fun resume(id: String) {
        val job = dao.getJob(id) ?: return
        ExportRunState.clearRequests(id)
        if (job.status in RESUMABLE) {
            dao.setStatus(id, AudioExportJobEntity.STATUS_QUEUED, null, null)
            kick()
        }
    }

    /** Removes [id]: a running job is cancelled by the worker; others are cancelled and their staging deleted. */
    suspend fun remove(id: String) {
        val job = dao.getJob(id) ?: return
        if (ExportRunState.currentJobId == id) {
            // The worker is the single writer of the running job's row: it stops the runner and writes CANCELLED.
            ExportRunState.requestCancel(id)
            return
        }
        if (job.status in AudioExportJobEntity.ACTIVE_STATUSES) {
            dao.updateJob(job.copy(status = AudioExportJobEntity.STATUS_CANCELLED, waitReason = null, finishedAt = clock()))
        }
        segments.delete(id)
    }

    /**
     * Clears the finished jobs from the queue. Failed and cancelled ones are deleted with their staged segments; finished
     * ones are archived, not deleted, so the book still knows what it exported. Output files are left alone.
     */
    suspend fun clearFinished() {
        for (j in dao.observeJobs().first()) {
            if (j.status in FINISHED_STATUSES) segments.delete(j.id)
        }
        dao.archiveDoneJobs()
        dao.deleteFailedJobs()
    }

    /** Clears one finished job: a done one is archived, a failed or cancelled one is deleted with its segments. */
    suspend fun removeFinished(id: String) {
        if (dao.getJob(id)?.status == AudioExportJobEntity.STATUS_ARCHIVED) return
        segments.delete(id)
        if (dao.archiveJob(id) == 0) dao.deleteJob(id)
    }

    /** Called when the app comes to the foreground: resumes jobs that were parked by Android, then kicks. */
    suspend fun onAppStart() {
        // The process may have been killed mid-run: nothing is running yet at this point in a fresh process.
        for (j in dao.observeJobs().first()) {
            if (j.status == AudioExportJobEntity.STATUS_WAITING &&
                (j.waitReason == AudioExportJobEntity.WAIT_TIME_LIMIT || j.waitReason == AudioExportJobEntity.WAIT_LOW_MEMORY ||
                    j.waitReason == AudioExportJobEntity.WAIT_NETWORK)
            ) dao.setStatus(j.id, AudioExportJobEntity.STATUS_QUEUED, null, null)
        }
        kick()
    }

    /** The reader stopped speaking: jobs parked for low memory run again. */
    suspend fun resumeLowMemory() {
        for (j in dao.observeJobs().first()) {
            if (j.status == AudioExportJobEntity.STATUS_WAITING && j.waitReason == AudioExportJobEntity.WAIT_LOW_MEMORY) {
                dao.setStatus(j.id, AudioExportJobEntity.STATUS_QUEUED, null, null)
            }
        }
        kick()
    }

    /**
     * A usable network came back: jobs parked for the network run again. With [wifiOnly] on, only an unmetered network
     * counts (the runner would refuse a metered one again). Returns how many jobs were re-queued.
     */
    suspend fun resumeNetwork(unmetered: Boolean, wifiOnly: Boolean): Int {
        if (wifiOnly && !unmetered) return 0
        var n = 0
        for (j in dao.observeJobs().first()) {
            if (j.status == AudioExportJobEntity.STATUS_WAITING && j.waitReason == AudioExportJobEntity.WAIT_NETWORK) {
                dao.setStatus(j.id, AudioExportJobEntity.STATUS_QUEUED, null, null); n++
            }
        }
        if (n > 0) kick()
        return n
    }

    /**
     * Makes sure a worker is scheduled when something is runnable. Safe to call from anywhere, any number of times.
     * Never cancels running work: while a worker runs, one follow-up is appended behind it (so a job enqueued just as it
     * finishes is still picked up); further kicks do nothing while a worker is waiting. Workers of this unique name
     * never run concurrently. Checks WorkManager off the caller's thread.
     */
    suspend fun kick() {
        val jobs = dao.observeJobs().first()
        val runnable = jobs.any {
            it.status == AudioExportJobEntity.STATUS_QUEUED ||
                it.status == AudioExportJobEntity.STATUS_RUNNING ||
                it.status == AudioExportJobEntity.STATUS_ASSEMBLING ||
                (it.status == AudioExportJobEntity.STATUS_WAITING && it.waitReason == AudioExportJobEntity.WAIT_CONSTRAINTS)
        }
        if (!runnable) return
        kickMutex.withLock {
            val wm = WorkManager.getInstance(context)
            val states = withContext(Dispatchers.IO) {
                wm.getWorkInfosForUniqueWork(AudioExportWorker.UNIQUE_WORK).get().map { it.state }
            }
            val policy = kickPolicy(states) ?: return
            val request = OneTimeWorkRequestBuilder<AudioExportWorker>()
                .setConstraints(constraints(prefs.onlyWhileCharging, prefs.batteryNotLow))
                .build()
            wm.enqueueUniqueWork(AudioExportWorker.UNIQUE_WORK, policy, request)
        }
    }

    companion object {
        private val kickMutex = Mutex()

        /**
         * What a kick does given the states of the unique work: nothing when a worker is already waiting (it will see the
         * new job), APPEND behind a running worker (at most one follow-up), otherwise start fresh.
         */
        fun kickPolicy(states: List<WorkInfo.State>): ExistingWorkPolicy? = when {
            states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED } -> null
            else -> ExistingWorkPolicy.APPEND_OR_REPLACE
        }

        private val FINISHED_STATUSES = setOf(
            AudioExportJobEntity.STATUS_DONE, AudioExportJobEntity.STATUS_FAILED, AudioExportJobEntity.STATUS_CANCELLED
        )

        private val RESUMABLE = setOf(
            AudioExportJobEntity.STATUS_PAUSED, AudioExportJobEntity.STATUS_WAITING, AudioExportJobEntity.STATUS_FAILED
        )

        fun constraints(onlyCharging: Boolean, batteryNotLow: Boolean): Constraints =
            Constraints.Builder().setRequiresCharging(onlyCharging).setRequiresBatteryNotLow(batteryNotLow).build()

        fun get(context: Context) =
            AudioExportQueue(context.applicationContext, AppDatabase.getDatabase(context).audioExportDao())
    }
}

/**
 * Run by the worker at start. Workers of the unique name are chained (APPEND_OR_REPLACE), never concurrent, so any
 * RUNNING/ASSEMBLING row seen at worker start is left over from a killed process (no ownership column needed;
 * [AudioExportDao.claimJob] still guarantees one runner per job); checkpoints are intact, so it simply goes back to QUEUED. WAITING(CONSTRAINTS) is runnable because
 * WorkManager only starts us when the constraints hold.
 */
suspend fun AudioExportDao.resetStaleForWorkerStart(): Int {
    var n = 0
    for (j in observeJobs().first()) {
        val stale = j.status == AudioExportJobEntity.STATUS_RUNNING || j.status == AudioExportJobEntity.STATUS_ASSEMBLING ||
            (j.status == AudioExportJobEntity.STATUS_WAITING && j.waitReason == AudioExportJobEntity.WAIT_CONSTRAINTS)
        if (stale) { setStatus(j.id, AudioExportJobEntity.STATUS_QUEUED, null, null); n++ }
    }
    return n
}
