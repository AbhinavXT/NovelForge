package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.manga.ComicStoragePrefs
import com.abhinavxt.novelforge.data.manga.MangaPaths
import com.abhinavxt.novelforge.data.manga.PageShrink
import com.abhinavxt.novelforge.worker.MangaStorageMoveWorker
import kotlinx.coroutines.delay

/** Settings → Storage: where comic pages are kept (internal or SD card) and the optional page shrink. */
@Composable
fun ComicStorageSection() {
    val context = LocalContext.current
    val prefs = remember { ComicStoragePrefs(context) }
    var shrink by remember { mutableStateOf(prefs.shrinkWidth) }
    var tick by remember { mutableStateOf(0) }
    var confirmBase by remember { mutableStateOf<String?>(null) }
    var confirmInternal by remember { mutableStateOf(false) }
    var confirmAbandon by remember { mutableStateOf(false) }
    var abandonResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Poll the few values a move changes; cheap, and only while the section is on screen.
    LaunchedEffect(Unit) { while (true) { delay(1500); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick
    val volumes = prefs.removableVolumes()
    val activeBase = prefs.externalBase
    val cardMissing = activeBase != null && !MangaPaths.isRootAvailable()
    // A pending move with the card gone is stuck, not running: leave the choices open so the user can switch anyway.
    val moving = prefs.pendingMove != null && !cardMissing
    val error = prefs.lastError

    Text("Comic pages", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    Text(
        "Downloaded source comics can be kept on an SD card. Imported comics always stay in the app.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(8.dp))
    Text("Stored on", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
    Column(Modifier.selectableGroup()) {
        StorageChoice("Internal storage", activeBase == null, enabled = !moving) { if (activeBase != null) { if (cardMissing) confirmAbandon = true else confirmInternal = true } }
        if (volumes.isNotEmpty() || activeBase != null) {
            val card = volumes.firstOrNull()?.path
            StorageChoice(
                if (cardMissing) "SD card (not available)" else "SD card",
                activeBase != null,
                enabled = !moving && card != null && activeBase == null
            ) { confirmBase = card }
        }
    }
    when {
        moving -> Text("Moving comic pages… this continues in the background.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        cardMissing -> Text(MangaPaths.UNAVAILABLE_MESSAGE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        abandonResult != null -> Text(abandonResult!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        error != null -> Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }

    Spacer(Modifier.height(12.dp))
    Text("Shrink downloaded pages", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
    Text(
        "New downloads wider than this are re-encoded smaller to save space. Pages already downloaded are not changed.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Column(Modifier.selectableGroup()) {
        PageShrink.CHOICES.forEach { w ->
            StorageChoice(if (w == 0) "Off" else "$w px wide", shrink == w) { shrink = w; prefs.shrinkWidth = w }
        }
    }

    confirmBase?.let { base ->
        AlertDialog(
            onDismissRequest = { confirmBase = null },
            title = { Text("Move comics to the SD card?") },
            text = {
                Text(
                    "Downloaded comic pages are copied to the card, checked, and then removed from the phone. " +
                        "The card's app folder is deleted when you uninstall NovelForge, and the pages are unavailable while the card is out."
                )
            },
            confirmButton = { TextButton(onClick = { confirmBase = null; MangaStorageMoveWorker.start(context, base) }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { confirmBase = null }) { Text("Cancel") } }
        )
    }
    if (confirmAbandon) {
        AlertDialog(
            onDismissRequest = { confirmAbandon = false },
            title = { Text("SD card not available") },
            text = { Text("SD card not available — switch anyway and mark its downloads as not downloaded? Chapters whose pages were on the card can be downloaded again.") },
            confirmButton = { TextButton(onClick = { confirmAbandon = false; scope.launch { abandonResult = try { MangaStorageMoveWorker.abandonCard(context) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { "Could not switch storage: ${e.message ?: "unknown error"}" } } }) { Text("Switch anyway") } },
            dismissButton = { TextButton(onClick = { confirmAbandon = false }) { Text("Cancel") } }
        )
    }
    if (confirmInternal) {
        AlertDialog(
            onDismissRequest = { confirmInternal = false },
            title = { Text("Move comics back to the phone?") },
            text = { Text("Downloaded comic pages are copied from the card, checked, and then removed from it.") },
            confirmButton = { TextButton(onClick = { confirmInternal = false; MangaStorageMoveWorker.start(context, null) }) { Text("Move") } },
            dismissButton = { TextButton(onClick = { confirmInternal = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun StorageChoice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
