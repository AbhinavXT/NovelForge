package com.abhinavxt.novelforge.data.importer

/**
 * Mihon / Tachiyomi `.tachibk` (gzip + protobuf, also old `.proto.gz`). Field numbers follow Mihon's
 * BackupManga / BackupChapter / BackupCategory / BackupHistory / BackupSource @ProtoNumber values.
 */
object MihonBackup {
    private class Cat(val name: String, val order: Long?, val id: Long?)

    private class Ch(
        var url: String? = null, var name: String? = null, var read: Boolean = false,
        var bookmark: Boolean = false, var lastPage: Long = 0, var number: Float? = null
    )

    fun parse(bytes: ByteArray): ForeignBackup = decode(gunzipCapped(bytes))

    internal fun decode(raw: ByteArray): ForeignBackup {
        val mangaReaders = ArrayList<ProtoReader>()
        val cats = ArrayList<Cat>()
        val sources = HashMap<Long, String>()
        val root = ProtoReader(raw)
        root.forEachField { f, t ->
            when {
                f == 1 && t == 2 -> mangaReaders += root.bytes()
                f == 2 && t == 2 -> cats += readCategory(root.bytes())
                f == 101 && t == 2 -> {
                    val s = root.bytes()
                    var name: String? = null
                    var id: Long? = null
                    s.forEachField { sf, st ->
                        when {
                            sf == 1 && st == 2 -> name = s.string()
                            sf == 2 && st == 0 -> id = s.varint()
                            else -> s.skip(st)
                        }
                    }
                    val n = name
                    val i = id
                    if (n != null && i != null) sources[i] = n
                }
                else -> root.skip(t)
            }
        }
        val byOrder = HashMap<Long, String>()
        val byId = HashMap<Long, String>()
        cats.forEach { c ->
            c.order?.let { byOrder.putIfAbsent(it, c.name) }
            c.id?.let { byId.putIfAbsent(it, c.name) }
        }

        val entries = ArrayList<ForeignEntry>()
        var skipped = 0
        for (r in mangaReaders) {
            val e = readManga(r, sources, byOrder, byId)
            if (e == null) skipped++ else entries += e
        }
        return ForeignBackup(ForeignApp.MIHON, entries, cats.map { it.name }, skipped)
    }

    private fun readCategory(r: ProtoReader): Cat {
        var name = ""
        var order: Long? = null
        var id: Long? = null
        r.forEachField { f, t ->
            when {
                f == 1 && t == 2 -> name = r.string()
                f == 2 && t == 0 -> order = r.varint()
                f == 3 && t == 0 -> id = r.varint()
                else -> r.skip(t)
            }
        }
        return Cat(name, order, id)
    }

    private fun readChapter(r: ProtoReader): Ch {
        val c = Ch()
        r.forEachField { f, t ->
            when {
                f == 1 && t == 2 -> c.url = r.string()
                f == 2 && t == 2 -> c.name = r.string()
                f == 4 && t == 0 -> c.read = r.varint() != 0L
                f == 5 && t == 0 -> c.bookmark = r.varint() != 0L
                f == 6 && t == 0 -> c.lastPage = r.varint()
                f == 9 && t == 5 -> c.number = r.float()
                else -> r.skip(t)
            }
        }
        return c
    }

    /** Null when the title is not a favorite (not in the library). */
    private fun readManga(
        r: ProtoReader, sources: Map<Long, String>, byOrder: Map<Long, String>, byId: Map<Long, String>
    ): ForeignEntry? {
        var source: Long? = null
        var url = ""
        var title = ""
        var author: String? = null
        var description: String? = null
        var thumb: String? = null
        var dateAdded: Long? = null
        var favorite = true
        val chapters = ArrayList<Ch>()
        val catRefs = ArrayList<Long>()
        val history = ArrayList<Pair<String, Long>>()
        r.forEachField { f, t ->
            when {
                f == 1 && t == 0 -> source = r.varint()
                f == 2 && t == 2 -> url = r.string()
                f == 3 && t == 2 -> title = r.string()
                f == 5 && t == 2 -> author = r.string()
                f == 6 && t == 2 -> description = r.string()
                f == 9 && t == 2 -> thumb = r.string()
                f == 13 && t == 0 -> dateAdded = r.varint()
                f == 16 && t == 2 -> chapters += readChapter(r.bytes())
                f == 17 && (t == 0 || t == 2) -> r.repeatedVarint(t, catRefs)
                f == 100 && t == 0 -> favorite = r.varint() != 0L
                f == 104 && t == 2 -> {
                    val h = r.bytes()
                    var hu = ""
                    var last = 0L
                    h.forEachField { hf, ht ->
                        when {
                            hf == 1 && ht == 2 -> hu = h.string()
                            hf == 2 && ht == 0 -> last = h.varint()
                            else -> h.skip(ht)
                        }
                    }
                    history += hu to last
                }
                else -> r.skip(t)
            }
        }
        if (!favorite) return null
        val cats = catRefs.mapNotNull { byOrder[it] ?: byId[it] }.distinct()
        val lastRead = history.maxOfOrNull { it.second }?.takeIf { it > 0 }
        val src = source
        return ForeignEntry(
            title = title, author = author?.ifBlank { null }, cover = thumb?.ifBlank { null },
            description = description?.ifBlank { null },
            sourceName = src?.let { sources[it] }, sourceHost = null, pluginIdHint = null,
            url = url, categories = cats,
            chapters = chapters.map {
                ForeignChapter(it.url, it.name, it.number, it.read, it.bookmark, it.lastPage.toInt().takeIf { p -> p > 0 })
            },
            progressPercent = null, lastReadAt = lastRead, addedAt = dateAdded?.takeIf { it > 0 }, isComic = true
        )
    }
}
