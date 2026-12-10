package com.abhinavxt.novelforge.data.manga

import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** One entry of a sequentially read archive. [open] is only valid until the next [EntrySource.next]. */
internal class ArchiveItem(
    val name: String,
    val isDirectory: Boolean,
    val encrypted: Boolean,
    /** False for symlinks, hardlinks and devices; those are never extracted. */
    val isRegular: Boolean = true,
    val open: () -> InputStream
)

/** A forward-only list of archive entries (RAR, 7z, ...). Implemented over libarchive; faked in tests. */
internal interface EntrySource : Closeable {
    /** The next entry, or null at the end of the archive. */
    fun next(): ArchiveItem?
}

class PasswordProtectedArchiveException : IOException("Password-protected archives aren't supported.")

class TooManyEntriesException(limit: Int) : IOException("This archive has too many files (limit $limit).")

internal object MangaLimits {
    const val MAX_ENTRY_BYTES = 64L * 1024 * 1024
}

/** Copies at most [maxBytes] from [input] and counts every byte against [budget]. */
internal fun copyLimited(
    input: InputStream,
    out: OutputStream,
    digest: MessageDigest?,
    budget: ByteBudget,
    maxBytes: Long = MangaLimits.MAX_ENTRY_BYTES,
    checkCancelled: () -> Unit = {}
) {
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        checkCancelled()
        val n = input.read(buf)
        if (n < 0) break
        total += n
        budget.consume(n.toLong())
        if (total > maxBytes) throw IOException("A page is larger than the 64 MB limit")
        digest?.update(buf, 0, n)
        out.write(buf, 0, n)
    }
}

/** An entry written to disk by [ArchiveExtractor]; [name] is its normalised archive path. */
internal class ExtractedEntry(val name: String, val file: File)

/**
 * Turns a forward-only [EntrySource] into files on disk, keeping only what the
 * importer needs (pages and ComicInfo.xml) and applying the same safety rules
 * as the ZIP path: [ComicLayout.safePath] names, an entry-count limit, and a
 * per-entry and total byte limit. Files get generated names; archive names are
 * never used as paths.
 */
internal object ArchiveExtractor {
    fun extract(
        source: EntrySource,
        dir: File,
        budget: ByteBudget,
        maxEntries: Int,
        checkCancelled: () -> Unit = {}
    ): List<ExtractedEntry> {
        dir.mkdirs()
        val result = ArrayList<ExtractedEntry>()
        var count = 0
        var index = 0
        while (true) {
            checkCancelled()
            val item = source.next() ?: break
            if (item.isDirectory || !item.isRegular) continue
            if (++count > maxEntries) throw TooManyEntriesException(maxEntries)
            val path = ComicLayout.safePath(item.name) ?: continue
            val isInfo = path.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)
            if (!isInfo && !ComicLayout.isPage(path)) continue
            if (item.encrypted) throw PasswordProtectedArchiveException()
            val out = File(dir, "e${"%05d".format(++index)}")
            try {
                item.open().use { input ->
                    FileOutputStream(out).use { os -> copyLimited(input, os, null, budget, checkCancelled = checkCancelled) }
                }
            } catch (e: Throwable) {
                out.delete()
                throw e
            }
            result.add(ExtractedEntry(path, out))
        }
        return result
    }
}

/** [EntrySource] over libarchive for RAR (4 and 5), 7z, tar and ZIP files. Native; not exercised by JVM tests. */
internal class LibArchiveEntrySource(file: File) : EntrySource {
    private var archive: Long = 0

    init {
        val a = wrap { Archive.readNew() }
        try {
            wrap {
                Archive.readSupportFormatRar(a)
                Archive.readSupportFormatRar5(a)
                Archive.readSupportFormat7zip(a)
                Archive.readSupportFormatZip(a)
                Archive.readSupportFormatTar(a)
                Archive.readOpenFileName(a, file.path.toByteArray(Charsets.UTF_8) + 0, 64 * 1024L)
            }
        } catch (e: Throwable) {
            runCatching { Archive.readFree(a) }
            throw e
        }
        archive = a
    }

    override fun next(): ArchiveItem? {
        if (archive == 0L) throw IOException("Archive closed")
        val entry = wrap { Archive.readNextHeader(archive) }
        if (entry == 0L) return null
        val name = ArchiveEntry.pathnameUtf8(entry)
            ?: ArchiveEntry.pathname(entry)?.toString(Charsets.UTF_8)
            ?: ""
        return ArchiveItem(
            name = name,
            isDirectory = ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFDIR,
            encrypted = ArchiveEntry.isEncrypted(entry) || ArchiveEntry.isDataEncrypted(entry),
            isRegular = isRegularFile(entry),
            open = { DataStream() }
        )
    }

    private fun isRegularFile(entry: Long): Boolean {
        if (ArchiveEntry.hardlinkIsSet(entry) || ArchiveEntry.symlink(entry) != null) return false
        val type = ArchiveEntry.filetype(entry)
        return type == ArchiveEntry.AE_IFREG || type == 0
    }

    override fun close() {
        val a = archive
        if (a == 0L) return
        archive = 0
        runCatching { Archive.readClose(a) }
        runCatching { Archive.readFree(a) }
    }

    private inner class DataStream : InputStream() {
        private val buf: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).also { it.limit(0) }
        private var done = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (archive == 0L) throw IOException("Archive closed")
            if (!buf.hasRemaining()) {
                if (done) return -1
                buf.clear()
                wrap { Archive.readData(archive, buf) }
                buf.flip() // readData advances the position by the bytes read
                if (!buf.hasRemaining()) {
                    done = true
                    return -1
                }
            }
            val n = minOf(len, buf.remaining())
            buf.get(b, off, n)
            return n
        }
    }

    private inline fun <T> wrap(block: () -> T): T = try {
        block()
    } catch (e: ArchiveException) {
        val m = e.message.orEmpty()
        if (m.contains("assphrase", true) || m.contains("encrypted", true)) {
            throw PasswordProtectedArchiveException()
        }
        throw e
    }
}
