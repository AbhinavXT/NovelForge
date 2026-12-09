package com.abhinavxt.novelforge.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import android.content.Context
import com.abhinavxt.novelforge.data.ComicHistoryRow
import com.abhinavxt.novelforge.data.HiddenLibrary
import com.abhinavxt.novelforge.data.HistoryHiddenStore
import com.abhinavxt.novelforge.data.filterHidden
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.visibleHistory
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One rendered history row, titles resolved. */
data class HistoryItem(
    val novelId: String,
    val novelTitle: String,
    val chapterLabel: String,
    val readingTimeMs: Long,
    val wordsRead: Int,
    val completedAt: Long
)

/** History rows bucketed under a day header ("Today", "Yesterday", date). */
data class HistoryDay(
    val label: String,
    val items: List<HistoryItem>
)

/**
 * Reading history (Phase 7): chronological "chapters I've read", derived
 * from the reading_stats events — no new table needed.
 */
class HistoryViewModel(
    private val repository: NovelRepository,
    private val hiddenStore: HistoryHiddenStore
) : ViewModel() {

    private val hidden = MutableStateFlow(hiddenStore.all())

    /** One row per comic series, newest first, minus entries the user removed. */
    val comics: StateFlow<List<ComicHistoryRow>> =
        combine(
            repository.getComicHistory(), hidden, repository.hiddenNovelIds(), HiddenLibrary.revealed
        ) { rows, h, hiddenNovels, shown ->
            filterHidden(visibleHistory(rows, h), { it.novelId }, hiddenNovels, shown)
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun removeComic(row: ComicHistoryRow) {
        hiddenStore.hide(row.novelId, row.lastReadAt)
        hidden.value = hiddenStore.all()
    }

    private val _items = MutableStateFlow<List<HistoryItem>>(emptyList())
    val days: StateFlow<List<HistoryDay>> =
        combine(_items, repository.hiddenNovelIds(), HiddenLibrary.revealed) { items, hiddenNovels, shown ->
            groupByDay(filterHidden(items, { it.novelId }, hiddenNovels, shown))
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _isLoading.value = true
            val rows = repository.getReadingHistory(limit = 300)

            // Resolve novel titles (same pattern as the stats screen fix)
            val titleById = rows
                .map { it.novelId }
                .distinct()
                .mapNotNull { id ->
                    repository.getNovelById(id)?.let { novel -> id to novel.title }
                }
                .toMap()

            val items = rows.map { row ->
                HistoryItem(
                    novelId = row.novelId,
                    novelTitle = titleById[row.novelId] ?: fallbackName(row.novelId),
                    chapterLabel = when {
                        row.chapterTitle != null && row.chapterNumber != null ->
                            "Ch. ${row.chapterNumber}: ${row.chapterTitle}"
                        row.chapterNumber != null -> "Chapter ${row.chapterNumber}"
                        else -> "Chapter"
                    },
                    readingTimeMs = row.readingTimeMs,
                    wordsRead = row.wordsRead,
                    completedAt = row.completedAt
                )
            }

            _items.value = items
            _isLoading.value = false
        }
    }

    private fun fallbackName(novelId: String): String {
        if (novelId.startsWith("local_")) return "Imported book"
        return novelId
            .substringAfter("_")
            .replace("-", " ")
            .replaceFirstChar { it.uppercase() }
    }

    private fun groupByDay(items: List<HistoryItem>): List<HistoryDay> {
        val dateFormat = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        val todayStart = dayStart(System.currentTimeMillis())
        val yesterdayStart = todayStart - 24L * 60 * 60 * 1000

        return items
            .groupBy { dayStart(it.completedAt) }
            .toSortedMap(compareByDescending { it })
            .map { (dayStartMs, dayItems) ->
                val label = when (dayStartMs) {
                    todayStart -> "Today"
                    yesterdayStart -> "Yesterday"
                    else -> dateFormat.format(Date(dayStartMs))
                }
                HistoryDay(label = label, items = dayItems)
            }
    }

    private fun dayStart(timestamp: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = timestamp
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    companion object {
        fun provideFactory(repository: NovelRepository, context: Context): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return HistoryViewModel(repository, HistoryHiddenStore(context)) as T
                }
            }
        }
    }
}
