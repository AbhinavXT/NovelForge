package com.abhinavxt.novelforge.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

/** Width buckets following the Material window size classes (dp). */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

internal const val MEDIUM_WIDTH_DP = 600
internal const val EXPANDED_WIDTH_DP = 840

/** Widest the reader's text column grows on a wide screen. */
internal const val READER_MAX_COLUMN_DP = 680

fun widthClassFor(widthDp: Int): WidthClass = when {
    widthDp >= EXPANDED_WIDTH_DP -> WidthClass.EXPANDED
    widthDp >= MEDIUM_WIDTH_DP -> WidthClass.MEDIUM
    else -> WidthClass.COMPACT
}

/** True when a navigation rail replaces the bottom bar. */
fun useNavigationRail(widthDp: Int): Boolean = widthClassFor(widthDp) != WidthClass.COMPACT

/**
 * Extra side padding (dp, each side) that centres a reader column of at most
 * [READER_MAX_COLUMN_DP] on a wide screen. Zero below 600 dp, so phones are
 * unchanged. The user's own margin is added on top by the caller.
 */
fun readerSideInsetDp(widthDp: Float): Float =
    if (widthDp < MEDIUM_WIDTH_DP) 0f
    else ((widthDp - READER_MAX_COLUMN_DP) / 2f).coerceAtLeast(0f)

@Composable
fun currentWidthDp(): Int = LocalConfiguration.current.screenWidthDp
