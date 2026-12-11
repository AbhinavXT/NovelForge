package com.abhinavxt.novelforge.ui.components

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.sync.E2eState
import com.abhinavxt.novelforge.data.sync.SyncCrypto
import com.abhinavxt.novelforge.data.sync.SyncOutcome
import com.abhinavxt.novelforge.ui.viewmodel.SyncUiState
import com.abhinavxt.novelforge.ui.viewmodel.SyncViewModel

/** Settings -> Sync: the reader's own WebDAV folder. No NovelForge server is involved. */
@Composable
fun SyncSettingsSection(viewModel: SyncViewModel) {
    val s by viewModel.state.collectAsState()
    var showPassword by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var showWhat by remember { mutableStateOf(false) }
    // A background sync may have paused sync since this screen was built.
    LaunchedEffect(Unit) { viewModel.refreshStatus() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Keep your library, reading positions, bookmarks and highlights the same on your devices. " +
                "It uses a WebDAV folder you provide, such as Nextcloud or a NAS. There is no NovelForge server.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = s.serverUrl,
            onValueChange = viewModel::onServerUrlChange,
            label = { Text("Server address") },
            placeholder = { Text("https://cloud.example.com/remote.php/dav/files/NAME/") },
            supportingText = { Text(s.urlError ?: "Must start with https://") },
            isError = s.urlError != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = s.username,
            onValueChange = viewModel::onUsernameChange,
            label = { Text("Username") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = s.passwordInput,
            onValueChange = viewModel::onPasswordChange,
            label = { Text("Password") },
            placeholder = { if (s.passwordSaved) Text("Saved on this device") },
            supportingText = {
                Text(
                    if (s.passwordSaved) "Leave empty to keep the saved password. It is stored encrypted and left out of backups."
                    else "Stored encrypted on this phone and left out of backups."
                )
            },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showPassword) "Hide password" else "Show password"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = s.deviceName,
            onValueChange = viewModel::onDeviceNameChange,
            label = { Text("Device name") },
            supportingText = { Text("Shown to your other devices.") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (s.pinnedFingerprint != null) {
            Text(
                "Trusted certificate: ${s.pinnedFingerprint}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = viewModel::forgetCertificate) { Text("Stop trusting this certificate") }
        }

        s.message?.let {
            Text(
                it.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (it.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = viewModel::testConnection, enabled = !s.busy) { Text("Test connection") }
            Button(onClick = viewModel::save, enabled = !s.busy) { Text(if (s.connected) "Save" else "Save and sync") }
        }
        if (s.connected) {
            OutlinedButton(onClick = viewModel::syncNow, enabled = !s.busy) {
                Text(if (s.busy) "Syncing..." else "Sync now")
            }
            Text(
                if (s.lastSyncTime > 0L) {
                    "Last synced " + DateUtils.getRelativeTimeSpanString(s.lastSyncTime) +
                        if (s.lastResult.isNotBlank()) ". ${s.lastResult}" else ""
                } else if (s.lastResult.isNotBlank()) s.lastResult else "Not synced yet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Sync automatically", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "When the app opens, after you stop reading, and every 12 hours.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = s.enabled, onCheckedChange = viewModel::setEnabled)
            }
        }

        if (s.connected) E2eSection(s, viewModel)

        if (s.pendingRemoteRemovals > 0 || s.pendingLocalRemovals > 0) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (s.pendingRemoteRemovals > 0) {
                        val n = s.pendingRemoteRemovals
                        Text(
                            "Sync is paused. Another device removed $n ${if (n == 1) "book" else "books"}. " +
                                "Remove them here too, or keep them?",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Row {
                            TextButton(onClick = viewModel::removeHere, enabled = !s.busy) { Text("Remove here") }
                            TextButton(onClick = viewModel::keepThem, enabled = !s.busy) { Text("Keep them") }
                        }
                    }
                    if (s.pendingLocalRemovals > 0) {
                        val n = s.pendingLocalRemovals
                        Text(
                            "Sync is paused. This device no longer has $n ${if (n == 1) "book" else "books"} " +
                                "that are in sync. Remove them from your other devices too? " +
                                "Sync stays paused until you answer.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        TextButton(onClick = viewModel::removeEverywhere, enabled = !s.busy) { Text("Remove everywhere") }
                    }
                }
            }
        }

        if (s.skewWarning) {
            Text(
                "The clock on one of your devices differs from the server's by more than 2 minutes. " +
                    "Set its date and time to automatic, or edits may be ordered wrongly.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        s.skippedDevices.forEach {
            Text(
                "Skipped $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        TextButton(onClick = { showWhat = !showWhat }) {
            Text(if (showWhat) "Hide what is synced" else "What is synced")
        }
        if (showWhat) {
            Text(
                "Synced: library, reading positions, bookmarks, highlights, categories, per-book looks and reading stats.\n\n" +
                    "Not synced: chapter text, covers, book files, global reader settings and API keys. " +
                    "An imported book syncs only between devices that have the same file.\n\n" +
                    "Your server's owner can read the titles, highlights and notes stored there. " +
                    "Turn on end-to-end encryption to keep them unreadable on the server.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (s.connected) {
            // An encryption flow must finish first, or its key writes could land after the clear.
            TextButton(onClick = { confirmDisconnect = true }, enabled = !s.busy) {
                Text("Disconnect", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            title = { Text("Disconnect sync?") },
            text = {
                Text(
                    "This removes the server address and password from this device and turns sync off. " +
                        "The encryption key is also removed from this device, so the passphrase is needed to reconnect. " +
                        "Nothing is deleted on the server or on your other devices."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDisconnect = false; viewModel.disconnect() }, enabled = !s.busy) { Text("Disconnect") }
            },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("Cancel") } }
        )
    }

    s.certificatePrompt?.let { fp ->
        AlertDialog(
            onDismissRequest = viewModel::declineCertificate,
            title = { Text("Trust this certificate?") },
            text = {
                Text(
                    "The server's certificate is not signed by an authority this phone knows. " +
                        "If this is your own server, check that this fingerprint (SHA-256) matches it:\n\n$fp"
                )
            },
            confirmButton = { TextButton(onClick = viewModel::trustCertificate) { Text("Trust this certificate") } },
            dismissButton = { TextButton(onClick = viewModel::declineCertificate) { Text("Cancel") } }
        )
    }
}

private enum class E2eDialog { Enable, Unlock, Change, Reset, ConfirmOff }

/** End-to-end encryption: off, on, and the states where this device needs the person. */
@Composable
private fun E2eSection(s: SyncUiState, vm: SyncViewModel) {
    var dialog by remember { mutableStateOf<E2eDialog?>(null) }
    // Close the open dialog when an action finished without an error.
    var seenTick by remember { mutableStateOf(s.e2eDoneTick) }
    LaunchedEffect(s.e2eDoneTick) {
        if (s.e2eDoneTick != seenTick) { seenTick = s.e2eDoneTick; dialog = null }
    }
    val close = { dialog = null; vm.clearE2eError() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("End-to-end encryption", style = MaterialTheme.typography.titleSmall)
        when (s.e2eNeed) {
            is SyncOutcome.PassphraseNeeded -> NeedCard(
                if (s.e2eNeed.keyChanged) "The encryption key was changed on another device. Enter the current passphrase."
                else "This sync folder is encrypted. Enter your current passphrase to confirm and keep syncing on this device.",
            ) { Button(onClick = { dialog = E2eDialog.Unlock }, enabled = !s.busy) { Text("Unlock") } }
            SyncOutcome.EncryptionTurnedOffElsewhere -> NeedCard("Encryption was turned off on another device.") {
                Button(onClick = vm::dropEncryption, enabled = !s.busy) { Text("Sync without encryption") }
                TextButton(onClick = vm::keepPaused) { Text("Keep paused") }
            }
            SyncOutcome.EncryptionChangeInterrupted -> NeedCard(
                "Turning encryption on or off did not finish. Finish it, or cancel and leave this device as it was.",
            ) {
                Button(
                    onClick = { if (s.e2e == E2eState.DISABLING) vm.turnOffEncryption() else dialog = E2eDialog.Enable },
                    enabled = !s.busy,
                ) { Text("Finish") }
                TextButton(onClick = vm::dropEncryption, enabled = !s.busy) { Text("Cancel") }
            }
            else -> {}
        }
        if (s.e2e == E2eState.ON && s.e2eNeed == null) {
            Text("Encrypted (end-to-end)", style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { dialog = E2eDialog.Change }, enabled = !s.busy) { Text("Change passphrase") }
                TextButton(onClick = { dialog = E2eDialog.Reset }, enabled = !s.busy) { Text("Reset key") }
            }
            TextButton(onClick = { dialog = E2eDialog.ConfirmOff }, enabled = !s.busy) { Text("Turn off encryption") }
        } else if (s.e2e == E2eState.OFF && s.e2eNeed == null) {
            Text(
                "Encrypt your synced data so the server only stores unreadable files.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(onClick = { dialog = E2eDialog.Enable }, enabled = !s.busy) { Text("Turn on encryption") }
        }
        if (s.busy && dialog == null) CircularProgressIndicator(Modifier.padding(4.dp))
    }

    when (dialog) {
        E2eDialog.Enable -> PassphraseDialog(
            vm, s, "Encrypt your sync folder",
            "Your library, notes and reading data will be encrypted on this phone before upload. The server, and " +
                "anyone who can see it, only stores unreadable data. Every device must enter this passphrase once.\n\n" +
                "If you forget the passphrase, the synced data cannot be recovered by anyone, including us. " +
                "The copy on the server becomes unreadable. Your books on each device are not affected; you can " +
                "start a new sync folder from any device. Devices running an older NovelForge stop syncing until " +
                "they are updated.",
            "Encrypt", "Encrypting...", repeat = true, needAck = true, onCancel = close,
        ) { p, c -> vm.enableEncryption(p, c!!) }
        E2eDialog.Unlock -> PassphraseDialog(
            vm, s, "Enter the passphrase", "The passphrase you chose when encryption was turned on.",
            "Unlock", "Unlocking...", repeat = false, needAck = false, onCancel = close,
        ) { p, _ -> vm.joinEncryption(p) }
        E2eDialog.Change -> PassphraseDialog(
            vm, s, "Change passphrase",
            "Your other devices keep working; they do not need to enter anything. Forgetting the new passphrase " +
                "makes the synced data unrecoverable.",
            "Change", "Changing...", repeat = true, needAck = false, onCancel = close,
        ) { p, c -> vm.changePassphrase(p, c!!) }
        E2eDialog.Reset -> PassphraseDialog(
            vm, s, "Reset key",
            "Makes a new encryption key and removes the other devices' old files. Enter a new passphrase " +
                "below; every other device must enter it before it syncs. Use this if you think the key leaked.",
            "Reset key", "Resetting...", repeat = true, needAck = false, onCancel = close,
        ) { p, c -> vm.resetKey(p, c!!) }
        E2eDialog.ConfirmOff -> AlertDialog(
            onDismissRequest = { if (!s.busy) close() },
            title = { Text("Turn off encryption?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Your sync data will be stored unencrypted on the server again, and the encrypted files " +
                            "are deleted. Your other devices will ask whether to sync without encryption."
                    )
                    if (s.busy) CircularProgressIndicator()
                }
            },
            confirmButton = { TextButton(onClick = vm::turnOffEncryption, enabled = !s.busy) { Text("Turn off") } },
            dismissButton = { TextButton(onClick = close, enabled = !s.busy) { Text("Cancel") } }
        )
        null -> {}
    }
}

@Composable
private fun NeedCard(text: String, actions: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
        }
    }
}

/** The passphrase lives in these fields only until the button is tapped; the arrays go to [onConfirm] and are wiped there. */
@Composable
private fun PassphraseDialog(
    viewModel: SyncViewModel,
    s: SyncUiState,
    title: String,
    body: String,
    confirmLabel: String,
    workingLabel: String,
    repeat: Boolean,
    needAck: Boolean,
    onCancel: () -> Unit,
    onConfirm: (CharArray, CharArray?) -> Unit,
) {
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var ack by remember { mutableStateOf(!needAck) }
    val opts = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
    val transform = if (show) VisualTransformation.None else PasswordVisualTransformation()
    AlertDialog(
        onDismissRequest = { if (!s.busy) onCancel() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(body, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = pass, onValueChange = { pass = it; viewModel.clearE2eError() },
                    label = { Text("Passphrase") }, singleLine = true, enabled = !s.busy,
                    visualTransformation = transform, keyboardOptions = opts,
                    isError = s.e2eError != null && !repeat,
                    supportingText = { if (repeat) Text("Use 4 or more random words, at least 12 characters.") },
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(
                                if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (show) "Hide passphrase" else "Show passphrase"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (repeat) OutlinedTextField(
                    value = again, onValueChange = { again = it; viewModel.clearE2eError() },
                    label = { Text("Repeat passphrase") }, singleLine = true, enabled = !s.busy,
                    visualTransformation = transform, keyboardOptions = opts,
                    modifier = Modifier.fillMaxWidth()
                )
                s.e2eError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                if (needAck) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ack, onCheckedChange = { ack = it }, enabled = !s.busy)
                    Text("I understand that a forgotten passphrase cannot be recovered.", style = MaterialTheme.typography.bodySmall)
                }
                if (s.busy) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.padding(4.dp))
                    Text(workingLabel)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !s.busy && ack && pass.isNotEmpty() &&
                    (!repeat || (pass == again && SyncCrypto.isValidPassphrase(pass.toCharArray()))),
                onClick = {
                    val p = pass.toCharArray()
                    val c = if (repeat) again.toCharArray() else null
                    pass = ""; again = ""
                    onConfirm(p, c)
                }
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !s.busy) { Text("Cancel") } }
    )
}
