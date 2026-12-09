package com.abhinavxt.novelforge.widget

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Quick Settings tile that reopens the most recent book. Tapping opens
 * MainActivity, so the app lock still applies. The title is hidden as the
 * subtitle while the device is locked.
 */
@RequiresApi(Build.VERSION_CODES.N)
class ContinueReadingTileService : TileService() {

    private var scope: CoroutineScope? = null

    @Volatile
    private var current: WidgetStateRepository.WidgetState =
        WidgetStateRepository.WidgetState.Empty

    override fun onStartListening() {
        super.onStartListening()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope?.cancel()
        scope = s
        s.launch {
            try {
                current = WidgetStateRepository(applicationContext).getStateOnce()
            } catch (e: Exception) {
                Logger.e("ContinueTile", "state load failed", e)
            }
            render()
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    private fun render() {
        val tile = qsTile ?: return
        val state = current
        tile.label = getString(R.string.tile_continue_reading)
        if (state is WidgetStateRepository.WidgetState.HasNovel) {
            tile.state = Tile.STATE_ACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = if (isLocked) null else state.novelTitle
            }
        } else {
            tile.state = Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = null
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val state = current
        val intent: Intent =
            if (state is WidgetStateRepository.WidgetState.HasNovel &&
                AppShortcuts.areReaderExtrasValid(
                    state.novelId, state.novelUrl, state.chapterId, state.chapterUrl
                )
            ) {
                ContinueReadingWidget.resumeReadingIntent(this, state)
            } else {
                AppShortcuts.launchIntent(this)
            }
        if (isLocked) unlockAndRun { launch(intent) } else launch(intent)
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launch(intent: Intent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (e: Exception) {
            Logger.e("ContinueTile", "launch failed", e)
        }
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        super.onDestroy()
    }
}
