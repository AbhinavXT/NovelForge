package com.abhinavxt.novelforge.ui.screens

import com.abhinavxt.novelforge.data.recs.RecScheduler
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.abhinavxt.novelforge.data.recs.Recommender
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.BackupInfo
import com.abhinavxt.novelforge.data.BackupManager
import com.abhinavxt.novelforge.worker.AutoBackupWorker
import com.abhinavxt.novelforge.data.AppFont
import com.abhinavxt.novelforge.data.AppTheme
import com.abhinavxt.novelforge.data.ColorScheme
import com.abhinavxt.novelforge.data.DictionaryLanguage
import com.abhinavxt.novelforge.data.epub.LibraryFolder
import com.abhinavxt.novelforge.data.ThemeMode
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.ui.theme.*
import com.abhinavxt.novelforge.ui.viewmodel.BackupUiState
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.ui.viewmodel.DaoRecsStore
import com.abhinavxt.novelforge.ui.viewmodel.SettingsViewModel
import com.abhinavxt.novelforge.ui.viewmodel.recsLastRunText
import com.abhinavxt.novelforge.BuildConfig
import com.abhinavxt.novelforge.data.UpdateChecker
import com.abhinavxt.novelforge.ui.components.UpdateStatusRow
import com.abhinavxt.novelforge.ui.components.LibraryStorageSection
import com.abhinavxt.novelforge.ui.components.OfflineDictionariesSection
import com.abhinavxt.novelforge.ui.components.openUpdateUrlInBrowser
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch


private const val SOURCE_URL = "https://github.com/abhinavxt/novelforge"
private const val LICENSE_URL =
    "https://github.com/abhinavxt/novelforge/blob/main/LICENSE"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    backupManager: BackupManager,
    themePreferences: ThemePreferences,
    onNavigateToPronunciation: () -> Unit = {},
    onNavigateToReadingStats: () -> Unit = {},
    onNavigateToChangelog: () -> Unit = {},
    onNavigateToGuide: () -> Unit = {},
    onNavigateToPlugins: () -> Unit = {},
    onNavigateToDownloads: () -> Unit = {},
    onNavigateToAudioExports: () -> Unit = {},
    onNavigateToForeignImport: () -> Unit = {},
    updateChecker: UpdateChecker,
    viewModel: SettingsViewModel = viewModel(
        factory = LocalContext.current.applicationContext.let { ctx -> remember(ctx) {
            SettingsViewModel.Factory(
                backupManager, themePreferences,
                RecPrefs(ctx),
                DaoRecsStore(AppDatabase.getDatabase(ctx).recommendationDao()),
                onRecsSettingsChanged = { RecScheduler.offMain { applySettings(ctx) } },
                onRecsDisabled = { RecScheduler.disableAndClear(ctx) },
                refreshRecs = { RecScheduler.offMain { runNow(ctx) } },
                recsRunning = RecScheduler.isRunning(ctx)
            )
        } }
    )
) {
    val backupState by viewModel.backupState.collectAsState()
    val currentThemeMode by viewModel.themeMode.collectAsState()
    val currentColorScheme by viewModel.colorScheme.collectAsState()
    val currentAppFont by viewModel.appFont.collectAsState()
    val currentCustomPrimary by viewModel.customPrimaryColor.collectAsState()
    val currentDictionaryLanguage by viewModel.dictionaryLanguage.collectAsState()

    val showBackupOptions by viewModel.showBackupOptions.collectAsState()
    val backupSelection by viewModel.backupSelection.collectAsState()
    // File picker for creating backup
    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let { viewModel.createBackup(it, backupSelection) }
    }

    // File picker for restoring backup
    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.prepareRestore(it) }
    }
    val onboardingAction by com.abhinavxt.novelforge.data.Onboarding.pendingAction.collectAsState()
    LaunchedEffect(onboardingAction) {
        if (com.abhinavxt.novelforge.data.Onboarding.pendingAction.compareAndSet(
                com.abhinavxt.novelforge.data.Onboarding.Action.RESTORE_BACKUP, null)
        ) restoreBackupLauncher.launch(arrayOf("application/json"))
    }

    val updateStatus by updateChecker.status.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    UpdateStatusRow(
        status = updateStatus,
        currentVersion = BuildConfig.VERSION_NAME,
        onCheckNow = {
            scope.launch {
                updateChecker.check(force = true)
            }
        },
        onOpenDownload = { url ->
            openUpdateUrlInBrowser(context, url)
        }
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // ── Appearance Section ────────────────────────────────
            Text(
                text = "Appearance",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            // ── Compact appearance rows ──────────────────────────
            // Full pickers moved into bottom sheets (same interaction
            // language as the reader's QuickSettingsSheet). Selection
            // applies immediately, so the app re-themes live behind
            // the open sheet.
            val currentAppTheme by viewModel.appTheme.collectAsState()
            val currentCustomAppBackground by viewModel.customAppBackground.collectAsState()
            val currentCustomAppText by viewModel.customAppTextColor.collectAsState()
            var showThemeSheet by remember { mutableStateOf(false) }
            var showColorSheet by remember { mutableStateOf(false) }
            var showFontSheet by remember { mutableStateOf(false) }

            AppearanceRow(
                title = "Theme",
                value = currentAppTheme.label +
                        if (currentAppTheme == AppTheme.DEFAULT) " · ${currentThemeMode.label}" else "",
                onClick = { showThemeSheet = true },
                leading = {
                    ThemePreviewDot(
                        theme = currentAppTheme,
                        customBackground = currentCustomAppBackground
                    )
                }
            )

            // Accent applies to the Default theme only — palettes
            // carry their own canonical accents.
            if (currentAppTheme == AppTheme.DEFAULT) {
                AppearanceRow(
                    title = "Accent color",
                    value = currentColorScheme.label,
                    onClick = { showColorSheet = true },
                    leading = {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(
                                    if (currentColorScheme == ColorScheme.CUSTOM)
                                        Color(currentCustomPrimary)
                                    else MaterialTheme.colorScheme.primary
                                )
                        )
                    }
                )
            }

            AppearanceRow(
                title = "Font",
                value = currentAppFont.label,
                onClick = { showFontSheet = true },
                leading = {
                    Text(
                        text = "Ag",
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = if (currentAppFont == AppFont.DEFAULT) HeadingFont
                        else currentAppFont.toFontFamily(),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            )

            val einkOn by themePreferences.einkMode.collectAsState()
            PrivacySwitchRow(
                title = "E-ink mode",
                summary = "No animations, ripples or smooth scrolling. Turning it on also sets " +
                        "the app and reader to black on white and the reader to paged mode; " +
                        "turning it off puts them back.",
                checked = einkOn,
                onCheckedChange = { on ->
                    scope.launch {
                        com.abhinavxt.novelforge.data.EinkMode.set(
                            on, themePreferences,
                            (context.applicationContext as NovelReaderApplication).repository
                        )
                    }
                }
            )

            val coverAccentOn by themePreferences.coverAccent.collectAsState()
            PrivacySwitchRow(
                title = "Colour book pages from their cover",
                summary = "Tints a book's page with a colour from its cover. Off in E-ink mode.",
                checked = coverAccentOn,
                onCheckedChange = themePreferences::setCoverAccent
            )

            if (showThemeSheet) {
                ThemePickerSheet(
                    currentTheme = currentAppTheme,
                    currentMode = currentThemeMode,
                    customBackground = currentCustomAppBackground,
                    customText = currentCustomAppText,
                    customAccent = currentCustomPrimary,
                    onThemeSelected = { viewModel.setAppTheme(it) },
                    onModeSelected = { viewModel.setThemeMode(it) },
                    onBackgroundPicked = { viewModel.setCustomAppBackground(it) },
                    onTextPicked = { viewModel.setCustomAppTextColor(it) },
                    onAccentPicked = { viewModel.setCustomPrimaryColor(it) },
                    onDismiss = { showThemeSheet = false }
                )
            }
            if (showColorSheet) {
                AccentPickerSheet(
                    currentScheme = currentColorScheme,
                    customSeed = currentCustomPrimary,
                    onSchemeSelected = { viewModel.setColorScheme(it) },
                    onSeedPicked = { viewModel.setCustomPrimaryColor(it) },
                    onDismiss = { showColorSheet = false }
                )
            }
            if (showFontSheet) {
                FontPickerSheet(
                    currentFont = currentAppFont,
                    onFontSelected = { viewModel.setAppFont(it) },
                    onDismiss = { showFontSheet = false }
                )
            }

            // Dictionary Language
            Text(
                text = "Dictionary Language",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Words you select in the reader will be looked up in this language",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Show first row (3 chips)
                DictionaryLanguage.entries.take(3).forEach { language ->
                    FilterChip(
                        selected = currentDictionaryLanguage == language,
                        onClick = { viewModel.setDictionaryLanguage(language) },
                        label = { Text(language.label) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Show second row (remaining chips)
                DictionaryLanguage.entries.drop(3).forEach { language ->
                    FilterChip(
                        selected = currentDictionaryLanguage == language,
                        onClick = { viewModel.setDictionaryLanguage(language) },
                        label = { Text(language.label) },
                        modifier = Modifier.weight(1f)
                    )
                }
                // Fill empty slots if needed
                repeat(3 - DictionaryLanguage.entries.drop(3).size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }

            (context.applicationContext as? NovelReaderApplication)?.offlineDictionaries?.let {
                Spacer(modifier = Modifier.height(16.dp))
                OfflineDictionariesSection(manager = it)
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Library Folder Section ───────────────────────────
            Text(
                text = "Library Folder",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Point NovelForge at a folder of .epub, .txt or .md files " +
                        "you already keep on this device. Scanning imports the ones " +
                        "it hasn't seen before. Nothing in the folder is moved, " +
                        "renamed or deleted, so it's safe to share with another " +
                        "reader app.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))

            var libraryFolder by remember {
                mutableStateOf(LibraryFolder.getFolderUri(context))
            }
            var libraryFolderAccessible by remember {
                mutableStateOf(LibraryFolder.hasAccess(context))
            }
            // Read once. Recomputing this inside the layout would hit
            // SharedPreferences on every recomposition, and would also make
            // the "cleared" confirmation impossible to show: clearing empties
            // the set, so the branch that renders the message would vanish
            // in the same frame that earned it.
            var ignoredCount by remember {
                mutableStateOf(LibraryFolder.getIgnoredUris(context).size)
            }
            var ignoredCleared by remember { mutableStateOf(false) }
            var importArchived by remember {
                mutableStateOf(LibraryFolder.importsArchived(context))
            }
            var autoScan by remember {
                mutableStateOf(com.abhinavxt.novelforge.data.epub.LibraryFolderScan.isAutoScanEnabled(context))
            }
            val libraryFolderPicker = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree()
            ) { uri ->
                if (uri != null) {
                    // Read only — this folder is a source, never a destination.
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    LibraryFolder.setFolderUri(context, uri.toString())
                    libraryFolder = uri.toString()
                    libraryFolderAccessible = true
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = when {
                            libraryFolder == null -> "No folder chosen"
                            !libraryFolderAccessible -> "Folder access was revoked"
                            else -> Uri.decode(
                                Uri.parse(libraryFolder).lastPathSegment ?: libraryFolder
                            )
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = when {
                            libraryFolder == null ->
                                "Choose one, then scan from the + button in your library"
                            !libraryFolderAccessible ->
                                "Choose the folder again to restore access"
                            else -> {
                                val last = LibraryFolder.getLastScanTime(context)
                                if (last > 0L) {
                                    "Last scanned " + android.text.format.DateUtils
                                        .getRelativeTimeSpanString(last)
                                } else {
                                    "Not scanned yet"
                                }
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { libraryFolderPicker.launch(null) }) {
                            Text(
                                if (libraryFolder == null) "Choose folder"
                                else "Change folder"
                            )
                        }
                        if (libraryFolder != null) {
                            TextButton(
                                onClick = {
                                    LibraryFolder.clearFolder(context)
                                    com.abhinavxt.novelforge.data.epub.LibraryFolderScan
                                        .setAutoScanEnabled(context, false)
                                    com.abhinavxt.novelforge.worker.LibraryFolderScanWorker
                                        .schedule(context, false)
                                    autoScan = false
                                    libraryFolder = null
                                    libraryFolderAccessible = false
                                }
                            ) {
                                Text("Forget")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Scan automatically",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Once a day, when the battery isn't low, " +
                                        "import new books and comics from the folder.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoScan,
                            enabled = libraryFolder != null && libraryFolderAccessible,
                            onCheckedChange = {
                                autoScan = it
                                com.abhinavxt.novelforge.data.epub.LibraryFolderScan
                                    .setAutoScanEnabled(context, it)
                                com.abhinavxt.novelforge.worker.LibraryFolderScanWorker
                                    .schedule(context, it)
                            }
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Import new books archived",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Leaves each book's text in its file until " +
                                        "you open it, so the app doesn't keep a second " +
                                        "copy. For folders of hundreds or thousands " +
                                        "of books.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = importArchived,
                            onCheckedChange = {
                                importArchived = it
                                LibraryFolder.setImportsArchived(context, it)
                            }
                        )
                    }

                    // Removing a scanned book records its file as unwanted,
                    // otherwise the next scan would import it straight back.
                    // This is the escape hatch when that was a mistake.
                    if (ignoredCount > 0) {
                        TextButton(
                            enabled = !ignoredCleared,
                            onClick = {
                                LibraryFolder.clearIgnoredUris(context)
                                ignoredCleared = true
                            }
                        ) {
                            Text(
                                if (ignoredCleared) {
                                    "They'll come back on the next scan"
                                } else {
                                    val files = if (ignoredCount == 1) "file" else "files"
                                    "Re-import $ignoredCount removed $files"
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Storage Section ──────────────────────────────────
            (context.applicationContext as? NovelReaderApplication)?.libraryStorage?.let {
                LibraryStorageSection(storage = it)

                Spacer(modifier = Modifier.height(24.dp))
                com.abhinavxt.novelforge.ui.components.ComicStorageSection()

                Spacer(modifier = Modifier.height(24.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(24.dp))
            }

            // ── Backup & Restore Section ─────────────────────────
            Text(
                text = "Backup & Restore",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Save your library, reading progress, and settings to a file. Restore on any device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))

            com.abhinavxt.novelforge.ui.components.AutoBackupSection()

            Spacer(modifier = Modifier.height(16.dp))

            // Backup Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudUpload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp)
                    )

                    Spacer(modifier = Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Create Backup",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Export library, progress & settings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Button(
                        onClick = {
                            viewModel.setShowBackupOptions(true)
                        },
                        enabled = backupState !is BackupUiState.Loading
                    ) {
                        Text("Backup")
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Restore Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(40.dp)
                    )

                    Spacer(modifier = Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Restore Backup",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Import from backup file",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            restoreBackupLauncher.launch(arrayOf("application/json"))
                        },
                        enabled = backupState !is BackupUiState.Loading
                    ) {
                        Text("Restore")
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedButton(
                onClick = onNavigateToForeignImport,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Import from another app")
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Info Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "What's included in backup:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "• Library (all added novels)\n" +
                                    "• Reading progress & position\n" +
                                    "• Downloaded chapters (optional)\n" +
                                    "• Bookmarks & notes\n" +
                                    "• Pronunciation dictionary\n" +
                                    "• Reader settings (font, theme)\n" +
                                    "• TTS settings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Sync Section ─────────────────────────────────────
            Text(
                text = "Sync",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            com.abhinavxt.novelforge.ui.components.SyncSettingsSection(
                viewModel = viewModel(
                    factory = com.abhinavxt.novelforge.ui.viewmodel.SyncViewModel.Factory(context)
                )
            )

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Readwise Section ─────────────────────────────────
            Text(
                text = "Readwise",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            com.abhinavxt.novelforge.ui.components.ReadwiseSettingsSection()

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── TTS Section ─────────────────────────────────────
            Text(
                text = "Text-to-Speech",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Read through the app-scoped TTSManager rather than touching
            // SharedPreferences directly, so its in-memory settings stay in
            // sync -- a raw pref write here would be invisible to the running
            // manager until the process restarted.
            val ttsManager = remember(context) {
                (context.applicationContext as NovelReaderApplication).ttsManager
            }
            val ttsSettingsState by ttsManager.settings.collectAsState()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Keep playing when you leave a chapter",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = if (ttsSettingsState.continueOnExit) {
                            "Playback continues in the background. Stop it from " +
                                    "the notification or the reader's stop button."
                        } else {
                            "Playback stops when you go back from the reader."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(
                    checked = ttsSettingsState.continueOnExit,
                    onCheckedChange = { ttsManager.setContinueOnExit(it) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Card(
                onClick = onNavigateToPronunciation,
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Pronunciation Dictionary",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Fix mispronounced character names",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Card(
                onClick = onNavigateToAudioExports,
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.LibraryMusic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_exports_title),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = androidx.compose.ui.res.stringResource(com.abhinavxt.novelforge.R.string.audio_exports_settings_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Updates Section ──────────────────────────────────
            val context = androidx.compose.ui.platform.LocalContext.current
            com.abhinavxt.novelforge.ui.components.UpdateSettingsSection(onOpenAudioExports = onNavigateToAudioExports)

            // Download over Wi-Fi only
            val downloadManager = (context.applicationContext as com.abhinavxt.novelforge.NovelReaderApplication).downloadManager
            val wifiOnly by downloadManager.wifiOnly.collectAsState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Download over Wi-Fi only",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Chapter downloads wait for an unmetered connection",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(
                    checked = wifiOnly,
                    onCheckedChange = { downloadManager.setWifiOnly(it) }
                )
            }

            // Delete chapters after reading
            val deleteAfterReading by downloadManager.deleteAfterReading.collectAsState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Delete chapters after reading",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Frees space as you go. Keeps chapters you highlighted, bookmarked or translated.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.material3.Switch(
                    checked = deleteAfterReading,
                    onCheckedChange = { downloadManager.setDeleteAfterReading(it) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // The only way into the Downloads screen: the queue and what each book has stored.
            Card(
                onClick = onNavigateToDownloads,
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Downloads",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "The download queue and the space each book uses",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Reading Stats Section ────────────────────────────
            Text(
                text = "Reading",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Card(
                onClick = onNavigateToReadingStats,
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Reading Stats",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Words read, time spent, streaks",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (com.abhinavxt.novelforge.AppConfig.ONLINE_SOURCES_ENABLED) {
                Spacer(modifier = Modifier.height(12.dp))

                Card(
                    onClick = onNavigateToPlugins,
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val updateCount by com.abhinavxt.novelforge.data.source.plugin.PluginManager.updateCount.collectAsState()
                        androidx.compose.material3.BadgedBox(badge = {
                            if (updateCount > 0) androidx.compose.material3.Badge { Text(updateCount.toString()) }
                        }) {
                            Icon(
                                Icons.Default.Extension,
                                contentDescription = if (updateCount > 0) "$updateCount extension updates" else null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Extensions",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Add sources from plugin repositories",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            TextButton(onClick = onNavigateToGuide) { Text("Guide") }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Recommendations Section ──────────────────────────
            val recs by viewModel.recs.collectAsState()
            Text(
                text = "Recommendations",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            PrivacySwitchRow(
                title = "Show recommendations on Home",
                summary = "Suggestions are worked out on this phone from your installed sources only.",
                checked = recs.enabled,
                onCheckedChange = viewModel::setRecsEnabled
            )
            PrivacySwitchRow(
                title = "Refresh only on Wi-Fi",
                summary = "Daily refresh only on Wi-Fi. Refreshing by hand uses any connection.",
                checked = recs.wifiOnly,
                onCheckedChange = viewModel::setRecsWifiOnly
            )
            PrivacySwitchRow(
                title = "Include adult sources",
                summary = "Off by default. Adult sources are skipped as suggestions and as a basis for them.",
                checked = recs.adultSources,
                onCheckedChange = viewModel::setRecsAdultSources
            )
            var showBlockedGenres by remember { mutableStateOf(false) }
            TextButton(
                onClick = { viewModel.loadKnownGenres(); showBlockedGenres = true },
                modifier = Modifier.semantics { contentDescription = "Blocked genres, ${recs.blockedGenres.size} blocked" }
            ) {
                Text(if (recs.blockedGenres.isEmpty()) "Blocked genres" else "Blocked genres (${recs.blockedGenres.size})")
            }
            if (showBlockedGenres) {
                val known by viewModel.knownGenres.collectAsState()
                BlockedGenresDialog(
                    known = known, blocked = recs.blockedGenres,
                    onToggle = viewModel::toggleBlockedGenre,
                    onDismiss = { showBlockedGenres = false }
                )
            }
            var showLanguages by remember { mutableStateOf(false) }
            TextButton(
                onClick = { showLanguages = true },
                modifier = Modifier.semantics { contentDescription = "Languages, ${if (recs.allowedLanguages.isEmpty()) "all" else "${recs.allowedLanguages.size} selected"}" }
            ) {
                Text(if (recs.allowedLanguages.isEmpty()) "Languages" else "Languages (${recs.allowedLanguages.size})")
            }
            if (showLanguages) {
                RecLanguagesDialog(
                    languages = remember { viewModel.installedLanguages() }, selected = recs.allowedLanguages,
                    onToggle = viewModel::toggleAllowedLanguage,
                    onDismiss = { showLanguages = false }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = viewModel::refreshRecsNow, enabled = recs.enabled && !recs.running) {
                    Text(if (recs.running) "Refreshing..." else "Refresh now")
                }
                TextButton(onClick = viewModel::clearRecsDismissals, enabled = recs.dismissedCount > 0) {
                    Text("Clear \"Not interested\" list (${recs.dismissedCount})")
                }
            }
            Text(
                text = recsLastRunText(recs.lastRun) {
                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(it)
                }?.let { "Last run: $it" } ?: "Not run yet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Discovery Section ────────────────────────────────
            Text(
                text = "Discovery",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            com.abhinavxt.novelforge.ui.components.CatalogSettingsSection()

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Translation Section ──────────────────────────────
            Text(
                text = "Translation",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            com.abhinavxt.novelforge.ui.components.TranslationSettingsSection(
                (context.applicationContext as NovelReaderApplication).translationSettings
            )

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── Privacy Section ──────────────────────────────────
            Text(
                text = "Privacy",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            val appLockOn by themePreferences.appLock.collectAsState()
            val incognitoOn by themePreferences.incognito.collectAsState()
            PrivacySwitchRow(
                title = "App lock",
                summary = "Ask for your fingerprint, face or screen lock when you open " +
                        "the app and after a minute away. Hides the app in Recents.",
                checked = appLockOn,
                onCheckedChange = { on ->
                    if (on && !com.abhinavxt.novelforge.ui.components.AppLock.hasScreenLock(context)) {
                        android.widget.Toast.makeText(
                            context, "Set a screen lock in Android settings first", android.widget.Toast.LENGTH_LONG
                        ).show()
                    } else {
                        themePreferences.setAppLock(on)
                    }
                }
            )
            PrivacySwitchRow(
                title = "Incognito mode",
                summary = "Reading isn't recorded in history, stats, streaks or your daily " +
                        "goal. Your place in each book still saves.",
                checked = incognitoOn,
                onCheckedChange = themePreferences::setIncognito
            )
            var confirmClearCookies by remember { mutableStateOf(false) }
            TextButton(onClick = { confirmClearCookies = true }) {
                Text("Clear all cookies")
            }
            Text(
                text = "Signs you out of sites and removes Cloudflare passes stored by the in-app browser.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (confirmClearCookies) {
                AlertDialog(
                    onDismissRequest = { confirmClearCookies = false },
                    title = { Text("Clear all cookies?") },
                    text = { Text("You will be signed out of sites you logged in to.") },
                    confirmButton = {
                        TextButton(onClick = {
                            android.webkit.CookieManager.getInstance().removeAllCookies(null)
                            confirmClearCookies = false
                        }) { Text("Clear") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmClearCookies = false }) { Text("Cancel") }
                    }
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(24.dp))

            // ── About Section ────────────────────────────────────
            Text(
                text = "About",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                // Was hardcoded "v1.8.0", which silently goes stale every
                // release. BuildConfig is already the source of truth.
                text = "NovelForge v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Read web novels offline with neural TTS, highlights, audio export, and bookmarks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Changelog navigation card — tapping opens the full version history screen
            Card(
                onClick = onNavigateToChangelog,
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Changelog",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Version history and release notes",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // ── License notice ───────────────────────────────────
            Card(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                android.net.Uri.parse(LICENSE_URL)
                            )
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "License — MIT",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Copyright © 2026 Abhinav\n\n" +
                                "Free and open source under the MIT License. " +
                                "Provided as is, without warranty of any kind.\n\n" +
                                "Tap to read the full license.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Card(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(SOURCE_URL))
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Source code",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Read, fork, or report a bug on GitHub",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showBackupOptions) {
        com.abhinavxt.novelforge.ui.components.BackupOptionsDialog(
            initial = backupSelection,
            onConfirm = {
                viewModel.setBackupSelection(it)
                viewModel.setShowBackupOptions(false)
                createBackupLauncher.launch(viewModel.generateBackupFilename())
            },
            onDismiss = { viewModel.setShowBackupOptions(false) }
        )
    }

    // Handle different states
    when (val state = backupState) {
        is BackupUiState.Loading -> {
            LoadingDialog()
        }
        is BackupUiState.BackupSuccess -> {
            SuccessDialog(
                title = "Backup Complete",
                message = state.message,
                onDismiss = { viewModel.dismissMessage() }
            )
        }
        is BackupUiState.RestoreSuccess -> {
            SuccessDialog(
                title = "Restore Complete",
                message = state.message,
                onDismiss = { viewModel.dismissMessage() }
            )
        }
        is BackupUiState.Error -> {
            ErrorDialog(
                message = state.message,
                onDismiss = { viewModel.dismissMessage() }
            )
        }
        is BackupUiState.ConfirmRestore -> {
            RestoreConfirmDialog(
                info = state.info,
                onConfirm = { includeDownloads ->
                    viewModel.confirmRestore(state.uri, includeDownloads)
                },
                onCancel = { viewModel.cancelRestore() }
            )
        }
        is BackupUiState.Idle -> { /* Do nothing */ }
    }
}

@Composable
private fun PrivacySwitchRow(title: String, summary: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

// ── Color circle picker ──────────────────────────────────────────

@Composable
private fun ColorCircle(
    color: Color,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(color)
                .then(
                    if (isSelected) Modifier.border(
                        width = 3.dp,
                        color = MaterialTheme.colorScheme.onBackground,
                        shape = CircleShape
                    ) else Modifier
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ── Compact appearance preference row ────────────────────────────
// Leading preview + title + current value + chevron. One line per
// setting; the full picker lives in a bottom sheet.

@Composable
private fun AppearanceRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    leading: @Composable () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center
            ) { leading() }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ThemePreviewDot(theme: AppTheme, customBackground: Long) {
    val preview = appThemePreviewColors(theme)
    val bg: Color
    val text: Color
    when {
        preview != null -> { bg = preview.first; text = preview.second }
        theme == AppTheme.CUSTOM -> {
            bg = Color(customBackground)
            text = if (bg.luminance() < 0.5f) Color(0xFFE3E0DA) else Color(0xFF24211D)
        }
        else -> {
            bg = MaterialTheme.colorScheme.background
            text = MaterialTheme.colorScheme.primary
        }
    }
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text("A", color = text, fontSize = 12.sp, fontFamily = FontFamily.Serif)
    }
}

// ── Picker bottom sheets ─────────────────────────────────────────
// LazyColumn inside ModalBottomSheet, per the QuickSettingsSheet
// precedent — nested scrolling stays correct and long content
// remains reachable. Selections apply immediately (live preview);
// swipe down or tap scrim to dismiss.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemePickerSheet(
    currentTheme: AppTheme,
    currentMode: ThemeMode,
    customBackground: Long,
    customText: Long,
    customAccent: Long,
    onThemeSelected: (AppTheme) -> Unit,
    onModeSelected: (ThemeMode) -> Unit,
    onBackgroundPicked: (Long) -> Unit,
    onTextPicked: (Long) -> Unit,
    onAccentPicked: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            item {
                Text(
                    text = "App Theme",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }

            // Mode chips — Default theme only
            if (currentTheme == AppTheme.DEFAULT) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = currentMode == mode,
                                onClick = { onModeSelected(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Light",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                AppThemeRow(
                    themes = listOf(
                        AppTheme.DEFAULT, AppTheme.PAPER,
                        AppTheme.SEPIA, AppTheme.SOLARIZED_LIGHT
                    ),
                    currentTheme = currentTheme,
                    customBackground = customBackground,
                    onSelect = onThemeSelected
                )
                Spacer(modifier = Modifier.height(12.dp))
            }

            item {
                Text(
                    text = "Dark",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            val darkThemes = listOf(
                AppTheme.DARK, AppTheme.AMOLED, AppTheme.NORD, AppTheme.DRACULA,
                AppTheme.GRUVBOX, AppTheme.CATPPUCCIN, AppTheme.NAVY, AppTheme.GREY
            )
            items(darkThemes.chunked(4)) { rowThemes ->
                AppThemeRow(
                    themes = rowThemes,
                    currentTheme = currentTheme,
                    customBackground = customBackground,
                    onSelect = onThemeSelected
                )
                Spacer(modifier = Modifier.height(12.dp))
            }

            item {
                AppThemeRow(
                    themes = listOf(AppTheme.CUSTOM),
                    currentTheme = currentTheme,
                    customBackground = customBackground,
                    onSelect = onThemeSelected
                )
            }

            if (currentTheme == AppTheme.CUSTOM) {
                item {
                    Spacer(modifier = Modifier.height(12.dp))
                    SwatchRow(
                        label = "Background",
                        swatches = appBackgroundSwatches,
                        selected = customBackground,
                        onPick = onBackgroundPicked
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    TextSwatchRow(
                        label = "Text",
                        swatches = appTextSwatches,
                        selected = customText,
                        onPick = onTextPicked
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwatchRow(
                        label = "Accent",
                        swatches = customSeedSwatches,
                        selected = customAccent,
                        onPick = onAccentPicked
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccentPickerSheet(
    currentScheme: ColorScheme,
    customSeed: Long,
    onSchemeSelected: (ColorScheme) -> Unit,
    onSeedPicked: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            item {
                Text(
                    text = "Accent Color",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            val visibleSchemes = ColorScheme.entries.filter { scheme ->
                scheme != ColorScheme.DYNAMIC ||
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            }
            items(visibleSchemes.chunked(4)) { rowSchemes ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    rowSchemes.forEach { scheme ->
                        val previewColor = when (scheme) {
                            ColorScheme.DYNAMIC -> MaterialTheme.colorScheme.primary
                            ColorScheme.PURPLE -> PreviewPurple
                            ColorScheme.BLUE -> PreviewBlue
                            ColorScheme.GREEN -> PreviewGreen
                            ColorScheme.TEAL -> PreviewTeal
                            ColorScheme.RED -> PreviewRed
                            ColorScheme.ORANGE -> PreviewOrange
                            ColorScheme.PINK -> PreviewPink
                            ColorScheme.INDIGO -> PreviewIndigo
                            ColorScheme.CYAN -> PreviewCyan
                            ColorScheme.AMBER -> PreviewAmber
                            ColorScheme.CUSTOM -> Color(customSeed)
                        }
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            ColorCircle(
                                color = previewColor,
                                label = scheme.label,
                                isSelected = currentScheme == scheme,
                                onClick = { onSchemeSelected(scheme) }
                            )
                        }
                    }
                    repeat(4 - rowSchemes.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
            if (currentScheme == ColorScheme.CUSTOM) {
                item {
                    SwatchRow(
                        label = "Custom color",
                        swatches = customSeedSwatches,
                        selected = customSeed,
                        onPick = onSeedPicked
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FontPickerSheet(
    currentFont: AppFont,
    onFontSelected: (AppFont) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            item {
                Text(
                    text = "App Font",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
                Text(
                    text = "Applies across the whole app. The reader keeps its own font setting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            items(AppFont.entries, key = { it.name }) { font ->
                AppFontRow(
                    font = font,
                    isSelected = font == currentFont,
                    onClick = { onFontSelected(font) }
                )
            }
        }
    }
}

// ── App theme grid pieces ────────────────────────────────────────
// Reader-style theme circles: palette background disc with an "A"
// in the palette's text color, label underneath. DEFAULT previews
// with the live Material scheme; CUSTOM with the picked background.

@Composable
private fun AppThemeRow(
    themes: List<AppTheme>,
    currentTheme: AppTheme,
    customBackground: Long,
    onSelect: (AppTheme) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        themes.forEach { theme ->
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center
            ) {
                AppThemeCircle(
                    theme = theme,
                    isSelected = theme == currentTheme,
                    customBackground = customBackground,
                    onClick = { onSelect(theme) }
                )
            }
        }
        repeat(4 - themes.size) {
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun AppThemeCircle(
    theme: AppTheme,
    isSelected: Boolean,
    customBackground: Long,
    onClick: () -> Unit
) {
    val preview = appThemePreviewColors(theme)
    val bg: Color
    val text: Color
    when {
        preview != null -> { bg = preview.first; text = preview.second }
        theme == AppTheme.CUSTOM -> {
            bg = Color(customBackground)
            text = if (bg.luminance() < 0.5f) Color(0xFFE3E0DA) else Color(0xFF24211D)
        }
        else -> { // DEFAULT — live scheme
            bg = MaterialTheme.colorScheme.background
            text = MaterialTheme.colorScheme.primary
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(bg)
                .then(
                    if (isSelected)
                        Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
                    else
                        Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Text("A", color = text, fontSize = 16.sp, fontFamily = FontFamily.Serif)
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = theme.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ── Shared swatch row (backgrounds / accent seeds) ───────────────

@Composable
private fun SwatchRow(
    label: String,
    swatches: List<Long>,
    selected: Long,
    onPick: (Long) -> Unit
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.outline
    )
    Spacer(modifier = Modifier.height(6.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        swatches.forEach { colorLong ->
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(colorLong))
                    .border(
                        width = if (selected == colorLong) 3.dp else 1.dp,
                        color = if (selected == colorLong)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                        shape = CircleShape
                    )
                    .clickable { onPick(colorLong) }
            )
        }
    }
}

// ── Text swatch row (custom app theme) ───────────────────────────
// Same as SwatchRow but with a leading "Auto" option that maps to
// ThemePreferences.CUSTOM_APP_TEXT_AUTO — text derived from the
// background's luminance, the pre-picker behavior.

@Composable
private fun TextSwatchRow(
    label: String,
    swatches: List<Long>,
    selected: Long,
    onPick: (Long) -> Unit
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.outline
    )
    Spacer(modifier = Modifier.height(6.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        // "Auto" — follow background luminance
        val autoSelected = selected == ThemePreferences.CUSTOM_APP_TEXT_AUTO
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(
                    width = if (autoSelected) 3.dp else 1.dp,
                    color = if (autoSelected)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                    shape = CircleShape
                )
                .clickable { onPick(ThemePreferences.CUSTOM_APP_TEXT_AUTO) },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "A",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        swatches.forEach { colorLong ->
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(colorLong))
                    .border(
                        width = if (selected == colorLong) 3.dp else 1.dp,
                        color = if (selected == colorLong)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                        shape = CircleShape
                    )
                    .clickable { onPick(colorLong) }
            )
        }
    }
}

// ── App font row ─────────────────────────────────────────────────
// Same shape as the reader's FontRow in QuickSettingsSheet: name +
// pangram preview rendered in the font itself, check when selected.

@Composable
private fun AppFontRow(
    font: AppFont,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    // DEFAULT previews with the heading font so the row visually
    // matches what the user will actually see in titles.
    val previewFamily = if (font == AppFont.DEFAULT) HeadingFont else font.toFontFamily()
    Surface(
        onClick = onClick,
        color = if (isSelected)
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        else
            Color.Transparent,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = font.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = previewFamily,
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "The quick brown fox jumps over the lazy dog",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = previewFamily,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1
                )
            }
            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

// ── Dialogs (unchanged) ──────────────────────────────────────────

@Composable
private fun LoadingDialog() {
    AlertDialog(
        onDismissRequest = { },
        confirmButton = { },
        icon = {
            CircularProgressIndicator(modifier = Modifier.size(48.dp))
        },
        title = {
            Text("Please wait...")
        },
        text = {
            Text("This may take a moment for large libraries.")
        }
    )
}

@Composable
private fun SuccessDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("OK")
            }
        },
        icon = {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp)
            )
        },
        title = { Text(title) },
        text = { Text(message) }
    )
}

@Composable
private fun ErrorDialog(
    message: String,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("OK")
            }
        },
        icon = {
            Icon(
                imageVector = Icons.Default.Error,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )
        },
        title = { Text("Error") },
        text = { Text(message) }
    )
}

@Composable
private fun RestoreConfirmDialog(
    info: BackupInfo,
    onConfirm: (includeDownloads: Boolean) -> Unit,
    onCancel: () -> Unit
) {
    var includeDownloads by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onCancel,
        confirmButton = {
            Button(onClick = { onConfirm(includeDownloads) }) {
                Text("Restore")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("Cancel")
            }
        },
        icon = {
            Icon(
                imageVector = Icons.Default.Restore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(48.dp)
            )
        },
        title = { Text("Restore Backup?") },
        text = {
            Column {
                Text("This will restore from the backup file.")

                Spacer(modifier = Modifier.height(12.dp))

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        InfoRow("Novels", "${info.novelCount}")
                        InfoRow("Chapters", "${info.chapterCount}")
                        InfoRow("Downloaded", "${info.downloadedChapterCount}")
                        if (info.bookmarkCount > 0) {
                            InfoRow("Bookmarks", "${info.bookmarkCount}")
                        }
                        if (info.pronunciationCount > 0) {
                            InfoRow("Pronunciations", "${info.pronunciationCount}")
                        }
                        if (info.readingStatsCount > 0) {
                            InfoRow("Reading Sessions", "${info.readingStatsCount}")
                        }
                        com.abhinavxt.novelforge.data.BackupSection.values().forEach { section ->
                            val count = info.sections[section]
                            InfoRow(section.label, if (count == null) "Not in file (kept)" else "$count")
                        }
                        InfoRow("Created", info.createdAt)
                        InfoRow("Size", info.sizeFormatted)
                    }
                }

                if (info.downloadedChapterCount > 0) {
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = includeDownloads,
                            onCheckedChange = { includeDownloads = it }
                        )
                        Text(
                            text = "Include downloaded chapters",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Existing data will be merged. Duplicates will be overwritten.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}

/** Genres to hide from recommendations: chips for known genres (selected = blocked) plus a field for any other. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlockedGenresDialog(
    known: List<String>,
    blocked: Set<String>,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var typed by remember { mutableStateOf("") }
    val knownKeys = known.map { Recommender.genreKey(it) }.toSet()
    // Blocked genres no longer in the library or cache still need a chip to be unblocked.
    val all = (known + blocked.filter { it !in knownKeys }.map { k -> k.split(' ').joinToString(" ") { w -> w.replaceFirstChar(Char::uppercase) } }).sortedBy { it.lowercase() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Blocked genres") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Books with a blocked genre are left out of Recommended.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    all.forEach { g ->
                        val on = Recommender.genreKey(g) in blocked
                        FilterChip(
                            selected = on,
                            onClick = { onToggle(g) },
                            label = { Text(g) },
                            modifier = Modifier.semantics { contentDescription = "$g, ${if (on) "blocked" else "not blocked"}" }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = typed, onValueChange = { typed = it },
                        label = { Text("Other genre") }, singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            val k = Recommender.genreKey(typed)
                            if (k.isNotEmpty() && k !in blocked) onToggle(typed)
                            typed = ""
                        },
                        enabled = typed.isNotBlank()
                    ) { Text("Add") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

/** Languages recommendations may come from: chips for the installed sources' languages; none selected = all. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecLanguagesDialog(languages: List<String>, selected: Set<String>, onToggle: (String) -> Unit, onDismiss: () -> Unit) {
    val all = (languages + selected).distinct().sorted()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Languages") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Only suggest books from sources in the chosen languages. Choose none for all.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    all.forEach { l ->
                        val on = l in selected
                        val name = java.util.Locale(l).displayLanguage.ifBlank { l }
                        FilterChip(
                            selected = on,
                            onClick = { onToggle(l) },
                            label = { Text(name) },
                            modifier = Modifier.semantics { contentDescription = "$name, ${if (on) "selected" else "not selected"}" }
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}
