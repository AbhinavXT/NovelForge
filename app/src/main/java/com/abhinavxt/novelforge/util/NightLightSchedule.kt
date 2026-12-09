package com.abhinavxt.novelforge.util

import androidx.compose.ui.graphics.Color

/** Pure helpers for the novel reader's warm light. */
object NightLightSchedule {

    /** True when [nowMinutes] (minutes since midnight) is inside start..end; the window may cross midnight, start == end means never. */
    fun isActive(nowMinutes: Int, startMinutes: Int, endMinutes: Int): Boolean = when {
        startMinutes == endMinutes -> false
        startMinutes < endMinutes -> nowMinutes in startMinutes until endMinutes
        else -> nowMinutes >= startMinutes || nowMinutes < endMinutes
    }

    /** Amber multiply colour for a strength of 0..100 percent; 0 is white (no change), 100 is a deep amber. */
    fun warmColor(strength: Int): Color {
        val t = strength.coerceIn(0, 100) / 100f
        // Multiply by white leaves the page alone; blue drops fastest, then green.
        return Color(red = 1f, green = 1f - 0.35f * t, blue = 1f - 0.75f * t, alpha = 1f)
    }
}
