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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.manga.MangaPageActions
import com.abhinavxt.novelforge.data.manga.MangaPageRef
import com.abhinavxt.novelforge.data.manga.comicBookmarkSnippet
import com.abhinavxt.novelforge.data.manga.mangaPageFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Page actions owned by the reader screen so they outlive the sheet that triggers them. */
internal class MangaPageActionsController(
    private val context: android.content.Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val novelId: () -> String,
    private val title: () -> String,
) {
    internal var launchSave: (String) -> Unit = {}
    private var pendingSource: java.io.File? = null

    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    private fun sourceOf(page: MangaPageRef) = mangaPageFile(context.filesDir, novelId(), page.fileName)
    private fun nameOf(page: MangaPageRef) = MangaPageActions.suggestedName(title(), page)

    fun save(page: MangaPageRef) {
        pendingSource = sourceOf(page)
        launchSave(nameOf(page))
    }

    fun onSaveResult(uri: android.net.Uri?) {
        val source = pendingSource ?: return
        if (uri == null) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { MangaPageActions.saveTo(context, source, uri) }
            toast(if (ok) "Page saved" else "Could not save the page")
        }
    }

    fun share(page: MangaPageRef) {
        val source = sourceOf(page)
        val name = nameOf(page)
        scope.launch {
            val intent = withContext(Dispatchers.IO) { runCatching { MangaPageActions.shareIntent(context, source, name) }.getOrNull() }
            val started = intent != null && runCatching { context.startActivity(intent) }.isSuccess
            if (!started) toast("Could not complete that action")
        }
    }

    private val repository
        get() = (context.applicationContext as com.abhinavxt.novelforge.NovelReaderApplication).repository

    suspend fun isBookmarked(page: MangaPageRef): Boolean =
        runCatching { repository.isPositionBookmarked(page.chapterId, page.pageIndex) }.getOrDefault(false)

    /** Adds the bookmark, or removes it when the page is already bookmarked. */
    fun toggleBookmark(page: MangaPageRef, currentlyBookmarked: Boolean) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (currentlyBookmarked) {
                        repository.getBookmarksForChapter(page.chapterId).first()
                            .filter { it.paragraphIndex == page.pageIndex }
                            .forEach { repository.deleteBookmark(it.id) }
                        "Bookmark removed"
                    } else {
                        val chapter = repository.getChaptersOnce(novelId()).firstOrNull { it.id == page.chapterId }
                        repository.addBookmark(
                            novelId = novelId(),
                            chapterId = page.chapterId,
                            chapterUrl = chapter?.url.orEmpty(),
                            chapterNumber = page.chapterNumber,
                            chapterTitle = chapter?.title ?: "Chapter ${page.chapterNumber}",
                            paragraphIndex = page.pageIndex,
                            textSnippet = comicBookmarkSnippet(page.pageIndex)
                        )
                        "Page bookmarked"
                    }
                }.getOrNull()
            }
            toast(result ?: "Could not complete that action")
        }
    }

    /** Whether the page image is on disk (a placeholder page has no file). */
    suspend fun hasFile(page: MangaPageRef): Boolean = withContext(Dispatchers.IO) { sourceOf(page).isFile }

    fun setAsCover(page: MangaPageRef) {
        val source = sourceOf(page)
        val id = novelId()
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    repository.setCustomCover(
                        id, source, MangaPageActions.coverExtension(page.fileName),
                        com.abhinavxt.novelforge.data.CustomCovers.dir(context)
                    ) != null
                }.getOrDefault(false)
            }
            toast(if (ok) "Cover updated" else "Could not complete that action")
        }
    }

    fun copy(page: MangaPageRef) {
        val source = sourceOf(page)
        val name = nameOf(page)
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { MangaPageActions.copyToClipboard(context, source, name) }.isSuccess }
            // Android 13+ shows its own clipboard confirmation.
            if (!ok) toast("Could not complete that action")
            else if (android.os.Build.VERSION.SDK_INT < 33) toast("Image copied")
        }
    }
}

@Composable
internal fun rememberMangaPageActions(novelId: String, title: String): MangaPageActionsController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestId = androidx.compose.runtime.rememberUpdatedState(novelId)
    val latestTitle = androidx.compose.runtime.rememberUpdatedState(title)
    val controller = androidx.compose.runtime.remember(context, scope) {
        MangaPageActionsController(context, scope, { latestId.value }, { latestTitle.value })
    }
    val launcher = rememberLauncherForActivityResult(object : ActivityResultContracts.CreateDocument("*/*") {
        override fun createIntent(context: android.content.Context, input: String) =
            super.createIntent(context, input).setType(MangaPageActions.mimeFor(input))
    }) { controller.onSaveResult(it) }
    controller.launchSave = { launcher.launch(it) }
    return controller
}

/** Long-press menu for one page: Share, Save to device, Copy image. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MangaPageActionsSheet(actions: MangaPageActionsController, page: MangaPageRef, onDismiss: () -> Unit) {
    val bookmarked by produceState<Boolean?>(null, page.chapterId, page.pageIndex) { value = actions.isBookmarked(page) }
    val hasFile by produceState(false, page.fileName) { value = actions.hasFile(page) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Page actions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() })
            ActionRow("Share") { actions.share(page); onDismiss() }
            ActionRow("Save to device") { actions.save(page); onDismiss() }
            ActionRow("Copy image") { actions.copy(page); onDismiss() }
            if (hasFile) ActionRow("Set as cover") { actions.setAsCover(page); onDismiss() }
            bookmarked?.let { marked ->
                ActionRow(if (marked) "Remove bookmark" else "Bookmark page") { actions.toggleBookmark(page, marked); onDismiss() }
            }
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
