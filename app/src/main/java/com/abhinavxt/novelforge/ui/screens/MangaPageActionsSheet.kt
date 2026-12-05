package com.abhinavxt.novelforge.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.manga.MangaPageActions
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.mangaPageFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Long-press menu for one page: Share, Save to device, Copy image. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MangaPageActionsSheet(novelId: String, title: String, page: MangaPageRef, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val source = mangaPageFile(context.filesDir, novelId, page.fileName)
    val name = MangaPageActions.suggestedName(title, page)
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MangaPageActions.mimeFor(name))) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { MangaPageActions.saveTo(context, source, uri) }
            toast(if (ok) "Page saved" else "Could not save the page")
        }
    }
    fun share() {
        scope.launch {
            val intent = withContext(Dispatchers.IO) { runCatching { MangaPageActions.shareIntent(context, source, name) }.getOrNull() }
            val started = intent != null && runCatching { context.startActivity(intent) }.isSuccess
            if (!started) toast("Could not complete that action")
        }
        onDismiss()
    }
    fun run(done: String, action: () -> Unit) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { action() }.isSuccess }
            if (!ok) toast("Could not complete that action") else if (done.isNotEmpty()) toast(done)
        }
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Page actions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() })
            ActionRow("Share") { share() }
            ActionRow("Save to device") { save.launch(name); onDismiss() }
            ActionRow("Copy image") { run("Image copied") { MangaPageActions.copyToClipboard(context, source, name) } }
        }
    }
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp, vertical = 16.dp)
    )
}
