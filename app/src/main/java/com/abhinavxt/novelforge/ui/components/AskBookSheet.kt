package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.ai.ReaderAssistant
import kotlinx.coroutines.launch

/** "Ask the book": a question answered only from the chapters read so far. Nothing is sent until Ask is tapped. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskBookSheet(
    title: String,
    novelId: String,
    assistant: ReaderAssistant,
    position: suspend () -> Pair<Int, Int?>?,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<AiReply?>(null) }
    fun run() {
        if (question.isBlank()) return
        reply = AiReply.Loading
        scope.launch {
            val at = position()
            reply = if (at == null) AiReply.Problem(NO_READ_TEXT)
            else assistant.askAboutBook(novelId, question, at.first, at.second).toReply(NO_READ_TEXT)
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp).padding(bottom = 32.dp)
        ) {
            Text("Ask the book", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (title.isNotBlank()) {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "Answers use only the chapters you've read, so there are no spoilers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text("Your question") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = ::run,
                enabled = question.isNotBlank() && reply != AiReply.Loading,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Ask") }
            reply?.let {
                Spacer(Modifier.height(16.dp))
                AiReplyView(it, onRetry = ::run)
            }
        }
    }
}

private const val NO_READ_TEXT = "None of the chapters you've read are saved on this device, so there's nothing to answer from."
