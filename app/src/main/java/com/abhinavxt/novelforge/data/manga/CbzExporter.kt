package com.abhinavxt.novelforge.data.manga

import java.io.File
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One page to write into a CBZ: the file on disk plus its pixel size for ComicInfo.xml. */
data class CbzPage(val file: File, val width: Int, val height: Int)

/** Outcome of [writeCbz]: how many pages were written and which source files were missing. */
data class CbzWriteResult(val written: Int, val missing: List<String>)

private val UNSAFE_NAME = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")

/** Max length of the file name stem, leaving room for " (2)" and ".cbz" under the 255-byte limit. */
private const val MAX_STEM = 120

/** "<Series> - <chapter title>.cbz" with path-hostile characters removed. */
fun cbzFileName(series: String, chapterTitle: String): String {
    fun clean(s: String) = s.replace(UNSAFE_NAME, " ").replace(Regex("\\s+"), " ").trim().trim('.')
    val s = clean(series)
    val t = clean(chapterTitle)
    val stem = when {
        s.isNotEmpty() && t.isNotEmpty() -> "$s - $t"
        s.isNotEmpty() -> s
        t.isNotEmpty() -> t
        else -> "Chapter"
    }.take(MAX_STEM).trim().trim('.').ifEmpty { "Chapter" }
    return "$stem.cbz"
}

/** [name] if unused, else "stem (2).cbz", "stem (3).cbz"... against [taken] (case-insensitive). */
fun dedupeCbzName(name: String, taken: Set<String>): String {
    val lower = taken.mapTo(HashSet()) { it.lowercase() }
    if (name.lowercase() !in lower) return name
    val stem = name.removeSuffix(".cbz")
    var n = 2
    while ("$stem ($n).cbz".lowercase() in lower) n++
    return "$stem ($n).cbz"
}

/** Zip entry name for page [index] (0-based) of [count]: zero-padded, extension from [fileName]. */
fun cbzEntryName(index: Int, count: Int, fileName: String): String {
    val digits = maxOf(3, count.toString().length)
    val ext = fileName.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }
    return (index + 1).toString().padStart(digits, '0') + "." + ext
}

/**
 * A chapter can be exported when it has page rows whose first file exists, and it is either an
 * imported (`local_`) comic's chapter or a downloaded one. Reader-cache chapters never are.
 */
fun eligibleForCbz(
    isLocalBook: Boolean,
    isDownloaded: Boolean,
    isTemporary: Boolean,
    hasPageRows: Boolean,
    firstPageExists: Boolean
): Boolean = !isTemporary && hasPageRows && firstPageExists && (isLocalBook || isDownloaded)

/**
 * Writes [pages] to [out] as a CBZ: images STORED as 001.jpg..., then ComicInfo.xml. Pages whose
 * file is missing are skipped (reported in the result); entry numbers and ComicInfo cover only the
 * pages written. [comicInfo] receives the written pages' sizes and returns the XML.
 */
fun writeCbz(
    out: OutputStream,
    pages: List<CbzPage>,
    comicInfo: (List<Pair<Int, Int>>) -> String
): CbzWriteResult {
    val present = pages.filter { it.file.isFile }
    val missing = pages.filter { !it.file.isFile }.map { it.file.name }
    val zip = ZipOutputStream(out)
    for ((i, page) in present.withIndex()) {
        val crc = CRC32()
        page.file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
            }
        }
        val size = page.file.length()
        val entry = ZipEntry(cbzEntryName(i, present.size, page.file.name)).apply {
            method = ZipEntry.STORED
            this.size = size
            compressedSize = size
            this.crc = crc.value
        }
        zip.putNextEntry(entry)
        page.file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }
    val xml = comicInfo(present.map { it.width to it.height }).toByteArray(Charsets.UTF_8)
    zip.putNextEntry(ZipEntry("ComicInfo.xml"))
    zip.write(xml)
    zip.closeEntry()
    zip.finish()
    return CbzWriteResult(present.size, missing)
}
