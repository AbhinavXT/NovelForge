package com.abhinavxt.novelforge.data.epub.mobi

import java.nio.charset.Charset

/** A skeleton index entry: where the skeleton lies in the raw text and how many fragments belong to it. */
class Kf8Skeleton(val start: Int, val length: Int, val fragmentCount: Int)

/** A fragment index entry. [insertPos] is in assembled coordinates, [start] is relative to the end of its skeleton. */
class Kf8Fragment(val insertPos: Long, val start: Int, val length: Int)

/**
 * Turns the KF8 raw text (flows, skeletons and fragments) into a [VirtualBook].
 *
 * Layout, as observed in files made by Calibre: flow 0 is the HTML. Each skeleton is a whole
 * document with an empty body; its fragments' bytes sit right after it, and each fragment is
 * inserted into the skeleton at its insert position (given in assembled coordinates, so an
 * earlier fragment of the same file has already pushed later ones along). Raw text is handled
 * as an ISO-8859-1 string so one char is one byte, and each part is decoded at the end.
 */
object Kf8Converter {
    const val MAX_IMAGE_BYTES = Mobi6Converter.MAX_IMAGE_BYTES

    /** Cap on all assembled skeleton, fragment and CSS flow text together (twice the text cap). */
    const val MAX_ASSEMBLED_BYTES = 2L * MobiCompression.MAX_TEXT_BYTES

    private val POS_LINK = Regex("kindle:pos:fid:([0-9A-Va-v]{1,8}):off:([0-9A-Va-v]{1,12})")
    private val EMBED = Regex("kindle:embed:([0-9A-Va-v]{1,8})(\\?mime=[^\"'\\s)<>&]*)?")
    private val FLOW = Regex("kindle:flow:([0-9A-Va-v]{1,8})(\\?mime=[^\"'\\s)<>&]*)?")
    private val IMG_TAG = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val XML_DECL = Regex("^\\s*<\\?xml[^>]*\\?>\\s*")

    /** Skeleton table: tag 1 fragment count, tag 6 (start, length). Calibre repeats each value, the first is used. */
    fun skeletons(entries: List<MobiIndexEntry>): List<Kf8Skeleton> = entries.map { e ->
        val pos = e.tags[6]?.takeIf { it.size >= 2 } ?: throw MobiParseException.damaged()
        Kf8Skeleton(pos[0].toIntChecked(), pos[1].toIntChecked(), (e.first(1) ?: 0L).toIntChecked())
    }

    /** Fragment table: the entry name is the decimal insert position, tag 6 is (start, length). */
    fun fragments(entries: List<MobiIndexEntry>): List<Kf8Fragment> = entries.map { e ->
        val insert = e.name.trim().toLongOrNull() ?: throw MobiParseException.damaged()
        val pos = e.tags[6]?.takeIf { it.size >= 2 } ?: throw MobiParseException.damaged()
        Kf8Fragment(insert, pos[0].toIntChecked(), pos[1].toIntChecked())
    }

    /** FDST record: "FDST", table offset @4, count @8, then (start, end) pairs. Returns the flow ranges. */
    fun flows(fdst: ByteArray?, rawSize: Int): List<IntRange> {
        if (fdst == null) return listOf(0 until rawSize)
        if (fdst.size < 12 || String(fdst, 0, 4, Charsets.ISO_8859_1) != "FDST") throw MobiParseException.damaged()
        val off = fdst.beU32(4)
        val count = fdst.beU32(8)
        if (count < 1 || count > 10_000 || off + count * 8 > fdst.size) throw MobiParseException.damaged()
        val out = ArrayList<IntRange>()
        for (i in 0 until count.toInt()) {
            val s = fdst.beU32(off.toInt() + i * 8)
            val e = fdst.beU32(off.toInt() + i * 8 + 4)
            if (s > e || e > rawSize) throw MobiParseException.damaged()
            out.add(s.toInt() until e.toInt())
        }
        return out
    }

    /**
     * @param image returns the bytes of resource number n (1-based, as in kindle:embed), or null
     */
    fun convert(
        raw: ByteArray,
        charset: Charset,
        flows: List<IntRange>,
        skeletons: List<Kf8Skeleton>,
        fragments: List<Kf8Fragment>,
        ncx: List<MobiNcxEntry>,
        coverOffset: Int?,
        image: (Int) -> ByteArray?,
    ): VirtualBook {
        val s = String(raw, Charsets.ISO_8859_1)
        val flow0End = flows.firstOrNull()?.let { it.last + 1 } ?: raw.size
        if (skeletons.isEmpty()) throw MobiParseException.damaged()

        // 1. Assemble each skeleton with its fragments.
        val partText = ArrayList<String>(skeletons.size)
        val fragPart = IntArray(fragments.size) { -1 }
        val fragLocal = IntArray(fragments.size)
        val firstFragOfPart = IntArray(skeletons.size) { -1 }
        var fi = 0
        var assembled = 0L // chars produced so far, across all skeletons
        for ((si, sk) in skeletons.withIndex()) {
            val skEnd = sk.start.toLong() + sk.length
            if (sk.start < 0 || sk.length < 0 || skEnd > flow0End || sk.fragmentCount < 0 ||
                fi + sk.fragmentCount > fragments.size
            ) throw MobiParseException.damaged()
            assembled += sk.length.toLong()
            if (assembled > MAX_ASSEMBLED_BYTES) throw MobiParseException.tooLarge()
            val skel = s.substring(sk.start, skEnd.toInt())
            val out = StringBuilder(skel.length + 1024)
            var tail = 0 // chars of the skeleton already copied into out
            for (k in 0 until sk.fragmentCount) {
                val f = fragments[fi + k]
                val from = skEnd + f.start
                val to = from + f.length
                val at = f.insertPos - sk.start
                if (f.start < 0 || f.length < 0 || to > flow0End || at < 0 || at > out.length + (skel.length - tail)) {
                    throw MobiParseException.damaged()
                }
                assembled += f.length
                if (assembled > MAX_ASSEMBLED_BYTES) throw MobiParseException.tooLarge()
                if (at >= out.length) {
                    val take = (at - out.length).toIntChecked()
                    out.append(skel, tail, tail + take)
                    tail += take
                    out.append(s, from.toInt(), to.toInt())
                } else {
                    out.insert(at.toInt(), s.substring(from.toInt(), to.toInt()))
                }
                fragPart[fi + k] = si
                fragLocal[fi + k] = at.toInt()
                if (k == 0) firstFragOfPart[si] = fi
            }
            out.append(skel, tail, skel.length)
            partText.add(out.toString())
            fi += sk.fragmentCount
        }

        // 2. Link targets: kindle:pos links and NCX positions become anchors.
        fun target(fid: Long, off: Long): Pair<Int, Int>? {
            if (fid < 0 || fid >= fragments.size) return null
            val part = fragPart[fid.toInt()]
            if (part < 0) return null
            val local = fragLocal[fid.toInt()].toLong() + off
            if (local < 0 || local >= partText[part].length) return null
            return part to local.toInt()
        }
        val anchors = Array(partText.size) { sortedSetOf<Int>() }
        for ((pi, t) in partText.withIndex()) {
            for (m in POS_LINK.findAll(t)) {
                val fid = m.groupValues[1].toLongOrNull(32) ?: continue
                val off = m.groupValues[2].toLongOrNull(32) ?: continue
                target(fid, off)?.let { anchors[it.first].add(it.second) }
            }
        }
        val ncxTargets = ncx.map { e ->
            e to e.position?.let { target(it.first, it.second) }
        }
        for ((e, t) in ncxTargets) {
            if (t == null || e.label.isBlank()) continue
            if (!startsPart(t, e, firstFragOfPart, fragPart, fragments, skeletons)) anchors[t.first].add(t.second)
        }

        // 3. Insert the anchors (highest position last so the original offsets stay valid: collect, sort, rebuild).
        val anchored = partText.mapIndexed { pi, t -> insertAnchors(t, anchors[pi]) }

        // 4. Images and flows.
        val images = LinkedHashMap<String, ByteArray>()
        val imageName = HashMap<Int, String?>()
        var imageBytes = 0L
        fun imageFor(n: Int): String? = imageName.getOrPut(n) {
            val bytes = try { image(n) } catch (e: MobiParseException) { null } ?: return@getOrPut null
            val body = if (bytes.size > 12 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "CRES") {
                bytes.copyOfRange(12, bytes.size)
            } else {
                bytes
            }
            val ext = Mobi6Converter.imageExtension(body) ?: return@getOrPut null
            if (imageBytes + body.size > MAX_IMAGE_BYTES) return@getOrPut null
            imageBytes += body.size
            "images/%05d.%s".format(java.util.Locale.ROOT, n, ext).also { images[it] = body }
        }
        var flowBytes = 0L
        val styles = LinkedHashMap<String, ByteArray>()
        val styleName = HashMap<Int, String?>()
        fun flowFor(n: Int, mime: String?): String? = styleName.getOrPut(n) {
            if (n < 1 || n >= flows.size) return@getOrPut null
            val isCss = mime?.contains("css", ignoreCase = true) ?: true
            if (!isCss) return@getOrPut null
            val r = flows[n]
            flowBytes += (r.last - r.first + 1).toLong()
            if (flowBytes + assembled > MAX_ASSEMBLED_BYTES) throw MobiParseException.tooLarge()
            val text = String(raw, r.first, r.last - r.first + 1, Charsets.ISO_8859_1)
            val css = String(rewriteEmbeds(text, ::imageFor).toByteArray(Charsets.ISO_8859_1), charset)
            "styles/flow$n.css".also { styles[it] = css.toByteArray(Charsets.UTF_8) }
        }

        val parts = anchored.mapIndexed { pi, t ->
            var x = IMG_TAG.replace(t) { tag ->
                val m = EMBED.find(tag.value) ?: return@replace tag.value
                val n = m.groupValues[1].toIntOrNull(32)
                val name = n?.let { imageFor(it) } ?: return@replace ""
                tag.value.replaceRange(m.range, name)
            }
            x = rewriteEmbeds(x, ::imageFor)
            x = FLOW.replace(x) { m ->
                val n = m.groupValues[1].toIntOrNull(32)
                val mime = m.groupValues[2].removePrefix("?mime=").ifEmpty { null }
                n?.let { flowFor(it, mime) } ?: ""
            }
            x = POS_LINK.replace(x) { m ->
                val fid = m.groupValues[1].toLongOrNull(32)
                val off = m.groupValues[2].toLongOrNull(32)
                val t2 = if (fid != null && off != null) target(fid, off) else null
                if (t2 == null) "#" else "${VirtualEpub.partName(t2.first)}#kp${t2.second}"
            }
            x = XML_DECL.replace(x, "")
            String(x.toByteArray(Charsets.ISO_8859_1), charset).toByteArray(Charsets.UTF_8)
        }

        // 5. Contents list.
        val toc = ArrayList<VirtualTocItem>()
        for ((e, t) in ncxTargets) {
            if (t == null || e.label.isBlank()) continue
            val href = if (startsPart(t, e, firstFragOfPart, fragPart, fragments, skeletons)) {
                VirtualEpub.partName(t.first)
            } else {
                "${VirtualEpub.partName(t.first)}#kp${t.second}"
            }
            toc.add(VirtualTocItem(e.label, e.depth, href))
        }
        val cover = coverOffset?.let { imageFor(it + 1) }
        return VirtualBook(parts, images, styles, toc, cover)
    }

    /** True when the NCX target is the very start of its file (first fragment, offset 0). */
    @Suppress("UNUSED_PARAMETER")
    private fun startsPart(
        t: Pair<Int, Int>,
        e: MobiNcxEntry,
        firstFrag: IntArray,
        fragPart: IntArray,
        fragments: List<Kf8Fragment>,
        skeletons: List<Kf8Skeleton>,
    ): Boolean {
        val pos = e.position ?: return false
        val first = firstFrag[t.first]
        return pos.second == 0L && first >= 0 && pos.first == first.toLong()
    }

    private fun rewriteEmbeds(text: String, imageFor: (Int) -> String?): String =
        EMBED.replace(text) { m ->
            m.groupValues[1].toIntOrNull(32)?.let { imageFor(it) } ?: ""
        }

    /**
     * Puts an empty `<a id="kpN"></a>` for each original offset N, inside the element that starts
     * there (so a note's anchor lands in the note's own block). Offsets inside a tag move past it.
     */
    private fun insertAnchors(s: String, positions: Set<Int>): String {
        if (positions.isEmpty()) return s
        class Ins(val at: Int, val id: Int)
        val tags = TagIndex(s)
        val list = positions.map { p ->
            val out = tags.outsideTag(p)
            Ins(openingTagEnd(s, out, tags), p)
        }.sortedWith(compareBy({ it.at }, { it.id }))
        val sb = StringBuilder(s.length + list.size * 24)
        var pos = 0
        for (ins in list) {
            sb.append(s, pos, ins.at).append("<a id=\"kp").append(ins.id).append("\"></a>")
            pos = ins.at
        }
        sb.append(s, pos, s.length)
        return sb.toString()
    }

    private fun openingTagEnd(s: String, at: Int, tags: TagIndex): Int {
        if (at + 1 >= s.length || s[at] != '<' || s[at + 1] in "/!?") return at
        val end = tags.gtFrom(at)
        return if (end < 0) at else end + 1
    }

    private fun Long.toIntChecked(): Int {
        if (this < 0 || this > Int.MAX_VALUE) throw MobiParseException.damaged()
        return toInt()
    }
}
