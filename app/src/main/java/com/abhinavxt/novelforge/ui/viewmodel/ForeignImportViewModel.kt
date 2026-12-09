package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.abhinavxt.novelforge.data.importer.ForeignApp
import com.abhinavxt.novelforge.data.importer.ForeignBackup
import com.abhinavxt.novelforge.data.importer.ForeignEntry
import com.abhinavxt.novelforge.data.importer.ForeignImportState
import com.abhinavxt.novelforge.data.importer.ImportFormatException
import com.abhinavxt.novelforge.data.importer.SourceMatch
import com.abhinavxt.novelforge.data.importer.installedSourceCandidates
import com.abhinavxt.novelforge.data.importer.matchAll
import com.abhinavxt.novelforge.data.importer.parseForeignBackup
import com.abhinavxt.novelforge.data.importer.copyCapped
import com.abhinavxt.novelforge.worker.ForeignImportWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class ForeignImportPreview(
    val app: ForeignApp,
    val backup: ForeignBackup,
    val matches: List<Pair<ForeignEntry, SourceMatch>>,
    /** Source id to its display name, for the sources the matched titles map to. */
    val sourceNames: Map<String, String>
) {
    val matched get() = matches.count { it.second is SourceMatch.Matched }
    val unmatched get() = matches.size - matched
}

sealed interface ForeignImportUi {
    data object Pick : ForeignImportUi
    data object Reading : ForeignImportUi
    data class Preview(val preview: ForeignImportPreview) : ForeignImportUi
    data class Error(val message: String) : ForeignImportUi
    /** Import started; progress and result come from [ForeignImportState]. */
    data object Running : ForeignImportUi
}

class ForeignImportViewModel(application: Application) : AndroidViewModel(application) {

    private val _ui = MutableStateFlow<ForeignImportUi>(ForeignImportUi.Pick)
    val ui: StateFlow<ForeignImportUi> = _ui.asStateFlow()
    val progress = ForeignImportState.state

    /** Cache copy of the picked backup, not yet handed to a worker. */
    private var pendingFile: File? = null
    /** The run this screen is following; null before the first start. */
    private var currentWorkId: UUID? = null

    init {
        // Reopening the screen while an import runs (or just ended) shows it.
        if (progress.value !is ForeignImportState.State.Idle) _ui.value = ForeignImportUi.Running
        else deleteStaleFiles()
        watchWork()
    }

    private fun cacheDir() = getApplication<Application>().cacheDir

    private fun newCacheFile() = File(cacheDir(), "$FILE_PREFIX${UUID.randomUUID()}.bin")

    private fun deleteStaleFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            cacheDir().listFiles { f -> f.name.startsWith(FILE_PREFIX) }?.forEach { it.delete() }
        }
    }

    /** A job that was cancelled, failed or never ran must not leave the screen stuck on Running. */
    private fun watchWork() {
        viewModelScope.launch {
            WorkManager.getInstance(getApplication<Application>())
                .getWorkInfosForUniqueWorkFlow(ForeignImportWorker.WORK_NAME)
                .collect { infos ->
                    if (progress.value !is ForeignImportState.State.Running) return@collect
                    val info = currentWorkId?.let { id -> infos.firstOrNull { it.id == id } }
                        ?: infos.lastOrNull() ?: return@collect
                    if (info.state == WorkInfo.State.CANCELLED || info.state == WorkInfo.State.FAILED) {
                        ForeignImportState.set(ForeignImportState.State.Failed("The import did not finish"))
                    }
                }
        }
    }

    fun pick(uri: Uri) {
        _ui.value = ForeignImportUi.Reading
        discardPending()
        viewModelScope.launch {
            _ui.value = try {
                withContext(Dispatchers.IO) {
                    val file = newCacheFile()
                    try {
                        getApplication<Application>().contentResolver.openInputStream(uri)
                            ?.use { copyCapped(it, file) } ?: throw ImportFormatException("Could not open the file")
                        val backup = parseForeignBackup(file)
                        val candidates = installedSourceCandidates()
                        val matches = matchAll(backup, candidates)
                        pendingFile = file
                        ForeignImportUi.Preview(
                            ForeignImportPreview(backup.app, backup, matches, candidates.associate { it.id to it.name })
                        )
                    } catch (e: Throwable) {
                        file.delete()
                        throw e
                    }
                }
            } catch (e: ImportFormatException) {
                ForeignImportUi.Error(e.message ?: "Could not read the backup")
            } catch (e: OutOfMemoryError) {
                ForeignImportUi.Error("The backup is too large for this device to import")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ForeignImportUi.Error("Could not read the file")
            }
        }
    }

    fun start() {
        val file = pendingFile ?: return
        if (progress.value is ForeignImportState.State.Running) return
        pendingFile = null
        ForeignImportState.set(ForeignImportState.State.Running(0, 0, ""))
        _ui.value = ForeignImportUi.Running
        val request = OneTimeWorkRequestBuilder<ForeignImportWorker>()
            .setInputData(ForeignImportWorker.inputFor(file.absolutePath)).build()
        currentWorkId = request.id
        WorkManager.getInstance(getApplication<Application>())
            .enqueueUniqueWork(ForeignImportWorker.WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    fun cancel() {
        WorkManager.getInstance(getApplication<Application>()).cancelUniqueWork(ForeignImportWorker.WORK_NAME)
        // A job still waiting to start never runs its cleanup, so do it here.
        deleteStaleFiles()
        if (progress.value is ForeignImportState.State.Running) {
            ForeignImportState.set(ForeignImportState.State.Failed("Import cancelled"))
        }
    }

    fun reset() {
        discardPending()
        ForeignImportState.set(ForeignImportState.State.Idle)
        _ui.value = ForeignImportUi.Pick
    }

    private fun discardPending() {
        pendingFile?.let { f -> viewModelScope.launch(Dispatchers.IO) { f.delete() } }
        pendingFile = null
    }

    override fun onCleared() {
        pendingFile?.delete()
    }

    private companion object {
        const val FILE_PREFIX = "foreign_import_"
    }
}
