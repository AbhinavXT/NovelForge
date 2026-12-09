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

        kf8Book(pdb, header, fileName)?.let { return it }
        if (header.version >= 8 && header.kf8Boundary == null) throw MobiParseException.damaged()

        return mobi6Book(pdb, header, fileName)
    }

    /**
     * KF8 conversion for a pure AZW3 or for the KF8 half of a combo file. Returns null for a plain
     * MOBI6 book, and for a combo whose KF8 half cannot be read (the caller then uses the MOBI6
     * half). A pure KF8 file that cannot be read throws. DRM is never swallowed.
     */
    private fun kf8Book(pdb: PdbFile, header: MobiHeader, fileName: String): EpubBook? {
        val combo = header.kf8Boundary != null
        if (!combo && header.version < 8) return null
        try {
            val base = if (combo) header.kf8Boundary!! else 0
            if (base < 0 || base >= pdb.recordCount) throw MobiParseException.damaged()
            val h8 = if (combo) MobiHeader.parse(pdb.record(base), pdb.name) else header
            if (h8.version < 8) throw MobiParseException.damaged()
            val book = kf8Convert(pdb, h8, base, header, fileName)
            if (book.chapters.isEmpty()) throw MobiParseException.damaged()
            return book
        } catch (e: MobiParseException) {
            if (!combo || e.userMessage == MobiParseException.DRM) throw e
            return null
        } catch (e: OutOfMemoryError) {
            throw e
        } catch (e: Exception) {
            if (!combo) throw MobiParseException.damaged(e)
            return null
        }
    }

    private fun kf8Convert(pdb: PdbFile, h8: MobiHeader, base: Int, outer: MobiHeader, fileName: String): EpubBook {
        fun rec(rel: Int): ByteArray = pdb.record(base + rel)
        val raw = MobiCompression.decompressText(
            pdb,
            MobiCompression.TextParams(
                compression = h8.compression,
                textLength = h8.textLength,
                textRecordCount = h8.textRecordCount,
                recordSize = h8.recordSize,
                extraFlags = h8.extraRecordFlags,
                huffRecordIndex = h8.huffIndex ?: 0,
                huffRecordCount = h8.huffCount ?: 0,
            ),
            base,
        )
        val flows = Kf8Converter.flows(h8.fdstIndex?.let { rec(it) }, raw.size)
        val skeletonIndex = h8.skeletonIndex ?: throw MobiParseException.damaged()
        val fragmentIndex = h8.fragmentIndex ?: throw MobiParseException.damaged()
        val skeletons = Kf8Converter.skeletons(MobiIndex.read(skeletonIndex, ::rec).first)
        val fragments = Kf8Converter.fragments(MobiIndex.read(fragmentIndex, ::rec).first)
        val ncx = h8.ncxIndex?.let {
            try {
                MobiIndex.readNcx(it, h8.encoding, ::rec)
            } catch (e: MobiParseException) {
                emptyList() // a broken contents list is not worth refusing the book
            }
        }.orEmpty()

        // Resource n (1-based) is record firstImage + n - 1, relative to the KF8 header. A combo file's KF8
        // half owns no images (Calibre leaves its first-image field pointing past the index records) and
        // shares the MOBI6 half's, so when that guess is not an image the MOBI6 first image is used.
        val firstImage = chooseImageBase(pdb, h8, base, outer)
        val charset = if (h8.encoding == 65001) Charsets.UTF_8 else charset("windows-1252")
        val book = Kf8Converter.convert(raw, charset, flows, skeletons, fragments, ncx, h8.coverOffset ?: outer.coverOffset) { n ->
            val i = firstImage + n - 1
            if (firstImage >= 0 && i in 0 until pdb.recordCount) pdb.record(i) else null
        }

        val title = h8.title ?: outer.title ?: fileName.substringBeforeLast('.').ifBlank { "Unknown Title" }
        val authors = h8.authors.ifEmpty { outer.authors }
        val meta = VirtualMeta(title, authors, h8.description ?: outer.description, h8.language ?: outer.language)
        return EpubParser(context).parseEntries(VirtualEpub.build(meta, book))
            ?: throw MobiParseException.damaged()
    }

    /** Absolute record index of resource 1, or -1 when there is none. */
    private fun chooseImageBase(pdb: PdbFile, h8: MobiHeader, base: Int, outer: MobiHeader): Int {
        fun looksLikeImage(index: Int): Boolean {
            if (index < 0 || index >= pdb.recordCount) return false
            val head = pdb.record(index).let { if (it.size > 16) it.copyOf(16) else it }
            if (head.size >= 4 && String(head, 0, 4, Charsets.ISO_8859_1) == "CRES") return true
            return Mobi6Converter.imageExtension(head) != null
        }
        h8.firstImageIndex?.let { if (looksLikeImage(base + it)) return base + it }
        if (base != 0) outer.firstImageIndex?.let { if (looksLikeImage(it)) return it }
        return h8.firstImageIndex?.let { base + it } ?: -1
    }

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
