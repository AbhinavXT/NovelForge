package com.abhinavxt.novelforge.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

/**
 * App-wide theme — mirrors the reader's ReaderTheme grid.
 *
 * DEFAULT keeps the Material behavior: ThemeMode (System/Light/Dark)
 * plus the accent ColorScheme picker (incl. Dynamic). Every palette
 * theme is a fixed, complete Material scheme built from the same
 * community palettes the reader uses — mode and accent pickers don't
 * apply to them, exactly like the reader's theme grid.
 *
 * isDark is null for DEFAULT (ThemeMode decides) and CUSTOM
 * (background luminance decides).
 */
enum class AppTheme(val label: String, val isDark: Boolean?) {
    DEFAULT("Default", null),

    // ── Light palettes ───────────────────────────────────────────
    PAPER("Paper", false),
    SEPIA("Sepia", false),
    SOLARIZED_LIGHT("Solarized", false),
    EINK("E-ink", false),

    // ── Dark palettes ────────────────────────────────────────────
    DARK("Dark", true),
    AMOLED("AMOLED", true),
    NORD("Nord", true),
    DRACULA("Dracula", true),
    GRUVBOX("Gruvbox", true),
    CATPPUCCIN("Catppuccin", true),
    NAVY("Navy", true),
    GREY("Grey", true),

    // ── User-defined: app background swatch + accent seed ────────
    CUSTOM("Custom", null)
}

enum class ColorScheme(val label: String) {
    DYNAMIC("Dynamic"),
    PURPLE("Purple"),
    BLUE("Blue"),
    GREEN("Green"),
    TEAL("Teal"),
    RED("Red"),
    ORANGE("Orange"),
    PINK("Pink"),
    INDIGO("Indigo"),
    CYAN("Cyan"),
    AMBER("Amber"),

    // User-defined — light/dark schemes are derived from
    // ThemePreferences.customPrimaryColor (a seed color the user
    // picks from a swatch row), mirroring the reader's CUSTOM theme.
    CUSTOM("Custom")
}

/**
 * App-wide UI font. DEFAULT keeps the original pairing
 * (Outfit for headings, Literata for body). Every other option
 * applies one family across all Material text styles — same
 * bundled .ttf files the reader already ships.
 */
enum class AppFont(val label: String) {
    DEFAULT("Default"),
    LITERATA("Literata"),
    LORA("Lora"),
    MERRIWEATHER("Merriweather"),
    CRIMSON_TEXT("Crimson Text"),
    SOURCE_SANS("Source Sans"),
    NOTO_SANS("Noto Sans"),
    OPEN_DYSLEXIC("OpenDyslexic"),
    JETBRAINS_MONO("JetBrains Mono"),
    DANCING_SCRIPT("Dancing Script")
}

/**
 * How the Library tab renders the collection.
 * Persisted so the choice survives restarts.
 */
enum class LibraryViewMode(val label: String) {
    LIST("List"),
    GRID("Grid"),
    SHELF("Shelf")
}

/**
 * How wide the Library grid draws covers: the minimum cell width, so a
 * larger size fits fewer columns. Persisted like [LibraryViewMode].
 */
enum class LibraryCoverSize(val label: String, val minCellWidthDp: Int) {
    // On a typical phone (about 380dp of usable width) these give 4, 3
    // and 2 columns; with 90 and 120, Medium and Large both gave 2.
    SMALL("Small", 80),
    MEDIUM("Medium", 108),
    LARGE("Large", 160)
}

/** How a grid cell draws its title: under the cover, over a gradient on it, or not at all. */
enum class LibraryGridStyle(val label: String) {
    COMFORTABLE("Comfortable"),
    COMPACT("Compact"),
    COVER_ONLY("Cover only")
}

enum class DictionaryLanguage(val code: String, val label: String) {
    ENGLISH("en", "English"),
    HINDI("hi", "Hindi"),
    JAPANESE("ja", "Japanese"),
    CHINESE("zh", "Chinese"),
    FRENCH("fr", "French"),
    SPANISH("es", "Spanish")
}

class ThemePreferences(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _themeMode = MutableStateFlow(loadThemeMode())
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _colorScheme = MutableStateFlow(loadColorScheme())
    val colorScheme: StateFlow<ColorScheme> = _colorScheme.asStateFlow()

    private val _appFont = MutableStateFlow(loadAppFont())
    val appFont: StateFlow<AppFont> = _appFont.asStateFlow()

    private val _appTheme = MutableStateFlow(loadAppTheme())
    val appTheme: StateFlow<AppTheme> = _appTheme.asStateFlow()

    // Background for AppTheme.CUSTOM. ARGB Long, same convention as
    // the reader's customBackgroundColor.
    private val _customAppBackground = MutableStateFlow(loadCustomAppBackground())
    val customAppBackground: StateFlow<Long> = _customAppBackground.asStateFlow()

    // Text color for AppTheme.CUSTOM. CUSTOM_APP_TEXT_AUTO (0L) means
    // “derive from background luminance” — the pre-existing behavior —
    // so users who never touch the picker see no change.
    private val _customAppTextColor = MutableStateFlow(loadCustomAppTextColor())
    val customAppTextColor: StateFlow<Long> = _customAppTextColor.asStateFlow()

    // Seed color for ColorScheme.CUSTOM. Stored as an ARGB Long, same
    // convention as ReaderSettings.customBackgroundColor.
    private val _customPrimaryColor = MutableStateFlow(loadCustomPrimaryColor())
    val customPrimaryColor: StateFlow<Long> = _customPrimaryColor.asStateFlow()

    private val _dictionaryLanguage = MutableStateFlow(loadDictionaryLanguage())
    val dictionaryLanguage: StateFlow<DictionaryLanguage> = _dictionaryLanguage.asStateFlow()

    private val _libraryViewMode = MutableStateFlow(loadLibraryViewMode())
    val libraryViewMode: StateFlow<LibraryViewMode> = _libraryViewMode.asStateFlow()

    private val _libraryGridStyle = MutableStateFlow(loadLibraryGridStyle())
    val libraryGridStyle: StateFlow<LibraryGridStyle> = _libraryGridStyle.asStateFlow()

    private val _libraryGroupBy = MutableStateFlow(loadLibraryGroupBy())
    val libraryGroupBy: StateFlow<LibraryGroupBy> = _libraryGroupBy.asStateFlow()

    private val _libraryCoverSize = MutableStateFlow(loadLibraryCoverSize())
    val libraryCoverSize: StateFlow<LibraryCoverSize> = _libraryCoverSize.asStateFlow()

    private val _libraryShowUnread = MutableStateFlow(prefs.getBoolean(KEY_LIBRARY_SHOW_UNREAD, true))
    val libraryShowUnread: StateFlow<Boolean> = _libraryShowUnread.asStateFlow()

    private val _libraryShowDownloaded = MutableStateFlow(prefs.getBoolean(KEY_LIBRARY_SHOW_DOWNLOADED, false))
    val libraryShowDownloaded: StateFlow<Boolean> = _libraryShowDownloaded.asStateFlow()

    fun setLibraryShowUnread(show: Boolean) {
        prefs.edit().putBoolean(KEY_LIBRARY_SHOW_UNREAD, show).apply()
        _libraryShowUnread.value = show
    }

    fun setLibraryShowDownloaded(show: Boolean) {
        prefs.edit().putBoolean(KEY_LIBRARY_SHOW_DOWNLOADED, show).apply()
        _libraryShowDownloaded.value = show
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _themeMode.value = mode
    }

    fun setColorScheme(scheme: ColorScheme) {
        prefs.edit().putString(KEY_COLOR_SCHEME, scheme.name).apply()
        _colorScheme.value = scheme
    }

    fun setAppFont(font: AppFont) {
        prefs.edit().putString(KEY_APP_FONT, font.name).apply()
        _appFont.value = font
    }

    fun setAppTheme(theme: AppTheme) {
        prefs.edit().putString(KEY_APP_THEME, theme.name).apply()
        _appTheme.value = theme
    }

    fun setCustomAppBackground(color: Long) {
        prefs.edit().putLong(KEY_CUSTOM_APP_BACKGROUND, color).apply()
        _customAppBackground.value = color
    }

    fun setCustomAppTextColor(color: Long) {
        prefs.edit().putLong(KEY_CUSTOM_APP_TEXT, color).apply()
        _customAppTextColor.value = color
    }

    fun setCustomPrimaryColor(color: Long) {
        prefs.edit().putLong(KEY_CUSTOM_PRIMARY, color).apply()
        _customPrimaryColor.value = color
    }

    fun setDictionaryLanguage(language: DictionaryLanguage) {
        prefs.edit().putString(KEY_DICTIONARY_LANGUAGE, language.name).apply()
        _dictionaryLanguage.value = language
    }

    /** Daily reading goal in minutes; 0 means no goal. */
    private val _dailyGoalMinutes = MutableStateFlow(prefs.getInt(KEY_DAILY_GOAL_MINUTES, 0))
    val dailyGoalMinutes: StateFlow<Int> = _dailyGoalMinutes.asStateFlow()

    fun setDailyGoalMinutes(minutes: Int) {
        prefs.edit().putInt(KEY_DAILY_GOAL_MINUTES, minutes).apply()
        _dailyGoalMinutes.value = minutes
        com.abhinavxt.novelforge.widget.WidgetUpdater.requestUpdate(appContext)
    }

    /** Ask for the screen lock on launch and after a minute away. */
    private val _appLock = MutableStateFlow(prefs.getBoolean(KEY_APP_LOCK, false))
    val appLock: StateFlow<Boolean> = _appLock.asStateFlow()

    fun setAppLock(on: Boolean) {
        prefs.edit().putBoolean(KEY_APP_LOCK, on).apply()
        _appLock.value = on
        // The highlight widget hides its quote while locked, so repaint it now.
        com.abhinavxt.novelforge.widget.WidgetUpdater.requestUpdate(appContext)
    }

    /** While on, reading isn't recorded: no stats, history, streak or goal minutes. Your place still saves. */
    private val _incognito = MutableStateFlow(prefs.getBoolean(KEY_INCOGNITO, false))
    val incognito: StateFlow<Boolean> = _incognito.asStateFlow()

    fun setIncognito(on: Boolean) {
        prefs.edit().putBoolean(KEY_INCOGNITO, on).apply()
        _incognito.value = on
    }

    /** E-ink mode: no screen transitions, ripples or animated scrolling, which smear on an e-ink panel. */
    private val _einkMode = MutableStateFlow(prefs.getBoolean(KEY_EINK_MODE, false))
    val einkMode: StateFlow<Boolean> = _einkMode.asStateFlow()

    fun setEinkMode(on: Boolean) {
        prefs.edit().putBoolean(KEY_EINK_MODE, on).apply()
        _einkMode.value = on
    }

    /** Tint a book's detail page with a colour taken from its cover. */
    private val _coverAccent = MutableStateFlow(prefs.getBoolean(KEY_COVER_ACCENT, true))
    val coverAccent: StateFlow<Boolean> = _coverAccent.asStateFlow()

    fun setCoverAccent(on: Boolean) {
        prefs.edit().putBoolean(KEY_COVER_ACCENT, on).apply()
        _coverAccent.value = on
    }

    /** The look E-ink mode replaced, encoded by [EinkLook.encode]; null when none is saved. */
    var preEinkLook: String?
        get() = prefs.getString(KEY_PRE_EINK_LOOK, null)
        set(value) = prefs.edit().apply {
            if (value == null) remove(KEY_PRE_EINK_LOOK) else putString(KEY_PRE_EINK_LOOK, value)
        }.apply()

    fun setLibraryViewMode(mode: LibraryViewMode) {
        prefs.edit().putString(KEY_LIBRARY_VIEW_MODE, mode.name).apply()
        _libraryViewMode.value = mode
    }

    fun setLibraryCoverSize(size: LibraryCoverSize) {
        prefs.edit().putString(KEY_LIBRARY_COVER_SIZE, size.name).apply()
        _libraryCoverSize.value = size
    }

    private fun loadThemeMode(): ThemeMode {
        val name = prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        return try {
            ThemeMode.valueOf(name ?: ThemeMode.SYSTEM.name)
        } catch (_: IllegalArgumentException) {
            ThemeMode.SYSTEM
        }
    }

    private fun loadColorScheme(): ColorScheme {
        val name = prefs.getString(KEY_COLOR_SCHEME, ColorScheme.DYNAMIC.name)
        return try {
            ColorScheme.valueOf(name ?: ColorScheme.DYNAMIC.name)
        } catch (_: IllegalArgumentException) {
            ColorScheme.DYNAMIC
        }
    }

    private fun loadAppFont(): AppFont {
        val name = prefs.getString(KEY_APP_FONT, AppFont.DEFAULT.name)
        return try {
            AppFont.valueOf(name ?: AppFont.DEFAULT.name)
        } catch (_: IllegalArgumentException) {
            AppFont.DEFAULT
        }
    }

    private fun loadAppTheme(): AppTheme {
        val name = prefs.getString(KEY_APP_THEME, AppTheme.DEFAULT.name)
        return try {
            AppTheme.valueOf(name ?: AppTheme.DEFAULT.name)
        } catch (_: IllegalArgumentException) {
            AppTheme.DEFAULT
        }
    }

    private fun loadCustomAppBackground(): Long {
        return prefs.getLong(KEY_CUSTOM_APP_BACKGROUND, DEFAULT_CUSTOM_APP_BACKGROUND)
    }

    private fun loadCustomAppTextColor(): Long {
        return prefs.getLong(KEY_CUSTOM_APP_TEXT, CUSTOM_APP_TEXT_AUTO)
    }

    private fun loadCustomPrimaryColor(): Long {
        // Default seed = the app's original purple, so switching to
        // CUSTOM before ever picking a swatch still looks intentional.
        return prefs.getLong(KEY_CUSTOM_PRIMARY, DEFAULT_CUSTOM_PRIMARY)
    }

    fun setLibraryGridStyle(style: LibraryGridStyle) {
        prefs.edit().putString(KEY_LIBRARY_GRID_STYLE, style.name).apply()
        _libraryGridStyle.value = style
    }

    fun setLibraryGroupBy(mode: LibraryGroupBy) {
        prefs.edit().putString(KEY_LIBRARY_GROUP_BY, mode.name).apply()
        _libraryGroupBy.value = mode
    }

    private fun loadLibraryGroupBy(): LibraryGroupBy =
        LibraryGroupBy.entries.firstOrNull { it.name == prefs.getString(KEY_LIBRARY_GROUP_BY, null) }
            ?: LibraryGroupBy.CATEGORIES

    private fun loadLibraryGridStyle(): LibraryGridStyle {
        val name = prefs.getString(KEY_LIBRARY_GRID_STYLE, LibraryGridStyle.COMFORTABLE.name)
        return try {
            LibraryGridStyle.valueOf(name ?: LibraryGridStyle.COMFORTABLE.name)
        } catch (_: IllegalArgumentException) {
            LibraryGridStyle.COMFORTABLE
        }
    }

    private fun loadLibraryCoverSize(): LibraryCoverSize {
        val name = prefs.getString(KEY_LIBRARY_COVER_SIZE, LibraryCoverSize.MEDIUM.name)
        return try {
            LibraryCoverSize.valueOf(name ?: LibraryCoverSize.MEDIUM.name)
        } catch (_: IllegalArgumentException) {
            LibraryCoverSize.MEDIUM
        }
    }

    private fun loadLibraryViewMode(): LibraryViewMode {
        val name = prefs.getString(KEY_LIBRARY_VIEW_MODE, LibraryViewMode.LIST.name)
        return try {
            LibraryViewMode.valueOf(name ?: LibraryViewMode.LIST.name)
        } catch (_: IllegalArgumentException) {
            LibraryViewMode.LIST
        }
    }

    private fun loadDictionaryLanguage(): DictionaryLanguage {
        val name = prefs.getString(KEY_DICTIONARY_LANGUAGE, DictionaryLanguage.ENGLISH.name)
        return try {
            DictionaryLanguage.valueOf(name ?: DictionaryLanguage.ENGLISH.name)
        } catch (_: IllegalArgumentException) {
            DictionaryLanguage.ENGLISH
        }
    }

    companion object {
        private const val PREFS_NAME = "novel_reader_theme"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_COLOR_SCHEME = "color_scheme"
        private const val KEY_DICTIONARY_LANGUAGE = "dictionary_language"
        private const val KEY_LIBRARY_VIEW_MODE = "library_view_mode"
        private const val KEY_LIBRARY_COVER_SIZE = "library_cover_size"
        private const val KEY_LIBRARY_GRID_STYLE = "library_grid_style"
        private const val KEY_LIBRARY_GROUP_BY = "library_group_by"
        private const val KEY_LIBRARY_SHOW_UNREAD = "library_show_unread"
        private const val KEY_LIBRARY_SHOW_DOWNLOADED = "library_show_downloaded"
        private const val KEY_DAILY_GOAL_MINUTES = "daily_goal_minutes"
        private const val KEY_APP_LOCK = "app_lock"
        private const val KEY_EINK_MODE = "eink_mode"
        private const val KEY_PRE_EINK_LOOK = "pre_eink_look"
        private const val KEY_INCOGNITO = "incognito"
        private const val KEY_COVER_ACCENT = "cover_accent"
        private const val KEY_APP_FONT = "app_font"
        private const val KEY_APP_THEME = "app_theme"
        private const val KEY_CUSTOM_PRIMARY = "custom_primary_color"
        private const val KEY_CUSTOM_APP_BACKGROUND = "custom_app_background"
        private const val KEY_CUSTOM_APP_TEXT = "custom_app_text_color"

        const val DEFAULT_CUSTOM_PRIMARY = 0xFF6650A4L  // original purple
        const val DEFAULT_CUSTOM_APP_BACKGROUND = 0xFF1E2127L  // soft charcoal

        /** Sentinel: text color follows background luminance (default). */
        const val CUSTOM_APP_TEXT_AUTO = 0L
    }
}