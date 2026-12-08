package com.abhinavxt.novelforge.data.importer

/** Minimal protobuf wire reader over bytes[start, end). Every malformed input throws [ImportFormatException]. */
class ProtoReader(private val buf: ByteArray, start: Int = 0, private val end: Int = buf.size) {
    private var pos = start

    init {
        if (start < 0 || end > buf.size || start > end) throw ImportFormatException("Corrupt backup (bad range)")
    }

    fun hasMore(): Boolean = pos < end

    /** Next tag as `field shl 3 or wireType`. */
    fun nextTag(): Int {
        val v = varint()
        if (v <= 0 || v > Int.MAX_VALUE.toLong()) throw ImportFormatException("Corrupt backup (bad field tag)")
        if (v ushr 3 == 0L) throw ImportFormatException("Corrupt backup (field 0)")
        return v.toInt()
    }

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (pos >= end) throw ImportFormatException("Corrupt backup (truncated)")
            if (shift >= 70) throw ImportFormatException("Corrupt backup (varint too long)")
            val b = buf[pos++].toInt()
            if (shift < 64) result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }

    fun fixed32(): Int {
        if (end - pos < 4) throw ImportFormatException("Corrupt backup (truncated)")
        var r = 0
        for (i in 0 until 4) r = r or ((buf[pos + i].toInt() and 0xff) shl (8 * i))
        pos += 4
        return r
    }

    fun fixed64(): Long {
        if (end - pos < 8) throw ImportFormatException("Corrupt backup (truncated)")
        var r = 0L
        for (i in 0 until 8) r = r or ((buf[pos + i].toLong() and 0xff) shl (8 * i))
        pos += 8
        return r
    }

    fun float(): Float = Float.fromBits(fixed32())

    /** Length-delimited payload as a sub-reader. */
    fun bytes(): ProtoReader {
        val len = varint()
        if (len < 0 || len > (end - pos).toLong()) throw ImportFormatException("Corrupt backup (bad length)")
        val sub = ProtoReader(buf, pos, pos + len.toInt())
        pos += len.toInt()
        return sub
    }

    fun string(): String {
        val len = varint()
        if (len < 0 || len > (end - pos).toLong()) throw ImportFormatException("Corrupt backup (bad length)")
        val s = String(buf, pos, len.toInt(), Charsets.UTF_8)
        pos += len.toInt()
        return s
    }

    /** Skips a value of wire [type] (the low 3 bits of the tag). */
    fun skip(type: Int) {
        when (type) {
            0 -> varint()
            1 -> fixed64()
            2 -> bytes()
            5 -> fixed32()
            else -> throw ImportFormatException("Corrupt backup (unsupported wire type $type)")
        }
    }

    /** A repeated varint field, whether the writer packed it (type 2) or not (type 0). */
    fun repeatedVarint(type: Int, into: MutableList<Long>) {
        if (type == 2) {
            val sub = bytes()
            while (sub.hasMore()) into += sub.varint()
        } else if (type == 0) {
            into += varint()
        } else throw ImportFormatException("Corrupt backup (bad repeated field)")
    }
}

internal inline fun ProtoReader.forEachField(block: (field: Int, type: Int) -> Unit) {
    while (hasMore()) {
        val tag = nextTag()
        block(tag ushr 3, tag and 7)
    }
}
