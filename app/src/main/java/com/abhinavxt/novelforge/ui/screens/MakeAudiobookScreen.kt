package com.abhinavxt.novelforge.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import com.abhinavxt.novelforge.ui.viewmodel.CleanedLine
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.data.tts.export.ExportFormat
import com.abhinavxt.novelforge.data.tts.export.OutputKind
import com.abhinavxt.novelforge.ui.viewmodel.AudiobookPreset
import com.abhinavxt.novelforge.ui.viewmodel.ChapterScope
import com.abhinavxt.novelforge.ui.viewmodel.MakeAudiobookGateway
import com.abhinavxt.novelforge.ui.viewmodel.MakeAudiobookState
import com.abhinavxt.novelforge.ui.viewmodel.MakeAudiobookViewModel
import com.abhinavxt.novelforge.ui.viewmodel.MakeError

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MakeAudiobookScreen(
    novelId: String,
    gateway: MakeAudiobookGateway,
    onBack: () -> Unit,
    onViewProgress: () -> Unit = onBack,
    initialRange: IntRange? = null,
    viewModel: MakeAudiobookViewModel = viewModel(factory = MakeAudiobookViewModel.factory(novelId, gateway, initialRange)),
) {
    val s by viewModel.state.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(viewModel) { viewModel.load() }
    // The preview must not outlive the screen.
    DisposableEffect(viewModel) { onDispose { viewModel.stopPreview() } }

    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                viewModel.setFolder(uri.toString())
            } catch (e: SecurityException) {
                viewModel.folderAccessFailed(e.message)
            }
        }
    }
    // Survives rotation, so a recreated screen does not ask a second time while the dialog is up.
    var promptShown by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        promptShown = false
        viewModel.onStoragePermissionResult(it)
    }
    LaunchedEffect(s.permissionNeeded) {
        if (s.permissionNeeded && !promptShown) {
            promptShown = true
            permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.make_audiobook_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.make_audiobook_back))
                    }
                },
            )
        },
    ) { padding ->
        if (s.loading) {
            Column(Modifier.padding(padding).fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (!s.ready) {
            Column(Modifier.padding(padding).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                s.error?.let { ErrorText(it, s) }
                Button(onClick = viewModel::load) { Text(stringResource(R.string.make_audiobook_retry)) }
            }
            return@Scaffold
        }
        val scroll = rememberScrollState()
        // The "Queued" message and its buttons are at the bottom; bring them into view when the job is queued.
        LaunchedEffect(s.queued) { if (s.queued) scroll.animateScrollTo(scroll.maxValue) }
        Column(
            Modifier.padding(padding).verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(s.title, style = MaterialTheme.typography.titleMedium)
            EstimateHeader(s)
            AutoExportSection(s, viewModel)
            VoiceSection(s, viewModel)
            ChapterSection(s, viewModel)
            FormatSection(s, viewModel)
            CleanupSection(s, viewModel)
            DetailsSection(s, viewModel)
            OutputSection(s, viewModel) { folderLauncher.launch(null) }
            EstimateSection(s)
            SwitchRow(s.remember, stringResource(R.string.make_audiobook_remember), viewModel::setRemember)
            s.error?.let { ErrorText(it, s) }
            if (s.queued) {
                Text(stringResource(R.string.make_audiobook_queued), color = MaterialTheme.colorScheme.primary)
                Button(onClick = onViewProgress, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.make_audiobook_view_progress))
                }
                OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.make_audiobook_done))
                }
            } else {
                Button(
                    onClick = viewModel::create,
                    enabled = !s.working && s.voiceKey != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(if (s.working) R.string.make_audiobook_working else R.string.make_audiobook_create))
                }
            }
        }
    }
}

/** The total for the chosen range, big and first, so the effect of the range is seen without scrolling. */
@Composable
private fun EstimateHeader(s: MakeAudiobookState) {
    val e = s.estimate
    if (e == null || e.audioSeconds <= 0) return
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.make_audiobook_estimate_header, duration(e.audioSeconds), duration(e.makeSeconds)),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Auto-export is per book and lives here; a titled card keeps it from hiding among the switches. */
@Composable
private fun AutoExportSection(s: MakeAudiobookState, vm: MakeAudiobookViewModel) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            SectionTitle(R.string.make_audiobook_auto_title)
            SwitchRow(s.autoExport, stringResource(R.string.make_audiobook_auto), vm::setAutoExport)
            Text(stringResource(R.string.make_audiobook_auto_help), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ErrorText(e: MakeError, s: MakeAudiobookState) {
    val unknown = stringResource(R.string.make_audiobook_err_unknown)
    val detail = s.errorDetail ?: unknown
    val msg = when (e) {
        MakeError.LOAD_FAILED -> stringResource(R.string.make_audiobook_err_load, detail)
        MakeError.PREVIEW_NEEDS_PAUSE -> stringResource(R.string.make_audiobook_err_preview_pause)
        MakeError.FOLDER_LOST -> stringResource(R.string.make_audiobook_err_folder_lost)
        MakeError.SAVE_FAILED -> stringResource(R.string.make_audiobook_err_save, detail)
        MakeError.BAD_YEAR -> stringResource(R.string.make_audiobook_err_year)
        MakeError.NO_BOOK -> stringResource(R.string.make_audiobook_err_no_book)
        MakeError.NO_VOICE -> stringResource(R.string.make_audiobook_err_no_voice)
        MakeError.NO_CHAPTERS -> stringResource(R.string.make_audiobook_err_no_chapters)
        MakeError.BAD_RANGE -> stringResource(R.string.make_audiobook_err_range, s.chapterCount)
        MakeError.BAD_NAMING -> stringResource(R.string.make_audiobook_err_naming)
        MakeError.NO_FOLDER -> stringResource(R.string.make_audiobook_err_folder_missing)
        MakeError.PERMISSION_DENIED -> stringResource(R.string.make_audiobook_err_permission)
        MakeError.ENQUEUE_FAILED -> stringResource(R.string.make_audiobook_err_enqueue, detail)
        MakeError.PREVIEW_FAILED -> stringResource(R.string.make_audiobook_err_preview, detail)
        MakeError.FOLDER_ACCESS -> stringResource(R.string.make_audiobook_err_folder_access)
    }
    Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun SectionTitle(res: Int) = Text(stringResource(res), style = MaterialTheme.typography.titleSmall)

@Composable
private fun VoiceSection(s: MakeAudiobookState, vm: MakeAudiobookViewModel) {
    SectionTitle(R.string.make_audiobook_voice)
    if (s.voices.isEmpty()) {
        Text(stringResource(R.string.make_audiobook_no_voices), color = MaterialTheme.colorScheme.error)
        return
    }
    Column(Modifier.fillMaxWidth()) {
        // The chosen voice first, then neural (Piper/Kokoro) voices, then system voices, so nothing needs a long scroll.
        val selected = s.voices.firstOrNull { it.key == s.voiceKey }
        val rest = s.voices.filter { it.key != s.voiceKey }
        val neural = rest.filter { it.engine == com.abhinavxt.novelforge.data.tts.export.ExportEngine.SHERPA }
        val system = rest - neural.toSet()
        val ordered = listOfNotNull(selected) + neural + system
        ordered.forEach { v ->
            if (v === neural.firstOrNull()) {
                Text(stringResource(R.string.make_audiobook_voices_neural), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
            if (v === system.firstOrNull()) {
                Text(stringResource(R.string.make_audiobook_voices_system), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
            Row(
                Modifier.fillMaxWidth().selectable(selected = v.key == s.voiceKey, role = Role.RadioButton) { vm.selectVoice(v.key) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = v.key == s.voiceKey, onClick = null)
                Spacer(Modifier.width(8.dp))
                Text(v.label, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
    }
    OutlinedButton(onClick = vm::togglePreview) {
        Icon(if (s.previewing) Icons.Default.Stop else Icons.Default.PlayArrow, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(if (s.previewing) R.string.make_audiobook_preview_stop else R.string.make_audiobook_preview))
    }
    if (s.castAvailable) {
        SwitchRow(s.useCast, stringResource(R.string.make_audiobook_character_voices), vm::setUseCast)
    }
    Text(stringResource(R.string.make_audiobook_speed, s.speed))
    Slider(value = s.speed, onValueChange = vm::setSpeed, valueRange = 0.5f..2f)
    SectionTitle(R.string.make_audiobook_presets)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AudiobookPreset.entries.forEach { p ->
            FilterChip(
                selected = s.preset == p, onClick = { vm.applyPreset(p) },
                label = {
                    Text(
                        stringResource(
                            when (p) {
                                AudiobookPreset.STANDARD -> R.string.make_audiobook_preset_standard
                                AudiobookPreset.BEDTIME -> R.string.make_audiobook_preset_bedtime
                                AudiobookPreset.COMMUTE -> R.string.make_audiobook_preset_commute
                            }
                        )
                    )
                },
            )
        }
    }
}

@Composable
private fun ChapterSection(s: MakeAudiobookState, vm: MakeAudiobookViewModel) {
    SectionTitle(R.string.make_audiobook_chapters)
    RadioRow(s.scope == ChapterScope.ALL, stringResource(R.string.make_audiobook_scope_all, s.chapterCount)) { vm.setScope(ChapterScope.ALL) }
    RadioRow(
        s.scope == ChapterScope.FROM_READING,
        stringResource(R.string.make_audiobook_scope_reading, (s.chapterCount - s.readingPosition + 1).coerceAtLeast(0)),
    ) { vm.setScope(ChapterScope.FROM_READING) }
    RadioRow(s.scope == ChapterScope.RANGE, stringResource(R.string.make_audiobook_scope_range)) { vm.setScope(ChapterScope.RANGE) }
    // Always shown, so a range is one tap away; they show the chapters chosen above, and typing switches to Range.
    run {
        val chosen = s.selectedPositions()
        val from = if (s.scope == ChapterScope.RANGE) s.rangeFrom else chosen?.first ?: s.rangeFrom
        val to = if (s.scope == ChapterScope.RANGE) s.rangeTo else chosen?.last ?: s.rangeTo
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(from, stringResource(R.string.make_audiobook_range_from), Modifier.weight(1f)) {
                vm.setScope(ChapterScope.RANGE); vm.setRange(it, to)
            }
            NumberField(to, stringResource(R.string.make_audiobook_range_to, s.chapterCount), Modifier.weight(1f)) {
                vm.setScope(ChapterScope.RANGE); vm.setRange(from, it)
            }
        }
        if (s.scope == ChapterScope.RANGE) s.rangeFromTitle?.let { Text("$it", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
        if (s.scope == ChapterScope.RANGE) s.rangeToTitle?.takeIf { it != s.rangeFromTitle }?.let { Text("… $it", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
    }
}

@Composable
private fun NumberField(value: Int, label: String, modifier: Modifier, onChange: (Int) -> Unit) {
    OutlinedTextField(
        value = if (value > 0) value.toString() else "",
        onValueChange = { t -> onChange(t.filter { it.isDigit() }.take(6).toIntOrNull() ?: 0) },
        label = { Text(label) }, singleLine = true, modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun RadioRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label, modifier = Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun SwitchRow(checked: Boolean, label: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(vertical = 6.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun FormatSection(s: MakeAudiobookState, vm: MakeAudiobookViewModel) {
    SectionTitle(R.string.make_audiobook_format)
    RadioRow(s.format == ExportFormat.M4B_BOOK, stringResource(R.string.make_audiobook_format_m4b)) { vm.setFormat(ExportFormat.M4B_BOOK) }
    RadioRow(s.format == ExportFormat.M4A_CHAPTERS, stringResource(R.string.make_audiobook_format_m4a)) { vm.setFormat(ExportFormat.M4A_CHAPTERS) }
    RadioRow(s.format == ExportFormat.WAV_CHAPTERS, stringResource(R.string.make_audiobook_format_wav)) { vm.setFormat(ExportFormat.WAV_CHAPTERS) }
    if (s.mp3Available) {
        RadioRow(s.format == ExportFormat.MP3_CHAPTERS, stringResource(R.string.make_audiobook_format_mp3)) { vm.setFormat(ExportFormat.MP3_CHAPTERS) }
    }
    if (s.format != ExportFormat.WAV_CHAPTERS) {
        Text(stringResource(R.string.make_audiobook_bitrate, s.bitrateKbps))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(64, 96, 128).forEach { k ->
                FilterChip(selected = s.bitrateKbps == k, onClick = { vm.setBitrate(k) }, label = { Text(stringResource(R.string.make_audiobook_kbps, k)) })
            }
        }
        Text(stringResource(R.string.make_audiobook_bitrate_hint), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CleanupSection(s: MakeAudiobookState, vm: MakeAudiobookViewModel) {
    SectionTitle(R.string.make_audiobook_cleanup)
    val c = s.cleanup
    SwitchRow(c.announceChapterTitles, stringResource(R.string.make_audiobook_cleanup_announce)) { vm.setCleanup(c.copy(announceChapterTitles = it)) }
    SwitchRow(c.skipRepeatedTitle, stringResource(R.string.make_audiobook_cleanup_repeat)) { vm.setCleanup(c.copy(skipRepeatedTitle = it)) }
    SwitchRow(c.skipTranslatorNotes, stringResource(R.string.make_audiobook_cleanup_notes)) { vm.setCleanup(c.copy(skipTranslatorNotes = it)) }
    SwitchRow(c.skipLinksAndWatermarks, stringResource(R.string.make_audiobook_cleanup_links)) { vm.setCleanup(c.copy(skipLinksAndWatermarks = it)) }
    SwitchRow(c.separatorsToPause, stringResource(R.string.make_audiobook_cleanup_separators)) { vm.setCleanup(c.copy(separatorsToPause = it)) }
    OutlinedButton(onClick = vm::toggleCleaned) {
        Text(stringResource(if (s.cleanedOpen) R.string.make_audiobook_cleaned_hide else R.string.make_audiobook_cleaned_show))
    }
    if (s.cleanedOpen) {
        if (s.cleanedUnavailable) Text(stringResource(R.string.make_audiobook_cleaned_none), style = MaterialTheme.typography.bodySmall)
        else {
            Text(stringResource(R.string.make_audiobook_cleaned_help), style = MaterialTheme.typography.bodySmall)
            val removedColor = MaterialTheme.colorScheme.error
            val announceColor = MaterialTheme.colorScheme.primary
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                s.cleanedLines.forEach { Text(cleanedText(it, removedColor, announceColor), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    SectionTitle(R.string.make_audiobook_audio)
    val p = s.polish
    SwitchRow(p.normalizeLoudness, stringResource(R.string.make_audiobook_level)) { vm.setPolish(p.copy(normalizeLoudness = it, peakLimiter = it)) }
    SwitchRow(p.trimSilence, stringResource(R.string.make_audiobook_trim)) { vm.setPolish(p.copy(trimSilence = it)) }
}

@Composable
private fun OutputSection(s: MakeAudiobookState, vm: MakeAudiobookViewModel, pickFolder: () -> Unit) {
    SectionTitle(R.string.make_audiobook_output)
    RadioRow(s.outputKind == OutputKind.MEDIASTORE_MUSIC, stringResource(R.string.make_audiobook_folder_default)) { vm.useDefaultFolder() }
    RadioRow(
        s.outputKind == OutputKind.SAF,
        s.treeUri?.let { stringResource(R.string.make_audiobook_folder_current, folderName(it)) }
            ?: stringResource(R.string.make_audiobook_folder_choose),
    ) { pickFolder() }
    if (s.outputKind == OutputKind.SAF) {
        OutlinedButton(onClick = pickFolder) { Text(stringResource(R.string.make_audiobook_folder_choose)) }
    }
    SectionTitle(R.string.make_audiobook_naming)
    OutlinedTextField(
        value = s.bookPattern, onValueChange = vm::setBookPattern, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.make_audiobook_naming_book)) },
    )
    OutlinedTextField(
        value = s.chapterPattern, onValueChange = vm::setChapterPattern, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.make_audiobook_naming_chapter)) },
    )
    Text(stringResource(R.string.make_audiobook_naming_tokens), style = MaterialTheme.typography.bodySmall)
}

private fun folderName(tree: String): String =
    Uri.decode(tree).substringAfterLast(':').substringAfterLast('/').ifBlank { tree }

@Composable
private fun EstimateSection(s: MakeAudiobookState) {
    val context = LocalContext.current
    val e = s.estimate
    if (e == null || e.audioSeconds <= 0) {
        Text(stringResource(R.string.make_audiobook_estimate_none), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text(
        stringResource(
            R.string.make_audiobook_estimate, duration(e.audioSeconds),
            Formatter.formatFileSize(context, e.bytes), duration(e.makeSeconds),
        ),
        style = MaterialTheme.typography.bodyMedium,
    )
    if (s.estimateApprox) {
        Text(
            stringResource(R.string.make_audiobook_estimate_approx, s.downloadedChapters, s.rangeChapters),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    s.freeBytes?.let { free ->
        val low = e.bytes > free
        Text(
            if (low) stringResource(R.string.make_audiobook_estimate_low_space, Formatter.formatFileSize(context, free))
            else stringResource(R.string.make_audiobook_estimate_free, Formatter.formatFileSize(context, free)),
            style = MaterialTheme.typography.bodySmall,
            color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun duration(seconds: Long): String {
    val m = ((seconds + 30) / 60).toInt()
    return if (m < 60) stringResource(R.string.make_audiobook_duration_min, m)
    else stringResource(R.string.make_audiobook_duration_h_min, m / 60, m % 60)
}

private fun cleanedText(line: CleanedLine, removed: androidx.compose.ui.graphics.Color, announce: androidx.compose.ui.graphics.Color): AnnotatedString =
    buildAnnotatedString {
        for (seg in line.segments) {
            when {
                seg.removed -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = removed)) { append(seg.text) }
                line.announcement -> withStyle(SpanStyle(color = announce)) { append(seg.text) }
                else -> append(seg.text)
            }
        }
    }

@Composable
private fun DetailsSection(s: MakeAudiobookState, vm: MakeAudiobookViewModel) {
    SectionTitle(R.string.make_audiobook_details)
    OutlinedTextField(s.title, vm::setTitle, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.make_audiobook_details_title)) })
    OutlinedTextField(s.author, vm::setAuthor, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.make_audiobook_details_author)) })
    val voiceLabel = s.voices.firstOrNull { it.key == s.voiceKey }?.label.orEmpty()
    OutlinedTextField(
        s.narratorOverride ?: voiceLabel, vm::setNarrator, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(R.string.make_audiobook_details_narrator)) },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            s.yearText, vm::setYear, Modifier.weight(1f), singleLine = true,
            label = { Text(stringResource(R.string.make_audiobook_details_year)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedTextField(
            s.genre, vm::setGenre, Modifier.weight(2f), singleLine = true,
            label = { Text(stringResource(R.string.make_audiobook_details_genre)) },
        )
    }
}
