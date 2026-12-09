package com.abhinavxt.novelforge.ui.components

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.worker.AutoBackupWorker

private val INTERVALS = listOf(12 to "12 h", 24 to "Daily", 72 to "3 days", 168 to "Weekly")
private val KEEPS = listOf(3, 5, 10, 20)

/** Settings card for scheduled automatic backups. State mirrors AutoBackupWorker's prefs. */
@Composable
fun AutoBackupSection() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(AutoBackupWorker.isEnabled(context)) }
    var folder by remember { mutableStateOf(AutoBackupWorker.getFolderUri(context)) }
    var interval by remember { mutableIntStateOf(AutoBackupWorker.getIntervalHours(context)) }
    var keep by remember { mutableIntStateOf(AutoBackupWorker.getKeepCount(context)) }
    var lastError by remember { mutableStateOf(AutoBackupWorker.getLastError(context)) }
    var last by remember { mutableLongStateOf(AutoBackupWorker.getLastBackupTime(context)) }

    // The worker writes these from the background; follow them so the status updates while the screen is open.
    DisposableEffect(context) {
        val prefs = context.getSharedPreferences(AutoBackupWorker.PREFS_NAME, android.content.Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            last = AutoBackupWorker.getLastBackupTime(context)
            lastError = AutoBackupWorker.getLastError(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        // Catch a write that landed between composition and registration.
        last = AutoBackupWorker.getLastBackupTime(context)
        lastError = AutoBackupWorker.getLastError(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            // Persist access across reboots, otherwise the worker loses the folder
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            AutoBackupWorker.setFolderUri(context, uri.toString())
            folder = uri.toString()
            lastError = null
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Automatic backups",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = when {
                            folder == null -> "Choose a folder to enable"
                            last > 0L -> "Last: " +
                                android.text.format.DateUtils.getRelativeTimeSpanString(last)
                            else -> "No backup yet"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (lastError != null) {
                        Text(
                            text = "Last attempt failed: $lastError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { checked ->
                        if (checked && folder == null) {
                            folderPicker.launch(null)
                        } else {
                            AutoBackupWorker.setEnabled(context, checked)
                            enabled = checked
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text("Every", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                INTERVALS.forEach { (hours, label) ->
                    FilterChip(
                        selected = interval == hours,
                        onClick = {
                            interval = hours
                            AutoBackupWorker.setIntervalHours(context, hours)
                        },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text("Keep", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KEEPS.forEach { n ->
                    FilterChip(
                        selected = keep == n,
                        onClick = {
                            keep = n
                            AutoBackupWorker.setKeepCount(context, n)
                        },
                        label = { Text("$n") }
                    )
                }
            }
            Text(
                text = "Only files named novel_forge_auto_* are pruned; your manual backups are never deleted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row {
                TextButton(onClick = { folderPicker.launch(null) }) {
                    Text(if (folder == null) "Choose backup folder" else "Change backup folder")
                }
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(
                    enabled = folder != null,
                    onClick = {
                        AutoBackupWorker.runNow(context)
                        android.widget.Toast.makeText(
                            context, "Backing up in the background", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                ) { Text("Back up now") }
            }
        }
    }
}
