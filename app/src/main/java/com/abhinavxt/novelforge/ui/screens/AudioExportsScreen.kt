package com.abhinavxt.novelforge.ui.screens

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import com.abhinavxt.novelforge.data.tts.export.ExportLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.data.database.AudioExportJobEntity
import com.abhinavxt.novelforge.data.tts.export.ExportWaitReason
import com.abhinavxt.novelforge.data.tts.export.formatEta
import com.abhinavxt.novelforge.ui.viewmodel.AudioExportsViewModel
import com.abhinavxt.novelforge.ui.viewmodel.ExportJobRow

/** Plain-language explanation for each reason a job is parked. */
@StringRes
fun waitReasonText(reason: String?): Int = when (runCatching { ExportWaitReason.valueOf(reason ?: "") }.getOrNull()) {
    ExportWaitReason.USER -> R.string.audio_exports_wait_user
    ExportWaitReason.TIME_LIMIT -> R.string.audio_exports_wait_time_limit
    ExportWaitReason.STORAGE_FULL -> R.string.audio_exports_wait_storage_full
    ExportWaitReason.LOW_MEMORY -> R.string.audio_exports_wait_low_memory
    ExportWaitReason.CONTENT -> R.string.audio_exports_wait_content
    ExportWaitReason.CONSTRAINTS -> R.string.audio_exports_wait_constraints
    ExportWaitReason.VOICE_MISSING -> R.string.audio_exports_wait_voice_missing
    ExportWaitReason.NETWORK -> R.string.audio_exports_wait_network
    null -> R.string.audio_exports_wait_unknown
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioExportsScreen(
    onBack: () -> Unit,
    onOpenAudio: (novelId: String) -> Unit = {},
    viewModel: AudioExportsViewModel = viewModel(factory = AudioExportsViewModel.provideFactory(LocalContext.current)),
) {
    val rows by viewModel.rows.collectAsState(initial = emptyList())
    val charging by viewModel.onlyWhileCharging.collectAsState()
    val batteryNotLow by viewModel.batteryNotLow.collectAsState()
    var confirmRemove by remember { mutableStateOf<AudioExportJobEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.audio_exports_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.audio_exports_back))
                    }
                },
                actions = {
                    if (rows.any { it.isFinished }) {
                        TextButton(onClick = viewModel::clearFinished) { Text(stringResource(R.string.audio_exports_clear_finished)) }
                    }
                },
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingSwitch(stringResource(R.string.audio_exports_only_charging), charging, viewModel::setOnlyWhileCharging)
                SettingSwitch(stringResource(R.string.audio_exports_battery_not_low), batteryNotLow, viewModel::setBatteryNotLow)
            }
            if (rows.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.audio_exports_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    )
                }
            }
            items(rows, key = { it.job.id }) { row ->
                JobCard(
                    row = row,
                    onPause = { viewModel.pause(row.job.id) },
                    onResume = { viewModel.resume(row.job.id) },
                    onRemove = { if (row.isRunning) confirmRemove = row.job else viewModel.remove(row.job.id) },
                    onUp = { viewModel.move(row.job.id, -1) },
                    onDown = { viewModel.move(row.job.id, 1) },
                    onOpenAudio = { onOpenAudio(row.job.novelId) },
                )
            }
        }
    }

    confirmRemove?.let { job ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text(stringResource(R.string.audio_exports_remove_running_title)) },
            text = { Text(stringResource(R.string.audio_exports_remove_running_body, job.title)) },
            confirmButton = {
                TextButton(onClick = { viewModel.remove(job.id); confirmRemove = null }) {
                    Text(stringResource(R.string.audio_exports_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

/** Waits that end on their own: the button says Try now instead of Resume. */
private val AUTOMATIC_WAITS = setOf(
    AudioExportJobEntity.WAIT_NETWORK, AudioExportJobEntity.WAIT_CONSTRAINTS,
    AudioExportJobEntity.WAIT_LOW_MEMORY, AudioExportJobEntity.WAIT_TIME_LIMIT,
)

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun JobCard(
    row: ExportJobRow,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onOpenAudio: () -> Unit,
) {
    val job = row.job
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(job.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val status = when (job.status) {
                AudioExportJobEntity.STATUS_RUNNING -> stringResource(R.string.audio_exports_status_running, row.percent)
                AudioExportJobEntity.STATUS_ASSEMBLING -> stringResource(R.string.audio_exports_status_assembling)
                AudioExportJobEntity.STATUS_QUEUED -> stringResource(R.string.audio_exports_status_queued)
                AudioExportJobEntity.STATUS_PAUSED, AudioExportJobEntity.STATUS_WAITING ->
                    if (job.waitReason == null && job.status == AudioExportJobEntity.STATUS_PAUSED)
                        stringResource(R.string.audio_exports_status_paused)
                    else stringResource(waitReasonText(job.waitReason))
                AudioExportJobEntity.STATUS_DONE -> stringResource(R.string.audio_exports_status_done)
                AudioExportJobEntity.STATUS_CANCELLED -> stringResource(R.string.audio_exports_status_cancelled)
                else -> stringResource(R.string.audio_exports_status_failed_unknown)
            }
            Text(
                status, style = MaterialTheme.typography.bodySmall,
                color = if (job.status == AudioExportJobEntity.STATUS_FAILED) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (row.isRunning) {
                if (job.status == AudioExportJobEntity.STATUS_RUNNING) {
                    LinearProgressIndicator(progress = { row.percent / 100f }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                val eta = formatEta(LocalContext.current, row.etaSeconds)
                Text(
                    stringResource(R.string.audio_exports_chapter_progress, job.doneChapters, job.totalChapters) +
                        (eta?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (job.status == AudioExportJobEntity.STATUS_DONE) {
                row.outputs.firstOrNull()?.let { out ->
                    val ctx = LocalContext.current
                    val name by produceState(Uri.decode(out.uri).substringAfterLast('/').substringAfterLast(':'), out.uri) {
                        value = withContext(Dispatchers.IO) { ExportLocation.describe(ctx, out.uri) }
                    }
                    Text(stringResource(R.string.audio_exports_saved_to, name), style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (job.status == AudioExportJobEntity.STATUS_DONE) {
                    TextButton(onClick = onOpenAudio) { Text(stringResource(R.string.audio_exports_open_audio)) }
                }
                Spacer(Modifier.weight(1f))
                if (row.canMoveUp) IconButton(onClick = onUp) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.audio_exports_move_up))
                }
                if (row.canMoveDown) IconButton(onClick = onDown) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.audio_exports_move_down))
                }
                when (job.status) {
                    AudioExportJobEntity.STATUS_RUNNING, AudioExportJobEntity.STATUS_QUEUED -> IconButton(onClick = onPause) {
                        Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.audio_exports_pause))
                    }
                    AudioExportJobEntity.STATUS_PAUSED, AudioExportJobEntity.STATUS_WAITING ->
                        if (job.status == AudioExportJobEntity.STATUS_WAITING && job.waitReason in AUTOMATIC_WAITS) {
                            TextButton(onClick = onResume) { Text(stringResource(R.string.audio_exports_try_now)) }
                        } else IconButton(onClick = onResume) {
                            Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.audio_exports_resume))
                        }
                    AudioExportJobEntity.STATUS_FAILED -> TextButton(onClick = onResume) {
                        Text(stringResource(R.string.audio_exports_retry))
                    }
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.audio_exports_remove))
                }
            }
        }
    }
}
