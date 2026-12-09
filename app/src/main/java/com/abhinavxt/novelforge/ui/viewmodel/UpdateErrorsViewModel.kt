package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.filterHidden
import com.abhinavxt.novelforge.data.database.UpdateErrorEntity
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.worker.UpdateCheckerWorker
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** WorkManager input data is limited to about 10 KB, so a retry names at most this many titles. */
const val RETRY_BATCH_SIZE = 200

/** Failed titles that share one error message. */
data class UpdateErrorGroup(val message: String, val items: List<UpdateErrorEntity>)

/** Groups by message: biggest group first (ties by message), titles A-Z inside each. */
fun groupUpdateErrors(errors: List<UpdateErrorEntity>): List<UpdateErrorGroup> =
    errors.groupBy { it.message.trim().ifEmpty { "Unknown error" } }
        .map { (message, items) ->
            UpdateErrorGroup(message, items.sortedBy { it.novelTitle.lowercase() })
        }
        .sortedWith(compareByDescending<UpdateErrorGroup> { it.items.size }.thenBy { it.message })

/** Ids split into worker-sized requests. */
fun retryBatches(ids: List<String>, size: Int = RETRY_BATCH_SIZE): List<List<String>> =
    ids.distinct().chunked(size)

class UpdateErrorsViewModel(
    private val repository: NovelRepository,
    private val appContext: Context
) : ViewModel() {

    val groups: StateFlow<List<UpdateErrorGroup>?> = combine(
        repository.updateErrors(), repository.hiddenNovelIds(), HiddenLibrary.revealed
    ) { errors, hidden, shown -> groupUpdateErrors(filterHidden(errors, { it.novelId }, hidden, shown)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun retry(novelId: String) = retryAll(listOf(novelId))

    fun retryAll(ids: List<String>) {
        if (ids.isEmpty()) return
        // One request: the worker splits it into batches and runs them in order.
        UpdateCheckerWorker.runNow(appContext, novelIds = ids)
    }

    fun dismiss(novelId: String) {
        viewModelScope.launch { repository.clearUpdateError(novelId) }
    }

    fun clearAll() {
        viewModelScope.launch { repository.clearAllUpdateErrors() }
    }

    suspend fun loadNovel(novelId: String): Novel? = repository.getNovelById(novelId)

    companion object {
        fun provideFactory(repository: NovelRepository, context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    UpdateErrorsViewModel(repository, context.applicationContext) as T
            }
    }
}
