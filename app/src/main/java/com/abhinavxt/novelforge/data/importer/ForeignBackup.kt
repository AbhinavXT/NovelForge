package com.abhinavxt.novelforge.data.importer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

enum class ForeignApp { MIHON, KOTATSU, LNREADER }

/** Backup of another reader app, reduced to what NovelForge can import. Pure data, no Android types. */
data class ForeignBackup(
    val app: ForeignApp,
    val entries: List<ForeignEntry>,
    val categories: List<String>,
    /** Titles the other app knew about that were not in its library (history only); counted, never imported. */
    val skippedNonLibrary: Int
)

data class ForeignEntry(
    val title: String,
    val author: String?,
    val cover: String?,
    val description: String?,
    val sourceName: String?,
    val sourceHost: String?,
    val pluginIdHint: String?,
    /** Relative or absolute, as the other app stored it. */
    val url: String,
    val categories: List<String>,
    /** May be empty (Kotatsu). */
    val chapters: List<ForeignChapter>,
    /** Kotatsu only, 0..1, approximate. */
    val progressPercent: Float?,
    val lastReadAt: Long?,
    val addedAt: Long?,
    val isComic: Boolean
)

data class ForeignChapter(
    val url: String?,
    val name: String?,
    val number: Float?,
    val read: Boolean,
    val bookmark: Boolean,
    val lastPage: Int?
)

/** The file is not readable as a backup; the message is safe to show to the user. */
class ImportFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

const val NOT_A_BACKUP_MESSAGE = "Not a backup NovelForge can read"

/** Cap on decompressed size, stops zip/gzip bombs. */
const val MAX_DECOMPRESSED_BYTES = 200L * 1024 * 1024

/** Reads [input] fully, throwing [ImportFormatException] once more than [limit] bytes come out. */
internal fun readCapped(input: InputStream, limit: Long = MAX_DECOMPRESSED_BYTES): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > limit) throw ImportFormatException("The backup is too large to import")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Streams [input] to [file], throwing [ImportFormatException] once more than [limit] bytes arrive. */
fun copyCapped(input: InputStream, file: File, limit: Long = MAX_DECOMPRESSED_BYTES) {
    file.outputStream().use { out -> copyCapped(input, out, limit) }
}

private fun copyCapped(input: InputStream, out: OutputStream, limit: Long) {
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > limit) throw ImportFormatException("The backup is too large to import")
        out.write(buf, 0, n)
    }
}

private fun isGzip(b: ByteArray) = b.size >= 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()
private fun isZip(b: ByteArray) = b.size >= 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()

/** Entry name -> bytes of a zip, total capped. */
internal fun readZipEntries(bytes: ByteArray, limit: Long = MAX_DECOMPRESSED_BYTES): Map<String, ByteArray> =
    readZipEntries(ByteArrayInputStream(bytes), limit)

internal fun readZipEntries(input: InputStream, limit: Long = MAX_DECOMPRESSED_BYTES): Map<String, ByteArray> {
    val result = LinkedHashMap<String, ByteArray>()
    var total = 0L
    try {
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                val data = readCapped(zip, limit - total)
                total += data.size
                result[e.name] = data
            }
        }
    } catch (e: ImportFormatException) {
        throw e
    } catch (e: Exception) {
        throw ImportFormatException("The backup file is damaged", e)
    }
    return result
}

/**
 * Which app wrote [bytes] (the whole file), or null when it is not a recognised backup.
 * gzip -> Mihon/Tachiyomi; zip with `favourites`/`index` -> Kotatsu; zip with `Version.json` -> LNReader.
 */
fun detectFormat(bytes: ByteArray): ForeignApp? {
    if (isGzip(bytes)) return ForeignApp.MIHON
    if (!isZip(bytes)) return null
    val names = try {
        val list = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                list += e.name
            }
        }
        list
    } catch (e: Exception) {
        return null
    }
    return detectFromEntryNames(names)
}

internal fun detectFromEntryNames(names: Collection<String>): ForeignApp? {
    val base = names.map { it.substringAfterLast('/').removeSuffix(".json") }.toSet()
    return when {
        "Version" in base || names.any { it.startsWith("NovelAndChapters/") } -> ForeignApp.LNREADER
        "favourites" in base || "index" in base -> ForeignApp.KOTATSU
        else -> null
    }
}

/** Entry point for the importer: detect, parse, and turn every failure into [ImportFormatException]. */
fun parseForeignBackup(bytes: ByteArray): ForeignBackup {
    return try {
        when (detectFormat(bytes) ?: throw ImportFormatException(NOT_A_BACKUP_MESSAGE)) {
            ForeignApp.MIHON -> MihonBackup.parse(bytes)
            ForeignApp.KOTATSU -> KotatsuBackup.parse(bytes)
            ForeignApp.LNREADER -> LnReaderBackup.parse(bytes)
        }
    } catch (e: ImportFormatException) {
        throw e
    } catch (e: Exception) {
        throw ImportFormatException("The backup file is damaged", e)
    }
}

/**
 * Parses a backup straight from [file] (the cache copy), reading it once and without holding the
 * compressed bytes next to the decompressed ones.
 */
fun parseForeignBackup(file: File): ForeignBackup {
    return try {
        val head = ByteArray(4)
        val n = file.inputStream().use { it.read(head) }
        val first = head.copyOf(maxOf(n, 0))
        when {
            isGzip(first) -> MihonBackup.decode(
                try {
                    GZIPInputStream(file.inputStream().buffered()).use { readCapped(it) }
                } catch (e: ImportFormatException) {
                    throw e
                } catch (e: Exception) {
                    throw ImportFormatException("The backup file is damaged", e)
                }
            )
            isZip(first) -> {
                val files = file.inputStream().buffered().use { readZipEntries(it) }
                when (detectFromEntryNames(files.keys)) {
                    ForeignApp.LNREADER -> LnReaderBackup.decode(files)
                    ForeignApp.KOTATSU -> KotatsuBackup.decode(files)
                    else -> throw ImportFormatException(NOT_A_BACKUP_MESSAGE)
                }
            }
            else -> throw ImportFormatException(NOT_A_BACKUP_MESSAGE)
        }
    } catch (e: ImportFormatException) {
        throw e
    } catch (e: Exception) {
        throw ImportFormatException("The backup file is damaged", e)
    }
}

internal fun gunzipCapped(bytes: ByteArray): ByteArray = try {
    GZIPInputStream(ByteArrayInputStream(bytes)).use { readCapped(it) }
} catch (e: ImportFormatException) {
    throw e
} catch (e: Exception) {
    throw ImportFormatException("The backup file is damaged", e)
}
