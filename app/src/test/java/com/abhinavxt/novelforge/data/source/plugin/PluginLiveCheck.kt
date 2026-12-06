package com.abhinavxt.novelforge.data.source.plugin

import android.app.Application
import com.abhinavxt.novelforge.data.model.NovelPreview
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Developer tool: runs ONE plugin file against the live site through the same
 * runtime the app uses (Rhino, JsPluginSource, the fetch/parseHtml host functions),
 * and prints popular -> search -> details -> chapters -> pages -> image check.
 *
 *     ./gradlew :app:testDebugUnitTest --tests '*PluginLiveCheck*' -DpluginLive=/abs/plugin.js [-DpluginQuery=solo] -i
 *
 * Skipped unless `pluginLive` (system property or env) names a plugin file.
 * Like LivePluginCheck it has no Cloudflare solver, so challenged sites fail here
 * but may work on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginLiveCheck {

    private fun setting(name: String): String? =
        (System.getProperty(name) ?: System.getenv(name))?.takeIf { it.isNotBlank() }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val http = PluginHttp { request ->
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (k, v) -> builder.header(k, v) }
        if (request.headers.keys.none { it.equals("User-Agent", true) }) builder.header("User-Agent", DEFAULT_USER_AGENT)
        val body = if (request.method == "GET" || request.method == "HEAD") null else {
            val type = request.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.toMediaTypeOrNull()
            (request.body ?: "").toRequestBody(type)
        }
        builder.method(request.method, body)
        client.newCall(builder.build()).execute().use { r ->
            PluginResponse(
                r.code, r.request.url.toString(), r.body?.string() ?: "",
                r.headers.names().associate { it.lowercase() to r.headers.values(it).joinToString(", ") },
            )
        }
    }

    private class StepFailed(message: String) : AssertionError(message)

    /** Errors the plugin source logged (it swallows exceptions and returns empty). */
    private fun loggedErrors(): String =
        ShadowLog.getLogs().filter { it.type >= android.util.Log.WARN }
            .joinToString("; ") { it.msg }.take(800)

    private fun <T> step(name: String, block: () -> T?): T {
        val t0 = System.nanoTime()
        val result = try {
            block()
        } catch (e: Throwable) {
            throw StepFailed("[$name] threw ${e::class.simpleName}: ${e.message}")
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        val empty = result == null || (result is Collection<*> && result.isEmpty())
        if (empty) {
            val logged = loggedErrors()
            throw StepFailed("[$name] returned nothing after ${ms} ms" + if (logged.isNotEmpty()) "; plugin log: $logged" else "")
        }
        println("  ($name: $ms ms)")
        return result!!
    }

    private fun listing(items: List<NovelPreview>) {
        println("  ${items.size} results")
        items.take(3).forEach { println("    - ${it.title}  [${it.id}]") }
    }

    @Test
    fun `plugin works against the live site`() {
        val path = setting("pluginLive")
        assumeTrue("set -DpluginLive=/abs/plugin.js to run", path != null)
        val file = File(path!!)
        if (!file.isFile) throw StepFailed("pluginLive does not point to a file: $path")
        val query = setting("pluginQuery") ?: "solo"
        val script = file.readText()

        val info = step("load") { JsPlugin.load(script, file.name, http).info }
        val installed = InstalledPlugin(info.id, info.name, info.version, info.site, info.lang, null, null)
        val source = JsPluginSource(installed, file, http, MemoryPluginPrefStore())
        println("\n=== ${info.name} ${info.version} (${info.id}) ${info.site} ===")

        println("popular(1)")
        val popular = step("popular") { runBlocking { source.getPopular(1) } }
        listing(popular)

        println("search(\"$query\")")
        val searched = runCatching { runBlocking { source.search(query) } }.getOrDefault(emptyList())
        if (searched.isEmpty()) println("  no results (falling back to popular for details); plugin log: ${loggedErrors()}")
        else listing(searched)
        // Details of the first search result (or popular if search is empty). Titles can legitimately have
        // no chapters (licensed, wrong language), so up to 5 candidates are tried before failing.
        val candidates = (searched.ifEmpty { popular }).take(5)
        var novel: com.abhinavxt.novelforge.data.model.Novel? = null
        for (candidate in candidates) {
            val novelUrl = source.novelUrlFromId(candidate.id)
            println("details of \"${candidate.title}\" ($novelUrl)")
            val d = step("details") { runBlocking { source.getNovelDetails(novelUrl) } }
            println("  title=${d.title} author=${d.author} status=${d.status} type=${d.contentType}")
            println("  chapters: ${d.chapters.size}")
            if (d.chapters.isNotEmpty()) { novel = d; break }
            println("  no chapters, trying the next result")
        }
        if (novel == null) throw StepFailed("[chapters] none of the first ${candidates.size} titles had chapters; plugin log: ${loggedErrors()}")
        val chapters = novel.chapters
        println("  first: ${chapters.first().title}  ${chapters.first().url}")
        println("  last:  ${chapters.last().title}  ${chapters.last().url}")

        if (!source.isManga) {
            // Novel plugin: check the chapter text instead of page images.
            for ((label, chapter) in listOf("first" to chapters.first(), "last" to chapters.last())) {
                val text = step("text($label chapter)") { runBlocking { source.getChapterContent(chapter.url) } }
                val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
                println("text of $label chapter: ${text.length} chars, $words words; starts: ${text.take(80).replace('\n', ' ')}")
                if (words < 50) throw StepFailed("[text($label chapter)] only $words words; plugin log: ${loggedErrors()}")
            }
            println("OK: ${info.id}\n")
            return
        }

        var firstImage: com.abhinavxt.novelforge.data.source.PageRequest? = null
        for ((label, chapter) in listOf("first" to chapters.first(), "last" to chapters.last())) {
            val pages = step("pages($label chapter)") { runBlocking { source.getChapterPages(chapter.url) } }
            println("pages of $label chapter: ${pages.size}; first=${pages.first().url}")
            if (firstImage == null) firstImage = pages.first()
        }

        val img = firstImage!!
        println("image check: ${img.url}")
        val t0 = System.nanoTime()
        val req = Request.Builder().url(img.url).apply {
            img.headers.forEach { (k, v) -> header(k, v) }
            if (img.headers.keys.none { it.equals("User-Agent", true) }) header("User-Agent", DEFAULT_USER_AGENT)
        }.build()
        val (status, type, bytes) = try {
            client.newCall(req).execute().use { Triple(it.code, it.header("Content-Type"), it.body?.bytes()?.size ?: 0) }
        } catch (e: Throwable) {
            throw StepFailed("[image] request failed: ${e.message}")
        }
        println("  status=$status content-type=$type bytes=$bytes (${(System.nanoTime() - t0) / 1_000_000} ms)")
        if (status !in 200..299) throw StepFailed("[image] HTTP $status for ${img.url} with plugin headers ${img.headers.keys}")
        if (type?.startsWith("image/") != true) throw StepFailed("[image] content-type is $type, not an image")
        if (bytes == 0) throw StepFailed("[image] empty body")
        println("OK: ${info.id}\n")
    }
}
