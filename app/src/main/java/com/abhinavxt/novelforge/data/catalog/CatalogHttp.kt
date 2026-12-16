package com.abhinavxt.novelforge.data.catalog

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException
import java.util.concurrent.TimeUnit

/**
 * The HTTP client for the public catalogs: no cookie jar, short timeouts, only the two catalog hosts,
 * and a User-Agent that names the app and nothing about the device or the user.
 */
object CatalogHttp {
    const val ANILIST_HOST = "graphql.anilist.co"
    const val MANGAUPDATES_HOST = "api.mangaupdates.com"
    private val ALLOWED = setOf(ANILIST_HOST, MANGAUPDATES_HOST)

    /** [terminal] (tests) is added after the allowlist so it sees only requests that passed it. */
    fun build(base: OkHttpClient, userAgent: String, terminal: Interceptor? = null): OkHttpClient =
        base.newBuilder()
            // Drop the base client's interceptors (SourceHttp's retry loop would bypass the minimum gap).
            .apply { interceptors().clear(); networkInterceptors().clear() }
            // The allowlist below only sees the first hop, so a redirect to another host must not be followed.
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            // One request never outlives this, whatever the individual timeouts add up to.
            .callTimeout(25, TimeUnit.SECONDS)
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                if (req.url.host !in ALLOWED) throw IOException("Host not allowed for catalogs: ${req.url.host}")
                chain.proceed(
                    req.newBuilder()
                        .header("User-Agent", userAgent)
                        .header("Accept", "application/json")
                        .removeHeader("Referer")
                        .build()
                )
            })
            .apply { if (terminal != null) addInterceptor(terminal) }
            .build()
}

/** Sends one request at a time per catalog with a minimum gap, and turns HTTP errors into [IOException]s. */
class CatalogTransport(
    private val client: OkHttpClient,
    private val minGapMs: Long,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Mutex()
    private var lastEnd = 0L
    private var blockedUntil = 0L

    suspend fun send(request: Request): String = lock.withLock {
        val left = blockedUntil - now()
        if (left > 0) throw CatalogBusy(((left + 999) / 1000).toInt())
        val wait = lastEnd + minGapMs - now()
        if (lastEnd != 0L && wait > 0) sleep(wait)
        try {
            call(request)
        } finally {
            // Also on cancel: the gap is counted from the cancel, so the next request is never closer than minGapMs.
            lastEnd = now()
        }
    }

    /** Runs [request] without blocking the caller; cancelling the coroutine cancels the HTTP call, so the lock is freed at once. */
    private suspend fun call(request: Request): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val outcome = runCatching { response.use { read(it) } }
                if (cont.isActive) cont.resumeWith(outcome)
            }
        })
    }

    private fun read(resp: Response): String {
        if (resp.code == 429) {
            val secs = resp.header("Retry-After")?.trim()?.toIntOrNull()?.coerceIn(1, 3600) ?: 60
            blockedUntil = now() + secs * 1000L
            throw CatalogBusy(secs)
        }
        if (!resp.isSuccessful) throw CatalogHttpError(resp.code)
        return resp.body?.string() ?: throw IOException("Empty response")
    }
}
