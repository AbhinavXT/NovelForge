package com.abhinavxt.novelforge.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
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
import com.abhinavxt.novelforge.data.importer.readCapped
import com.abhinavxt.novelforge.worker.ForeignImportWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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

    private var pendingBytes: ByteArray? = null

    init {
        // Reopening the screen while an import runs (or just ended) shows it.
        if (progress.value !is ForeignImportState.State.Idle) _ui.value = ForeignImportUi.Running
    }

    fun pick(uri: Uri) {
        _ui.value = ForeignImportUi.Reading
        viewModelScope.launch {
            _ui.value = try {
                withContext(Dispatchers.IO) {
                    val bytes = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.use { readCapped(it) } ?: throw ImportFormatException("Could not open the file")
                    val backup = parseForeignBackup(bytes)
                    val candidates = installedSourceCandidates()
                    val matches = matchAll(backup, candidates)
                    pendingBytes = bytes
                    ForeignImportUi.Preview(
                        ForeignImportPreview(backup.app, backup, matches, candidates.associate { it.id to it.name })
                    )
                }
            } catch (e: ImportFormatException) {
                ForeignImportUi.Error(e.message ?: "Could not read the backup")
            } catch (e: Exception) {
                ForeignImportUi.Error("Could not read the file")
            }
        }
    }

    fun start() {
        val bytes = pendingBytes ?: return
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val file = withContext(Dispatchers.IO) {
                File(ctx.cacheDir, "foreign_import.bin").also { it.writeBytes(bytes) }
            }
            ForeignImportState.set(ForeignImportState.State.Running(0, 0, ""))
            _ui.value = ForeignImportUi.Running
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                ForeignImportWorker.WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<ForeignImportWorker>()
                    .setInputData(ForeignImportWorker.inputFor(file.absolutePath)).build()
            )
        }
    }

    fun cancel() {
        WorkManager.getInstance(getApplication<Application>()).cancelUniqueWork(ForeignImportWorker.WORK_NAME)
    }

    fun reset() {
        pendingBytes = null
        ForeignImportState.set(ForeignImportState.State.Idle)
        _ui.value = ForeignImportUi.Pick
    }
}
