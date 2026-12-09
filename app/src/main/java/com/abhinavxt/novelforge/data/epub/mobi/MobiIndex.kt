package com.abhinavxt.novelforge.data.epub.mobi

/** One decoded index entry: its name and the values of each tag. */
data class MobiIndexEntry(val name: String, val tags: Map<Int, List<Long>>) {
    fun first(tag: Int): Long? = tags[tag]?.firstOrNull()
}

/** An NCX (contents list) entry decoded from an index. */
data class MobiNcxEntry(
    val label: String,
    val depth: Int,
    val filePos: Long?,
    val length: Long?,
    val parent: Int?,
    val firstChild: Int?,
    val lastChild: Int?,
    /** Tag 6 pair (fragment id, offset) for KF8, if present. */
    val position: Pair<Long, Long>?,
)

/**
 * Generic INDX/TAGX/IDXT/CNCX reader. The INDX header and TAGX table layout are documented on
 * MobileRead; the entry (control byte) and CNCX layout are not, and follow general knowledge of
 * the format, exercised by tests that build the structures themselves.
 */
object MobiIndex {
    const val MAX_ENTRIES = 10_000
    const val MAX_VALUES = 64

    private data class TagDef(val tag: Int, val valuesPerEntry: Int, val mask: Int, val end: Boolean)

    /**
     * Reads the index whose header record is [first]. [record] returns record i of the file
     * (callers add the KF8 boundary themselves). Returns the entries and the CNCX records.
     */
    fun read(first: Int, record: (Int) -> ByteArray): Pair<List<MobiIndexEntry>, List<ByteArray>> {
        val head = record(first)
        if (head.size < 56 || String(head, 0, 4, Charsets.ISO_8859_1) != "INDX") damaged()
        val headerLength = head.beU32(4)
        val indexRecords = head.beU32(24)
        val cncxCount = head.beU32(52)
        if (headerLength < 56 || headerLength > head.size || indexRecords > 1000 || cncxCount > 1000) damaged()
        val (defs, controlBytes) = readTagx(head, headerLength.toInt())
        val entries = ArrayList<MobiIndexEntry>()
        for (i in 1..indexRecords.toInt()) readDataRecord(record(first + i), defs, controlBytes, entries)
        val cncx = (0 until cncxCount.toInt()).map { record(first + 1 + indexRecords.toInt() + it) }
        return entries to cncx
    }

    /** Reads an NCX index (MOBI6 or KF8) into labeled entries. */
    fun readNcx(first: Int, encoding: Int, record: (Int) -> ByteArray): List<MobiNcxEntry> {
        val (entries, cncx) = read(first, record)
        return entries.map { e ->
            MobiNcxEntry(
                label = e.first(3)?.let { cncxString(cncx, it, encoding) } ?: "",
                depth = e.first(4)?.toInt() ?: 0,
                filePos = e.first(1),
                length = e.first(2),
                parent = e.first(21)?.toInt(),
                firstChild = e.first(22)?.toInt(),
                lastChild = e.first(23)?.toInt(),
                position = e.tags[6]?.takeIf { it.size >= 2 }?.let { it[0] to it[1] },
            )
        }
    }

    /** CNCX string at [offset]: record = offset / 0x10000, then a varint length and the bytes. */
    fun cncxString(cncx: List<ByteArray>, offset: Long, encoding: Int): String {
        val rec = cncx.getOrNull((offset / 0x10000).toInt()) ?: damaged()
        val (len, p) = varint(rec, (offset % 0x10000).toInt())
        if (p + len > rec.size) damaged()
        val cs = if (encoding == 65001) Charsets.UTF_8 else charset("windows-1252")
        return String(rec, p, len.toInt(), cs)
    }

    /** Forward variable-width integer: 7 bits per byte, the last byte has bit 0x80 set. */
    internal fun varint(b: ByteArray, start: Int): Pair<Long, Int> {
        var v = 0L
        var p = start
        for (n in 0 until 5) {
            if (p < 0 || p >= b.size) damaged()
            val x = b[p++].toInt() and 0xFF
            v = (v shl 7) or (x and 0x7F).toLong()
            if (x and 0x80 != 0) return v to p
        }
        damaged()
    }

    private fun readTagx(head: ByteArray, at: Int): Pair<List<TagDef>, Int> {
        if (at + 12 > head.size || String(head, at, 4, Charsets.ISO_8859_1) != "TAGX") damaged()
        val len = head.beU32(at + 4).toInt()
        val controlBytes = head.beU32(at + 8).toInt()
        if (len < 12 || (len - 12) % 4 != 0 || at + len > head.size || controlBytes < 1 || controlBytes > 8) damaged()
        val defs = ArrayList<TagDef>()
        var p = at + 12
        while (p < at + len) {
            defs.add(
                TagDef(
                    head[p].toInt() and 0xFF, head[p + 1].toInt() and 0xFF,
                    head[p + 2].toInt() and 0xFF, head[p + 3].toInt() == 1,
                ),
            )
            p += 4
        }
        return defs to controlBytes
    }

    private fun readDataRecord(
        rec: ByteArray, defs: List<TagDef>, controlBytes: Int, out: MutableList<MobiIndexEntry>,
    ) {
        if (rec.size < 28 || String(rec, 0, 4, Charsets.ISO_8859_1) != "INDX") damaged()
        val idxt = rec.beU32(20)
        val count = rec.beU32(24)
        if (count > MAX_ENTRIES || out.size + count > MAX_ENTRIES || idxt + 4 + count * 2 > rec.size ||
            String(rec, idxt.toInt(), 4, Charsets.ISO_8859_1) != "IDXT"
        ) damaged()
        val idxtAt = idxt.toInt()
        val offsets = IntArray(count.toInt()) { rec.beU16(idxtAt + 4 + it * 2) }
        for (i in offsets.indices) {
            val start = offsets[i]
            val limit = if (i + 1 < offsets.size) offsets[i + 1] else idxtAt
            if (start >= limit || limit > rec.size) damaged()
            out.add(readEntry(rec, start, limit, defs, controlBytes))
        }
    }

    private fun readEntry(rec: ByteArray, start: Int, limit: Int, defs: List<TagDef>, controlBytes: Int): MobiIndexEntry {
        var p = start
        val nameLen = rec[p++].toInt() and 0xFF
        if (p + nameLen + controlBytes > limit) damaged()
        val name = String(rec, p, nameLen, Charsets.ISO_8859_1)
        p += nameLen
        val controls = IntArray(controlBytes) { rec[p + it].toInt() and 0xFF }
        p += controlBytes

        // Pass 1: which tags are present and how many value groups (or value bytes) each has.
        class Present(val def: TagDef, val groups: Int, val totalBytes: Long?)
        val present = ArrayList<Present>()
        var cb = 0
        for (d in defs) {
            if (d.end) { cb++; continue }
            if (cb >= controlBytes) damaged()
            val masked = controls[cb] and d.mask
            if (masked == 0) continue
            if (masked == d.mask && Integer.bitCount(d.mask) > 1) {
                // All mask bits set: a varint with the total byte length of the values follows.
                val (bytes, next) = varint(rec, p)
                p = next
                present.add(Present(d, 0, bytes))
            } else {
                present.add(Present(d, masked ushr Integer.numberOfTrailingZeros(d.mask), null))
            }
        }
        // Pass 2: the values themselves.
        val tags = LinkedHashMap<Int, MutableList<Long>>()
        for (t in present) {
            val list = tags.getOrPut(t.def.tag) { ArrayList() }
            if (t.totalBytes != null) {
                val stop = p + t.totalBytes
                if (stop > limit) damaged()
                while (p < stop) {
                    val (v, next) = varint(rec, p)
                    p = next
                    if (list.size >= MAX_VALUES) damaged()
                    list.add(v)
                }
            } else {
                val n = t.groups * t.def.valuesPerEntry
                if (n > MAX_VALUES) damaged()
                repeat(n) {
                    if (p >= limit) damaged()
                    val (v, next) = varint(rec, p)
                    p = next
                    list.add(v)
                }
            }
        }
        return MobiIndexEntry(name, tags)
    }

    private fun damaged(): Nothing = throw MobiFormatException(MobiMessages.DAMAGED)
}
