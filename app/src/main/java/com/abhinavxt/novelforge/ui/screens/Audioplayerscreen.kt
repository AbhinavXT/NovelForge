package com.abhinavxt.novelforge.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TimerOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.SleepTimerMode
import com.abhinavxt.novelforge.data.audiobook.AudiobookPlaybackState
import com.abhinavxt.novelforge.ui.viewmodel.AudioPlayerViewModel

/** Player for a book from the Audio tab (route `audiobook/{id}`). */
@Composable
fun AudiobookPlayerScreen(
    viewModel: AudioPlayerViewModel,
    bookId: String,
    onBackClick: () -> Unit
) {
    // Opening is idempotent for the loaded book, so a recreated screen does not restart it.
    LaunchedEffect(bookId) { viewModel.openBook(bookId) }
    AudiobookPlayerContent(viewModel, onBackClick)
}

/** Player for a generated file (route `audio_player/{folder}/{file}`); plays its folder as one book. */
@Composable
fun AudioPlayerScreen(
    viewModel: AudioPlayerViewModel,
    novelFolderName: String,
    chapterFilePath: String,
    onBackClick: () -> Unit
) {
    // Survives rotation, so a recreated screen does not jump back to the tapped file.
    var started by rememberSaveable(chapterFilePath) { mutableStateOf(false) }
    LaunchedEffect(chapterFilePath) {
        if (!started) {
            started = true
            viewModel.playGenerated(chapterFilePath)
        }
    }
    AudiobookPlayerContent(viewModel, onBackClick)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudiobookPlayerContent(
    viewModel: AudioPlayerViewModel,
    onBackClick: () -> Unit
) {
    val state by viewModel.playbackState.collectAsState()
    var showChapters by rememberSaveable { mutableStateOf(false) }
    val chapterTitle = state.chapters.getOrNull(state.chapterIndex)?.title

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.title.ifEmpty { "Audio Player" },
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
                },
                actions = {
                    IconButton(onClick = { showChapters = true }, enabled = state.chapters.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = "Chapters")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.size(180.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        modifier = Modifier.size(80.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            val error = state.error
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
                return@Column
            }

            Text(
                text = chapterTitle ?: if (state.isLoading) "Loading…" else "",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(32.dp))

            val (chapterStart, chapterLength) = AudioPlayerViewModel.chapterSpan(state)
            SeekBar(
                positionMs = (state.positionMs - chapterStart).coerceIn(0, chapterLength),
                durationMs = chapterLength,
                onSeek = { viewModel.seekInChapter(it) }
            )

            Spacer(modifier = Modifier.height(24.dp))

            PlaybackControls(
                isPlaying = state.isPlaying,
                isLoading = state.isLoading,
                hasNext = state.chapterIndex < state.chapters.size - 1,
                hasPrevious = state.chapters.isNotEmpty(),
                onPlayPause = { viewModel.togglePlayPause() },
                onSkipForward = { viewModel.skipForward() },
                onSkipBackward = { viewModel.skipBackward() },
                onNext = { viewModel.nextChapter() },
                onPrevious = { viewModel.previousChapter() }
            )

            Spacer(modifier = Modifier.height(16.dp))

            SleepTimerControl(
                state = state,
                onSelect = { viewModel.setSleepTimer(it) }
            )

            Spacer(modifier = Modifier.height(16.dp))

            SpeedControl(
                currentSpeed = state.speed,
                onSpeedChange = { viewModel.setSpeed(it) }
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showChapters) {
        AudiobookChapterSheet(
            chapters = state.chapters,
            currentIndex = state.chapterIndex,
            onJump = { viewModel.jumpToChapter(it) },
            onDismiss = { showChapters = false }
        )
    }
}

// ── Seek bar ─────────────────────────────────────────────────────

@Composable
private fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Float) -> Unit
) {
    var isDragging by remember { mutableStateOf(false) }
    var dragPosition by remember { mutableFloatStateOf(0f) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = if (isDragging) dragPosition
            else if (durationMs > 0) positionMs.toFloat() / durationMs
            else 0f,
            onValueChange = {
                isDragging = true
                dragPosition = it
            },
            onValueChangeFinished = {
                isDragging = false
                onSeek(dragPosition)
            },
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatTime(if (isDragging) (dragPosition * durationMs).toLong() else positionMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
            Text(
                text = formatTime(durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

// ── Playback controls ────────────────────────────────────────────

@Composable
private fun PlaybackControls(
    isPlaying: Boolean,
    isLoading: Boolean,
    hasNext: Boolean,
    hasPrevious: Boolean,
    onPlayPause: () -> Unit,
    onSkipForward: () -> Unit,
    onSkipBackward: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onPrevious, enabled = hasPrevious) {
            Icon(
                imageVector = Icons.Default.SkipPrevious,
                contentDescription = "Previous chapter",
                modifier = Modifier.size(28.dp)
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        IconButton(onClick = onSkipBackward) {
            Icon(
                imageVector = Icons.Default.Replay10,
                contentDescription = "Back 10 seconds",
                modifier = Modifier.size(32.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        FilledIconButton(
            onClick = onPlayPause,
            modifier = Modifier.size(64.dp),
            shape = CircleShape
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    modifier = Modifier.size(32.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        IconButton(onClick = onSkipForward) {
            Icon(
                imageVector = Icons.Default.Forward30,
                contentDescription = "Forward 30 seconds",
                modifier = Modifier.size(32.dp)
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        IconButton(onClick = onNext, enabled = hasNext) {
            Icon(
                imageVector = Icons.Default.SkipNext,
                contentDescription = "Next chapter",
                modifier = Modifier.size(28.dp)
            )
        }
    }
}

// ── Sleep timer (same modes and labels as the TTS reader panel) ──

@Composable
private fun SleepTimerControl(
    state: AudiobookPlaybackState,
    onSelect: (SleepTimerMode) -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    val active = state.sleepTimer != SleepTimerMode.NONE

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            IconButton(onClick = { showMenu = true }) {
                Icon(
                    imageVector = if (active) Icons.Default.Timer else Icons.Default.TimerOff,
                    contentDescription = "Sleep timer",
                    tint = if (active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                SleepTimerMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = mode.label,
                                color = if (mode == state.sleepTimer) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = {
                            onSelect(mode)
                            showMenu = false
                        }
                    )
                }
            }
        }
        if (active) {
            val text = if (state.sleepTimer == SleepTimerMode.END_OF_CHAPTER) {
                "Stopping at end of chapter"
            } else if (state.sleepRemainingMs > 0) {
                "Sleep in ${formatTime(state.sleepRemainingMs)}"
            } else {
                state.sleepTimer.label
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

// ── Speed control ────────────────────────────────────────────────

@Composable
private fun SpeedControl(
    currentSpeed: Float,
    onSpeedChange: (Float) -> Unit
) {
    val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "Playback Speed",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )

        Spacer(modifier = Modifier.height(8.dp))

        for (rowSpeeds in speeds.chunked(4)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                rowSpeeds.forEach { speed ->
                    val label = if (speed % 1.0f == 0f) "${speed.toInt()}x" else "${speed}x"
                    FilterChip(
                        selected = currentSpeed == speed,
                        onClick = { onSpeedChange(speed) },
                        // Compose maps Selected to the accessibility node's selected flag only for Role.Tab; without it the chip only reports checked.
                        modifier = Modifier.semantics { role = Role.Tab; selected = currentSpeed == speed },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        }
                    )
                }
            }
        }
    }
}

// ── Utilities ────────────────────────────────────────────────────

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60

    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
