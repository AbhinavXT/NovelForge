package com.abhinavxt.novelforge.data.epub.mobi

import android.content.Context
import com.abhinavxt.novelforge.data.epub.EpubBook
import com.abhinavxt.novelforge.data.epub.EpubParser
import java.io.File
import java.io.RandomAccessFile

/**
 * Reads a DRM-free MOBI file into an [EpubBook] by building a virtual EPUB and handing it to
 * [EpubParser.parseEntries], so chapter text, formatting, notes and contents come out the
 * same as for a real EPUB. Only [MobiParseException] escapes.
 */
class MobiParser(private val context: Context) {

    fun parse(file: File, fileName: String): EpubBook {
        try {
            if (file.length() > PdbFile.MAX_FILE_BYTES) throw MobiParseException.tooLarge()
            val head = RandomAccessFile(file, "r").use { raf ->
                ByteArray(minOf(raf.length(), 68L).toInt()).also { raf.readFully(it) }
            }
            MobiHeader.sniffFile(head)
            PdbFile.open(file).use { pdb -> return convert(pdb, fileName) }
        } catch (e: MobiParseException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw MobiParseException.tooLarge()
        } catch (e: Exception) {
            throw MobiParseException.damaged(e)
        }
    }

    private fun convert(pdb: PdbFile, fileName: String): EpubBook {
        val header = MobiHeader.parse(pdb.record(0), pdb.name)

        // Hook for KF8 (combo files and pure AZW3): a later task returns the KF8 book here and
        // falls back to the MOBI6 path below when it fails. Until then a combo file's MOBI6 half
        // is used and a KF8-only file is reported as unreadable.
        kf8Book(pdb, header, fileName)?.let { return it }
        if (header.version >= 8 && header.kf8Boundary == null) throw MobiParseException.damaged()

        return mobi6Book(pdb, header, fileName)
    }

    /** KF8 conversion, added by a later task. Null means "not available, use MOBI6". */
    @Suppress("UNUSED_PARAMETER")
    private fun kf8Book(pdb: PdbFile, header: MobiHeader, fileName: String): EpubBook? = null

    private fun mobi6Book(pdb: PdbFile, header: MobiHeader, fileName: String): EpubBook {
        val raw = MobiCompression.decompressText(
            pdb,
            MobiCompression.TextParams(
                compression = header.compression,
                textLength = header.textLength,
                textRecordCount = header.textRecordCount,
                recordSize = header.recordSize,
                extraFlags = header.extraRecordFlags,
                huffRecordIndex = header.huffIndex ?: 0,
                huffRecordCount = header.huffCount ?: 0,
            ),
        )
        val ncx = header.ncxIndex?.let {
            try {
                MobiIndex.readNcx(it, header.encoding) { i -> pdb.record(i) }
            } catch (e: MobiParseException) {
                emptyList() // a broken contents list is not worth refusing the book
            }
        }.orEmpty()
        val charset = if (header.encoding == 65001) Charsets.UTF_8 else charset("windows-1252")
        val book = Mobi6Converter.convert(
            raw, charset, ncx, header.firstImageIndex, header.coverOffset,
        ) { i -> if (i in 0 until pdb.recordCount) pdb.record(i) else null }

        val title = header.title ?: fileName.substringBeforeLast('.').ifBlank { "Unknown Title" }
        val meta = VirtualMeta(title, header.authors, header.description, header.language)
        val result = EpubParser(context).parseEntries(VirtualEpub.build(meta, book))
        if (result == null || result.chapters.isEmpty()) throw MobiParseException.damaged()
        return result
    }
}
