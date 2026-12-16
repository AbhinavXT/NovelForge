package com.abhinavxt.novelforge.data.server

import com.abhinavxt.novelforge.data.database.ContentType
import com.abhinavxt.novelforge.data.model.Chapter
import com.abhinavxt.novelforge.data.model.Novel
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.source.PageRequest
import com.google.gson.JsonObject
import okhttp3.Credentials
import okhttp3.OkHttpClient

/**
 * Komga REST (`/api/v1`). An empty [username] means [secret] is an API key (`X-API-Key`),
 * otherwise HTTP Basic.
 */
class KomgaApi(
    baseUrl: String,
    sourceId: String,
    sourceName: String,
    private val username: String,
    private val secret: () -> String?,
    client: OkHttpClient = defaultClient,
) : ServerApi(client, baseUrl, sourceId, sourceName) {

    override fun authHeaders(): Map<String, String> {
        val s = secret() ?: throw ServerException(ServerException.Reason.UNAUTHORIZED, "No credentials are stored for this server.")
        return if (username.isBlank()) mapOf("X-API-Key" to s)
        else mapOf("Authorization" to Credentials.basic(username, s, Charsets.UTF_8))
    }

    override fun libraries(): List<ServerLibrary> =
        get("/api/v1/libraries").arr()?.mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            ServerLibrary(o.str("id") ?: return@mapNotNull null, o.str("name") ?: "Library")
        } ?: throw bad()

    override fun browse(page: Int, libraryId: String?, sort: String?): List<NovelPreview> =
        seriesPage(page, libraryId, null, sort)

    override fun search(query: String): List<NovelPreview> = seriesPage(1, null, query, SORT_TITLE)

    private fun seriesPage(page: Int, libraryId: String?, query: String?, sort: String?): List<NovelPreview> {
        val params = mutableListOf(
            "page" to (page - 1).coerceAtLeast(0).toString(),
            "size" to PAGE_SIZE.toString(),
            "sort" to if (sort == SORT_TITLE) "metadata.titleSort,asc" else "lastModified,desc",
        )
        if (!libraryId.isNullOrBlank()) params += "library_id" to libraryId
        if (!query.isNullOrBlank()) params += "search" to query
        val content = get("/api/v1/series", *params.toTypedArray()).obj()?.list("content") ?: throw bad()
        return content.mapNotNull { it.obj() }.mapNotNull { previewOf(it) }
    }

    private fun previewOf(o: JsonObject): NovelPreview? {
        val id = o.str("id") ?: return null
        val meta = o.child("metadata")
        val books = o.child("booksMetadata")
        return NovelPreview(
            id = novelId(id),
            title = meta?.str("title") ?: o.str("name") ?: "Untitled",
            author = authorOf(books),
            coverUrl = "$baseUrl/api/v1/series/$id/thumbnail",
            description = meta?.str("summary") ?: books?.str("summary") ?: "",
            source = sourceName,
            status = meta?.str("status"),
            chapterCount = o.int("booksCount"),
            genres = meta?.list("genres")?.mapNotNull { g -> g.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() } }.orEmpty(),
        )
    }

    private fun authorOf(books: JsonObject?): String {
        val authors = books?.list("authors")?.mapNotNull { it.obj() } ?: return ""
        val writer = authors.firstOrNull { it.str("role")?.equals("writer", true) == true } ?: authors.firstOrNull()
        return writer?.str("name") ?: ""
    }

    override fun novelUrl(seriesId: String) = "$baseUrl/api/v1/series/$seriesId"

    override fun details(novelUrl: String, novelId: String): Novel {
        val seriesId = lastSegment(novelUrl)
        val series = get("/api/v1/series/$seriesId").obj() ?: throw bad()
        val preview = previewOf(series) ?: throw bad()
        val booksJson = get(
            "/api/v1/series/$seriesId/books",
            "unpaged" to "true", "sort" to "metadata.numberSort,asc",
        )
        // Unpaged answers are a bare array on some versions and a page object on others.
        val books = (booksJson.arr() ?: booksJson.obj()?.list("content") ?: throw bad()).mapNotNull { it.obj() }
        val (comics, other) = books.partition { b ->
            val profile = b.child("media")?.str("mediaProfile")
            profile == null || profile == "DIVINA"
        }
        val chapters = comics.mapIndexed { i, b ->
            val bookId = b.str("id") ?: ""
            val meta = b.child("metadata")
            Chapter(
                id = "${novelId}_$bookId",
                number = i + 1,
                title = b.child("metadata")?.str("title") ?: b.str("name") ?: "Book ${i + 1}",
                url = "$baseUrl/api/v1/books/$bookId",
                chapterNumber = parseChapterNumber(meta?.str("number")),
                uploadDate = parseServerDate(meta?.str("releaseDate")) ?: parseServerDate(b.str("created")),
            )
        }
        val note = if (other.isEmpty()) "" else {
            val n = other.size
            "\n\n$n EPUB/PDF book${if (n == 1) " is" else "s are"} not shown here; ${if (n == 1) "it is" else "they are"} available through the OPDS catalog."
        }
        val status = when (series.child("metadata")?.str("status")?.uppercase()) {
            "ENDED" -> "Completed"
            "ONGOING" -> "Ongoing"
            "HIATUS" -> "Hiatus"
            "ABANDONED" -> "Cancelled"
            else -> "Unknown"
        }
        return Novel(
            id = novelId,
            title = preview.title,
            author = preview.author,
            coverUrl = preview.coverUrl,
            description = (preview.description + note).trim(),
            source = sourceName,
            status = status,
            chapters = chapters,
            contentType = ContentType.MANGA,
        )
    }

    override fun pages(chapterUrl: String): List<PageRequest> {
        val bookId = lastSegment(chapterUrl)
        val list = get("/api/v1/books/$bookId/pages").arr() ?: throw bad()
        val headers = authHeaders()
        return list.mapNotNull { it.obj()?.int("number") }.sorted()
            .map { PageRequest("$baseUrl/api/v1/books/$bookId/pages/$it", headers) }
    }

    private fun bad() = ServerException(ServerException.Reason.BAD_RESPONSE, "The server sent something unexpected. Is this a Komga server?")
}

/** Parses a positive finite chapter/book number such as "12" or "1.5"; null for blank, junk, sentinels (<= 0). */
internal fun parseChapterNumber(raw: String?): Double? =
    raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

/**
 * Parses "yyyy-MM-dd" (UTC midnight) or an ISO date-time (zone-less values read as UTC) to epoch ms.
 * Returns null for blank/unparseable values and for sentinel dates before 1970 (Kavita's 0001-01-01).
 */
internal fun parseServerDate(raw: String?): Long? {
    val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val ms = runCatching {
        if (s.length <= 10) java.time.LocalDate.parse(s).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        else runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrElse {
            java.time.LocalDateTime.parse(s).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        }
    }.getOrNull() ?: return null
    return ms.takeIf { it > 0L }
}
