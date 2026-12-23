package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.clickable
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.audiobook.AudiobookPlaybackState
import com.abhinavxt.novelforge.data.audiobook.AudiobookRepository
import com.abhinavxt.novelforge.data.audiobook.AudiobookSource
import com.abhinavxt.novelforge.data.database.AudiobookEntity
import com.abhinavxt.novelforge.ui.viewmodel.AudioFile
import com.abhinavxt.novelforge.ui.viewmodel.AudioNovel
import com.abhinavxt.novelforge.ui.viewmodel.AudioPlayerViewModel

/**
 * Screen 1: Lists all novels that have exported audio chapters.
 * Tapping a novel navigates to the chapter list for that novel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioLibraryScreen(
    viewModel: AudioPlayerViewModel,
    onNovelClick: (String) -> Unit,  // folderName
    onBookClick: (String) -> Unit,   // audiobook id
    onBackClick: () -> Unit,
    /** Library books as (novelId, title), for "Make from a book in your library" and for linking cards to their book. */
    libraryBooks: List<Pair<String, String>> = emptyList(),
    /** novelId -> cover url, for the cover of an audiobook made in NovelForge. */
    libraryCovers: Map<String, String?> = emptyMap(),
    onMakeAudiobook: (novelId: String) -> Unit = {}
) {
    val allNovels by viewModel.novels.collectAsState()
    val allBooks by viewModel.audiobooks.collectAsState()
    val books = remember(allBooks) { exportsFirst(allBooks) }
    val (novels, foldedNovels) = remember(allNovels, allBooks) { splitLegacyFolders(allNovels, allBooks) }
    var showChapterFiles by remember { mutableStateOf(false) }
    val playbackState by viewModel.playbackState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var showAddMenu by remember { mutableStateOf(false) }
    var bookToRemove by remember { mutableStateOf<AudiobookEntity?>(null) }
    var showBookPicker by remember { mutableStateOf(false) }

    // Providers often label .m4b as octet-stream, so that type is offered too.
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { viewModel.addFile(it) }
    val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { viewModel.addFolder(it) }
    LaunchedEffect(Unit) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    // The scan lists Music/NovelForge, which needs READ_MEDIA_AUDIO (API 33+) or storage read (older).
    // Asked here, when the user opens the library, and the scan reruns once they answer.
    val audioPermission = if (android.os.Build.VERSION.SDK_INT >= 33)
        android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { viewModel.scanAudioFiles() }
    val context = androidx.compose.ui.platform.LocalContext.current

    // Refresh on entry
    LaunchedEffect(Unit) {
        viewModel.scanAudioFiles()
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, audioPermission) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) permissionLauncher.launch(audioPermission)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Audio Library") },
                actions = {
                    Box {
                        IconButton(onClick = { showAddMenu = true }) {
                            Icon(Icons.Default.Add, contentDescription = "Add audiobook")
                        }
                        DropdownMenu(expanded = showAddMenu, onDismissRequest = { showAddMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_add_from_library)) },
                                onClick = {
                                    showAddMenu = false
                                    showBookPicker = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_add_import_files)) },
                                onClick = {
                                    showAddMenu = false
                                    filePicker.launch(arrayOf("audio/*", "application/octet-stream"))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Import an audio folder") },
                                onClick = {
                                    showAddMenu = false
                                    folderPicker.launch(null)
                                }
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        if (novels.isEmpty() && books.isEmpty() && foldedNovels.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.LibraryMusic,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.outline
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "No audio files yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Add your own with +, or export chapters as audio from the novel detail screen",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (books.isNotEmpty()) {
                    item(key = "header_books") { SectionHeader("Audiobooks") }
                    items(books, key = { "book_" + it.id }) { book ->
                        AudiobookCard(
                            book = book,
                            playbackState = playbackState,
                            onClick = { onBookClick(book.id) },
                            onRemove = { bookToRemove = book },
                            linkedNovelId = exportInfo(book)?.novelId ?: matchLibraryBook(book.title, libraryBooks),
                            coverUrl = (exportInfo(book)?.novelId ?: matchLibraryBook(book.title, libraryBooks))?.let { libraryCovers[it] },
                            onMakeAudiobook = onMakeAudiobook
                        )
                    }
                }
                if (novels.isNotEmpty()) {
                    item(key = "header_generated") { SectionHeader("Generated by NovelForge") }
                }
                items(novels, key = { it.folderName }) { novel ->
                    AudioNovelCard(
                        novel = novel,
                        playbackState = playbackState,
                        onClick = { onNovelClick(novel.folderName) },
                        onDelete = { viewModel.deleteNovel(novel) },
                        linkedNovelId = matchLibraryBook(novel.displayName, libraryBooks) ?: matchLibraryBook(novel.folderName, libraryBooks),
                        onMakeAudiobook = onMakeAudiobook
                    )
                }
                if (foldedNovels.isNotEmpty()) {
                    item(key = "chapter_files_toggle") {
                        androidx.compose.material3.ListItem(
                            headlineContent = { Text("Chapter files") },
                            supportingContent = {
                                Text("${foldedNovels.sumOf { it.chapters.size }} files of books above, one per chapter")
                            },
                            trailingContent = {
                                Icon(
                                    if (showChapterFiles) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (showChapterFiles) "Hide chapter files" else "Show chapter files"
                                )
                            },
                            modifier = Modifier.clickable { showChapterFiles = !showChapterFiles }
                        )
                    }
                    if (showChapterFiles) {
                        items(foldedNovels, key = { "folded_" + it.folderName }) { novel ->
                            AudioNovelCard(
                                novel = novel,
                                playbackState = playbackState,
                                onClick = { onNovelClick(novel.folderName) },
                                onDelete = { viewModel.deleteNovel(novel) },
                                linkedNovelId = matchLibraryBook(novel.displayName, libraryBooks) ?: matchLibraryBook(novel.folderName, libraryBooks),
                                onMakeAudiobook = onMakeAudiobook
                            )
                        }
                    }
                }
            }
        }
    }

    if (showBookPicker) {
        AlertDialog(
            onDismissRequest = { showBookPicker = false },
            title = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_pick_book_title)) },
            text = {
                if (libraryBooks.isEmpty()) {
                    Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_pick_book_empty))
                } else {
                    LazyColumn {
                        items(libraryBooks, key = { it.first }) { (id, title) ->
                            androidx.compose.material3.ListItem(
                                headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.clickable {
                                    showBookPicker = false
                                    onMakeAudiobook(id)
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = { OutlinedButton(onClick = { showBookPicker = false }) { Text("Cancel") } }
        )
    }

    bookToRemove?.let { book ->
        AlertDialog(
            onDismissRequest = { bookToRemove = null },
            title = { Text("Remove from Audio") },
            text = { Text("Remove \"${book.title}\" from the Audio tab? The file itself is not deleted.") },
            confirmButton = {
                Button(onClick = {
                    viewModel.removeBook(book.id)
                    bookToRemove = null
                }) { Text("Remove") }
            },
            dismissButton = { OutlinedButton(onClick = { bookToRemove = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun AudiobookCard(
    book: AudiobookEntity,
    playbackState: AudiobookPlaybackState,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    linkedNovelId: String? = null,
    coverUrl: String? = null,
    onMakeAudiobook: (String) -> Unit = {}
) {
    val isCurrent = playbackState.bookId == book.id && playbackState.isPlaying
    val made = remember(book.rootUri) { exportInfo(book) }
    var menu by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (made != null && coverUrl != null) {
                com.abhinavxt.novelforge.ui.components.NovelCover(coverUrl = coverUrl, width = 48.dp, height = 68.dp)
            } else {
                Icon(
                    imageVector = if (isCurrent) Icons.Default.GraphicEq else Icons.Default.AudioFile,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val sub = if (made != null) madeInLabel(made.voice)
                else AudioPlayerViewModel.chapterLabel(playbackState, book.id) ?: book.author
                if (sub != null) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More options for ${book.title}")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (linkedNovelId != null) {
                        DropdownMenuItem(
                            text = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_menu_make_audiobook)) },
                            onClick = { menu = false; onMakeAudiobook(linkedNovelId) }
                        )
                        DropdownMenuItem(
                            text = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_menu_export_settings)) },
                            onClick = { menu = false; onMakeAudiobook(linkedNovelId) }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Remove from Audio") },
                        onClick = {
                            menu = false
                            onRemove()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioNovelCard(
    novel: AudioNovel,
    playbackState: AudiobookPlaybackState,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    linkedNovelId: String? = null,
    onMakeAudiobook: (String) -> Unit = {}
) {
    var menu by remember { mutableStateOf(false) }
    val isCurrentlyPlaying = playbackState.bookId != null && playbackState.bookId == generatedBookId(novel)
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Icon
            Surface(
                color = if (isCurrentlyPlaying)
                    MaterialTheme.colorScheme.primaryContainer
                else
                    MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium
            ) {
                Icon(
                    imageVector = if (isCurrentlyPlaying) Icons.Default.GraphicEq
                    else Icons.Default.AudioFile,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(12.dp)
                        .size(28.dp),
                    tint = if (isCurrentlyPlaying)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = novel.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${novel.chapters.size} chapter${if (novel.chapters.size != 1) "s" else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
                val playingTitle = playbackState.chapters.getOrNull(playbackState.chapterIndex)?.title
                if (isCurrentlyPlaying && playingTitle != null) {
                    Text(
                        text = "Playing: $playingTitle",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (linkedNovelId != null) {
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More options for ${novel.displayName}")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_menu_make_audiobook)) },
                            onClick = { menu = false; onMakeAudiobook(linkedNovelId) }
                        )
                        DropdownMenuItem(
                            text = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_menu_export_settings)) },
                            onClick = { menu = false; onMakeAudiobook(linkedNovelId) }
                        )
                    }
                }
            }

            // Delete button
            IconButton(
                onClick = { showDeleteConfirm = true },
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete novel audio",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
            }

            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = "Open",
                tint = MaterialTheme.colorScheme.outline
            )
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Audio") },
            text = {
                Text("Delete all ${novel.chapters.size} audio file${if (novel.chapters.size != 1) "s" else ""} for \"${novel.displayName}\"? This cannot be undone.")
            },
            confirmButton = {
                Button(onClick = {
                    onDelete()
                    showDeleteConfirm = false
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Screen 2: Lists chapters for a specific novel.
 * Tapping a chapter navigates to the player screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioChapterListScreen(
    viewModel: AudioPlayerViewModel,
    novelFolderName: String,
    onChapterClick: (String, String) -> Unit,  // folderName, filePath
    onBackClick: () -> Unit
) {
    val novel = viewModel.getNovel(novelFolderName)
    val playbackState by viewModel.playbackState.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // Audio merger
    val audioMerger = remember { com.abhinavxt.novelforge.data.tts.AudioMerger(context) }
    val mergeState by audioMerger.state.collectAsState()
    var showMergeDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = novel?.displayName ?: "Audio Chapters",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        if (novel == null || novel.chapters.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No audio chapters found",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Merge as Audiobook button
                if (novel.chapters.size > 1) {
                    item {
                        OutlinedButton(
                            onClick = { showMergeDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AudioFile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Merge as Audiobook (${novel.chapters.size} chapters)")
                        }
                    }
                }

                items(novel.chapters, key = { it.filePath }) { chapter ->
                    AudioChapterItem(
                        chapter = chapter,
                        isPlaying = playbackState.isPlaying && playbackState.bookId == generatedBookId(novel) &&
                                playbackState.chapters.getOrNull(playbackState.chapterIndex)?.title ==
                                AudiobookSource.titleFromFileName(java.io.File(chapter.filePath).name),
                        onClick = { onChapterClick(novelFolderName, chapter.filePath) },
                        onPlayClick = { viewModel.playGenerated(chapter.filePath) },
                        onDelete = { viewModel.deleteChapter(chapter) }
                    )
                }
            }
        }
    }

    // Merge confirmation + progress dialog
    if (showMergeDialog) {
        val currentMergeState = mergeState
        AlertDialog(
            onDismissRequest = {
                if (currentMergeState !is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Merging) {
                    showMergeDialog = false
                    audioMerger.reset()
                }
            },
            title = {
                Text(
                    when (currentMergeState) {
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Idle -> "Merge as Audiobook"
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Merging -> "Merging…"
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Complete -> "Audiobook Created"
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Error -> "Merge Failed"
                    }
                )
            },
            text = {
                Column {
                    when (currentMergeState) {
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Idle -> {
                            Text("Combine ${novel?.chapters?.size ?: 0} chapter files into an audiobook WAV. Very large books are split into parts of under 4 GB.")
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                "Saved alongside the chapter files in Music/NovelForge/.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Merging -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    if (currentMergeState.totalParts > 1)
                                        "Part ${currentMergeState.part} of ${currentMergeState.totalParts} · Chapter ${currentMergeState.currentChapter}/${currentMergeState.totalChapters}"
                                    else "Chapter ${currentMergeState.currentChapter}/${currentMergeState.totalChapters}"
                                )
                            }
                        }
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Complete -> {
                            val mins = currentMergeState.totalDurationMs / 60_000
                            Text(if (currentMergeState.parts > 1) "Audiobook saved as ${currentMergeState.parts} parts (a WAV file cannot exceed 4 GB)." else "Audiobook saved successfully.")
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Duration: ${mins}min",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Error -> {
                            Text(currentMergeState.message, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                when (currentMergeState) {
                    is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Idle -> {
                        Button(onClick = {
                            scope.launch {
                                audioMerger.mergeChapters(novelFolderName)
                            }
                        }) { Text("Merge") }
                    }
                    is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Complete,
                    is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Error -> {
                        Button(onClick = {
                            showMergeDialog = false
                            audioMerger.reset()
                        }) { Text("Done") }
                    }
                    else -> {}
                }
            },
            dismissButton = {
                if (currentMergeState is com.abhinavxt.novelforge.data.tts.AudioMerger.MergeState.Idle) {
                    OutlinedButton(onClick = { showMergeDialog = false }) { Text("Cancel") }
                }
            }
        )
    }
}

@Composable
private fun AudioChapterItem(
    chapter: AudioFile,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onPlayClick: () -> Unit,
    onDelete: () -> Unit
) {
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Music icon
            Icon(
                imageVector = if (isPlaying) Icons.Default.GraphicEq
                else Icons.Default.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = if (isPlaying) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = chapter.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = if (isPlaying) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
                val sizeMb = chapter.fileSizeBytes / (1024f * 1024f)
                Text(
                    text = "%.1f MB".format(sizeMb),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }

            // Delete button
            IconButton(
                onClick = { showDeleteConfirm = true },
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Quick play button
            IconButton(onClick = onPlayClick) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Audio") },
            text = { Text("Delete \"${chapter.displayName}\"?") },
            confirmButton = {
                Button(onClick = {
                    onDelete()
                    showDeleteConfirm = false
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/** Id of the folder book the player uses for a generated novel (see AudioPlayerViewModel.playGenerated). */
private fun generatedBookId(novel: AudioNovel): String? =
    novel.chapters.firstOrNull()?.let { java.io.File(it.filePath).parent }?.let(AudiobookRepository::idFor)

/** The library book whose title equals [title] ignoring case, punctuation and spacing (generated folders are sanitised titles). */
internal fun matchLibraryBook(title: String, books: List<Pair<String, String>>): String? {
    fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val key = norm(title)
    if (key.isEmpty()) return null
    return books.firstOrNull { norm(it.second) == key }?.first
}
