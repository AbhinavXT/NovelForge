package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.server.ServerConfig
import com.abhinavxt.novelforge.data.server.ServerException
import com.abhinavxt.novelforge.data.server.ServerKind
import com.abhinavxt.novelforge.data.server.ServerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Pure form rules for the Servers dialog. */
object ServerForm {
    /** Komga with no username means the secret is an API key; Kavita always uses an API key. */
    fun secretLabel(kind: ServerKind, username: String): String =
        if (kind == ServerKind.KAVITA || username.isBlank()) "API key" else "Password"

    fun showsUsername(kind: ServerKind): Boolean = kind == ServerKind.KOMGA

    /** Problem with the form, or null when it can be saved/tested. Never echoes the secret. */
    fun validate(name: String, url: String, secret: String): String? = ServerManager.validate(name, url, secret)

    /** On edit, the previous id must be removed when kind or URL changed the id. */
    fun staleId(oldId: String?, kind: ServerKind, url: String): String? {
        if (oldId == null) return null
        return if (ServerManager.idFor(kind, url) != oldId) oldId else null
    }
}

@Composable
fun ServersDialog(onDismiss: () -> Unit) {
    val servers by ServerManager.servers.collectAsState()
    var editing by remember { mutableStateOf<ServerConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ServerConfig?>(null) }

    if (adding || editing != null) {
        ServerEditDialog(existing = editing, onDismiss = { adding = false; editing = null })
        return
    }
    removing?.let { s ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${s.name}?") },
            text = { Text("Its saved key is deleted. Titles already in your library stay.") },
            confirmButton = {
                TextButton(onClick = { ServerManager.removeServer(s.id); removing = null }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Servers") },
        text = {
            if (servers.isEmpty()) {
                Text("Add a Komga or Kavita server to read its comics as a source.")
            } else {
                LazyColumn {
                    items(servers, key = { it.id }) { s ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name, style = MaterialTheme.typography.bodyLarge)
                                Text("${s.kind.label} · ${s.baseUrl}", style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { editing = s }) { Icon(Icons.Default.Edit, "Edit ${s.name}") }
                            IconButton(onClick = { removing = s }) { Icon(Icons.Default.Delete, "Remove ${s.name}") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { adding = true }) { Text("Add server") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun ServerEditDialog(existing: ServerConfig?, onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf(existing?.kind ?: ServerKind.KOMGA) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var url by remember { mutableStateOf(existing?.baseUrl ?: "https://") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var secret by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add server" else "Edit server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ServerKind.entries.forEach { k ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) })
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    url, { url = it }, label = { Text("Address (https)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
                if (ServerForm.showsUsername(kind)) {
                    OutlinedTextField(
                        username, { username = it }, label = { Text("Username (empty to use an API key)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedTextField(
                    secret, { secret = it }, label = { Text(ServerForm.secretLabel(kind, username)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = if (existing != null) ({ Text("Enter the key again to save changes") }) else null,
                    modifier = Modifier.fillMaxWidth(),
                )
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                TextButton(
                    enabled = !testing,
                    onClick = {
                        val problem = ServerForm.validate(name, url, secret)
                        if (problem != null) { message = problem; return@TextButton }
                        testing = true; message = "Testing..."
                        scope.launch {
                            message = try {
                                val libs = ServerManager.testConnection(kind, url, username, secret)
                                if (libs.isEmpty()) "Connected. No libraries found."
                                else "Connected. Libraries: " + libs.joinToString { it.name }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: ServerException) {
                                e.message ?: "Could not connect."
                            } catch (e: Exception) {
                                "Could not connect."
                            }
                            testing = false
                        }
                    },
                ) { Text("Test connection") }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = {
                val problem = ServerForm.validate(name, url, secret)
                if (problem != null) { message = problem; return@TextButton }
                saving = true
                scope.launch {
                    try {
                        // First use generates a Keystore key, which must not block the main thread.
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            val stale = ServerForm.staleId(existing?.id, kind, url)
                            ServerManager.addServer(kind, name, url, username, secret)
                            stale?.let { ServerManager.removeServer(it) }
                        }
                        onDismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ServerException) {
                        message = e.message
                    } catch (e: Exception) {
                        message = "Could not save the server."
                    } finally {
                        saving = false
                    }
                }
            }) { Text(if (saving) "Saving..." else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
