package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.abhinavxt.novelforge.data.export.HighlightMarkdown
import com.abhinavxt.novelforge.data.export.ReadwiseClient
import com.abhinavxt.novelforge.data.export.ReadwiseResult
import com.abhinavxt.novelforge.data.source.SourceHttp
import com.abhinavxt.novelforge.data.sync.KeystoreSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import com.abhinavxt.novelforge.ui.components.QuoteCardSheet
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.database.HighlightWithBook

/** Opens the reader at a highlight: novelId, chapterId, chapterUrl, paragraph. */
typealias OpenHighlight = (String, String, String, Int) -> Unit

/** Every highlight in the library, newest first, filterable by book. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HighlightsScreen(
    repository: NovelRepository,
    onBackClick: () -> Unit,
    onOpen: OpenHighlight
) {
    val all by remember { repository.getAllHighlightsWithBook() }.collectAsState(initial = null)
    var book by rememberSaveable { mutableStateOf<String?>(null) }
    var sharing by remember { mutableStateOf<HighlightWithBook?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }

    // One book -> one file picked by the user; all books -> a folder, one file per book.
    // With one book in the library there are no filter chips, so that book is the target.
    val target = book ?: all?.map { it.highlight.novelId }?.distinct()?.singleOrNull()
    val singleFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val items = all?.filter { it.highlight.novelId == target }.orEmpty()
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { writeMarkdown(context, uri, items) }.isSuccess }
            snackbar.showSnackbar(if (ok) "Exported ${items.size} highlights" else "Could not write the file")
        }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val items = all.orEmpty()
        if (tree != null) scope.launch {
            val groups = items.groupBy { it.highlight.novelId }.values.toList()
            val failed = withContext(Dispatchers.IO) {
                val used = mutableSetOf<String>()
                groups.mapNotNull { g ->
                    val first = g.first()
                    // Suffix after truncation: appending to the title could be cut off and repeat the name forever.
                    val base = HighlightMarkdown.fileName(first.novelTitle).removeSuffix(".md")
                    var name = "$base.md"
                    var n = 2
                    while (!used.add(name.lowercase())) name = "$base (${n++}).md"
                    runCatching { writeMarkdownToFolder(context, tree, name, g) }.exceptionOrNull()?.let { first.novelTitle }
                }
            }
            val where = DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').substringAfterLast('/').ifBlank { "the folder" }
            snackbar.showSnackbar(
                when {
                    failed.isEmpty() -> "Exported ${groups.size} ${if (groups.size == 1) "book" else "books"} to $where"
                    failed.size == groups.size -> "Could not write to $where"
                    else -> "Exported ${groups.size - failed.size} of ${groups.size} books to $where; failed: ${failed.joinToString()}"
                }
            )
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Highlights") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Go back")
                    }
                },
                actions = {
                    if (!all.isNullOrEmpty()) {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Export")
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = {
                                    val title = all?.firstOrNull { it.highlight.novelId == target }?.novelTitle
                                    Text(
                                        if (title == null) "Export all books to Markdown" else "Export $title to Markdown",
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = {
                                    menu = false
                                    val first = all?.firstOrNull { it.highlight.novelId == target }
                                    if (target == null) folder.launch(null)
                                    else singleFile.launch(HighlightMarkdown.fileName(first?.novelTitle.orEmpty()))
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (sending) "Sending\u2026"
                                        else if (book == null) "Send all to Readwise" else "Send this book to Readwise"
                                    )
                                },
                                enabled = !sending,
                                onClick = {
                                    menu = false
                                    sending = true
                                    val items = all?.filter { book == null || it.highlight.novelId == book }.orEmpty()
                                    scope.launch {
                                        val token = withContext(Dispatchers.IO) { readwiseStore(context).get(READWISE_TOKEN) }.orEmpty()
                                        val msg = when (val r = ReadwiseClient(SourceHttp.client).send(token, items)) {
                                            is ReadwiseResult.Ok -> "Sent ${r.sent} highlights to Readwise"
                                            is ReadwiseResult.Failed -> r.message
                                        }
                                        sending = false
                                        snackbar.showSnackbar(msg)
                                    }
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        val list = all
        when {
            list == null -> Unit
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    "No highlights yet. Select text while reading and tap Highlight.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(32.dp)
                )
            }
            else -> {
                val books = list.map { it.highlight.novelId to it.novelTitle }.distinct()
                val shown = if (book == null) list else list.filter { it.highlight.novelId == book }
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (books.size > 1) item {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(selected = book == null, onClick = { book = null }, label = { Text("All books") })
                            books.forEach { (id, title) ->
                                FilterChip(
                                    selected = book == id,
                                    onClick = { book = id },
                                    label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                        }
                    }
                    items(shown, key = { it.highlight.id }) { HighlightCard(it, onOpen, onShare = { sharing = it }) }
                }
            }
        }
    }

    sharing?.let { item ->
        QuoteCardSheet(
            quote = item.highlight.selectedText,
            bookTitle = item.novelTitle,
            author = item.novelAuthor,
            highlightColor = item.highlight.color,
            onDismiss = { sharing = null }
        )
    }
}

/** One highlight: its colour, the quote, the note, and where it is. Tapping opens the reader there. */
@Composable
fun HighlightCard(
    item: HighlightWithBook,
    onOpen: OpenHighlight,
    modifier: Modifier = Modifier,
    onShare: ((HighlightWithBook) -> Unit)? = null
) {
    val h = item.highlight
    val url = item.chapterUrl
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(if (url != null) Modifier.clickable { onOpen(h.novelId, h.chapterId, url, h.paragraphIndex) } else Modifier)
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Spacer(Modifier.width(4.dp).fillMaxHeight().background(getHighlightColor(h.color).copy(alpha = 1f)))
            Column(Modifier.weight(1f).padding(14.dp)) {
                Text("“${h.selectedText}”", style = MaterialTheme.typography.bodyLarge, fontStyle = FontStyle.Italic)
                if (!h.note.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(h.note, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${item.novelTitle} · Ch. ${h.chapterNumber}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onShare != null) {
                IconButton(onClick = { onShare(item) }) {
                    Icon(Icons.Default.Share, contentDescription = "Share as image")
                }
            }
        }
    }
}

/** Today's highlight for the Home card: a different one each day, the same one all day. */
fun highlightOfTheDay(list: List<HighlightWithBook>, epochDay: Long): HighlightWithBook? =
    // Sorted by id: the list arrives newest first, so a new highlight would otherwise change today's pick.
    if (list.isEmpty()) null else list.sortedBy { it.highlight.id }[Math.floorMod(epochDay, list.size)]

const val READWISE_TOKEN = "readwise_token"

/** The Readwise access token lives in its own Keystore-backed file, left out of backups. */
fun readwiseStore(context: Context) =
    KeystoreSecretStore(context, "readwise_secret", "novelforge_readwise_secret_v1")

private fun markdownFor(items: List<HighlightWithBook>): String {
    val first = items.first()
    return HighlightMarkdown.format(
        title = first.novelTitle,
        author = first.novelAuthor,
        source = items.firstNotNullOfOrNull { it.chapterUrl } ?: "NovelForge",
        exportedDate = LocalDate.now().toString(),
        highlights = items.map { it.highlight },
    )
}

private fun writeMarkdown(context: Context, uri: Uri, items: List<HighlightWithBook>) {
    if (items.isEmpty()) return
    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(markdownFor(items).toByteArray()) }
}

/** Overwrites a file of the same name in the folder, so re-exporting does not pile up "Title (1).md". */
private fun writeMarkdownToFolder(context: Context, tree: Uri, name: String, items: List<HighlightWithBook>) {
    val resolver = context.contentResolver
    val dirId = DocumentsContract.getTreeDocumentId(tree)
    val dir = DocumentsContract.buildDocumentUriUsingTree(tree, dirId)
    val existing = resolver.query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId),
        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null, null, null
    )?.use { c ->
        var found: Uri? = null
        while (found == null && c.moveToNext()) {
            if (c.getString(1) == name) found = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        found
    }
    val file = existing ?: DocumentsContract.createDocument(resolver, dir, "text/markdown", name) ?: error("create failed")
    writeMarkdown(context, file, items)
}
