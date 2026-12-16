package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.recs.RecCandidate
import com.abhinavxt.novelforge.ui.viewmodel.MoreLikeUi

/** At most this many covers show on the card. */
const val WHAT_NEXT_MAX = 6

/** The covers the card shows. */
internal fun whatNextItems(items: List<RecCandidate>?): List<RecCandidate> = items.orEmpty().take(WHAT_NEXT_MAX)

/**
 * "What next" after the last chapter of a finished book: cached or loaded "More like this" covers (tap opens the
 * book), or a button that loads them (network only on that tap). [onMore] opens the book's own page.
 */
@Composable
fun WhatNextCard(
    state: MoreLikeUi,
    onLoad: () -> Unit,
    onOpenNovel: (id: String) -> Unit,
    onMore: () -> Unit,
    textColor: Color,
    secondaryColor: Color,
    modifier: Modifier = Modifier
) {
    val items = whatNextItems(state.items)
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            "What next", Modifier.semantics { heading() }, color = textColor,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        when {
            state.loading && items.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = secondaryColor)
                Spacer(Modifier.width(12.dp))
                Text("Finding similar books...", color = secondaryColor, style = MaterialTheme.typography.bodyMedium)
            }
            state.items == null -> Column {
                OutlinedButton(onClick = onLoad) { Text("Find more like this") }
                if (state.failed) Text("Could not load suggestions. Try again.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            items.isEmpty() -> Text("Nothing found", color = secondaryColor, style = MaterialTheme.typography.bodyMedium)
            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(items, key = { it.id }) { c ->
                    Column(Modifier.width(100.dp).clickable(onClickLabel = "Open details") { onOpenNovel(c.id) }) {
                        NovelCover(coverUrl = c.coverUrl, width = 100.dp, height = 140.dp)
                        Spacer(Modifier.height(6.dp))
                        Text(c.title, color = textColor, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        TextButton(onClick = onMore) { Text("More") }
    }
}
