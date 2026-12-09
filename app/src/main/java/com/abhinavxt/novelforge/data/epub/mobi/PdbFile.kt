package com.abhinavxt.novelforge.data.epub.mobi

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Palm Database container. Header is 78 bytes (type at 60, creator at 64, record count u16 at 76),
 * followed by an 8-byte record-info entry per record (u32 offset, 1 byte attrs, 3 byte uid).
 * Record i spans offset[i] until offset[i+1] (the last one until end of file). Big-endian.
 * Records are read on demand.
 */
class PdbFile private constructor(
    private val length: Long,
    private val reader: (pos: Long, len: Int) -> ByteArray,
    private val closer: () -> Unit,
) : Closeable {

    val name: String
    val typeAndCreator: String
    val recordCount: Int
    private val offsets: LongArray

    init {
        try {
            if (length < HEADER_SIZE) throw MobiParseException(MobiParseException.NOT_MOBI)
            val h = reader(0, HEADER_SIZE)
            val nameEnd = (0 until 32).firstOrNull { h[it].toInt() == 0 } ?: 32
            name = String(h, 0, nameEnd, Charsets.ISO_8859_1)
            typeAndCreator = String(h, 60, 8, Charsets.ISO_8859_1)
            recordCount = ((h[76].toInt() and 0xFF) shl 8) or (h[77].toInt() and 0xFF)
            val tableEnd = HEADER_SIZE + recordCount * 8L
            if (recordCount == 0 || tableEnd > length) throw MobiParseException.damaged()
            val table = reader(HEADER_SIZE.toLong(), recordCount * 8)
            offsets = LongArray(recordCount)
            var prev = tableEnd
            for (i in 0 until recordCount) {
                val o = u32(table, i * 8)
                if (o < prev || o > length) throw MobiParseException.damaged()
                offsets[i] = o
                prev = o
            }
        } catch (e: Throwable) {
            closer()
            throw e
        }
    }

    /** True for BOOKMOBI or plain PalmDOC (TEXtREAd). */
    val isMobiOrPalmDoc: Boolean get() = typeAndCreator == "BOOKMOBI" || typeAndCreator == "TEXtREAd"

    fun recordLength(index: Int): Int {
        checkIndex(index)
        val end = if (index + 1 < recordCount) offsets[index + 1] else length
        val n = end - offsets[index]
        if (n > MAX_RECORD_BYTES) throw MobiParseException.tooLarge()
        return n.toInt()
    }

    fun record(index: Int): ByteArray {
        val n = recordLength(index)
        return try {
            reader(offsets[index], n)
        } catch (e: OutOfMemoryError) {
            throw MobiParseException.tooLarge()
        } catch (e: IOException) {
            throw MobiParseException.damaged(e)
        }
    }

    private fun checkIndex(index: Int) {
        if (index < 0 || index >= recordCount) throw MobiParseException.damaged()
    }

    override fun close() = closer()

    companion object {
        const val HEADER_SIZE = 78
        const val MAX_FILE_BYTES = 150L * 1024 * 1024
        const val MAX_RECORD_BYTES = 32L * 1024 * 1024

        fun open(file: File): PdbFile {
            if (file.length() > MAX_FILE_BYTES) throw MobiParseException.tooLarge()
            val raf = RandomAccessFile(file, "r")
            return try {
                PdbFile(
                    raf.length(),
                    { pos, len ->
                        val b = ByteArray(len)
                        raf.seek(pos)
                        raf.readFully(b)
                        b
                    },
                    { raf.close() },
                )
            } catch (e: IOException) {
                raf.close()
                throw MobiParseException.damaged(e)
            }
        }

        fun fromBytes(bytes: ByteArray): PdbFile {
            if (bytes.size > MAX_FILE_BYTES) throw MobiParseException.tooLarge()
            return PdbFile(
                bytes.size.toLong(),
                { pos, len -> bytes.copyOfRange(pos.toInt(), pos.toInt() + len) },
                {},
            )
        }

        internal fun u32(b: ByteArray, o: Int): Long {
            if (o < 0 || o + 4 > b.size) throw MobiParseException.damaged()
            return ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
                ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
        }

        internal fun u16(b: ByteArray, o: Int): Int {
            if (o < 0 || o + 2 > b.size) throw MobiParseException.damaged()
            return ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        }
    }
}
