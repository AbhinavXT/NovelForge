package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.BackupSection
import com.abhinavxt.novelforge.data.BackupSelection

/** Pick what a manual backup contains. Library and reading progress are always included. */
@Composable
fun BackupOptionsDialog(
    initial: BackupSelection,
    onConfirm: (BackupSelection) -> Unit,
    onDismiss: () -> Unit
) {
    var selection by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose what to back up") },
        text = {
            Column {
                Text(
                    "Library and reading progress are always included.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                BackupSection.values().forEach { section ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = section in selection,
                            onCheckedChange = { selection = selection.toggled(section, it) }
                        )
                        Text(section.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onConfirm(selection) }) { Text("Back up") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
