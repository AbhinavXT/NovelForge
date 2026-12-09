package com.abhinavxt.novelforge.data.epub.mobi

import java.nio.charset.Charset

/**
 * Error with a user-facing message. Placeholder until the shared MobiParseException exists:
 * the lead reconciles this with the type defined alongside PdbFile.
 */
class MobiFormatException(message: String) : Exception(message)

object MobiMessages {
    const val DRM = "This book is protected with DRM. NovelForge can only open DRM-free MOBI and AZW3 files."
    const val KFX = "This is a Kindle KFX file, which NovelForge can't read. Only MOBI and AZW3 files are supported."
    const val TOPAZ = "This is a Kindle Topaz file, which NovelForge can't read."
    const val NOT_MOBI = "This file isn't a MOBI or AZW3 book."
    const val DAMAGED = "This MOBI file is damaged or uses a layout NovelForge can't read."
}

/** Big-endian reads with bounds checks that raise [MobiFormatException] instead of crashing. */
internal fun ByteArray.beU16(o: Int): Int {
    if (o < 0 || o + 2 > size) throw MobiFormatException(MobiMessages.DAMAGED)
    return ((this[o].toInt() and 0xFF) shl 8) or (this[o + 1].toInt() and 0xFF)
}

internal fun ByteArray.beU32(o: Int): Long {
    if (o < 0 || o + 4 > size) throw MobiFormatException(MobiMessages.DAMAGED)
    return ((this[o].toLong() and 0xFF) shl 24) or ((this[o + 1].toLong() and 0xFF) shl 16) or
        ((this[o + 2].toLong() and 0xFF) shl 8) or (this[o + 3].toLong() and 0xFF)
}

data class MobiHeader(
    val compression: Int,
    val textLength: Long,
    val textRecordCount: Int,
    val recordSize: Int,
    val encryption: Int,
    val headerLength: Int,
    val mobiType: Long,
    val encoding: Int,
    val version: Long,
    val fullName: String?,
    val firstImageIndex: Int?,
    val huffIndex: Int?,
    val huffCount: Int?,
    val extraRecordFlags: Int,
    val ncxIndex: Int?,
    val fdstIndex: Int?,
    val fdstCount: Int?,
    val fragmentIndex: Int?,
    val skeletonIndex: Int?,
    val guideIndex: Int?,
    val title: String?,
    val authors: List<String>,
    val description: String?,
    val language: String?,
    val coverOffset: Int?,
    val thumbOffset: Int?,
    /** EXTH 121: record index of the KF8 record 0 in a combo file (the BOUNDARY record is the one before). */
    val kf8Boundary: Int?,
    val resourceCount: Int?,
) {
    companion object {
        private const val ABSENT = 0xFFFFFFFFL

        /**
         * Checks the first bytes of the file (at least 68 bytes) for KFX, Topaz and
         * non-MOBI files. Throws [MobiFormatException] with the user message.
         */
        fun sniffFile(head: ByteArray) {
            fun startsWith(s: String) =
                head.size >= s.length && s.indices.all { head[it].toInt() == s[it].code }
            val drmion = "êDRMIONî"
            if (startsWith("TPZ0")) throw MobiFormatException(MobiMessages.TOPAZ)
            if (startsWith("CONT") || String(head, 0, minOf(head.size, 64), Charsets.ISO_8859_1).contains(drmion)) {
                throw MobiFormatException(MobiMessages.KFX)
            }
            if (head.size < 68) throw MobiFormatException(MobiMessages.NOT_MOBI)
            val type = String(head, 60, 8, Charsets.ISO_8859_1)
            if (type != "BOOKMOBI" && type != "TEXtREAd") throw MobiFormatException(MobiMessages.NOT_MOBI)
        }

        /** Parses record 0 (a plain book, or the KF8 half of a combo file). */
        fun parse(record0: ByteArray, pdbName: String? = null): MobiHeader {
            if (record0.size < 24 || String(record0, 16, 4, Charsets.ISO_8859_1) != "MOBI") {
                throw MobiFormatException(MobiMessages.NOT_MOBI)
            }
            val encryption = record0.beU16(12)
            if (encryption != 0) throw MobiFormatException(MobiMessages.DRM)
            val headerLength = record0.beU32(20)
            if (headerLength < 24 || headerLength > 1024 || 16 + headerLength > record0.size) {
                throw MobiFormatException(MobiMessages.DAMAGED)
            }
            val hl = headerLength.toInt()
            val end = 16 + hl // fields at or beyond this offset are absent

            fun u32OrNull(off: Int): Long? =
                if (off + 4 > end || off + 4 > record0.size) null else record0.beU32(off)
            fun idx(off: Int): Int? =
                u32OrNull(off)?.takeIf { it != ABSENT && it <= Int.MAX_VALUE }?.toInt()

            val encodingValue = u32OrNull(28) ?: 1252L
            val charset: Charset = if (encodingValue == 65001L) Charsets.UTF_8 else charset("windows-1252")
            val exthFlags = u32OrNull(128) ?: 0L
            // Wiki: u32 at 240; the low 16 bits are the flags (design's u16 @242 is the same value).
            val extraFlags = u32OrNull(240)?.toInt()?.and(0xFFFF) ?: 0

            var fullName: String? = null
            val nameOff = u32OrNull(84)
            val nameLen = u32OrNull(88)
            if (nameOff != null && nameLen != null && nameLen > 0 &&
                nameLen < 4096 && nameOff + nameLen <= record0.size
            ) {
                fullName = String(record0, nameOff.toInt(), nameLen.toInt(), charset).trim().ifEmpty { null }
            }

            val authors = ArrayList<String>()
            var description: String? = null
            var language: String? = null
            var updatedTitle: String? = null
            var cover: Int? = null
            var thumb: Int? = null
            var boundary: Int? = null
            var resources: Int? = null
            if (exthFlags and 0x40L != 0L && end + 12 <= record0.size &&
                String(record0, end, 4, Charsets.ISO_8859_1) == "EXTH"
            ) {
                val count = record0.beU32(end + 8)
                var p = end + 12
                var n = 0L
                while (n < count && n < 1000 && p + 8 <= record0.size) {
                    val type = record0.beU32(p).toInt()
                    val len = record0.beU32(p + 4)
                    if (len < 8 || p + len > record0.size) break
                    val ds = p + 8
                    val dl = (len - 8).toInt()
                    fun str() = String(record0, ds, dl, charset).trim().ifEmpty { null }
                    fun int(): Int? =
                        if (dl == 4) record0.beU32(ds).takeIf { it <= Int.MAX_VALUE }?.toInt() else null
                    when (type) {
                        100 -> str()?.let { authors.add(it) }
                        103 -> description = str()
                        503 -> updatedTitle = str()
                        524 -> language = str()
                        201 -> cover = int()
                        202 -> thumb = int()
                        121 -> boundary = int()
                        125 -> resources = int()
                    }
                    p += len.toInt()
                    n++
                }
            }

            return MobiHeader(
                compression = record0.beU16(0),
                textLength = record0.beU32(4),
                textRecordCount = record0.beU16(8),
                recordSize = record0.beU16(10),
                encryption = encryption,
                headerLength = hl,
                mobiType = u32OrNull(24) ?: 0L,
                encoding = encodingValue.toInt(),
                version = u32OrNull(36) ?: 0L,
                fullName = fullName,
                firstImageIndex = idx(108),
                huffIndex = idx(112),
                huffCount = idx(116),
                extraRecordFlags = extraFlags,
                ncxIndex = idx(244),
                fdstIndex = idx(192),
                fdstCount = idx(196),
                fragmentIndex = idx(248),
                skeletonIndex = idx(252),
                guideIndex = idx(260),
                title = updatedTitle ?: fullName ?: pdbName?.trim()?.ifEmpty { null },
                authors = authors,
                description = description,
                language = language,
                coverOffset = cover,
                thumbOffset = thumb,
                kf8Boundary = boundary,
                resourceCount = resources,
            )
        }
    }
}
