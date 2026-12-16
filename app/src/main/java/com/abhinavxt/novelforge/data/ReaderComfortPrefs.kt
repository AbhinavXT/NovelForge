package com.abhinavxt.novelforge.data

import android.content.Context
import android.content.SharedPreferences

enum class NightLightMode { OFF, ON, SCHEDULED }

enum class ProgressLineMode { OFF, CHAPTER, BOOK }

/** Novel reader comfort options. App-wide, not per book, and not part of backups. */
data class ReaderComfort(
    val leftEdgeBrightness: Boolean = true,
    val rightEdgeFontSize: Boolean = false,
    val nightLight: NightLightMode = NightLightMode.OFF,
    /** 10..80 percent. */
    val nightLightStrength: Int = 40,
    val nightLightStartMinutes: Int = 21 * 60,
    val nightLightEndMinutes: Int = 7 * 60,
    val progressLine: ProgressLineMode = ProgressLineMode.OFF,
    val statusFooter: Boolean = false,
    val footerTimeBattery: Boolean = false,
    val readingRuler: Boolean = false,
    /** Ruler top edge as a fraction of the text area height. */
    val rulerPosition: Float = 0.4f,
    /** Ambient sound while reading; app-wide (not per book). */
    val ambient: AmbientType = AmbientType.OFF,
    /** 0..1. */
    val ambientVolume: Float = 0.5f
)

class ReaderComfortPrefs(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    fun load(): ReaderComfort {
        val d = ReaderComfort()
        return ReaderComfort(
            leftEdgeBrightness = prefs.getBoolean("left_edge", d.leftEdgeBrightness),
            rightEdgeFontSize = prefs.getBoolean("right_edge", d.rightEdgeFontSize),
            nightLight = enumOr(prefs.getString("night_light", null), d.nightLight),
            nightLightStrength = prefs.getInt("night_strength", d.nightLightStrength).coerceIn(10, 80),
            nightLightStartMinutes = prefs.getInt("night_start", d.nightLightStartMinutes).coerceIn(0, 1439),
            nightLightEndMinutes = prefs.getInt("night_end", d.nightLightEndMinutes).coerceIn(0, 1439),
            progressLine = enumOr(prefs.getString("progress_line", null), d.progressLine),
            statusFooter = prefs.getBoolean("status_footer", d.statusFooter),
            footerTimeBattery = prefs.getBoolean("footer_time_battery", d.footerTimeBattery),
            readingRuler = prefs.getBoolean("reading_ruler", d.readingRuler),
            rulerPosition = prefs.getFloat("ruler_position", d.rulerPosition).coerceIn(0f, 1f),
            ambient = enumOr(prefs.getString("ambient", null), d.ambient),
            ambientVolume = prefs.getFloat("ambient_volume", d.ambientVolume).coerceIn(0f, 1f)
        )
    }

    fun save(value: ReaderComfort) {
        prefs.edit()
            .putBoolean("left_edge", value.leftEdgeBrightness)
            .putBoolean("right_edge", value.rightEdgeFontSize)
            .putString("night_light", value.nightLight.name)
            .putInt("night_strength", value.nightLightStrength.coerceIn(10, 80))
            .putInt("night_start", value.nightLightStartMinutes)
            .putInt("night_end", value.nightLightEndMinutes)
            .putString("progress_line", value.progressLine.name)
            .putBoolean("status_footer", value.statusFooter)
            .putBoolean("footer_time_battery", value.footerTimeBattery)
            .putBoolean("reading_ruler", value.readingRuler)
            .putFloat("ruler_position", value.rulerPosition.coerceIn(0f, 1f))
            .putString("ambient", value.ambient.name)
            .putFloat("ambient_volume", value.ambientVolume.coerceIn(0f, 1f))
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: fallback

    companion object {
        private const val PREFS_NAME = "reader_comfort"
    }
}

enum class Edge { LEFT, RIGHT }

/** Which edge strip a touch at [x] falls in, or null. */
fun edgeZone(x: Float, width: Float, edgePx: Float): Edge? = when {
    width <= 0f || edgePx <= 0f -> null
    x <= edgePx -> Edge.LEFT
    x >= width - edgePx -> Edge.RIGHT
    else -> null
}

/** Whole font steps for a vertical drag; dragging up (negative dy) grows. Truncates toward zero. */
fun fontStep(dragPx: Float, stepPx: Float): Int =
    if (stepPx <= 0f) 0 else (-dragPx / stepPx).toInt()

/** Position / last position as 0..1; a single-item list counts as 0. */
fun progressFraction(position: Int, lastPosition: Int): Float =
    if (lastPosition <= 0) 0f else (position.toFloat() / lastPosition).coerceIn(0f, 1f)

/** Book progress: chapter index (0-based) of [total] plus the fraction through that chapter. */
fun bookProgressFraction(chapterIndex: Int, total: Int, chapterFraction: Float): Float =
    if (total <= 0) 0f else ((chapterIndex + chapterFraction.coerceIn(0f, 1f)) / total).coerceIn(0f, 1f)

/** Position of [chapterId] in the book's chapter order; falls back to [number] - 1 when it is not listed. */
fun bookChapterIndex(order: List<String>, chapterId: String, number: Int): Int =
    order.indexOf(chapterId).takeIf { it >= 0 } ?: (number - 1).coerceAtLeast(0)

/** Tick fractions for entry offsets within [total] items; none when [total] > [max] or empty. Offset 0 and duplicates are dropped. */
fun tickPositions(entryOffsets: List<Int>, total: Int, max: Int): List<Float> {
    if (total <= 0 || total > max) return emptyList()
    return entryOffsets.filter { it in 1 until total }.distinct().sorted().map { it.toFloat() / total }
}

/** Status footer text: "45 % \u00B7 6 min left", plus optional clock and battery parts. */
fun statusFooterText(percent: Int, minutesLeft: Int?, time: String?, batteryPercent: Int?): String =
    listOfNotNull(
        "$percent %",
        minutesLeft?.let { "$it min left" },
        time,
        batteryPercent?.let { "$it%" }
    ).joinToString(" \u00B7 ")

/** New ruler top (fraction of the area) after dragging [dragPx], kept fully inside the area. */
fun rulerPositionAfterDrag(position: Float, dragPx: Float, areaPx: Float, bandPx: Float): Float {
    if (areaPx <= bandPx) return 0f
    return (position + dragPx / areaPx).coerceIn(0f, (areaPx - bandPx) / areaPx)
}
