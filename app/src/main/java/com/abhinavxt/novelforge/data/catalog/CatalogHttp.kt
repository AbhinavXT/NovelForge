package com.abhinavxt.novelforge.data.catalog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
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
            withContext(Dispatchers.IO) {
                client.newCall(request).execute().use { resp -> read(resp) }
            }
        } finally {
            lastEnd = now()
        }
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
