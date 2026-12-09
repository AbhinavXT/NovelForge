package com.abhinavxt.novelforge.data.server

import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.PageRequest
import com.google.gson.JsonObject
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Kavita REST (`/api`). The user's API key is exchanged for a JWT via the plugin endpoint;
 * the JWT is kept in memory only and sent as a Bearer header. The key is never put in an
 * image URL (Kavita would accept that, we deliberately do not).
 */
class KavitaApi(
    baseUrl: String,
    sourceId: String,
    sourceName: String,
    private val secret: () -> String?,
    client: OkHttpClient = defaultClient,
) : ServerApi(client, baseUrl, sourceId, sourceName) {

    @Volatile private var token: String? = null

    @Synchronized
    private fun ensureToken(): String {
        token?.let { return it }
        val key = secret() ?: throw ServerException(ServerException.Reason.UNAUTHORIZED, "No API key is stored for this server.")
        // Plain request without auth headers: this is the call that obtains them.
        val request = okhttp3.Request.Builder()
            .url(url("/api/Plugin/authenticate", "apiKey" to key, "pluginName" to "NovelForge"))
            .post(ByteArray(0).toRequestBody())
            .header("Accept", "application/json")
            .build()
        val json = sendRaw(request)
        val t = json.obj()?.str("token") ?: throw ServerException(ServerException.Reason.UNAUTHORIZED, "The server rejected the API key.")
        token = t
        return t
    }

    override fun authHeaders(): Map<String, String> = mapOf("Authorization" to "Bearer ${ensureToken()}")

    override fun onUnauthorized(): Boolean {
        val had = token != null
        token = null
        return had
    }

    /** One call without the auth headers; maps errors the same way. A 401 here means a bad API key. */
    private fun sendRaw(request: okhttp3.Request): com.google.gson.JsonElement {
        val response = try {
            client.newCall(request).execute()
        } catch (e: javax.net.ssl.SSLException) {
            throw ServerException(ServerException.Reason.NETWORK, "Secure connection failed. Check the server's certificate.", e)
        } catch (e: java.io.IOException) {
            throw ServerException(ServerException.Reason.NETWORK, "Could not reach the server.", e)
        }
        response.use { r ->
            when {
                r.code == 401 || r.code == 403 -> throw ServerException(ServerException.Reason.UNAUTHORIZED, "The server rejected the API key.")
                r.code == 404 -> throw ServerException(ServerException.Reason.NOT_FOUND, "Not found on the server. Is this a Kavita server?")
                r.code in 300..399 -> throw ServerException(ServerException.Reason.BAD_RESPONSE, "The server redirected the request. Check the address.")
                r.code >= 500 -> throw ServerException(ServerException.Reason.SERVER_ERROR, "The server had an error (${r.code}).")
                r.code !in 200..299 -> throw ServerException(ServerException.Reason.BAD_RESPONSE, "Unexpected response (${r.code}).")
            }
            val body = try { r.body?.string().orEmpty() } catch (e: java.io.IOException) {
                throw ServerException(ServerException.Reason.NETWORK, "Could not reach the server.", e)
            }
            return try { com.google.gson.JsonParser.parseString(body) } catch (e: com.google.gson.JsonParseException) {
                throw ServerException(ServerException.Reason.BAD_RESPONSE, "The server sent something unexpected. Is this the right address?", e)
            }
        }
    }

    override fun libraries(): List<ServerLibrary> =
        get("/api/Library/libraries").arr()?.mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            ServerLibrary(o.int("id")?.toString() ?: return@mapNotNull null, o.str("name") ?: "Library")
        } ?: throw bad()

    override fun browse(page: Int, libraryId: String?, sort: String?): List<NovelPreview> {
        val sortField = if (sort == SORT_TITLE) 1 else 4 // SortName / LastChapterAdded
        val ascending = sort == SORT_TITLE
        val statements = if (libraryId.isNullOrBlank() || libraryId.toIntOrNull() == null) "[]"
        else """[{"comparison":0,"field":19,"value":"$libraryId"}]""" // Equal, Libraries
        val body = """{"id":0,"name":null,"statements":$statements,"combination":1,""" +
            """"sortOptions":{"sortField":$sortField,"isAscending":$ascending},"limitTo":0}"""
        val arr = post(
            "/api/Series/all-v2", body,
            "PageNumber" to page.coerceAtLeast(1).toString(), "PageSize" to PAGE_SIZE.toString(),
        ).arr() ?: throw bad()
        return arr.mapNotNull { it.obj() }.mapNotNull { seriesPreview(it, it.int("id")) }
    }

    override fun search(query: String): List<NovelPreview> {
        val arr = get("/api/Search/search", "queryString" to query).obj()?.list("series") ?: return emptyList()
        return arr.mapNotNull { it.obj() }.mapNotNull { seriesPreview(it, it.int("seriesId")) }
    }

    private fun seriesPreview(o: JsonObject, id: Int?): NovelPreview? {
        id ?: return null
        return NovelPreview(
            id = novelId(id.toString()),
            title = o.str("name") ?: o.str("localizedName") ?: "Untitled",
            author = "",
            coverUrl = coverUrl(id.toString()),
            description = "",
            source = sourceName,
        )
    }

    private fun coverUrl(seriesId: String) = "$baseUrl/api/Image/series-cover?seriesId=$seriesId"

    override fun novelUrl(seriesId: String) = "$baseUrl/api/Series/$seriesId"

    override fun details(novelUrl: String, novelId: String): Novel {
        val seriesId = lastSegment(novelUrl)
        val series = get("/api/Series/$seriesId").obj() ?: throw bad()
        val meta = get("/api/Series/metadata", "seriesId" to seriesId).obj()
        val volumes = get("/api/Series/volumes", "seriesId" to seriesId).arr() ?: throw bad()
        val chapters = mutableListOf<Chapter>()
        var skipped = 0
        volumes.mapNotNull { it.obj() }.forEach { vol ->
            val volNumber = vol.int("number") ?: vol.str("name")?.toIntOrNull() ?: 0
            vol.list("chapters")?.mapNotNull { it.obj() }?.forEach { ch ->
                val id = ch.int("id") ?: return@forEach
                val formats = ch.list("files")?.mapNotNull { it.obj()?.int("format") } ?: emptyList()
                if (formats.isNotEmpty() && formats.all { it == FORMAT_EPUB || it == FORMAT_PDF }) {
                    skipped++
                    return@forEach
                }
                val num = ch.str("number") ?: ch.str("range") ?: ""
                val loose = num.isBlank() || num == "0" || num == DEFAULT_NUMBER
                val title = ch.str("titleName") ?: when {
                    loose && volNumber > 0 -> "Vol. $volNumber"
                    ch.get("isSpecial")?.asBoolean == true -> ch.str("range") ?: "Special"
                    loose -> "Chapter ${chapters.size + 1}"
                    else -> "Chapter $num"
                }
                chapters += Chapter(
                    id = "${novelId}_$id",
                    number = chapters.size + 1,
                    title = title,
                    url = "$baseUrl/api/Reader/chapter-info?chapterId=$id",
                    chapterNumber = if (loose) null else parseChapterNumber(ch.str("number"))
                        ?: ch.get("minNumber")?.takeIf { it.isJsonPrimitive }
                            ?.let { runCatching { it.asDouble }.getOrNull() }
                            ?.takeIf { it.isFinite() && it > 0.0 },
                    uploadDate = parseServerDate(ch.str("releaseDate"))
                        ?: parseServerDate(ch.str("createdUtc")) ?: parseServerDate(ch.str("created")),
                )
            }
        }
        val author = meta?.list("writers")?.mapNotNull { it.obj()?.str("name") }?.firstOrNull() ?: ""
        val note = if (skipped == 0) "" else
            "\n\n$skipped EPUB/PDF file${if (skipped == 1) " is" else "s are"} not shown here."
        val status = when (meta?.int("publicationStatus")) {
            0 -> "Ongoing"
            1 -> "Hiatus"
            2, 4 -> "Completed"
            3 -> "Cancelled"
            else -> "Unknown"
        }
        return Novel(
            id = novelId,
            title = series.str("name") ?: series.str("localizedName") ?: "Untitled",
            author = author,
            coverUrl = coverUrl(seriesId),
            description = ((meta?.str("summary") ?: "") + note).trim(),
            source = sourceName,
            status = status,
            chapters = chapters,
            contentType = ContentType.MANGA,
        )
    }

    override fun pages(chapterUrl: String): List<PageRequest> {
        val chapterId = chapterUrl.substringAfter("chapterId=", "").substringBefore('&')
        if (chapterId.isBlank()) throw bad()
        val count = get("/api/Reader/chapter-info", "chapterId" to chapterId).obj()?.int("pages") ?: throw bad()
        val headers = authHeaders()
        return (0 until count).map { PageRequest("$baseUrl/api/Reader/image?chapterId=$chapterId&page=$it", headers) }
    }

    private fun bad() = ServerException(ServerException.Reason.BAD_RESPONSE, "The server sent something unexpected. Is this a Kavita server?")

    private companion object {
        const val FORMAT_EPUB = 3
        const val FORMAT_PDF = 4
        const val DEFAULT_NUMBER = "-100000"
    }
}
