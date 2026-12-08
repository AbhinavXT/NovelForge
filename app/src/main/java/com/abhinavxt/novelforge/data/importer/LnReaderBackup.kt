package com.abhinavxt.novelforge.data.importer

/**
 * LNReader backup: zip with `Version.json`, `Category.json` and one JSON per novel under `NovelAndChapters/`.
 * Only novels with `inLibrary` true are imported.
 */
object LnReaderBackup {
    fun parse(bytes: ByteArray): ForeignBackup = decode(readZipEntries(bytes))

    internal fun decode(files: Map<String, ByteArray>): ForeignBackup {
        val novelFiles = files.filterKeys { it.startsWith("NovelAndChapters/") && it.endsWith(".json") }
        if (novelFiles.isEmpty() && files.keys.none { it.substringAfterLast('/') == "Version.json" }) {
            throw ImportFormatException(NOT_A_BACKUP_MESSAGE)
        }
        val categoryNames = ArrayList<String>()
        val byNovel = HashMap<Long, MutableList<String>>()
        files.entries.firstOrNull { it.key.substringAfterLast('/') == "Category.json" }?.let { (_, b) ->
            parseJson(b, "Category.json").asArrOrEmpty().forEach { e ->
                val o = e.asObjOrNull() ?: return@forEach
                val name = o.str("name") ?: return@forEach
                categoryNames += name
                o.get("novelIds").asArrOrEmpty().forEach { n ->
                    runCatching { n.asLong }.getOrNull()?.let { byNovel.getOrPut(it) { ArrayList() } += name }
                }
            }
        }
        val entries = ArrayList<ForeignEntry>()
        var skipped = 0
        for ((name, b) in novelFiles.toSortedMap()) {
            val o = parseJson(b, name).asObjOrNull() ?: continue
            if (o.bool("inLibrary") != true) { skipped++; continue }
            val title = o.str("name") ?: continue
            val chapters = o.get("chapters").asArrOrEmpty().mapNotNull { ce ->
                val c = ce.asObjOrNull() ?: return@mapNotNull null
                ForeignChapter(
                    url = c.str("path"), name = c.str("name"), number = c.float("chapterNumber"),
                    read = c.bool("unread")?.not() ?: false, bookmark = c.bool("bookmark") ?: false, lastPage = null
                )
            }
            entries += ForeignEntry(
                title = title, author = o.str("author"), cover = o.str("cover"), description = o.str("summary"),
                sourceName = null, sourceHost = null, pluginIdHint = o.str("pluginId"),
                url = o.str("path") ?: "", categories = o.long("id")?.let { byNovel[it] }?.distinct() ?: emptyList(),
                chapters = chapters, progressPercent = null, lastReadAt = null, addedAt = null, isComic = false
            )
        }
        return ForeignBackup(ForeignApp.LNREADER, entries, categoryNames, skipped)
    }
}
