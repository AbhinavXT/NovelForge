package com.abhinavxt.novelforge.data

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether titles in hidden categories are currently shown. Process-wide and never persisted: it is
 * false after every cold start and goes back to false shortly after the last activity stops.
 *
 * The background hook uses ActivityLifecycleCallbacks (lifecycle-process is not a dependency). It is
 * registered lazily by [reveal] with a context, or earlier by [install] from the Application; both are
 * idempotent. A short delay before concealing keeps a rotation or activity recreation from hiding again.
 */
object HiddenLibrary {
    private const val CONCEAL_DELAY_MS = 700L

    private val _revealed = MutableStateFlow(false)
    val revealed: StateFlow<Boolean> = _revealed.asStateFlow()

    private var installed = false
    private var started = 0
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val concealRunnable = Runnable { if (started == 0) conceal() }

    /** Shows hidden titles and makes sure the background hook is registered. */
    fun reveal(context: Context) {
        install(context.applicationContext as Application)
        reveal()
    }

    fun reveal() {
        _revealed.value = true
    }

    fun conceal() {
        _revealed.value = false
    }

    /** Registers the activity callbacks once. Safe to call repeatedly. */
    @Synchronized
    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started++
                handler.removeCallbacks(concealRunnable)
            }

            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) handler.postDelayed(concealRunnable, CONCEAL_DELAY_MS)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}

/** Items whose id is in [hiddenIds] are dropped unless [revealed]. */
fun <T> filterHidden(items: List<T>, id: (T) -> String, hiddenIds: Set<String>, revealed: Boolean): List<T> =
    if (revealed || hiddenIds.isEmpty()) items else items.filter { id(it) !in hiddenIds }
