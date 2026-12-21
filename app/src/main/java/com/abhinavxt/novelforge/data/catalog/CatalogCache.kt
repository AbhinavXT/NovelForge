package com.abhinavxt.novelforge.data.catalog

import com.google.gson.Gson
import java.io.File
import java.security.MessageDigest

/** JSON files under one directory. Keys are hashed into file names; the oldest files go past [maxFiles]. */
class CatalogCache(
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxFiles: Int = 500,
) {
    private data class Stored(val savedAt: Long, val payload: String)
    private val gson = Gson()

    private fun file(key: String) = File(dir, MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")

    /** The payload when it is younger than [ttlMs]; with [allowStale] whatever is stored. */
    fun get(key: String, ttlMs: Long, allowStale: Boolean = false): String? = try {
        val f = file(key)
        if (!f.exists()) null else {
            val s = gson.fromJson(f.readText(), Stored::class.java)
            if (s?.payload == null) null
            else if (allowStale || now() - s.savedAt <= ttlMs) s.payload else null
        }
    } catch (_: Exception) {
        null
    }

    fun put(key: String, payload: String) {
        try {
            dir.mkdirs()
            val f = file(key)
            f.writeText(gson.toJson(Stored(now(), payload)))
            f.setLastModified(now())
            prune()
        } catch (_: Exception) {
        }
    }

    /** Deletes one entry, e.g. when its payload turned out to be unreadable. */
    fun remove(key: String) {
        try { file(key).delete() } catch (_: Exception) {}
    }

    /** Every stored payload, whatever its age; unreadable files are skipped. */
    fun allPayloads(): List<String> = dir.listFiles()?.filter { it.isFile }?.mapNotNull {
        try { gson.fromJson(it.readText(), Stored::class.java)?.payload } catch (_: Exception) { null }
    }.orEmpty()

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun prune() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }.take(files.size - maxFiles).forEach { it.delete() }
    }

    companion object {
        const val CHART_TTL_MS = 6L * 60 * 60 * 1000
        const val ALT_TTL_MS = 30L * 24 * 60 * 60 * 1000
    }
}
