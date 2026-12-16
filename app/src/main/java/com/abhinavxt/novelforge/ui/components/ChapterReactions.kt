package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.novelforge.data.database.ChapterReactionRow

val REACTION_EMOJI = listOf("😂", "😮", "😢", "😡", "❤️")

/** Book page: the reader's reactions in chapter order, tap to open the chapter. Nothing when empty. */
@Composable
fun ReactionsSection(rows: List<ChapterReactionRow>, onOpenChapter: (chapterId: String) -> Unit) {
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Reactions", style = MaterialTheme.typography.titleMedium)
        rows.forEach { r ->
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpenChapter(r.chapterId) }.padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(r.emoji, fontSize = 22.sp)
                Column {
                    Text(r.chapterTitle, style = MaterialTheme.typography.bodyMedium)
                    if (!r.note.isNullOrBlank()) {
                        Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
