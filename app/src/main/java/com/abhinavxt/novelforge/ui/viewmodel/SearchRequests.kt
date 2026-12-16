package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.source.SearchTypeFilter
import kotlinx.coroutines.flow.MutableStateFlow

/** A request from another screen to run a global search; set it, then navigate to the Search route. */
data class SearchRequest(
    val query: String,
    val altTitles: List<String> = emptyList(),
    val type: SearchTypeFilter? = null,
)

object SearchRequests {
    val pending = MutableStateFlow<SearchRequest?>(null)
}
