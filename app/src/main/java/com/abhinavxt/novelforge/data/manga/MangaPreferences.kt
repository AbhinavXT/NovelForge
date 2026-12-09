package com.abhinavxt.novelforge.data.manga

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.graphics.Color

/** App-wide manga defaults. The settings UI arrives with a later task; for now it is only read. */
class MangaPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("manga_prefs", Context.MODE_PRIVATE)

    /** Name of a [MangaReaderMode], or null when the user never chose one. */
    var defaultReaderMode: String?
        get() = prefs.getString(KEY_DEFAULT_MODE, null)
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_DEFAULT_MODE) else putString(KEY_DEFAULT_MODE, value)
        }.apply()

    /** Fallback direction for legacy plain-SPREAD data; new spread choices store SPREAD_RTL or SPREAD_LTR per book. Null = never chosen. */
    var spreadRtl: Boolean?
        get() = if (prefs.contains(KEY_SPREAD_RTL)) prefs.getBoolean(KEY_SPREAD_RTL, false) else null
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_SPREAD_RTL) else putBoolean(KEY_SPREAD_RTL, value)
        }.apply()

    /** Keep the first page of a book on its own when pairing spreads. */
    var spreadCoverAlone: Boolean
        get() = prefs.getBoolean(KEY_COVER_ALONE, true)
        set(value) = prefs.edit().putBoolean(KEY_COVER_ALONE, value).apply()

    /** All comic view options in one value; [save] writes them back. */
    var view: MangaViewSettings
        get() = MangaViewSettings(
            background = enumOr(KEY_BG, MangaBackground.BLACK),
            scale = enumOr(KEY_SCALE, MangaScale.FIT_SCREEN),
            showPageNumber = prefs.getBoolean(KEY_PAGE_NUM, true),
            fullscreen = prefs.getBoolean(KEY_FULLSCREEN, true),
            drawUnderCutout = prefs.getBoolean(KEY_CUTOUT, false),
            doubleTapZoom = prefs.getBoolean(KEY_DOUBLE_TAP, true),
            doubleTapLevel = prefs.getInt(KEY_DOUBLE_TAP_LEVEL, 2).let { if (it in DOUBLE_TAP_LEVELS) it else 2 },
            zoomStart = enumOr(KEY_ZOOM_START, MangaZoomStart.AUTOMATIC),
            tapLayout = enumOr(KEY_TAP_LAYOUT, MangaTapLayout.THIRDS),
            tapInvert = enumOr(KEY_TAP_INVERT, MangaTapInvert.NONE),
            volumeInvert = prefs.getBoolean(KEY_VOLUME_INVERT, false),
            loadAheadWifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false),
            brightness = if (prefs.contains(KEY_BRIGHTNESS)) prefs.getInt(KEY_BRIGHTNESS, 0).coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX) else null,
            grayscale = prefs.getBoolean(KEY_GRAYSCALE, false),
            invertColors = prefs.getBoolean(KEY_INVERT, false),
            webtoonGapDp = prefs.getInt(KEY_WEBTOON_GAP, 0).let { if (it in WEBTOON_GAP_CHOICES) it else 0 },
            webtoonSidePct = prefs.getInt(KEY_WEBTOON_SIDE, 0).let { if (it in WEBTOON_SIDE_CHOICES) it else 0 },
            warmth = prefs.getInt(KEY_WARMTH, 0).coerceIn(0, WARMTH_MAX),
            preloadAhead = prefs.getInt(KEY_PRELOAD, PREFETCH_LAST_PAGES).let { if (it in PRELOAD_CHOICES) it else PREFETCH_LAST_PAGES },
            cropBorders = prefs.getBoolean(KEY_CROP, false),
            splitWide = prefs.getBoolean(KEY_SPLIT, false),
            panelByPanel = prefs.getBoolean(KEY_PANEL, false)
        )
        set(v) = prefs.edit()
            .putString(KEY_BG, v.background.name).putString(KEY_SCALE, v.scale.name)
            .putBoolean(KEY_PAGE_NUM, v.showPageNumber).putBoolean(KEY_FULLSCREEN, v.fullscreen)
            .putBoolean(KEY_CUTOUT, v.drawUnderCutout).putBoolean(KEY_DOUBLE_TAP, v.doubleTapZoom)
            .putInt(KEY_DOUBLE_TAP_LEVEL, if (v.doubleTapLevel in DOUBLE_TAP_LEVELS) v.doubleTapLevel else 2)
            .putString(KEY_ZOOM_START, v.zoomStart.name)
            .putString(KEY_TAP_LAYOUT, v.tapLayout.name).putString(KEY_TAP_INVERT, v.tapInvert.name)
            .putBoolean(KEY_VOLUME_INVERT, v.volumeInvert).putBoolean(KEY_WIFI_ONLY, v.loadAheadWifiOnly)
            .putBoolean(KEY_GRAYSCALE, v.grayscale).putBoolean(KEY_INVERT, v.invertColors)
            .putInt(KEY_WEBTOON_GAP, if (v.webtoonGapDp in WEBTOON_GAP_CHOICES) v.webtoonGapDp else 0)
            .putInt(KEY_WEBTOON_SIDE, if (v.webtoonSidePct in WEBTOON_SIDE_CHOICES) v.webtoonSidePct else 0)
            .putInt(KEY_WARMTH, v.warmth.coerceIn(0, WARMTH_MAX))
            .putBoolean(KEY_CROP, v.cropBorders).putBoolean(KEY_SPLIT, v.splitWide)
            .putBoolean(KEY_PANEL, v.panelByPanel)
            .putInt(KEY_PRELOAD, if (v.preloadAhead in PRELOAD_CHOICES) v.preloadAhead else PREFETCH_LAST_PAGES)
            .apply {
                if (v.brightness == null) remove(KEY_BRIGHTNESS)
                else putInt(KEY_BRIGHTNESS, v.brightness.coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX))
            }
            .apply()

    /**
     * One-time carry-over of the novel reader's "tap zones off" choice: when no manga tap layout was ever
     * stored and [legacyTapZonesOff] is set, the manga layout becomes [MangaTapLayout.OFF]. Returns true when it wrote.
     */
    fun adoptLegacyTapOff(legacyTapZonesOff: Boolean): Boolean {
        if (!legacyTapZonesOff || prefs.contains(KEY_TAP_LAYOUT)) return false
        prefs.edit().putString(KEY_TAP_LAYOUT, MangaTapLayout.OFF.name).apply()
        return true
    }

    /** This series' own display settings, or null when it follows the "All comics" defaults. */
    fun seriesView(novelId: String): MangaSeriesView? {
        if (!prefs.getBoolean("sv_$novelId", false)) return null
        val d = MangaViewSettings()
        fun k(f: String) = "sv_${novelId}_$f"
        return MangaSeriesView(
            background = enumOr(k("bg"), d.background),
            scale = enumOr(k("scale"), d.scale),
            webtoonGapDp = prefs.getInt(k("gap"), 0).let { if (it in WEBTOON_GAP_CHOICES) it else 0 },
            webtoonSidePct = prefs.getInt(k("side"), 0).let { if (it in WEBTOON_SIDE_CHOICES) it else 0 },
            grayscale = prefs.getBoolean(k("gray"), false),
            invertColors = prefs.getBoolean(k("invert"), false),
            warmth = prefs.getInt(k("warmth"), 0).coerceIn(0, WARMTH_MAX),
            cropBorders = prefs.getBoolean(k("crop"), false),
            splitWide = prefs.getBoolean(k("split"), false)
        )
    }

    fun setSeriesView(novelId: String, v: MangaSeriesView) {
        fun k(f: String) = "sv_${novelId}_$f"
        prefs.edit()
            .putBoolean("sv_$novelId", true)
            .putString(k("bg"), v.background.name).putString(k("scale"), v.scale.name)
            .putInt(k("gap"), if (v.webtoonGapDp in WEBTOON_GAP_CHOICES) v.webtoonGapDp else 0)
            .putInt(k("side"), if (v.webtoonSidePct in WEBTOON_SIDE_CHOICES) v.webtoonSidePct else 0)
            .putBoolean(k("gray"), v.grayscale).putBoolean(k("invert"), v.invertColors)
            .putInt(k("warmth"), v.warmth.coerceIn(0, WARMTH_MAX))
            .putBoolean(k("crop"), v.cropBorders).putBoolean(k("split"), v.splitWide)
            .apply()
    }

    /** Back to "All comics": removes every stored override key of the series. */
    fun clearSeriesView(novelId: String) {
        val prefix = "sv_$novelId"
        prefs.edit().apply {
            prefs.all.keys.filter { it == prefix || it.startsWith("${prefix}_") }.forEach { remove(it) }
        }.apply()
    }

    /** Per-series rotation; [MangaOrientation.FREE] when the series has no choice stored. */
    fun orientationFor(novelId: String): MangaOrientation = enumOr("orientation_$novelId", MangaOrientation.FREE)

    fun setOrientation(novelId: String, value: MangaOrientation) =
        prefs.edit().putString("orientation_$novelId", value.name).apply()

    /** True once the user picked a reading mode for this series; auto-detect then never overrides it. */
    fun modeChosenFor(novelId: String): Boolean = prefs.getBoolean("mode_chosen_$novelId", false)

    fun setModeChosen(novelId: String) = prefs.edit().putBoolean("mode_chosen_$novelId", true).apply()

    /** True once the webtoon auto-detect rule has run for this series (it runs once). */
    fun autoDetectDoneFor(novelId: String): Boolean = prefs.getBoolean("autodetect_done_$novelId", false)

    fun setAutoDetectDone(novelId: String) = prefs.edit().putBoolean("autodetect_done_$novelId", true).apply()

    /** The tap layout + invert the zone hint was last shown for (null = never shown). */
    var tapHintKey: String?
        get() = prefs.getString(KEY_TAP_HINT, null)
        set(value) = prefs.edit().apply { if (value == null) remove(KEY_TAP_HINT) else putString(KEY_TAP_HINT, value) }.apply()

    /** Auto-scroll speed, 1 (slowest) to 10; one scale for the webtoon drift and the paged page timer. */
    var autoScrollLevel: Int
        get() = prefs.getInt(KEY_AUTO_LEVEL, 4).coerceIn(1, 10)
        set(value) = prefs.edit().putInt(KEY_AUTO_LEVEL, value.coerceIn(1, 10)).apply()

    /** Whether auto-scroll carries on into the next chapter at a chapter's end. */
    var autoScrollAdvance: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ADVANCE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_ADVANCE, value).apply()

    /** The sheet's auto-scroll "Enabled" switch: shows the play button. Never starts scrolling by itself. */
    var autoScrollEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_ENABLED, value).apply()

    private inline fun <reified E : Enum<E>> enumOr(key: String, default: E): E =
        prefs.getString(key, null)?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

    private companion object {
        const val KEY_BG = "view_background"
        const val KEY_SCALE = "view_scale"
        const val KEY_PAGE_NUM = "view_page_number"
        const val KEY_FULLSCREEN = "view_fullscreen"
        const val KEY_CUTOUT = "view_cutout"
        const val KEY_DOUBLE_TAP = "view_double_tap"
        const val KEY_DOUBLE_TAP_LEVEL = "view_double_tap_level"
        const val KEY_ZOOM_START = "view_zoom_start"
        const val KEY_TAP_LAYOUT = "view_tap_layout"
        const val KEY_TAP_INVERT = "view_tap_invert"
        const val KEY_VOLUME_INVERT = "view_volume_invert"
        const val KEY_WIFI_ONLY = "view_wifi_only"
        const val KEY_BRIGHTNESS = "view_brightness"
        const val KEY_GRAYSCALE = "view_grayscale"
        const val KEY_INVERT = "view_invert"
        const val KEY_WEBTOON_GAP = "view_webtoon_gap"
        const val KEY_WEBTOON_SIDE = "view_webtoon_side"
        const val KEY_WARMTH = "view_warmth"
        const val KEY_CROP = "view_crop"
        const val KEY_PANEL = "view_panel_by_panel"
        const val KEY_SPLIT = "view_split"
        const val KEY_PRELOAD = "view_preload_ahead"
        const val KEY_TAP_HINT = "tap_hint_key"
        const val KEY_SPREAD_RTL = "spread_rtl"
        const val KEY_COVER_ALONE = "spread_cover_alone"
        const val KEY_AUTO_LEVEL = "auto_scroll_level"
        const val KEY_AUTO_ENABLED = "auto_scroll_enabled"
        const val KEY_AUTO_ADVANCE = "auto_scroll_advance"
        const val KEY_DEFAULT_MODE = "default_reader_mode"
    }
}

enum class MangaBackground { BLACK, GRAY, WHITE, THEME }
enum class MangaZoomStart { AUTOMATIC, LEFT, RIGHT, CENTRE }
val DOUBLE_TAP_LEVELS = listOf(2, 3)

enum class MangaScale { FIT_SCREEN, FIT_WIDTH }
enum class MangaTapLayout { THIRDS, L_SHAPED, KINDLE, EDGE, OFF }
enum class MangaTapInvert { NONE, HORIZONTAL, VERTICAL, BOTH }
enum class MangaOrientation { FREE, PORTRAIT, LANDSCAPE, LOCKED_PORTRAIT, LOCKED_LANDSCAPE }

/** Global comic view options. Tap layout, invert, volume invert and Wi-Fi-only are stored here; their behaviour lands in M8 T6/T2. */
data class MangaViewSettings(
    val background: MangaBackground = MangaBackground.BLACK,
    val scale: MangaScale = MangaScale.FIT_SCREEN,
    val showPageNumber: Boolean = true,
    val fullscreen: Boolean = true,
    val drawUnderCutout: Boolean = false,
    val doubleTapZoom: Boolean = true,
    /** Double-tap zoom target in x, one of [DOUBLE_TAP_LEVELS]. */
    val doubleTapLevel: Int = 2,
    /** Where a paged page lands horizontally after a double-tap zoom. */
    val zoomStart: MangaZoomStart = MangaZoomStart.AUTOMATIC,
    val tapLayout: MangaTapLayout = MangaTapLayout.THIRDS,
    val tapInvert: MangaTapInvert = MangaTapInvert.NONE,
    val volumeInvert: Boolean = false,
    val loadAheadWifiOnly: Boolean = false,
    /** Null = follow the system. Otherwise [BRIGHTNESS_MIN]..[BRIGHTNESS_MAX]; see [mangaBrightness]. */
    val brightness: Int? = null,
    val grayscale: Boolean = false,
    val invertColors: Boolean = false,
    /** Webtoon scroll: space below each page in dp, one of [WEBTOON_GAP_CHOICES]. */
    val webtoonGapDp: Int = 0,
    /** Webtoon scroll: side padding as a percentage of the width on each side, one of [WEBTOON_SIDE_CHOICES]. */
    val webtoonSidePct: Int = 0,
    /** Warm (sepia-like) tint strength, 0 (off) to [WARMTH_MAX]. */
    val warmth: Int = 0,
    /** Load the next chapter when this many pages from the end; one of [PRELOAD_CHOICES]. */
    val preloadAhead: Int = PREFETCH_LAST_PAGES,
    /** Trim blank page margins. Stored now; the reader applies it in a later change. */
    val cropBorders: Boolean = false,
    /** Show each wide page as two halves in single-page paged modes. Stored now; applied later. */
    val splitWide: Boolean = false,
    /** Guided view: single-page paged modes step through detected panels. Global, off by default. */
    val panelByPanel: Boolean = false
)

/** The display fields a series can override; always a full snapshot, never partial. Everything else stays global. */
data class MangaSeriesView(
    val background: MangaBackground,
    val scale: MangaScale,
    val webtoonGapDp: Int,
    val webtoonSidePct: Int,
    val grayscale: Boolean,
    val invertColors: Boolean,
    val warmth: Int,
    val cropBorders: Boolean,
    val splitWide: Boolean
) {
    companion object {
        fun of(v: MangaViewSettings) = MangaSeriesView(
            v.background, v.scale, v.webtoonGapDp, v.webtoonSidePct, v.grayscale, v.invertColors, v.warmth,
            v.cropBorders, v.splitWide
        )
    }
}

/** The view to render with: the series override's fields on top of [global]. */
fun effectiveView(global: MangaViewSettings, series: MangaSeriesView?): MangaViewSettings =
    if (series == null) global else global.copy(
        background = series.background, scale = series.scale, webtoonGapDp = series.webtoonGapDp,
        webtoonSidePct = series.webtoonSidePct, grayscale = series.grayscale, invertColors = series.invertColors,
        warmth = series.warmth, cropBorders = series.cropBorders, splitWide = series.splitWide
    )

/**
 * Where an edited view goes. Returns the new global and the new override. With the series scope active the
 * covered fields go to the override only (global keeps its values); uncovered fields always go to the global.
 */
fun routeViewEdit(
    edited: MangaViewSettings,
    global: MangaViewSettings,
    seriesActive: Boolean
): Pair<MangaViewSettings, MangaSeriesView?> {
    if (!seriesActive) return edited to null
    val newGlobal = effectiveView(edited, MangaSeriesView.of(global))
    return newGlobal to MangaSeriesView.of(edited)
}

val WEBTOON_GAP_CHOICES = listOf(0, 4, 8, 16, 32)
val WEBTOON_SIDE_CHOICES = listOf(0, 5, 10, 15, 20)

/** Offered values for "load next chapter when N pages from the end". */
val PRELOAD_CHOICES = listOf(3, 5, 10, 20)

const val WARMTH_MAX = 100
const val BRIGHTNESS_MIN = -75
const val BRIGHTNESS_MAX = 100

/**
 * Window brightness (0..1, or [windowBrightness] = -1 for "system") and black overlay alpha (0..0.75) for a
 * brightness setting. Above 0 the window is set (never fully off); at or below 0 the system level is kept and
 * the overlay dims further. Null (use system) changes nothing.
 */
data class MangaBrightness(val windowBrightness: Float, val overlayAlpha: Float)

fun mangaBrightness(value: Int?): MangaBrightness {
    if (value == null) return MangaBrightness(-1f, 0f)
    val v = value.coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX)
    return if (v > 0) MangaBrightness((v / 100f).coerceAtLeast(0.01f), 0f)
    else MangaBrightness(-1f, -v / 100f)
}

/**
 * Row-major 4x5 colour matrix (the android.graphics.ColorMatrix layout) for the page filters, or null when
 * none is on. Grayscale uses Rec. 601 luma; invert is 255 - c, applied after grayscale.
 */
fun mangaColorMatrix(grayscale: Boolean, invert: Boolean, warmth: Int = 0): FloatArray? {
    val warm = warmth.coerceIn(0, WARMTH_MAX)
    if (!grayscale && !invert && warm == 0) return null
    val base = grayInvert(grayscale, invert)
    if (warm == 0) return base
    // Warm tint: fade green a little and blue more, applied last so it also warms a grayscale page.
    val g = 1f - 0.12f * warm / WARMTH_MAX
    val b = 1f - 0.45f * warm / WARMTH_MAX
    val src = base ?: floatArrayOf(
        1f, 0f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f, 0f,
        0f, 0f, 1f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )
    return src.copyOf().also { out ->
        for (c in 0..4) { out[5 + c] *= g; out[10 + c] *= b }
    }
}

private fun grayInvert(grayscale: Boolean, invert: Boolean): FloatArray? {
    if (!grayscale && !invert) return null
    val gray = floatArrayOf(
        0.299f, 0.587f, 0.114f, 0f, 0f,
        0.299f, 0.587f, 0.114f, 0f, 0f,
        0.299f, 0.587f, 0.114f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )
    val inv = floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f
    )
    return when {
        grayscale && !invert -> gray
        !grayscale -> inv
        else -> FloatArray(20).also { out ->
            // inv * gray: each colour row is -1 * grayRow, offset 255.
            for (r in 0..2) {
                for (c in 0..4) out[r * 5 + c] = -gray[r * 5 + c]
                out[r * 5 + 4] = 255f
            }
            out[18] = 1f
        }
    }
}

/** Page background: e-ink always gets white; THEME follows the app colour [theme]. */
fun mangaBackgroundColor(bg: MangaBackground, eink: Boolean, theme: Color): Color = when {
    eink -> Color.White
    bg == MangaBackground.BLACK -> Color.Black
    bg == MangaBackground.GRAY -> Color(0xFF303030)
    bg == MangaBackground.WHITE -> Color.White
    else -> theme
}

fun mangaOrientationFlag(o: MangaOrientation): Int = when (o) {
    MangaOrientation.FREE -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    MangaOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    MangaOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    MangaOrientation.LOCKED_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    MangaOrientation.LOCKED_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
}
