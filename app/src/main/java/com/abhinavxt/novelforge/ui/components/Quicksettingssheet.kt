package com.abhinavxt.novelforge.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brightness6
import kotlin.math.roundToInt
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.FormatLineSpacing
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.ViewDay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import com.abhinavxt.novelforge.data.model.BookLanguages
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.AmbientType
import com.abhinavxt.novelforge.data.NightLightMode
import com.abhinavxt.novelforge.data.ProgressLineMode
import com.abhinavxt.novelforge.data.ReaderComfort
import com.abhinavxt.novelforge.data.ReaderFontException
import com.abhinavxt.novelforge.data.model.PageTransition
import com.abhinavxt.novelforge.data.model.ReaderFont
import com.abhinavxt.novelforge.data.model.ReaderPreset
import com.abhinavxt.novelforge.data.model.ReaderSettings
import com.abhinavxt.novelforge.data.model.ReaderTheme
import com.abhinavxt.novelforge.data.model.ReadingMode
import com.abhinavxt.novelforge.data.model.TapZoneLayout
import com.abhinavxt.novelforge.ui.screens.customFontFamily
import com.abhinavxt.novelforge.ui.screens.forgetCustomFontFamily
import com.abhinavxt.novelforge.ui.screens.getThemeColors
import com.abhinavxt.novelforge.ui.screens.toFontFamily
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

/**
 * Unified quick-settings bottom sheet for the reader.
 *
 * Uses LazyColumn internally so nested scrolling works correctly
 * with ModalBottomSheet — all fonts (including Accessibility and
 * Monospace categories) are reachable by scrolling.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickSettingsSheet(
    settings: ReaderSettings,
    onSettingsChanged: (ReaderSettings) -> Unit,
    onNavigateToPronunciation: (() -> Unit)? = null,
    onOpenTextReplacements: (() -> Unit)? = null,
    onOpenTranslation: (() -> Unit)? = null,
    // null hides the switch, for a book that isn't in the library.
    bookLookOn: Boolean? = null,
    onBookLookChange: (Boolean) -> Unit = {},
    comfort: ReaderComfort = ReaderComfort(),
    onComfortChange: (ReaderComfort) -> Unit = {},
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        // LazyColumn instead of scrollable Column — plays nicely with
        // ModalBottomSheet's own drag/scroll gesture handling.
        // This fixes the bug where bottom font categories were unreachable.
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            // ── Section 0: Looks ────────────────────────────────
            // Goes through onSettingsChanged like every control below, so a
            // look lands on the book's own settings when "this book only" is on.
            item {
                SectionHeader(title = "Looks")
                LooksRow(settings = settings, onSettingsChanged = onSettingsChanged)
                SectionDivider()
            }

            // ── Section 1: Reading Mode Toggle ──────────────────
            item {
                SectionHeader(title = "Reading Mode")
                ReadingModeToggle(
                    currentMode = settings.readingMode,
                    onModeChanged = { mode ->
                        onSettingsChanged(settings.copy(readingMode = mode))
                    }
                )
                SectionDivider()
            }

            // ── Section 1.5: Auto-Scroll Speed (scroll mode only) ──
            // Only relevant for scroll mode — paged mode advances
            // page-by-page on swipe, no continuous drift to control.
            //
            // Slider config:
            //  - Range 20–200 px/sec matches AutoScrollController's
            //    MIN_SPEED/MAX_SPEED clamps.
            //  - 17 steps gives 18 stops at 10-px increments
            //    (20, 30, 40, …, 190, 200) — granular enough to feel
            //    smooth, coarse enough that the slider lands on round
            //    numbers the user can recognise across sessions.
            //  - `label` is the left-side text ("Speed"), `valueDisplay`
            //    is the right-side number ("60 px/sec") — same shape
            //    as the Line Spacing and Margins sliders below for
            //    visual consistency.
            if (settings.readingMode == ReadingMode.SCROLL) {
                item {
                    SectionHeader(title = "Auto-Scroll Speed")
                    CompactSlider(
                        icon = Icons.Default.Speed,
                        label = "Speed",
                        value = settings.autoScrollSpeed.toFloat(),
                        valueDisplay = "${settings.autoScrollSpeed} px/sec",
                        onValueChange = { speed ->
                            onSettingsChanged(
                                settings.copy(autoScrollSpeed = speed.toInt())
                            )
                        },
                        valueRange = 20f..200f,
                        steps = 17,
                    )
                    SectionDivider()
                }
            }

            // ── Section 2: Typography Controls ──────────────────
            item {
                if (bookLookOn != null) {
                    SettingToggleRow(
                        label = "Font, size and theme for this book only",
                        checked = bookLookOn,
                        onCheckedChange = onBookLookChange
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                TypographySection(
                    fontSize = settings.fontSize,
                    lineSpacing = settings.lineSpacing,
                    horizontalMargin = settings.horizontalMargin,
                    paragraphSpacing = settings.paragraphSpacing,
                    onFontSizeChanged = { size ->
                        onSettingsChanged(settings.copy(fontSize = size))
                    },
                    onLineSpacingChanged = { spacing ->
                        onSettingsChanged(settings.copy(lineSpacing = spacing))
                    },
                    onMarginChanged = { margin ->
                        onSettingsChanged(settings.copy(horizontalMargin = margin))
                    },
                    onParagraphSpacingChanged = { spacing ->
                        onSettingsChanged(settings.copy(paragraphSpacing = spacing))
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                // ── Alignment & indent (Reader Polish) ───────────
                SettingToggleRow(
                    label = "Justify text",
                    checked = settings.justifyText,
                    onCheckedChange = { checked ->
                        onSettingsChanged(settings.copy(justifyText = checked))
                    }
                )
                SettingToggleRow(
                    label = "Hyphenate words",
                    checked = settings.hyphenation,
                    onCheckedChange = { checked ->
                        onSettingsChanged(settings.copy(hyphenation = checked))
                    }
                )
                // The language lives on the book, so only a library book can have one.
                if (settings.hyphenation && bookLookOn != null) {
                    BookLanguageRow(settings.bookLanguage) { onSettingsChanged(settings.copy(bookLanguage = it)) }
                }
                SettingToggleRow(
                    label = "Drop cap",
                    checked = settings.dropCap,
                    onCheckedChange = { checked ->
                        onSettingsChanged(settings.copy(dropCap = checked))
                    }
                )
                SettingToggleRow(
                    label = "Bionic reading",
                    checked = settings.bionicReading,
                    onCheckedChange = { checked ->
                        onSettingsChanged(settings.copy(bionicReading = checked))
                    },
                    description = "Bold word starts to guide the eye"
                )
                SettingToggleRow(
                    label = "Paragraph indent",
                    checked = settings.paragraphIndent,
                    onCheckedChange = { checked ->
                        onSettingsChanged(settings.copy(paragraphIndent = checked))
                    }
                )
                SectionDivider()
            }

            // ── Section 3: Theme Grid ───────────────────────────
            item {
                SectionHeader(title = "Theme")
                ThemeGrid(
                    currentTheme = settings.theme,
                    onThemeSelected = { theme ->
                        onSettingsChanged(settings.copy(theme = theme))
                    }
                )
                if (settings.theme == ReaderTheme.CUSTOM) {
                    Spacer(modifier = Modifier.height(8.dp))
                    CustomColorRow(
                        label = "Background",
                        swatches = customBackgroundSwatches,
                        selected = settings.customBackgroundColor,
                        onPick = { color ->
                            onSettingsChanged(settings.copy(customBackgroundColor = color))
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    CustomColorRow(
                        label = "Text",
                        swatches = customTextSwatches,
                        selected = settings.customTextColor,
                        onPick = { color ->
                            onSettingsChanged(settings.copy(customTextColor = color))
                        }
                    )
                }
                SectionDivider()
            }

            // ── Section 4: Font List (each font is its own item) ─
            item {
                SectionHeader(title = "Font")
                CustomFonts(settings, onSettingsChanged)
            }

            // Emit each font category + its fonts as individual items
            // so they all participate in the LazyColumn scroll
            val fontsByCategory = ReaderFont.entries.groupBy { it.category }
            fontsByCategory.forEach { (category, fonts) ->
                item(key = "font_cat_${category.name}") {
                    Text(
                        text = category.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }

                items(
                    items = fonts,
                    key = { "font_${it.name}" }
                ) { font ->
                    FontRow(
                        name = font.displayName,
                        family = font.toFontFamily(),
                        isSelected = settings.customFont == null && font == settings.font,
                        onClick = { onSettingsChanged(settings.copy(font = font, customFont = null)) }
                    )
                }

                item(key = "font_spacer_${category.name}") {
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            // ── Section 5: Page Transition (only in paged mode) ─
            if (settings.readingMode == ReadingMode.PAGED) {
                item {
                    SectionDivider()
                    SectionHeader(title = "Page Turn Animation")
                    PageTransitionPicker(
                        currentTransition = settings.pageTransition,
                        onTransitionSelected = { transition ->
                            onSettingsChanged(settings.copy(pageTransition = transition))
                        }
                    )
                }
            }

            // ── Section 5b: Tap Zones (both modes) ──────────────
            item {
                SectionDivider()
                SectionHeader(title = "Tap Zones")
                TapZonePicker(
                    currentLayout = settings.tapZoneLayout,
                    onLayoutSelected = { layout ->
                        onSettingsChanged(settings.copy(tapZoneLayout = layout))
                    }
                )
            }

            // ── Section 6: Extras ───────────────────────────────
            item {
                SectionDivider()
                SectionHeader(title = "More")

                SettingToggle(
                    label = "Keep Screen On",
                    description = "Prevent screen dimming while reading",
                    checked = settings.keepScreenOn,
                    onCheckedChange = { enabled ->
                        onSettingsChanged(settings.copy(keepScreenOn = enabled))
                    }
                )

                SettingToggle(
                    label = "Volume Key Navigation",
                    description = "Use volume buttons to turn pages/scroll",
                    checked = settings.volumeKeyNavigation,
                    onCheckedChange = { enabled ->
                        onSettingsChanged(settings.copy(volumeKeyNavigation = enabled))
                    }
                )

                ComfortSettings(comfort, onComfortChange)

                // Pronunciation Dictionary link
                if (onNavigateToPronunciation != null) {
                    Surface(
                        onClick = onNavigateToPronunciation,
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
                            Icon(
                                imageVector = Icons.Default.RecordVoiceOver,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Pronunciation Dictionary",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "Manage TTS word replacements",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (onOpenTextReplacements != null) {
                    Surface(
                        onClick = onOpenTextReplacements,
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
                            Icon(
                                imageVector = Icons.Default.FindReplace,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Text Replacements",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "Fix names or remove junk text while reading",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (onOpenTranslation != null) {
                    Surface(
                        onClick = onOpenTranslation,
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
                            Icon(
                                imageVector = Icons.Default.Translate,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Translation",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "Translate this book, with a glossary for names",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // Bottom spacing for safe area
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════════
// Sub-composables
// ═══════════════════════════════════════════════════════════════

@Composable
private fun ReadingModeToggle(
    currentMode: ReadingMode,
    onModeChanged: (ReadingMode) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        ReadingMode.entries.forEach { mode ->
            val isSelected = mode == currentMode
            Surface(
                onClick = { onModeChanged(mode) },
                color = if (isSelected)
                    MaterialTheme.colorScheme.primaryContainer
                else
                    Color.Transparent,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (mode == ReadingMode.SCROLL)
                            Icons.Default.ViewDay
                        else
                            Icons.Default.AutoStories,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = if (isSelected)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = mode.displayName,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected)
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun TypographySection(
    fontSize: Int,
    lineSpacing: Float,
    horizontalMargin: Int,
    paragraphSpacing: Int,
    onFontSizeChanged: (Int) -> Unit,
    onLineSpacingChanged: (Float) -> Unit,
    onMarginChanged: (Int) -> Unit,
    onParagraphSpacingChanged: (Int) -> Unit
) {
    // Font Size ± row
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.FormatSize,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = "Font Size", style = MaterialTheme.typography.bodyMedium)
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = { if (fontSize > 12) onFontSizeChanged(fontSize - 1) },
                enabled = fontSize > 12,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Default.Remove, contentDescription = "Decrease", modifier = Modifier.size(18.dp))
            }
            Text(
                text = "$fontSize",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(32.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.primary
            )
            IconButton(
                onClick = { if (fontSize < 32) onFontSizeChanged(fontSize + 1) },
                enabled = fontSize < 32,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = "Increase", modifier = Modifier.size(18.dp))
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    CompactSlider(
        icon = Icons.Default.FormatLineSpacing,
        label = "Line Spacing",
        value = lineSpacing,
        valueDisplay = String.format("%.1fx", lineSpacing),
        onValueChange = onLineSpacingChanged,
        valueRange = 1.2f..2.4f,
        steps = 5
    )

    Spacer(modifier = Modifier.height(4.dp))

    CompactSlider(
        icon = Icons.Default.ViewDay,
        label = "Paragraph Spacing",
        value = paragraphSpacing.toFloat(),
        valueDisplay = "${paragraphSpacing}dp",
        onValueChange = { onParagraphSpacingChanged(it.toInt()) },
        valueRange = 0f..32f,
        steps = 7
    )

    Spacer(modifier = Modifier.height(4.dp))

    CompactSlider(
        icon = Icons.Default.SwapHoriz,
        label = "Margins",
        value = horizontalMargin.toFloat(),
        valueDisplay = "${horizontalMargin}dp",
        onValueChange = { onMarginChanged(it.toInt()) },
        valueRange = 8f..40f,
        steps = 7
    )
}

@Composable
private fun CompactSlider(
    icon: ImageVector,
    label: String,
    value: Float,
    valueDisplay: String,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.bodySmall)
            }
            Text(valueDisplay, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        Slider(value = value, onValueChange = onValueChange,
            valueRange = valueRange, steps = steps, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ThemeGrid(
    currentTheme: ReaderTheme,
    onThemeSelected: (ReaderTheme) -> Unit
) {
    val themes = ReaderTheme.entries
    val dayThemes = themes.filter { !it.isDark }
    val darkThemes = themes.filter { it.isDark }

    Text("Light", style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(bottom = 6.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(bottom = 12.dp)
    ) {
        dayThemes.forEach { theme ->
            ThemeCircle(theme, theme == currentTheme) { onThemeSelected(theme) }
        }
    }

    Text("Dark", style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(bottom = 6.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
    ) {
        darkThemes.take(4).forEach { theme ->
            ThemeCircle(theme, theme == currentTheme) { onThemeSelected(theme) }
        }
    }
    if (darkThemes.size > 4) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(bottom = 8.dp)
        ) {
            darkThemes.drop(4).forEach { theme ->
                ThemeCircle(theme, theme == currentTheme) { onThemeSelected(theme) }
            }
        }
    }
}

@Composable
private fun ThemeCircle(
    theme: ReaderTheme,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val themeColors = getThemeColors(theme)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(themeColors.background)
                .then(
                    if (isSelected)
                        Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
                    else
                        Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                )
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Text("A", color = themeColors.text, fontSize = 16.sp, fontFamily = FontFamily.Serif)
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            theme.displayName.take(6),
            style = MaterialTheme.typography.labelSmall, fontSize = 8.sp,
            color = if (isSelected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outline,
            maxLines = 1
        )
    }
}

/** The user's own fonts and the button that adds one. */
@Composable
private fun CustomFonts(settings: ReaderSettings, onSettingsChanged: (ReaderSettings) -> Unit) {
    val manager = (LocalContext.current.applicationContext as? NovelReaderApplication)?.readerFonts ?: return
    val fonts by manager.fonts.collectAsState()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var toDelete by remember { mutableStateOf<File?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        error = null
        scope.launch {
            try {
                val font = manager.import(uri)
                onSettingsChanged(settings.copy(customFont = font.path))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("ReaderFonts", "Import failed", e)
                error = (e as? ReaderFontException)?.message ?: "Couldn't read that font."
            } finally {
                importing = false
            }
        }
    }

    fonts.forEach { font ->
        FontRow(
            name = font.nameWithoutExtension,
            family = customFontFamily(font.path),
            isSelected = settings.customFont == font.path,
            onClick = { onSettingsChanged(settings.copy(customFont = font.path)) },
            onDelete = { toDelete = font }
        )
    }
    OutlinedButton(
        onClick = { picker.launch(arrayOf("*/*")) },  // Providers rarely agree on a font's MIME type
        enabled = !importing,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(if (importing) "Adding…" else "Add font (TTF or OTF)")
    }
    error?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    Spacer(modifier = Modifier.height(8.dp))

    toDelete?.let { font ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Remove ${font.nameWithoutExtension}?") },
            confirmButton = {
                TextButton(onClick = {
                    toDelete = null
                    if (settings.customFont == font.path) onSettingsChanged(settings.copy(customFont = null))
                    forgetCustomFontFamily(font.path)
                    scope.launch { manager.delete(font) }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun FontRow(
    name: String,
    family: FontFamily,
    isSelected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clickable { onClick() },
        color = if (isSelected)
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        else
            Color.Transparent,
        shape = RoundedCornerShape(8.dp)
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
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = family,
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "The quick brown fox jumps over the lazy dog",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = family,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1
                )
            }
            if (isSelected) {
                Icon(
                    Icons.Default.Check, contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)
                )
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove $name")
                }
            }
        }
    }
}

@Composable
private fun PageTransitionPicker(
    currentTransition: PageTransition,
    onTransitionSelected: (PageTransition) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PageTransition.entries.forEach { transition ->
            val isSelected = transition == currentTransition
            Surface(
                onClick = { onTransitionSelected(transition) },
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = transition.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Tap-zone layout picker: a row of pills plus a one-line description
 * of the selected layout underneath, so the zone geometry is
 * self-explanatory without a diagram.
 */
/** One chip per [ReaderPreset]; the one the current settings match is highlighted. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LooksRow(settings: ReaderSettings, onSettingsChanged: (ReaderSettings) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = 4
    ) {
        ReaderPreset.entries.forEach { preset ->
            val isSelected = preset.matches(settings)
            Surface(
                onClick = { onSettingsChanged(preset.applyTo(settings)) },
                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = preset.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TapZonePicker(
    currentLayout: TapZoneLayout,
    onLayoutSelected: (TapZoneLayout) -> Unit
) {
    Column {
        // A single Row divides the width evenly, which truncated the
        // longer labels once there were five layouts. FlowRow wraps to
        // a second line instead, so every label stays readable.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = 3
        ) {
            TapZoneLayout.entries.forEach { layout ->
                val isSelected = layout == currentLayout
                Surface(
                    onClick = { onLayoutSelected(layout) },
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = layout.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(vertical = 10.dp),
                        textAlign = TextAlign.Center,
                        color = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = currentLayout.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingToggle(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(bottom = 12.dp))
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    )
}

// ─────────────────────────────────────────────────────────────────
// Reader Polish: custom theme swatches + toggle row
// ─────────────────────────────────────────────────────────────────

// Curated backgrounds: warm papers, cool greys, tinted lights and
// darks, true darks — spans the useful reading range without a full
// color wheel. Keep in sync with appBackgroundSwatches in Color.kt.
private val customBackgroundSwatches = listOf(
    // Whites & warm papers
    0xFFFFFFFF, 0xFFF5F0E8, 0xFFFBF0D9, 0xFFFDF6E3, 0xFFF0EAD6,
    0xFFF2E2C9, 0xFFEDE7D9,
    // Cool & tinted lights (eye-care green, lavender, blush)
    0xFFE8EDF2, 0xFFDCE3EA, 0xFFE3EDCD, 0xFFC9D1C8, 0xFFEAE4F2,
    0xFFF7E6E3,
    // Dark greys & true darks
    0xFF3A3A3A, 0xFF2B2B2B, 0xFF1E2127, 0xFF16181D, 0xFF101216,
    0xFF0B0D10, 0xFF000000,
    // Tinted darks (navy, forest, violet, nord)
    0xFF0D1B2A, 0xFF1B2621, 0xFF241B2F, 0xFF2E3440,
)

// Text colors: warm inks for light backgrounds, muted lights for dark.
private val customTextSwatches = listOf(
    // Inks for light backgrounds
    0xFF000000, 0xFF2D2A26, 0xFF3B3630, 0xFF5F4B32, 0xFF37474F,
    0xFF263238, 0xFF1B4332, 0xFF1E3A5F, 0xFF4A2C2A, 0xFF3E2C41,
    // Muted lights for dark backgrounds
    0xFFBFC7CF, 0xFFC5C1B8, 0xFFD8D4CC, 0xFFE6E1D6, 0xFFECEFF1,
    0xFFFFFFFF, 0xFFE8D5B0, 0xFFA8C5A0, 0xFFA9BCD4, 0xFFC9ADA7,
)

@Composable
private fun CustomColorRow(
    label: String,
    swatches: List<Long>,
    selected: Long,
    onPick: (Long) -> Unit
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(bottom = 6.dp)
    )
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
                        color = if (selected == colorLong) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                        shape = CircleShape
                    )
                    .clickable { onPick(colorLong) }
            )
        }
    }
}

/** "Book language" with a picker; hyphenation uses the book's language rather than the device's. */
@Composable
private fun BookLanguageRow(language: String?, onPick: (String?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().clickable { picking = true }.padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Book language", style = MaterialTheme.typography.bodySmall)
        Text(
            language?.let(BookLanguages::displayName) ?: "Device language",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
    if (picking) {
        // A language the book declared that isn't in the list still shows, so it can be picked back.
        val options = listOf<String?>(null) + (listOfNotNull(language) + BookLanguages.choices).distinct()
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Book language") },
            text = {
                LazyColumn {
                    items(options.size) { i ->
                        val tag = options[i]
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { picking = false; onPick(tag) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = tag == language, onClick = { picking = false; onPick(tag) })
                            Text(tag?.let(BookLanguages::displayName) ?: "Device language")
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SettingToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun <T> ChoiceRow(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, name) ->
                androidx.compose.material3.FilterChip(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    label = { Text(name) }
                )
            }
        }
    }
}

@Composable
private fun TimeStepper(label: String, minutes: Int, onChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onChange((minutes + 1440 - 30) % 1440) }) { Text("-30 min") }
            Text("%02d:%02d".format(minutes / 60, minutes % 60), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { onChange((minutes + 30) % 1440) }) { Text("+30 min") }
        }
    }
}

/** Edge gestures, warm light and progress options for the novel reader (app-wide). */
@Composable
private fun ComfortSettings(comfort: ReaderComfort, onChange: (ReaderComfort) -> Unit) {
    SettingToggle(
        label = "Left edge: brightness",
        description = "Drag up or down along the left edge",
        checked = comfort.leftEdgeBrightness,
        onCheckedChange = { onChange(comfort.copy(leftEdgeBrightness = it)) }
    )
    SettingToggle(
        label = "Right edge: font size",
        description = "Drag up or down along the right edge",
        checked = comfort.rightEdgeFontSize,
        onCheckedChange = { onChange(comfort.copy(rightEdgeFontSize = it)) }
    )
    ChoiceRow(
        "Warm light",
        listOf(NightLightMode.OFF to "Off", NightLightMode.ON to "On", NightLightMode.SCHEDULED to "Scheduled"),
        comfort.nightLight
    ) { onChange(comfort.copy(nightLight = it)) }
    if (comfort.nightLight != NightLightMode.OFF) {
        CompactSlider(
            icon = Icons.Filled.Brightness6,
            label = "Warm light strength",
            value = comfort.nightLightStrength.toFloat(),
            valueDisplay = "${comfort.nightLightStrength}%",
            onValueChange = { onChange(comfort.copy(nightLightStrength = (it / 5f).roundToInt() * 5)) },
            valueRange = 10f..80f
        )
    }
    if (comfort.nightLight == NightLightMode.SCHEDULED) {
        TimeStepper("From", comfort.nightLightStartMinutes) { onChange(comfort.copy(nightLightStartMinutes = it)) }
        TimeStepper("Until", comfort.nightLightEndMinutes) { onChange(comfort.copy(nightLightEndMinutes = it)) }
    }
    ChoiceRow(
        "Progress line",
        listOf(ProgressLineMode.OFF to "Off", ProgressLineMode.CHAPTER to "Chapter", ProgressLineMode.BOOK to "Book"),
        comfort.progressLine
    ) { onChange(comfort.copy(progressLine = it)) }
    SettingToggle(
        label = "Status footer",
        description = "Percent and time left under the text while the bars are hidden",
        checked = comfort.statusFooter,
        onCheckedChange = { onChange(comfort.copy(statusFooter = it)) }
    )
    SettingToggle(
        label = "Show time and battery",
        description = "Adds the clock and battery level to the status footer",
        checked = comfort.footerTimeBattery,
        onCheckedChange = { onChange(comfort.copy(footerTimeBattery = it)) }
    )
    SettingToggle(
        label = "Reading ruler",
        description = "A band over the text to keep your place; drag it up or down",
        checked = comfort.readingRuler,
        onCheckedChange = { onChange(comfort.copy(readingRuler = it)) }
    )
    ChoiceRow(
        "Ambient sound",
        listOf(
            AmbientType.OFF to "Off", AmbientType.RAIN to "Rain",
            AmbientType.BROWN to "Brown", AmbientType.PINK to "Pink"
        ),
        comfort.ambient
    ) { onChange(comfort.copy(ambient = it)) }
    if (comfort.ambient != AmbientType.OFF) {
        CompactSlider(
            icon = Icons.AutoMirrored.Filled.VolumeUp,
            label = "Ambient volume",
            value = comfort.ambientVolume,
            valueDisplay = "${(comfort.ambientVolume * 100).roundToInt()}%",
            onValueChange = { onChange(comfort.copy(ambientVolume = it)) },
            valueRange = 0f..1f
        )
    }
}
