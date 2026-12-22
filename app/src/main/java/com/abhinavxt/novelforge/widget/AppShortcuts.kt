package com.abhinavxt.novelforge.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.util.Logger

/** Top-level destinations reachable from launcher shortcuts. */
enum class ShortcutTarget { SEARCH, LIBRARY, UPDATES }

/**
 * Launcher shortcuts (static ones live in res/xml/shortcuts.xml) and the
 * dynamic "Continue: <title>" shortcut. The pure helpers at the top are
 * what MainActivity uses to validate incoming intents.
 */
object AppShortcuts {

    private const val TAG = "AppShortcuts"
    private const val CONTINUE_ID = "continue_reading"
    private const val MAX_EXTRA_LENGTH = 4096
    private const val MAX_LABEL_LENGTH = 40

    const val ACTION_OPEN_SEARCH = "com.abhinavxt.novelforge.action.OPEN_SEARCH"
    const val ACTION_OPEN_LIBRARY = "com.abhinavxt.novelforge.action.OPEN_LIBRARY"
    const val ACTION_OPEN_UPDATES = "com.abhinavxt.novelforge.action.OPEN_UPDATES"

    /** Maps an intent action to a target; unknown or null actions give null. */
    fun targetForAction(action: String?): ShortcutTarget? = when (action) {
        ACTION_OPEN_SEARCH -> ShortcutTarget.SEARCH
        ACTION_OPEN_LIBRARY -> ShortcutTarget.LIBRARY
        ACTION_OPEN_UPDATES -> ShortcutTarget.UPDATES
        else -> null
    }

    /** Search and Updates need online sources; otherwise open the Library. */
    fun effectiveTarget(target: ShortcutTarget, onlineSourcesEnabled: Boolean): ShortcutTarget =
        if (onlineSourcesEnabled) target else ShortcutTarget.LIBRARY

    /** An id/url extra from an incoming intent: non-blank, bounded, no control characters. */
    fun isValidExtra(value: String?): Boolean =
        value != null && value.isNotBlank() && value.length <= MAX_EXTRA_LENGTH &&
            value.none { it.isISOControl() }

    /** True when all four reader extras are acceptable. */
    fun areReaderExtrasValid(
        novelId: String?, novelUrl: String?, chapterId: String?, chapterUrl: String?
    ): Boolean = isValidExtra(novelId) && isValidExtra(novelUrl) &&
        isValidExtra(chapterId) && isValidExtra(chapterUrl)

    /** Short label for the dynamic shortcut. */
    fun continueLabel(
        title: String,
        locked: Boolean = false,
        lockedLabel: String = "Continue reading",
        labelFormat: String = "Continue: %s",
    ): String {
        // With the app lock on, a launcher must not show what is being read.
        if (locked) return lockedLabel
        val t = title.trim().replace(Regex("\\s+"), " ")
        val clipped = if (t.length > MAX_LABEL_LENGTH) t.take(MAX_LABEL_LENGTH - 1) + "…" else t
        return labelFormat.format(clipped)
    }

    /** Rebuilds the dynamic shortcut and nudges the tile. Safe to call from any thread. */
    suspend fun refresh(context: Context) {
        val locked = (context.applicationContext as? com.abhinavxt.novelforge.NovelReaderApplication)
            ?.themePreferences?.appLock?.value == true
        try {
            val state = WidgetStateRepository(context).getStateOnce()
            if (state is WidgetStateRepository.WidgetState.HasNovel &&
                areReaderExtrasValid(state.novelId, state.novelUrl, state.chapterId, state.chapterUrl)
            ) {
                val info = ShortcutInfoCompat.Builder(context, CONTINUE_ID)
                    .setShortLabel(continueLabel(
                        state.novelTitle, locked,
                        context.getString(R.string.tile_continue_reading),
                        context.getString(R.string.shortcut_continue_format, "%s"),
                    ))
                    .setLongLabel(
                        context.getString(R.string.shortcut_continue_long) +
                            if (locked) "" else ": " + state.novelTitle.trim().take(60)
                    )
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_play))
                    .setIntent(ContinueReadingWidget.resumeReadingIntent(context, state))
                    .build()
                ShortcutManagerCompat.setDynamicShortcuts(context, listOf(info))
            } else {
                ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            }
        } catch (e: Exception) {
            Logger.e(TAG, "dynamic shortcut refresh failed", e)
        }
        requestTileUpdate(context)
    }

    private fun requestTileUpdate(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            TileService.requestListeningState(
                context,
                ComponentName(context, ContinueReadingTileService::class.java)
            )
        } catch (e: Exception) {
            Logger.d(TAG, "tile update request ignored: ${e.message}")
        }
    }

    /** Launches the app main screen; used when there is nothing to continue. */
    fun launchIntent(context: Context): Intent = ContinueReadingWidget.launchAppIntent(context)
}
