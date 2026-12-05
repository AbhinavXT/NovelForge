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
            tapLayout = enumOr(KEY_TAP_LAYOUT, MangaTapLayout.THIRDS),
            tapInvert = enumOr(KEY_TAP_INVERT, MangaTapInvert.NONE),
            volumeInvert = prefs.getBoolean(KEY_VOLUME_INVERT, false),
            loadAheadWifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false)
        )
        set(v) = prefs.edit()
            .putString(KEY_BG, v.background.name).putString(KEY_SCALE, v.scale.name)
            .putBoolean(KEY_PAGE_NUM, v.showPageNumber).putBoolean(KEY_FULLSCREEN, v.fullscreen)
            .putBoolean(KEY_CUTOUT, v.drawUnderCutout).putBoolean(KEY_DOUBLE_TAP, v.doubleTapZoom)
            .putString(KEY_TAP_LAYOUT, v.tapLayout.name).putString(KEY_TAP_INVERT, v.tapInvert.name)
            .putBoolean(KEY_VOLUME_INVERT, v.volumeInvert).putBoolean(KEY_WIFI_ONLY, v.loadAheadWifiOnly)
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

    private inline fun <reified E : Enum<E>> enumOr(key: String, default: E): E =
        prefs.getString(key, null)?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

    private companion object {
        const val KEY_BG = "view_background"
        const val KEY_SCALE = "view_scale"
        const val KEY_PAGE_NUM = "view_page_number"
        const val KEY_FULLSCREEN = "view_fullscreen"
        const val KEY_CUTOUT = "view_cutout"
        const val KEY_DOUBLE_TAP = "view_double_tap"
        const val KEY_TAP_LAYOUT = "view_tap_layout"
        const val KEY_TAP_INVERT = "view_tap_invert"
        const val KEY_VOLUME_INVERT = "view_volume_invert"
        const val KEY_WIFI_ONLY = "view_wifi_only"
        const val KEY_TAP_HINT = "tap_hint_key"
        const val KEY_SPREAD_RTL = "spread_rtl"
        const val KEY_COVER_ALONE = "spread_cover_alone"
        const val KEY_AUTO_LEVEL = "auto_scroll_level"
        const val KEY_AUTO_ADVANCE = "auto_scroll_advance"
        const val KEY_DEFAULT_MODE = "default_reader_mode"
    }
}

enum class MangaBackground { BLACK, GRAY, WHITE, THEME }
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
    val tapLayout: MangaTapLayout = MangaTapLayout.THIRDS,
    val tapInvert: MangaTapInvert = MangaTapInvert.NONE,
    val volumeInvert: Boolean = false,
    val loadAheadWifiOnly: Boolean = false
)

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
