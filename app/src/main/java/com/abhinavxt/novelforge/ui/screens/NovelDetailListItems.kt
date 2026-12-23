package com.abhinavxt.novelforge.ui.screens

import androidx.compose.material3.PlainTooltip
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.data.displayNumber
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.AppConfig
import com.abhinavxt.novelforge.data.database.BookmarkEntity
import com.abhinavxt.novelforge.data.model.Chapter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ─────────────────────────────────────────────────────────────────
// Split out of the original NovelDetailScreen.kt (Phase 3 refactor).
// Same package, pure move — no behavior change. Declarations used
// across files were promoted private → internal.
// ─────────────────────────────────────────────────────────────────

/** Which bookmark icon a chapter row shows: filled for a whole-chapter bookmark, outline for paragraph or page ones only. */
internal enum class ChapterBookmarkMark { None, Page, Chapter }

/** The upload date as the locale's short date, or null when unknown. Read in UTC: sources often give a date with no time. */
internal fun formatChapterDate(millis: Long?, locale: java.util.Locale = java.util.Locale.getDefault()): String? {
    if (millis == null) return null
    val format = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, locale)
    format.timeZone = java.util.TimeZone.getTimeZone("UTC")
    return format.format(java.util.Date(millis))
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun ChapterListItem(
    chapter: Chapter,
    isDownloading: Boolean,
    isExporting: Boolean,
    isAudioExported: Boolean,
    isLocalNovel: Boolean,
    isComic: Boolean = false,
    titleMode: com.abhinavxt.novelforge.data.ChapterTitleMode = com.abhinavxt.novelforge.data.ChapterTitleMode.TITLE_AND_NUMBER,
    isRead: Boolean = false,
    canDeleteDownload: Boolean = false,
    onDeleteDownload: () -> Unit = {},
    pendingDelete: Boolean = false,
    onUndoDelete: () -> Unit = {},
    onClick: () -> Unit,
    onLongPress: () -> Unit = {},
    selectionMode: Boolean = false,
    selected: Boolean = false,
    bookmark: ChapterBookmarkMark = ChapterBookmarkMark.None,
    /** Merged book: the source this chapter is read from, shown when it is not the main one. */
    sourceLabel: String? = null,
    onDownload: () -> Unit,
    onExportAudio: () -> Unit,
    onCancelExport: () -> Unit,
    /** Tap on the "audio exported" note: opens the book's audiobook. Null when the book has none, then the tap shows the tip. */
    onOpenAudiobook: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) {
                if (selectionMode) {
                    this.selected = selected
                    stateDescription = if (selected) "Selected" else "Not selected"
                }
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress
            ),
        colors = if (selected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            else CardDefaults.cardColors()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val cleanTitle = remember(chapter.title) { chapter.title.replace(Regex("\\s+"), " ").trim() }
            // A blank title falls back to the number, so Title only keeps the badge then rather than an empty row.
            val showBadge = titleMode == com.abhinavxt.novelforge.data.ChapterTitleMode.TITLE_AND_NUMBER ||
                (titleMode == com.abhinavxt.novelforge.data.ChapterTitleMode.TITLE_ONLY && cleanTitle.isEmpty())
            if (showBadge) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = chapter.displayNumber(),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
            }

            // Chapter title, with the upload date under it when the source gave one
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    // A line break inside a title would end the single line early, ellipsized at half width.
                    text = if (titleMode == com.abhinavxt.novelforge.data.ChapterTitleMode.NUMBER_ONLY || cleanTitle.isEmpty())
                        "Chapter ${chapter.displayNumber()}" else cleanTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    // Read chapters recede, so the unread ones stand out.
                    color = if (isRead) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                        else androidx.compose.ui.graphics.Color.Unspecified,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (sourceLabel != null) {
                    Text(
                        text = sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
                val uploaded = remember(chapter.uploadDate) { formatChapterDate(chapter.uploadDate) }
                if (uploaded != null) {
                    Text(
                        text = uploaded,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }

            if (bookmark != ChapterBookmarkMark.None) {
                Icon(
                    imageVector = if (bookmark == ChapterBookmarkMark.Chapter) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    contentDescription = if (bookmark == ChapterBookmarkMark.Chapter) "Bookmarked" else "Has bookmarks",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Audio export button
            if (selectionMode) {
                Icon(
                    imageVector = if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
            } else if (isExporting) {
                // Show progress or cancel
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(32.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    // Tap to cancel
                    IconButton(
                        onClick = onCancelExport,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel export",
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            } else if (isAudioExported) {
                // Already exported — show completed icon
                StatusIconTip(androidx.compose.ui.res.stringResource(R.string.chapter_icon_audio_exported_tip), onTap = onOpenAudiobook) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = androidx.compose.ui.res.stringResource(R.string.chapter_icon_audio_exported),
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                }
            } else if (!isComic) {
                IconTip(androidx.compose.ui.res.stringResource(R.string.chapter_icon_export_audio_tip)) {
                    IconButton(
                        onClick = onExportAudio,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = androidx.compose.ui.res.stringResource(R.string.chapter_icon_export_audio),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }

            // Download status / button — only when online sources enabled
            if (!selectionMode && !isLocalNovel && AppConfig.ONLINE_SOURCES_ENABLED) {
                when {
                    isDownloading -> {
                        // Downloading spinner
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    pendingDelete -> {
                        // The delete waits out its Undo window; the row stays put.
                        TextButton(onClick = onUndoDelete) { Text("Undo") }
                    }
                    chapter.isDownloaded && canDeleteDownload -> {
                        // Remote comic: tap to free the page files. Debounced so a double tap cannot fire twice.
                        var lastTap by remember { mutableStateOf(0L) }
                        IconButton(onClick = {
                            val now = System.currentTimeMillis()
                            if (now - lastTap > 600) { lastTap = now; onDeleteDownload() }
                        }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Default.DownloadDone,
                                contentDescription = "Delete download",
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    chapter.isDownloaded -> {
                        // Downloaded indicator
                        StatusIconTip(androidx.compose.ui.res.stringResource(R.string.chapter_icon_downloaded_tip), onTap = onClick) {
                            Icon(
                                imageVector = Icons.Default.DownloadDone,
                                contentDescription = androidx.compose.ui.res.stringResource(R.string.chapter_icon_downloaded),
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    else -> {
                        // Download button
                        IconButton(
                            onClick = onDownload,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "Download chapter",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BookmarkListItem(
    bookmark: BookmarkEntity,
    isComic: Boolean = false,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onEditNote: (String?) -> Unit
) {
    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            // Top row: chapter info + action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Chapter badge
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = if (com.abhinavxt.novelforge.data.isChapterBookmark(bookmark) || !isComic) {
                            com.abhinavxt.novelforge.ui.viewmodel.bookmarkChapterLabel(bookmark.chapterNumber, bookmark.paragraphIndex)
                        } else {
                            com.abhinavxt.novelforge.data.manga.comicBookmarkLabel(bookmark.chapterNumber, bookmark.paragraphIndex)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Chapter title
                Text(
                    text = bookmark.chapterTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // Edit note button
                IconButton(
                    onClick = { showEditDialog = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Edit note",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.outline
                    )
                }

                // Delete button
                IconButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete bookmark",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Text snippet preview — helps users recognize which passage they bookmarked
            if (!isComic && !com.abhinavxt.novelforge.data.isChapterBookmark(bookmark)) Text(
                text = "\"${bookmark.textSnippet}\"",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            // Show the user's note if present
            if (!bookmark.note.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "\uD83D\uDCDD ${bookmark.note}",  // 📝 emoji
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Timestamp showing when the bookmark was created
            Text(
                text = formatBookmarkDate(bookmark.createdAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }

    // Edit note dialog
    if (showEditDialog) {
        EditBookmarkNoteDialog(
            currentNote = bookmark.note,
            onDismiss = { showEditDialog = false },
            onSave = { note ->
                onEditNote(note)
                showEditDialog = false
            }
        )
    }

    // Delete confirmation dialog
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Bookmark") },
            text = { Text("Remove this bookmark from Ch. ${bookmark.chapterNumber}?") },
            confirmButton = {
                Button(
                    onClick = {
                        onDelete()
                        showDeleteConfirm = false
                    }
                ) {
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

@Composable
private fun EditBookmarkNoteDialog(
    currentNote: String?,
    onDismiss: () -> Unit,
    onSave: (String?) -> Unit
) {
    var noteText by remember { mutableStateOf(currentNote ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bookmark Note") },
        text = {
            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Add a note about this passage...") },
                maxLines = 4
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(noteText.ifBlank { null })
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

/**
 * Format timestamp into a readable date string.
 */
private fun formatBookmarkDate(timestamp: Long): String {
    val sdf = SimpleDateFormat("MMM d, yyyy 'at' h:mm a", Locale.getDefault())
    return sdf.format(Date(timestamp))
}


/** A long-press explanation for a small status icon. The icon keeps its own contentDescription for screen readers. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun IconTip(text: String, content: @Composable () -> Unit) {
    androidx.compose.material3.TooltipBox(
        positionProvider = androidx.compose.material3.TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(text) } },
        state = androidx.compose.material3.rememberTooltipState(),
        content = content
    )
}

/**
 * A long-press explanation for a status icon that is not a button. The row's own long-press (selection) would swallow
 * the gesture, so this takes it: long-press shows the tip and does nothing else; a tap runs [onTap], or shows the tip
 * when there is none.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun StatusIconTip(text: String, onTap: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val state = androidx.compose.material3.rememberTooltipState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.material3.TooltipBox(
        positionProvider = androidx.compose.material3.TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(text) } },
        state = state,
        enableUserInput = false,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .combinedClickable(
                    onClick = { if (onTap != null) onTap() else scope.launch { state.show() } },
                    onLongClick = { scope.launch { state.show() } },
                ),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/**
 * Replaces the filter row while chapters are selected: count, selection helpers, then the actions that
 * apply. Mark read/unread name the chapter they act on so the position semantics are visible.
 */
@Composable
internal fun ChapterSelectionBar(
    count: Int,
    selected: List<Chapter>,
    allChapters: List<Chapter>,
    canDownload: Boolean,
    canDeleteDownload: Boolean,
    chapterBookmarked: Set<String>,
    currentChapterNumber: Int,
    hasProgress: Boolean,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onInvert: () -> Unit,
    onFillRange: () -> Unit,
    onDownload: (List<Chapter>) -> Unit,
    onDeleteDownload: (List<Chapter>) -> Unit,
    onBookmark: (List<Chapter>) -> Unit,
    onMarkReadUpTo: (Chapter) -> Unit,
    onMarkUnreadFrom: (Chapter) -> Unit,
    onStartReading: (Chapter) -> Unit,
    /** Merged book: choose which source one chapter is read from. Null when the book is not merged. */
    onReadFrom: ((Chapter) -> Unit)? = null,
    /** Opens Make audiobook for the selection. Null hides the action (comics). */
    onMakeAudiobook: ((List<Chapter>) -> Unit)? = null
) {
    val (highest, lowest) = com.abhinavxt.novelforge.ui.viewmodel.bulkMarkTargets(allChapters, selected.map { it.id }.toSet())
    val toDownload = selected.filter { !it.isDownloaded }
    val toDelete = selected.filter { it.isDownloaded }
    val allBookmarked = selected.isNotEmpty() && selected.all { it.id in chapterBookmarked }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Clear selection")
            }
            Text(
                text = "$count selected",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }
            )
            TextButton(onClick = onSelectAll) { Text("All", style = MaterialTheme.typography.labelMedium) }
            TextButton(onClick = onInvert) { Text("Invert", style = MaterialTheme.typography.labelMedium) }
            TextButton(onClick = onFillRange) { Text("Fill range", style = MaterialTheme.typography.labelMedium) }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (canDownload && toDownload.isNotEmpty()) {
                AssistChip(onClick = { onDownload(toDownload) }, label = { Text("Download") })
            }
            if (canDeleteDownload && toDelete.isNotEmpty()) {
                AssistChip(onClick = { onDeleteDownload(toDelete) }, label = { Text("Delete download") })
            }
            if (selected.isNotEmpty() && onMakeAudiobook != null) {
                AssistChip(
                    onClick = { onMakeAudiobook(selected) },
                    leadingIcon = { Icon(Icons.Default.Headphones, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    label = { Text(androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.make_audiobook_selected_chapters)) }
                )
            }
            if (selected.isNotEmpty()) {
                AssistChip(
                    onClick = { onBookmark(selected) },
                    label = { Text(if (allBookmarked) "Remove bookmark" else "Bookmark") }
                )
            }
            if (highest != null && com.abhinavxt.novelforge.ui.viewmodel.canMarkRead(highest.number, currentChapterNumber, hasProgress)) {
                AssistChip(onClick = { onMarkReadUpTo(highest) }, label = { Text("Mark read up to Ch. ${highest.number}") })
            }
            if (lowest != null && com.abhinavxt.novelforge.ui.viewmodel.canMarkUnread(lowest.number, currentChapterNumber, hasProgress)) {
                AssistChip(onClick = { onMarkUnreadFrom(lowest) }, label = { Text("Mark unread from Ch. ${lowest.number}") })
            }
            if (selected.size == 1) {
                AssistChip(onClick = { onStartReading(selected.first()) }, label = { Text("Start reading here") })
                if (onReadFrom != null) {
                    AssistChip(onClick = { onReadFrom(selected.first()) }, label = { Text("Read from...") })
                }
            }
        }
        HorizontalDivider()
    }
}

/** Chapter list display options, global across books. */
@Composable
internal fun ChapterDisplayDialog(
    titleMode: com.abhinavxt.novelforge.data.ChapterTitleMode,
    onTitleModeChange: (com.abhinavxt.novelforge.data.ChapterTitleMode) -> Unit,
    groupByVolume: Boolean,
    onGroupByVolumeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Display") },
        text = {
            Column {
                Text("Chapter titles", style = MaterialTheme.typography.labelLarge)
                listOf(
                    com.abhinavxt.novelforge.data.ChapterTitleMode.TITLE_AND_NUMBER to "Title and number",
                    com.abhinavxt.novelforge.data.ChapterTitleMode.NUMBER_ONLY to "Number only",
                    com.abhinavxt.novelforge.data.ChapterTitleMode.TITLE_ONLY to "Title only"
                ).forEach { (mode, label) ->
                    Row(
                        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = { onTitleModeChange(mode) }),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.RadioButton(selected = titleMode == mode, onClick = { onTitleModeChange(mode) })
                        Text(label)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Group by volume", modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked = groupByVolume, onCheckedChange = onGroupByVolumeChange)
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Done") } }
    )
}
