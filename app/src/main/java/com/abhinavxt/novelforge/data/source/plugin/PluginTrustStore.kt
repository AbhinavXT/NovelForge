package com.abhinavxt.novelforge.data.source.plugin

// Source plugins - trust records for third-party code.
//
// A plugin from a custom repository or a raw .js file never runs until the
// user approves it. The approval is stored in filesDir/plugins/trust.json:
//     { "<pluginId>": { "origin": "...", "sha256": "...", "approvedAt": 123 } }
// origin is the repository index URL, or FILE_ORIGIN for a file install.
// Bundled plugins and plugins from the official repository are trusted
// implicitly and have no record.

import com.abhinavxt.novelforge.util.Logger
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.IOException

data class TrustRecord(
    val origin: String,
    /** Hash of the script that was approved (for repository origins: the latest approved version). */
    val sha256: String?,
    val approvedAt: Long,
)

/** Reads and writes trust.json. Writes are atomic; a missing or unreadable file means "nothing trusted". */
class PluginTrustStore(private val file: File) {

    private val gson = Gson()
    private val lock = Any()
    private var cache: Map<String, TrustRecord>? = null

    private fun load(): Map<String, TrustRecord> = cache ?: run {
        val loaded: Map<String, TrustRecord> = try {
            if (!file.exists()) emptyMap()
            else gson.fromJson<Map<String, TrustRecord?>>(
                file.readText(), object : TypeToken<Map<String, TrustRecord?>>() {}.type,
            ).orEmpty().mapNotNull { (k, v) -> if (v?.origin != null) k to v else null }.toMap()
        } catch (e: Exception) {
            Logger.e("PluginTrustStore", "trust.json unreadable, trusting nothing: ${e.message}")
            emptyMap()
        }
        cache = loaded
        loaded
    }

    fun get(pluginId: String): TrustRecord? = synchronized(lock) { load()[pluginId] }

    fun all(): Map<String, TrustRecord> = synchronized(lock) { load() }

    fun put(pluginId: String, record: TrustRecord) = synchronized(lock) {
        save(load() + (pluginId to record))
    }

    fun remove(pluginId: String) = synchronized(lock) {
        if (pluginId in load()) save(load() - pluginId)
    }

    /** Puts [record] back, or removes the entry when [record] is null (rollback). */
    fun restore(pluginId: String, record: TrustRecord?) {
        if (record == null) remove(pluginId) else put(pluginId, record)
    }

    private fun save(updated: Map<String, TrustRecord>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(gson.toJson(updated))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("Could not write ${file.name}")
        }
        cache = updated
    }

    companion object {
        /** Origin recorded for plugins installed from a local .js file. */
        const val FILE_ORIGIN = "file"
    }
}

/** What a script file looked like when its hash was last computed. */
data class ScriptFingerprint(val size: Long, val mtime: Long, val sha256: String)

/**
 * Remembers (size, lastModified, sha256) per script file in script_hashes.json so a cold start
 * only re-hashes a script whose size or mtime changed. A cache entry is only a shortcut for
 * reading the file again; the hash it holds is still compared to the one recorded at install.
 */
class ScriptHashCache(private val file: File) {

    private val gson = Gson()
    private val lock = Any()
    private var cache: Map<String, ScriptFingerprint>? = null

    private fun load(): Map<String, ScriptFingerprint> = cache ?: run {
        val loaded: Map<String, ScriptFingerprint> = try {
            if (!file.exists()) emptyMap()
            else gson.fromJson<Map<String, ScriptFingerprint?>>(
                file.readText(), object : TypeToken<Map<String, ScriptFingerprint?>>() {}.type,
            ).orEmpty().mapNotNull { (k, v) -> if (v?.sha256 != null) k to v else null }.toMap()
        } catch (e: Exception) {
            Logger.e("ScriptHashCache", "script_hashes.json unreadable, rehashing everything: ${e.message}")
            emptyMap()
        }
        cache = loaded
        loaded
    }

    fun get(name: String): ScriptFingerprint? = synchronized(lock) { load()[name] }

    fun put(name: String, fp: ScriptFingerprint) = synchronized(lock) { save(load() + (name to fp)) }

    fun remove(name: String) = synchronized(lock) { if (name in load()) save(load() - name) }

    private fun save(updated: Map<String, ScriptFingerprint>) {
        cache = updated
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(gson.toJson(updated))
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (e: Exception) {
            // Only a cache: the worst case is hashing again next start.
            Logger.e("ScriptHashCache", "could not write ${file.name}: ${e.message}")
        }
    }
}
