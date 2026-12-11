package com.abhinavxt.novelforge.data.export

import com.abhinavxt.novelforge.data.database.HighlightWithBook
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant

sealed interface ReadwiseResult {
    data class Ok(val sent: Int) : ReadwiseResult
    data class Failed(val message: String) : ReadwiseResult
}

/** Sends highlights to the user's own Readwise account. The token is only ever put in the Authorization header. */
class ReadwiseClient(
    private val client: OkHttpClient,
    private val baseUrl: String = "https://readwise.io",
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {

    suspend fun checkToken(token: String): ReadwiseResult = call(token, 0) {
        Request.Builder().url("$baseUrl/api/v2/auth/").header("Authorization", "Token $token").get().build()
    }

    suspend fun send(token: String, items: List<HighlightWithBook>): ReadwiseResult {
        var sent = 0
        for (batch in items.chunked(BATCH)) {
            val r = call(token, batch.size) {
                Request.Builder().url("$baseUrl/api/v2/highlights/").header("Authorization", "Token $token")
                    .post(payload(batch).toRequestBody("application/json".toMediaType())).build()
            }
            if (r is ReadwiseResult.Failed) {
                return if (sent == 0) r else ReadwiseResult.Failed("Sent $sent of ${items.size}, then: ${r.message}")
            }
            sent += batch.size
        }
        return ReadwiseResult.Ok(items.size)
    }

    private suspend fun call(token: String, count: Int, build: () -> Request): ReadwiseResult {
        if (token.isBlank()) return ReadwiseResult.Failed("Add your Readwise token in Settings first.")
        var retried = false
        while (true) {
            val (code, retryAfter) = try {
                withContext(Dispatchers.IO) {
                    client.newCall(build()).execute().use { it.code to it.header("Retry-After")?.toLongOrNull() }
                }
            } catch (e: IOException) {
                return ReadwiseResult.Failed("Could not reach Readwise. Check your connection and try again.")
            }
            when {
                code in 200..299 -> return ReadwiseResult.Ok(count)
                code == 401 || code == 403 -> return ReadwiseResult.Failed("Readwise rejected the token. Check it in Settings.")
                code == 429 && !retried -> {
                    retried = true
                    wait((retryAfter ?: 5).coerceIn(1, 60) * 1000)
                }
                code == 429 -> return ReadwiseResult.Failed("Readwise is rate limiting requests. Try again in a minute.")
                else -> return ReadwiseResult.Failed("Readwise returned an error ($code).")
            }
        }
    }

    companion object {
        const val BATCH = 100

        fun payload(batch: List<HighlightWithBook>): String {
            val arr = JsonArray()
            for (item in batch) {
                val h = item.highlight
                arr.add(JsonObject().apply {
                    addProperty("text", h.selectedText.trim().take(8191))
                    addProperty("title", item.novelTitle.take(511))
                    if (item.novelAuthor.isNotBlank()) addProperty("author", item.novelAuthor.take(1024))
                    addProperty("source_type", "novelforge")
                    addProperty("category", "books")
                    if (!h.note.isNullOrBlank()) addProperty("note", h.note.take(8191))
                    addProperty("location", h.chapterNumber)
                    addProperty("location_type", "order")
                    if (h.createdAt > 0) addProperty("highlighted_at", Instant.ofEpochMilli(h.createdAt).toString())
                })
            }
            return JsonObject().apply { add("highlights", arr) }.toString()
        }
    }
}
