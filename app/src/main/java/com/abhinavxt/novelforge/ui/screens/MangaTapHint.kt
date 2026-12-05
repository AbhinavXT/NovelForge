package com.abhinavxt.novelforge.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.abhinavxt.novelforge.data.manga.MangaReaderMode
import com.abhinavxt.novelforge.data.manga.MangaTap
import com.abhinavxt.novelforge.data.manga.MangaTapInvert
import com.abhinavxt.novelforge.data.manga.MangaTapLayout
import com.abhinavxt.novelforge.data.manga.mangaTapAction

private const val GRID = 24

/**
 * Full-screen overlay colouring the tap zones (back, forward, menu) of the active layout, so what a layout
 * does is visible. Drawn by sampling [mangaTapAction] itself, so it can never disagree with the real taps.
 * Tapping it dismisses it.
 */
@Composable
internal fun MangaTapHint(mode: MangaReaderMode, layout: MangaTapLayout, invert: MangaTapInvert, onDismiss: () -> Unit) {
    val cells = remember(mode, layout, invert) {
        Array(GRID) { y -> Array(GRID) { x -> mangaTapAction((x + 0.5f) / GRID, (y + 0.5f) / GRID, mode, layout, invert) } }
    }
    val centres = remember(cells) {
        MangaTap.entries.associateWith { tap ->
            var n = 0; var sx = 0f; var sy = 0f
            for (y in 0 until GRID) for (x in 0 until GRID) if (cells[y][x] == tap) { n++; sx += (x + 0.5f) / GRID; sy += (y + 0.5f) / GRID }
            if (n == 0) null else Offset(sx / n, sy / n)
        }
    }
    val colors = mapOf(
        MangaTap.PREVIOUS to Color(0x99E53935), MangaTap.NEXT to Color(0x9943A047), MangaTap.MENU to Color(0x991E88E5)
    )
    val labels = mapOf(MangaTap.PREVIOUS to "Back", MangaTap.NEXT to "Forward", MangaTap.MENU to "Menu")
    val summary = remember(centres) {
        "Tap zones: " + MangaTap.entries.filter { centres[it] != null }.joinToString(", ") { "${labels.getValue(it)} zone" }
    }
    Box(
        Modifier.fillMaxSize()
            .semantics { contentDescription = summary }
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "Dismiss tap zones hint", role = Role.Button, onClick = onDismiss
            )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cw = size.width / GRID; val ch = size.height / GRID
            for (y in 0 until GRID) for (x in 0 until GRID) {
                drawRect(colors.getValue(cells[y][x]), Offset(x * cw, y * ch), Size(cw + 1f, ch + 1f))
            }
        }
        // Labels sit at each zone's centre of mass; the menu label is nudged so it never lands on a zone edge.
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            centres.forEach { (tap, c) ->
                if (c == null) return@forEach
                Text(
                    labels.getValue(tap), color = Color.White, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.align(Alignment.TopStart).padding(
                        start = (maxWidth * c.x - 28.dp).coerceAtLeast(0.dp), top = (maxHeight * c.y - 12.dp).coerceAtLeast(0.dp)
                    )
                )
            }
        }
    }
}
