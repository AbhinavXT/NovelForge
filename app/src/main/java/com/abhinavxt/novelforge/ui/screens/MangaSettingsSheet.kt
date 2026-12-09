package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.manga.BRIGHTNESS_MAX
import com.abhinavxt.novelforge.data.manga.BRIGHTNESS_MIN
import com.abhinavxt.novelforge.data.manga.MangaBackground
import com.abhinavxt.novelforge.data.manga.MangaOrientation
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.MangaScale
import com.abhinavxt.novelforge.data.manga.MangaTapInvert
import com.abhinavxt.novelforge.data.manga.MangaZoomStart
import com.abhinavxt.novelforge.data.manga.DOUBLE_TAP_LEVELS
import com.abhinavxt.novelforge.data.manga.MangaTapLayout
import com.abhinavxt.novelforge.data.manga.MangaViewSettings
import com.abhinavxt.novelforge.data.manga.PRELOAD_CHOICES
import com.abhinavxt.novelforge.data.manga.WARMTH_MAX
import com.abhinavxt.novelforge.data.manga.WEBTOON_GAP_CHOICES
import com.abhinavxt.novelforge.data.manga.WEBTOON_SIDE_CHOICES
import com.abhinavxt.novelforge.ui.viewmodel.MangaReaderUiState
import kotlin.math.roundToInt

private const val WARMTH_DEFAULT = 50

/**
 * Comic reader settings: Reading (per series), Navigation and Display (app-wide). Tap layout, invert, volume invert,
 * double-tap zoom and Wi-Fi-only are stored here; M8 T6 makes the reader obey them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MangaSettingsSheet(
    state: MangaReaderUiState.Ready,
    view: MangaViewSettings,
    orientation: MangaOrientation,
    onDismiss: () -> Unit,
    onSetMode: (MangaReaderMode, Boolean) -> Unit,
    onSpreadOptions: (rtl: Boolean?, coverAlone: Boolean?, shift: Boolean?) -> Unit,
    onOrientation: (MangaOrientation) -> Unit,
    onView: (MangaViewSettings) -> Unit,
    seriesActive: Boolean,
    onSeriesActive: (Boolean) -> Unit,
    autoEnabled: Boolean,
    autoLevel: Int,
    autoAdvance: Boolean,
    onAutoEnabled: (Boolean) -> Unit,
    onAutoLevel: (Int) -> Unit,
    onAutoAdvance: (Boolean) -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Reading", "Navigation", "Display")
    ModalBottomSheet(onDismissRequest = onDismiss) {
        TabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            when (tab) {
                0 -> {
                    AutoScrollSection(
                        paged = state.mode != MangaReaderMode.WEBTOON,
                        enabled = autoEnabled, level = autoLevel, advance = autoAdvance,
                        onEnabled = onAutoEnabled, onLevel = onAutoLevel, onAdvance = onAutoAdvance
                    )
                    ReadingMode(state, onSetMode, onSpreadOptions)
                    Label("Rotation (this series)")
                    Choices(MangaOrientation.entries, orientation, onOrientation) {
                        when (it) {
                            MangaOrientation.FREE -> "Free"
                            MangaOrientation.PORTRAIT -> "Portrait"
                            MangaOrientation.LANDSCAPE -> "Landscape"
                            MangaOrientation.LOCKED_PORTRAIT -> "Locked portrait"
                            MangaOrientation.LOCKED_LANDSCAPE -> "Locked landscape"
                        }
                    }
                }
                1 -> {
                    Label("Tap zones")
                    Choices(MangaTapLayout.entries, view.tapLayout, { onView(view.copy(tapLayout = it)) }) {
                        when (it) {
                            MangaTapLayout.THIRDS -> "Thirds"
                            MangaTapLayout.L_SHAPED -> "L-shaped"
                            MangaTapLayout.KINDLE -> "Kindle"
                            MangaTapLayout.EDGE -> "Edge"
                            MangaTapLayout.OFF -> "Off"
                        }
                    }
                    Label("Invert tap zones")
                    Choices(MangaTapInvert.entries, view.tapInvert, { onView(view.copy(tapInvert = it)) }) {
                        it.name.lowercase().replaceFirstChar(Char::uppercase)
                    }
                    SheetSwitch("Invert volume keys", view.volumeInvert) { onView(view.copy(volumeInvert = it)) }
                    SheetSwitch("Panel by panel (paged)", view.panelByPanel) { onView(view.copy(panelByPanel = it)) }
                    if (view.panelByPanel) Text("Tap steps through detected panels; pages without clear panels turn normally. Single pages only.", style = MaterialTheme.typography.bodySmall)
                    SheetSwitch("Double-tap to zoom", view.doubleTapZoom) { onView(view.copy(doubleTapZoom = it)) }
                    if (view.doubleTapZoom) {
                        Label("Double-tap zoom level")
                        Choices(DOUBLE_TAP_LEVELS, view.doubleTapLevel, { onView(view.copy(doubleTapLevel = it)) }) { "${it}x" }
                        Label("Zoom start position (paged)")
                        Choices(MangaZoomStart.entries, view.zoomStart, { onView(view.copy(zoomStart = it)) }) {
                            it.name.lowercase().replaceFirstChar(Char::uppercase)
                        }
                    }
                    SheetSwitch("Load ahead only on Wi-Fi", view.loadAheadWifiOnly) { onView(view.copy(loadAheadWifiOnly = it)) }
                    Label("Load next chapter when this many pages from the end")
                    Choices(PRELOAD_CHOICES, view.preloadAhead, { onView(view.copy(preloadAhead = it)) }) { "$it pages" }
                }
                else -> {
                    Label("Apply to")
                    Choices(listOf(false, true), seriesActive, onSeriesActive) { if (it) "This series" else "All comics" }
                    val tag = if (seriesActive) " (this series)" else ""
                    Label("Background$tag")
                    Choices(MangaBackground.entries, view.background, { onView(view.copy(background = it)) }) {
                        when (it) {
                            MangaBackground.BLACK -> "Black"
                            MangaBackground.GRAY -> "Gray"
                            MangaBackground.WHITE -> "White"
                            MangaBackground.THEME -> "Theme"
                        }
                    }
                    Label("Webtoon page gap$tag")
                    Choices(WEBTOON_GAP_CHOICES, view.webtoonGapDp, { onView(view.copy(webtoonGapDp = it)) }) { if (it == 0) "None" else "$it dp" }
                    Label("Webtoon side padding$tag")
                    Choices(WEBTOON_SIDE_CHOICES, view.webtoonSidePct, { onView(view.copy(webtoonSidePct = it)) }) { if (it == 0) "None" else "$it%" }
                    Label("Paged scale$tag")
                    Choices(MangaScale.entries, view.scale, { onView(view.copy(scale = it)) }) {
                        if (it == MangaScale.FIT_SCREEN) "Fit screen" else "Fit width"
                    }
                    Label("Page layout$tag")
                    SheetSwitch("Crop borders", view.cropBorders) { onView(view.copy(cropBorders = it)) }
                    SheetSwitch("Split double pages", view.splitWide) { onView(view.copy(splitWide = it)) }
                    Text("Single-page paged modes only", style = MaterialTheme.typography.bodySmall)
                    SheetSwitch("Show page number", view.showPageNumber) { onView(view.copy(showPageNumber = it)) }
                    SheetSwitch("Fullscreen", view.fullscreen) { onView(view.copy(fullscreen = it)) }
                    SheetSwitch("Draw under cutout", view.drawUnderCutout) { onView(view.copy(drawUnderCutout = it)) }
                    Label("Brightness")
                    SheetSwitch("Use system brightness", view.brightness == null) { onView(view.copy(brightness = if (it) null else 0)) }
                    view.brightness?.let { b ->
                        // Local value so dragging does not write preferences on every frame.
                        var drag by remember(b) { mutableFloatStateOf(b.toFloat()) }
                        Slider(
                            value = drag,
                            onValueChange = { drag = it },
                            onValueChangeFinished = { onView(view.copy(brightness = drag.roundToInt())) },
                            valueRange = BRIGHTNESS_MIN.toFloat()..BRIGHTNESS_MAX.toFloat()
                        )
                        Text(
                            if (drag.roundToInt() < 0) "Dimmed ${-drag.roundToInt()}%" else "${drag.roundToInt()}%",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Label("Filters$tag")
                    SheetSwitch("Grayscale", view.grayscale) { onView(view.copy(grayscale = it)) }
                    SheetSwitch("Invert colours", view.invertColors) { onView(view.copy(invertColors = it)) }
                    SheetSwitch("Warm filter", view.warmth > 0) { onView(view.copy(warmth = if (it) WARMTH_DEFAULT else 0)) }
                    if (view.warmth > 0) {
                        var drag by remember(view.warmth) { mutableFloatStateOf(view.warmth.toFloat()) }
                        Slider(
                            value = drag,
                            onValueChange = { drag = it },
                            onValueChangeFinished = { onView(view.copy(warmth = drag.roundToInt().coerceAtLeast(1))) },
                            valueRange = 1f..WARMTH_MAX.toFloat(),
                            modifier = Modifier.semantics { stateDescription = "Warmth ${drag.roundToInt()} percent" }
                        )
                        Text("Warmth ${drag.roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/** Auto-scroll switch (shows the play button; remembered), speed and next-chapter switch. */
@Composable
private fun AutoScrollSection(
    paged: Boolean,
    enabled: Boolean,
    level: Int,
    advance: Boolean,
    onEnabled: (Boolean) -> Unit,
    onLevel: (Int) -> Unit,
    onAdvance: (Boolean) -> Unit
) {
    Label("Auto-scroll")
    SheetSwitch("Enabled", enabled, onEnabled)
    // Local value while dragging so preferences are written once, on release.
    var drag by remember(level) { mutableFloatStateOf(level.toFloat()) }
    Slider(
        value = drag,
        onValueChange = { drag = it },
        onValueChangeFinished = { onLevel(drag.roundToInt()) },
        valueRange = AUTO_SCROLL_MIN_LEVEL.toFloat()..AUTO_SCROLL_MAX_LEVEL.toFloat(),
        steps = AUTO_SCROLL_MAX_LEVEL - AUTO_SCROLL_MIN_LEVEL - 1,
        modifier = Modifier.semantics { stateDescription = "Speed ${drag.roundToInt()} of $AUTO_SCROLL_MAX_LEVEL" }
    )
    Text("Speed ${drag.roundToInt()}: ${autoScrollCaption(drag.roundToInt(), paged)}", style = MaterialTheme.typography.bodySmall)
    SheetSwitch("Continue into next chapter", advance, onAdvance)
}

@Composable
private fun ReadingMode(
    state: MangaReaderUiState.Ready,
    onSetMode: (MangaReaderMode, Boolean) -> Unit,
    onSpreadOptions: (rtl: Boolean?, coverAlone: Boolean?, shift: Boolean?) -> Unit
) {
    val options = listOf(
        MangaReaderMode.WEBTOON to "Webtoon (vertical scroll)",
        MangaReaderMode.PAGED_RTL to "Paged, right to left",
        MangaReaderMode.PAGED_LTR to "Paged, left to right",
        MangaReaderMode.PAGED_VERTICAL to "Paged, top to bottom",
        MangaReaderMode.SPREAD to "Two-page spread"
    )
    // Any spread variant selects the single "Two-page spread" row.
    val selected = { m: MangaReaderMode -> if (m == MangaReaderMode.SPREAD) state.mode.isSpread else state.mode == m }
    Label("Reading mode")
    options.forEach { (mode, label) ->
        Row(
            Modifier.fillMaxWidth()
                .selectable(selected = selected(mode), role = Role.RadioButton) { onSetMode(mode, false) }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected(mode), onClick = null)
            Spacer(Modifier.width(12.dp))
            Text(label)
        }
    }
    if (state.mode.isSpread) {
        Text(
            "Spreads are used when the screen is landscape or wide; otherwise pages show one at a time.",
            style = MaterialTheme.typography.bodySmall
        )
        SheetSwitch("Right-to-left spreads", state.spreadRtl) { onSpreadOptions(it, null, null) }
        SheetSwitch("Show the cover alone", state.coverAlone) { onSpreadOptions(null, it, null) }
        SheetSwitch("Shift pairing by one page", state.spreadShift) { onSpreadOptions(null, null, it) }
    }
    TextButton(onClick = { onSetMode(state.mode, true) }) { Text("Set as default for new comics") }
}

@Composable
private fun Label(text: String) =
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(options: List<T>, selected: T, onSelect: (T) -> Unit, label: (T) -> String) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { FilterChip(selected = it == selected, onClick = { onSelect(it) }, label = { Text(label(it)) }) }
    }
}

@Composable
private fun SheetSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}
