package com.abhinavxt.novelforge.data.source.net

import kotlinx.coroutines.asContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Lets background work (global search) ask source requests not to start the
 * hidden-WebView Cloudflare solve, which can wait up to 30 s, and find out
 * afterwards whether a challenge was met.
 *
 * Put [element] in the coroutine context around the source call. The thread
 * that runs a plugin's fetch() then sees the probe through [current], tags the
 * request with it, and [CloudflareInterceptor] marks it [Probe.hit] instead of
 * solving. Free of Android imports so it can be unit-tested on the JVM.
 */
object BrowserCheck {

    class Probe {
        @Volatile var hit: Boolean = false
    }

    private val local = ThreadLocal<Probe?>()

    /** The probe for the work running on this thread, or null for ordinary (interactive) requests. */
    fun current(): Probe? = local.get()

    fun element(probe: Probe): CoroutineContext = local.asContextElement(probe)
}
