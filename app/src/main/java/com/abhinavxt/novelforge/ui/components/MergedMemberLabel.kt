package com.abhinavxt.novelforge.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.abhinavxt.novelforge.data.NovelRepository

/** Ids of the sources that are part of a merged book in the library. Empty outside [ProvideMergedMemberIds]. */
val LocalMergedMemberIds = staticCompositionLocalOf<Set<String>> { emptySet() }

/** Makes the merged-source ids available to Browse and Search result items below it. */
@Composable
fun ProvideMergedMemberIds(repository: NovelRepository, content: @Composable () -> Unit) {
    val ids by repository.observeMergedMemberIds().collectAsState(initial = emptySet())
    CompositionLocalProvider(LocalMergedMemberIds provides ids, content = content)
}

/** "In library (merged)" for a result that is one of the sources of a merged book. */
@Composable
fun MergedMemberLabel(novelId: String, modifier: Modifier = Modifier) {
    if (novelId in LocalMergedMemberIds.current) {
        Text(
            text = "In library (merged)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = modifier
        )
    }
}
