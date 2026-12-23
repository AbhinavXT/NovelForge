package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.database.AudioExportDao
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.export.AudioExportQueue
import com.abhinavxt.novelforge.data.tts.export.ExportOutput
import com.abhinavxt.novelforge.data.tts.export.ExportQueuePrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One row of the exports screen: the job plus what the UI derives from it. */
data class ExportJobRow(
    val job: AudioExportJobEntity,
    /** 0..100 */
    val percent: Int,
    val etaSeconds: Long?,
    val outputs: List<ExportOutput>,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
) {
    val isRunning get() = job.status == AudioExportJobEntity.STATUS_RUNNING || job.status == AudioExportJobEntity.STATUS_ASSEMBLING
    val isFinished get() = job.status in FINISHED
    companion object {
        val FINISHED = setOf(
            AudioExportJobEntity.STATUS_DONE, AudioExportJobEntity.STATUS_FAILED, AudioExportJobEntity.STATUS_CANCELLED,
            AudioExportJobEntity.STATUS_ARCHIVED
        )
    }
}

/** Jobs that can be reordered: waiting their turn, not running, not finished. */
private val MOVABLE = setOf(
    AudioExportJobEntity.STATUS_QUEUED, AudioExportJobEntity.STATUS_PAUSED, AudioExportJobEntity.STATUS_WAITING
)

/** Running first, then the rest of the queue in order, then finished jobs (newest first). */
fun orderForDisplay(jobs: List<AudioExportJobEntity>): List<AudioExportJobEntity> {
    fun rank(j: AudioExportJobEntity) = when (j.status) {
        AudioExportJobEntity.STATUS_RUNNING, AudioExportJobEntity.STATUS_ASSEMBLING -> 0
        in MOVABLE -> 1
        else -> 2
    }
    val (finished, live) = jobs.partition { rank(it) == 2 }
    return live.sortedWith(compareBy({ rank(it) }, { it.position }, { it.createdAt })) +
        finished.sortedByDescending { it.finishedAt ?: it.createdAt }
}

/** ETA from the measured synthesis speed: remaining characters x (synthesis ms per character). Null until measurable. */
fun etaSeconds(job: AudioExportJobEntity): Long? {
    if (job.doneChars <= 0 || job.synthMsSpent <= 0 || job.totalChars <= job.doneChars) return null
    return (job.totalChars - job.doneChars) * job.synthMsSpent / job.doneChars / 1000
}

fun percentDone(job: AudioExportJobEntity): Int = when {
    job.status == AudioExportJobEntity.STATUS_DONE -> 100
    job.totalChars > 0 -> (job.doneChars * 100 / job.totalChars).toInt().coerceIn(0, 100)
    job.totalChars == 0L && job.totalChapters > 0 -> (job.doneChapters * 100 / job.totalChapters).coerceIn(0, 100)
    else -> 0
}

/**
 * The full queue order after moving [id] one step ([delta] = -1 up, +1 down) among the movable jobs, or null if it
 * cannot move. Jobs that are not movable keep their slots.
 */
fun reorderedIds(jobs: List<AudioExportJobEntity>, id: String, delta: Int): List<String>? {
    val ordered = orderForDisplay(jobs)
    val movable = ordered.filter { it.status in MOVABLE }
    val from = movable.indexOfFirst { it.id == id }
    val to = from + delta
    if (from < 0 || to !in movable.indices) return null
    val swapped = movable.toMutableList().also { java.util.Collections.swap(it, from, to) }
    var next = 0
    return ordered.map { if (it.status in MOVABLE) swapped[next++].id else it.id }
}

class AudioExportsViewModel(
    private val dao: AudioExportDao,
    private val queue: AudioExportQueue,
    private val prefs: ExportQueuePrefs,
) : ViewModel() {

    val rows: Flow<List<ExportJobRow>> = dao.observeJobs().map { all ->
        val jobs = all.filter { it.status != AudioExportJobEntity.STATUS_ARCHIVED && it.status != AudioExportJobEntity.STATUS_CANCELLED }
        val ordered = orderForDisplay(jobs)
        val movable = ordered.filter { it.status in MOVABLE }.map { it.id }
        ordered.map { j ->
            val i = movable.indexOf(j.id)
            ExportJobRow(
                job = j,
                percent = percentDone(j),
                etaSeconds = if (j.status == AudioExportJobEntity.STATUS_RUNNING) etaSeconds(j) else null,
                outputs = ExportOutput.listFromJson(j.outputsJson),
                canMoveUp = i > 0,
                canMoveDown = i >= 0 && i < movable.lastIndex,
            )
        }
    }

    private val _onlyCharging = MutableStateFlow(prefs.onlyWhileCharging)
    val onlyWhileCharging: StateFlow<Boolean> = _onlyCharging.asStateFlow()
    private val _batteryNotLow = MutableStateFlow(prefs.batteryNotLow)
    val batteryNotLow: StateFlow<Boolean> = _batteryNotLow.asStateFlow()

    fun setOnlyWhileCharging(on: Boolean) {
        prefs.onlyWhileCharging = on
        _onlyCharging.value = on
        viewModelScope.launch { queue.kick() }
    }

    fun setBatteryNotLow(on: Boolean) {
        prefs.batteryNotLow = on
        _batteryNotLow.value = on
        viewModelScope.launch { queue.kick() }
    }

    fun pause(id: String) { viewModelScope.launch { queue.pause(id) } }
    fun resume(id: String) { viewModelScope.launch { queue.resume(id) } }

    /** Running job: only signals the worker (it writes CANCELLED, which the list hides). Finished job: drops its row. Others: deleted. */
    fun remove(id: String) {
        viewModelScope.launch {
            val job = dao.getJob(id) ?: return@launch
            when {
                job.status in ExportJobRow.FINISHED -> queue.removeFinished(id)
                job.status == AudioExportJobEntity.STATUS_RUNNING || job.status == AudioExportJobEntity.STATUS_ASSEMBLING -> queue.remove(id)
                else -> { queue.remove(id); dao.deleteJob(id) } // not running: gone at once, no leftover Cancelled row
            }
        }
    }

    fun move(id: String, delta: Int) {
        viewModelScope.launch {
            val order = reorderedIds(dao.observeJobs().first(), id, delta) ?: return@launch
            queue.reorder(order)
        }
    }

    fun clearFinished() { viewModelScope.launch { queue.clearFinished() } }

    companion object {
        fun provideFactory(context: Context): ViewModelProvider.Factory {
            val app = context.applicationContext
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val dao = AppDatabase.getDatabase(app).audioExportDao()
                    return AudioExportsViewModel(dao, AudioExportQueue(app, dao), ExportQueuePrefs(app)) as T
                }
            }
        }
    }
}
