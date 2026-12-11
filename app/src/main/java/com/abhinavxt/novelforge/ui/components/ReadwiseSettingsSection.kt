package com.abhinavxt.novelforge.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.export.ReadwiseClient
import com.abhinavxt.novelforge.data.export.ReadwiseResult
import com.abhinavxt.novelforge.data.source.SourceHttp
import com.abhinavxt.novelforge.ui.screens.READWISE_TOKEN
import com.abhinavxt.novelforge.ui.screens.readwiseStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Paste a Readwise access token; it is stored encrypted on this device and only sent to readwise.io. */
@Composable
fun ReadwiseSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { readwiseStore(context) }
    // has() true but get() null means the Keystore key was lost: show it as missing so it can be re-entered.
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { saved = withContext(Dispatchers.IO) { store.get(READWISE_TOKEN) != null } }
    var input by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Send your highlights and notes to your own Readwise account from the Highlights screen. " +
                "Get your access token at readwise.io/access_token.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = input,
            onValueChange = { input = it.trim() },
            label = { Text("Readwise access token") },
            placeholder = { if (saved) Text("Saved on this device") },
            supportingText = { Text("Stored encrypted and left out of backups.") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = input.isNotBlank(),
                onClick = {
                    val token = input
                    input = ""
                    scope.launch {
                        withContext(Dispatchers.IO) { store.put(READWISE_TOKEN, token) }
                        saved = true; status = "Token saved"
                    }
                }
            ) { Text("Save") }
            OutlinedButton(
                enabled = saved || input.isNotBlank(),
                onClick = {
                    status = "Checking..."
                    scope.launch {
                        val token = input.ifBlank { withContext(Dispatchers.IO) { store.get(READWISE_TOKEN) }.orEmpty() }
                        status = when (val r = ReadwiseClient(SourceHttp.client).checkToken(token)) {
                            is ReadwiseResult.Ok -> "Token is valid"
                            // The client's "Check it in Settings" hint is for the Highlights screen; we are in Settings.
                            is ReadwiseResult.Failed -> r.message.replace("rejected the token. Check it in Settings.", "rejected this token.")
                        }
                    }
                }
            ) { Text("Check token") }
            if (saved) TextButton(onClick = {
                scope.launch { withContext(Dispatchers.IO) { store.put(READWISE_TOKEN, null) }; saved = false; status = "Token removed" }
            }) {
                Text("Remove")
            }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
