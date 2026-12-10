package com.abhinavxt.novelforge.data.recs

import com.google.gson.Gson
import java.io.File
import java.security.MessageDigest

/** "More like this" results remembered per book as small JSON files in [dir] (the app cache dir, so clearing it just loses them). */
class MoreLikeCache(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    private class Entry(val savedAt: Long, val items: List<RecCandidate>)

    private val gson = Gson()

    private fun file(novelId: String) =
        File(dir, MessageDigest.getInstance("SHA-1").digest(novelId.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")

    /** Items saved less than [TTL_MS] ago, or null (missing, stale or unreadable). */
    fun read(novelId: String): List<RecCandidate>? = try {
        gson.fromJson(file(novelId).readText(), Entry::class.java)?.takeIf { now() - it.savedAt in 0 until TTL_MS }?.items
    } catch (e: Exception) {
        null
    }

    /** Replaces the entry; keeps at most [MAX_FILES] files, oldest removed first. Failures are ignored (it is only a cache). */
    fun write(novelId: String, items: List<RecCandidate>) {
        try {
            dir.mkdirs()
            val f = file(novelId)
            f.writeText(gson.toJson(Entry(now(), items)))
            f.setLastModified(now())
            dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(MAX_FILES)?.forEach { it.delete() }
        } catch (e: Exception) {
        }
    }

    companion object {
        const val TTL_MS = 7 * 24 * 3_600_000L
        const val MAX_FILES = 200
    }
}

/** Same exclusions as [Recommender.rank]: owned/liked books (ids, merge members, title keys), dismissals, adult/genre/language rules, plus the book itself. */
fun excludeKnown(items: List<RecCandidate>, input: RecInput, selfId: String): List<RecCandidate> {
    val ids = input.books.map { it.id }.toSet() + input.members.map { it.memberId } + selfId
    val keys = (input.books.map { Recommender.dismissalKey(it.contentType, it.title) } +
        input.members.map { Recommender.dismissalKey(it.contentType, it.title) }).toSet() + input.dismissedKeys
    return items.filter { it.id !in ids && Recommender.dismissalKey(it.contentType, it.title) !in keys && Recommender.passesFilters(it, input) }
}
