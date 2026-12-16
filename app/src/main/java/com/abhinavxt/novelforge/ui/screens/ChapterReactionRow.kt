package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.novelforge.data.database.ChapterReactionEntity
import com.abhinavxt.novelforge.ui.components.REACTION_EMOJI
import kotlinx.coroutines.flow.Flow

private val REACTION_NAMES = mapOf("😂" to "Funny", "😮" to "Surprised", "😢" to "Sad", "😡" to "Angry", "❤️" to "Love")

/** End-of-chapter reaction picker: five emoji (tap again to clear) and a one-line note saved on Done. */
@Composable
internal fun ChapterReactionRow(
    chapterId: String,
    reactionFor: (String) -> Flow<ChapterReactionEntity?>,
    onReact: (chapterId: String, emoji: String?, note: String?) -> Unit,
    colors: ThemeColors
) {
    val flow = remember(chapterId) { reactionFor(chapterId) }
    val saved by flow.collectAsState(initial = null)
    var note by remember(chapterId, saved?.note) { mutableStateOf(saved?.note.orEmpty()) }
    // Save an edited note on Done, on focus loss and when the row leaves composition.
    val latest by rememberUpdatedState(Triple(saved, note, chapterId))
    fun commit() {
        val (s, n, id) = latest
        if (s != null && n != s.note.orEmpty()) onReact(id, s.emoji, n)
    }
    DisposableEffect(Unit) { onDispose { commit() } }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            REACTION_EMOJI.forEach { e ->
                val on = saved?.emoji == e
                Text(
                    e, fontSize = 26.sp,
                    modifier = Modifier.clip(CircleShape)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${REACTION_NAMES[e] ?: "Reaction"}${if (on) ", selected" else ""}"
                            selected = on
                        }
                        .background(if (on) colors.secondaryText.copy(alpha = 0.3f) else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable(role = Role.Button) {
                            if (on) { note = ""; onReact(chapterId, null, null) } else onReact(chapterId, e, note)
                        }
                        .padding(10.dp)
                )
            }
        }
        if (saved != null) {
            OutlinedTextField(
                value = note, onValueChange = { note = it.replace("\n", "") },
                placeholder = { Text("Add a note") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commit() }),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    .onFocusChanged { if (!it.isFocused) commit() }
            )
        }
    }
}
