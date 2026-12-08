package com.abhinavxt.novelforge.data.server

import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.PageRequest
import com.abhinavxt.novelforge.data.source.SourceHttp
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.IOException
import javax.net.ssl.SSLException

data class ServerLibrary(val id: String, val name: String)

const val SORT_RECENT = "recent"
const val SORT_TITLE = "title"
const val PAGE_SIZE = 30

/** Client for one configured server. Blocking calls; [ServerSource] moves them to IO. */
abstract class ServerApi(
    protected val client: OkHttpClient,
    baseUrl: String,
    protected val sourceId: String,
    protected val sourceName: String,
) {
    val baseUrl: String = normalizeBaseUrl(baseUrl)

    /** Auth headers for requests to this server. Never log the result. */
    abstract fun authHeaders(): Map<String, String>

    /** Called after a 401. Return true to retry the request once (e.g. after dropping a cached token). */
    protected open fun onUnauthorized(): Boolean = false

    abstract fun libraries(): List<ServerLibrary>
    abstract fun browse(page: Int, libraryId: String?, sort: String?): List<NovelPreview>
    abstract fun search(query: String): List<NovelPreview>
    abstract fun novelUrl(seriesId: String): String
    abstract fun details(novelUrl: String, novelId: String): Novel
    abstract fun pages(chapterUrl: String): List<PageRequest>

    protected fun novelId(seriesId: String) = "${sourceId}_$seriesId"

    protected fun url(path: String, vararg query: Pair<String, String>): HttpUrl {
        val b = (baseUrl + path).toHttpUrl().newBuilder()
        query.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build()
    }

    /** Sends [request] with auth headers; maps failures to [ServerException]. */
    protected fun send(build: () -> Request): JsonElement {
        var retried = false
        while (true) {
            val request = build().newBuilder().apply {
                authHeaders().forEach { (k, v) -> header(k, v) }
                header("Accept", "application/json")
            }.build()
            val response = try {
                client.newCall(request).execute()
            } catch (e: SSLException) {
                throw ServerException(ServerException.Reason.NETWORK, "Secure connection failed. Check the server's certificate.", e)
            } catch (e: IOException) {
                throw ServerException(ServerException.Reason.NETWORK, "Could not reach the server.", e)
            }
            response.use { r ->
                val code = r.code
                when {
                    code == 401 || code == 403 -> {
                        if (code == 401 && !retried && onUnauthorized()) {
                            retried = true
                            return@use
                        }
                        throw ServerException(ServerException.Reason.UNAUTHORIZED, "The server rejected the credentials.")
                    }
                    code == 404 -> throw ServerException(ServerException.Reason.NOT_FOUND, "Not found on the server.")
                    code in 300..399 -> throw ServerException(
                        ServerException.Reason.BAD_RESPONSE, "The server redirected the request. Check the address.",
                    )
                    code >= 500 -> throw ServerException(ServerException.Reason.SERVER_ERROR, "The server had an error ($code).")
                    code !in 200..299 -> throw ServerException(ServerException.Reason.BAD_RESPONSE, "Unexpected response ($code).")
                }
                val body = try { r.body?.string().orEmpty() } catch (e: IOException) {
                    throw ServerException(ServerException.Reason.NETWORK, "Could not reach the server.", e)
                }
                return try {
                    JsonParser.parseString(body)
                } catch (e: JsonParseException) {
                    throw ServerException(ServerException.Reason.BAD_RESPONSE, "The server sent something unexpected. Is this the right address?", e)
                }
            }
        }
    }

    protected fun get(path: String, vararg query: Pair<String, String>): JsonElement =
        send { Request.Builder().url(url(path, *query)).get().build() }

    protected fun post(path: String, jsonBody: String?, vararg query: Pair<String, String>): JsonElement =
        send {
            val body: RequestBody = (jsonBody ?: "").toRequestBody("application/json".toMediaType())
            Request.Builder().url(url(path, *query)).post(body).build()
        }

    protected fun lastSegment(u: String): String =
        u.substringBefore('?').trimEnd('/').substringAfterLast('/')

    companion object {
        /** No redirects: an auth header must never follow a redirect to another host. */
        val defaultClient: OkHttpClient by lazy {
            SourceHttp.client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        }
    }
}

internal fun JsonElement?.obj(): JsonObject? = if (this != null && this.isJsonObject) asJsonObject else null
internal fun JsonElement?.arr(): JsonArray? = if (this != null && this.isJsonArray) asJsonArray else null
internal fun JsonObject.str(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
internal fun JsonObject.int(key: String): Int? =
    get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() }
internal fun JsonObject.child(key: String): JsonObject? = get(key).obj()
internal fun JsonObject.list(key: String): JsonArray? = get(key).arr()
