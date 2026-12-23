package com.abhinavxt.novelforge.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.export.ExportHooks
import com.abhinavxt.novelforge.data.tts.export.ExportNotifications
import com.abhinavxt.novelforge.data.tts.export.ExportNotifier
import com.abhinavxt.novelforge.data.tts.export.ExportOutput
import com.abhinavxt.novelforge.data.tts.export.ExportRunState
import com.abhinavxt.novelforge.data.tts.export.ExportServices
import com.abhinavxt.novelforge.data.tts.export.ExportSpec
import com.abhinavxt.novelforge.data.tts.export.ExportWaitReason
import com.abhinavxt.novelforge.data.tts.export.JobOutcome
import com.abhinavxt.novelforge.data.tts.export.JobProgress
import com.abhinavxt.novelforge.data.tts.export.JobRunner
import com.abhinavxt.novelforge.data.tts.export.SegmentStore
import com.abhinavxt.novelforge.data.tts.export.StopSignal
import com.abhinavxt.novelforge.data.tts.export.resetStaleForWorkerStart
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** What to do with the running job when WorkManager stops us. */
sealed interface StopDecision {
    /** Park with [reason]; resumed by the queue (see AudioExportQueue). */
    data class Park(val reason: ExportWaitReason) : StopDecision
    /** The system stopped us for its own reasons; back to QUEUED, WorkManager reschedules (Result.retry). */
    data object Requeue : StopDecision
}

/** Maps a WorkInfo stop reason to what happens to the job. Pure, so it is unit tested without a device. */
fun decideStop(stopReason: Int): StopDecision = when (stopReason) {
    WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> StopDecision.Park(ExportWaitReason.TIME_LIMIT)
    WorkInfo.STOP_REASON_CONSTRAINT_CHARGING,
    WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> StopDecision.Park(ExportWaitReason.CONSTRAINTS)
    // User pause/remove never uses a WorkManager cancel (they signal the runner), so an app cancel is just a stop.
    else -> StopDecision.Requeue
}

/** Everything the worker needs from outside; tests replace [AudioExportWorker.depsProvider]. */
class AudioExportDeps(
    val dao: AudioExportDao,
    val runner: JobRunner?,
    val notifier: ExportNotifier,
    val segments: SegmentStore,
    /** Extra hooks (library registration, ...) called alongside the notification hooks. */
    val extraHooks: ExportHooks? = null,
    val clock: () -> Long = System::currentTimeMillis,
    /** Called after DONE is persisted; deletes the job's staged segments. Defaults to the segment store. */
    val afterDone: (String) -> Unit = { segments.delete(it) },
    val stopReasonOf: (AudioExportWorker) -> Int = { if (android.os.Build.VERSION.SDK_INT >= 31) it.stopReason else WorkInfo.STOP_REASON_UNKNOWN },
    /** Promotes the worker to the foreground; may throw when Android refuses a background start. */
    val promote: suspend (AudioExportWorker, ForegroundInfo) -> Unit = { w, info -> w.setForeground(info) },
    /** True when the job should park as WAITING(LOW_MEMORY) now (reader playing a heavy model, low memory). */
    val lowMemory: (AudioExportJobEntity) -> Boolean = { false },
    /** The word in "Chapter N" titles; part of the audio fingerprint recorded for later appends. */
    val chapterWord: String = "Chapter",
)

/**
 * Runs the audiobook export queue: one job at a time, lowest position first, until nothing is QUEUED.
 * Unique work [UNIQUE_WORK]; constraints (charging / battery not low) come from the global export settings.
 * Foreground type: media processing on API 35+, data sync on 29-34, none below.
 */
class AudioExportWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val deps = depsProvider(applicationContext)
        val runner = deps.runner
        if (runner == null) {
            // Jobs stay QUEUED. failure() (not retry) so there is no retry storm; the next kick (app start) tries again.
            Logger.w(TAG, "No export runner wired; jobs stay queued")
            return Result.failure()
        }
        val dao = deps.dao
        dao.resetStaleForWorkerStart()
        deps.segments.sweepOrphans(dao.observeJobsSnapshot().filter { it.status in AudioExportJobEntity.ACTIVE_STATUSES }.map { it.id }.toSet())

        var retry = false
        while (!isStopped) {
            val job = dao.nextRunnable() ?: break
            retry = runOne(deps, runner, job) || retry
            if (retry) break
        }
        deps.notifier.clearProgress()
        return if (retry) Result.retry() else Result.success()
    }

    /** Runs [job]. Returns true when the system stopped us and WorkManager should retry. */
    private suspend fun runOne(deps: AudioExportDeps, runner: JobRunner, job: AudioExportJobEntity): Boolean {
        val dao = deps.dao
        if (job.kind == AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS && mergeIntoEarlierAutoJob(dao, job)) return false
        // Atomic claim: a job removed or paused since nextRunnable() (or taken by another worker) is skipped.
        if (dao.claimJob(job.id) == 0) return false
        ExportRunState.currentJobId = job.id
        try {
            try {
                deps.promote(this, deps.notifier.foregroundInfo(job.id, job.title))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Android 12+ refuses foreground starts from the background (ForegroundServiceStartNotAllowedException).
                // Continue as a plain job: JobScheduler gives it about 10 minutes, then stops it with TIMEOUT, which
                // requeues the job (checkpoints keep the work) and retries; it is promoted next time the app is open.
                // Show an ordinary progress notification instead.
                Logger.e(TAG, "Could not run in the foreground", e)
                deps.notifier.progress(job.id, job.title, JobProgress(job.id, job.title, job.doneChapters, job.totalChapters, null, null))
            }
            val running = (dao.getJob(job.id) ?: return false).copy(startedAt = job.startedAt ?: deps.clock())
            dao.updateJob(running)

            val outcome: JobOutcome = try {
                runner.run(job.id, hooks(deps, job), stopSignal(deps, job))
            } catch (e: CancellationException) {
                withContext(NonCancellable) { onCancelled(deps, job) }
                throw e
            } catch (e: Throwable) {
                // Errors too (ExceptionInInitializerError, NoClassDefFoundError, OOM): never report a silent success.
                Logger.e(TAG, "Export job failed", e)
                val msg = if (e is Exception) e.message ?: e.javaClass.simpleName
                else "Export failed unexpectedly (${e.javaClass.simpleName}${e.message?.let { ": $it" }.orEmpty()}). Please try again or report this."
                runCatching { deps.notifier.failed(job.id, job.title, msg) }
                JobOutcome.Failed(msg)
            }

            if (isStopped) {
                // Stopped but the runner returned cooperatively: the stop reason decides, not the outcome.
                return withContext(NonCancellable) { applyStop(deps, job, deps.stopReasonOf(this@AudioExportWorker)) }
            }
            applyOutcome(deps, job, outcome)
            return false
        } finally {
            ExportRunState.clearRequests(job.id)
            ExportRunState.currentJobId = null
        }
    }

    /** Jobs sent back to the queue once in this run because rows were still PENDING when the runner said done. */
    private val requeuedOnce = HashSet<String>()

    private suspend fun onCancelled(deps: AudioExportDeps, job: AudioExportJobEntity) {
        applyStop(deps, job, deps.stopReasonOf(this))
    }

    /** Persists the stop decision; returns true when WorkManager should retry us. */
    private suspend fun applyStop(deps: AudioExportDeps, job: AudioExportJobEntity, stopReason: Int): Boolean {
        val dao = deps.dao
        val current = dao.getJob(job.id) ?: return false
        if (ExportRunState.cancelRequested(job.id) || current.status == AudioExportJobEntity.STATUS_CANCELLED) {
            dao.updateJob(current.copy(status = AudioExportJobEntity.STATUS_CANCELLED, waitReason = null, finishedAt = deps.clock()))
            deps.segments.delete(job.id)
            deps.notifier.clearProgress()
            return false
        }
        if (ExportRunState.pauseRequested(job.id)) {
            dao.setStatus(job.id, AudioExportJobEntity.STATUS_PAUSED, AudioExportJobEntity.WAIT_USER)
            deps.notifier.clearProgress()
            return false
        }
        return when (val d = decideStop(stopReason)) {
            is StopDecision.Park -> {
                dao.setStatus(job.id, AudioExportJobEntity.STATUS_WAITING, d.reason.name)
                deps.notifier.paused(job.id, job.title, d.reason)
                false
            }
            StopDecision.Requeue -> {
                dao.setStatus(job.id, AudioExportJobEntity.STATUS_QUEUED, null, null)
                true
            }
        }
    }

    private suspend fun applyOutcome(deps: AudioExportDeps, job: AudioExportJobEntity, outcome: JobOutcome) {
        val dao = deps.dao
        val current = dao.getJob(job.id) ?: return
        if (ExportRunState.cancelRequested(job.id) || current.status == AudioExportJobEntity.STATUS_CANCELLED) {
            dao.updateJob(current.copy(status = AudioExportJobEntity.STATUS_CANCELLED, waitReason = null, finishedAt = deps.clock()))
            deps.segments.delete(job.id)
            deps.notifier.clearProgress()
            return
        }
        when (outcome) {
            is JobOutcome.Done -> {
                val outputsJson = if (outcome.outputs.isNotEmpty()) ExportOutput.listToJson(outcome.outputs) else current.outputsJson
                // DONE only while no chapter is still PENDING (rows merged in late): otherwise the job runs again.
                if (dao.markDoneIfComplete(job.id, outputsJson, deps.clock()) == 0) {
                    if (requeuedOnce.add(job.id)) {
                        dao.setStatus(job.id, AudioExportJobEntity.STATUS_QUEUED, null, null)
                    } else {
                        dao.setStatus(job.id, AudioExportJobEntity.STATUS_FAILED, null, "Some chapters were left unprocessed")
                    }
                    return
                }
                // Remember the finished M4B volumes for later appends (survives "Clear finished").
                runCatching {
                    val spec = ExportSpec.fromJson(current.specJson)
                    val outs = ExportOutput.listFromJson(outputsJson)
                    if (spec != null && outs.isNotEmpty()) {
                        com.abhinavxt.novelforge.data.tts.export.ExportWiring.recordOutputs(dao, current.novelId, spec, outs, deps.chapterWord, deps.clock())
                    }
                }.onFailure { Logger.e(TAG, "Could not record outputs", it) }
                // The finished-notification and the Audio-tab entry: the runner leaves these to us, after DONE is persisted.
                runCatching {
                    val spec = ExportSpec.fromJson(current.specJson)
                    if (spec != null) hooks(deps, job).onJobDone(job.id, job.title, spec, ExportOutput.listFromJson(outputsJson))
                }.onFailure { if (it is CancellationException) throw it; Logger.e(TAG, "Done hook failed", it) }
                // Only after DONE is persisted: a crash before this can still re-assemble from the segments.
                runCatching { deps.afterDone(job.id) }.onFailure { Logger.e(TAG, "Segment cleanup failed", it) }
            }
            is JobOutcome.Failed -> dao.updateJob(
                current.copy(status = AudioExportJobEntity.STATUS_FAILED, waitReason = null, error = outcome.message, finishedAt = deps.clock())
            )
            is JobOutcome.Waiting ->
                if (outcome.reason == ExportWaitReason.USER) {
                    dao.setStatus(job.id, AudioExportJobEntity.STATUS_PAUSED, AudioExportJobEntity.WAIT_USER, outcome.message)
                } else {
                    dao.setStatus(job.id, AudioExportJobEntity.STATUS_WAITING, outcome.reason.name, outcome.message)
                }
        }
    }

    private fun stopSignal(deps: AudioExportDeps, job: AudioExportJobEntity) = object : StopSignal {
        override fun stopRequested(): ExportWaitReason? = when {
            ExportRunState.pauseRequested(job.id) -> ExportWaitReason.USER
            isStopped -> (decideStop(deps.stopReasonOf(this@AudioExportWorker)) as? StopDecision.Park)?.reason ?: ExportWaitReason.CONSTRAINTS
            else -> null
        }

        // Memory pressure only parks a job between chapters, never in the middle of one.
        override fun boundaryRequested(): ExportWaitReason? = stopRequested()
            ?: if (runCatching { deps.lowMemory(job) }.getOrDefault(false)) ExportWaitReason.LOW_MEMORY else null
    }

    private fun hooks(deps: AudioExportDeps, job: AudioExportJobEntity) = object : ExportHooks {
        private val extra = deps.extraHooks
        override suspend fun onProgress(progress: JobProgress) {
            deps.notifier.progress(job.id, job.title, progress)
            extra?.onProgress(progress)
        }
        override suspend fun onChapterDone(jobId: String, chapterId: String, ord: Int) {
            extra?.onChapterDone(jobId, chapterId, ord)
        }
        override suspend fun onJobDone(jobId: String, title: String, spec: ExportSpec, outputs: List<ExportOutput>) {
            runCatching { deps.notifier.done(jobId, title, outputs) }.onFailure { Logger.e(TAG, "Done notification failed", it) }
            extra?.onJobDone(jobId, title, spec, outputs)
        }
        override suspend fun onJobStopped(jobId: String, title: String, outcome: JobOutcome) {
            when (outcome) {
                is JobOutcome.Failed -> deps.notifier.failed(jobId, title, outcome.message)
                is JobOutcome.Waiting -> deps.notifier.paused(jobId, title, outcome.reason, outcome.message)
                is JobOutcome.Done -> Unit
            }
            extra?.onJobStopped(jobId, title, outcome)
        }
    }

    companion object {
        const val UNIQUE_WORK = "audio-export-queue"
        private const val TAG = "AudioExportWorker"

        /** Test seam: tests install their own deps. */
        @Volatile
        var depsProvider: (Context) -> AudioExportDeps = { ctx ->
            val app = ctx.applicationContext
            val db = AppDatabase.getDatabase(app)
            AudioExportDeps(
                dao = db.audioExportDao(),
                extraHooks = com.abhinavxt.novelforge.data.tts.export.LibraryRegistrar(
                    app, com.abhinavxt.novelforge.data.audiobook.AudiobookRepository(db.audiobookDao(), app), db.audioExportDao()
                ),
                runner = ExportServices.runnerFactory?.invoke(app),
                notifier = ExportNotifications(app),
                segments = ExportServices.segmentStore(app),
                chapterWord = app.getString(com.abhinavxt.novelforge.R.string.audio_export_chapter_word),
                lowMemory = ExportServices.memoryGateFactory?.invoke(app)?.let { g -> { j: AudioExportJobEntity -> g.shouldPause(j.specJson) } } ?: { false },
            )
        }
    }
}

/**
 * A follow-up auto job of a book about to run while an earlier auto job of the same book is not done (waiting, paused,
 * failed): the follow-up's chapters move into the earlier job, which runs instead, so chapters always land in order.
 */
internal suspend fun mergeIntoEarlierAutoJob(dao: AudioExportDao, job: AudioExportJobEntity): Boolean {
    val active = setOf(
        AudioExportJobEntity.STATUS_QUEUED, AudioExportJobEntity.STATUS_WAITING, AudioExportJobEntity.STATUS_PAUSED,
        AudioExportJobEntity.STATUS_FAILED,
    )
    val earlier = dao.getJobsForNovel(job.novelId)
        .filter {
            it.id != job.id && it.kind == AudioExportJobEntity.KIND_AUTO_NEW_CHAPTERS && it.status in active &&
                (it.createdAt < job.createdAt || (it.createdAt == job.createdAt && it.position < job.position))
        }
        .minByOrNull { it.createdAt } ?: return false
    return try { dao.mergeFollowUp(job.id, earlier.id) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
}

private suspend fun AudioExportDao.observeJobsSnapshot(): List<AudioExportJobEntity> =
    observeJobs().first()
