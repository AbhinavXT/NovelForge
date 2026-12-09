package com.abhinavxt.novelforge.data.merge

/** One chapter in a member's own listing. [chapterNumber] is the source's decimal number, if it gave one. */
data class MergeChapter(val id: String, val chapterNumber: Double?, val title: String)

/** A member of a merged entry. The list passed to [MergeBuilder.build] is in priority order (first = highest). */
data class MergeMember(
    val memberId: String,
    val chapters: List<MergeChapter>,
    /** Chapter ids of this member the user pinned ("read from this source"). */
    val pinnedChapterIds: Set<String> = emptySet(),
)

/** A row currently in the merged entry's chapter list. */
data class ExistingRow(
    val chapterId: String,
    val servingMemberId: String,
    val number: Int,
    val isDownloaded: Boolean,
    val title: String,
    val chapterNumber: Double?,
    /** Something of the user's points at this row (mark, position, stat); an unnumbered one is kept like a downloaded one. */
    val keep: Boolean = false,
)

/** A row of the merged list. [key] is null for kept keyless chapters. [number] is the sequential position (1..N). */
data class MergedRow(val chapterId: String, val memberId: String, val number: Int, val key: Double?)

data class Rekey(val oldChapterId: String, val newChapterId: String, val newMemberId: String)
data class Renumber(val chapterId: String, val oldNumber: Int, val newNumber: Int)

data class MergeDiff(
    val inserted: List<MergedRow>,
    val rekeyed: List<Rekey>,
    val renumbered: List<Renumber>,
    val deletedChapterIds: List<String>,
)

data class MergeReport(
    /** Keys listed by at least two members. */
    val sharedKeys: Int,
    /** Keys only this member lists. */
    val addedPerMember: Map<String, Int>,
    /** Keyless chapters not shown, per lower-priority member. */
    val hiddenKeyless: Map<String, Int>,
    val totalRows: Int,
)

sealed interface MergeResult {
    /** These members' chapters have no usable numbers; the merge is refused. */
    data class Refused(val memberIds: List<String>) : MergeResult
    data class Built(val rows: List<MergedRow>, val diff: MergeDiff, val report: MergeReport) : MergeResult
}

/** Builds the merged chapter list of a merge entry. Pure Kotlin; see docs/state/M17_MERGE.md section 3. */
object MergeBuilder {
    private val titleKey = Regex("""(?i)(?:chapter|chap\.?|ch\.?|episode|ep\.?|#)\s*(\d+(?:\.\d+)?)""")
    private val leadingKey = Regex("""^\s*(\d+(?:\.\d+)?)(?![\d.])""")

    /** Decimal number from the source, else a number parsed from the title; 12.50 and 12.5 are the same key. */
    fun chapterKey(chapterNumber: Double?, title: String): Double? {
        if (chapterNumber != null && chapterNumber.isFinite()) return chapterNumber
        val m = titleKey.find(title) ?: leadingKey.find(title)
        return m?.groupValues?.get(1)?.toDoubleOrNull()
    }

    /** At least 80% keyed and at least 95% of steps between keyed chapters non-decreasing. */
    fun isAlignable(chapters: List<MergeChapter>): Boolean {
        if (chapters.isEmpty()) return true
        val keyed = chapters.mapNotNull { chapterKey(it.chapterNumber, it.title) }
        if (keyed.size * 10 < chapters.size * 8) return false
        if (keyed.size < 2) return true
        val steps = keyed.size - 1
        val ok = keyed.zipWithNext().count { (a, b) -> b >= a }
        return ok * 100 >= steps * 95
    }

    /**
     * Merged list for [members] (priority order) given the rows currently in the entry ([existing]).
     * Winner per key: downloaded current server > pinned > current server (sticky) > highest priority.
     * Numbers are sequential 1..N in merged order; [MergeDiff] lists what changed against [existing].
     */
    fun build(members: List<MergeMember>, existing: List<ExistingRow>): MergeResult {
        val bad = members.filterNot { isAlignable(it.chapters) }.map { it.memberId }
        if (bad.isNotEmpty()) return MergeResult.Refused(bad)

        val keyOf = HashMap<Pair<String, String>, Double?>()
        val groups = HashMap<String, LinkedHashMap<Double, MutableList<MergeChapter>>>()
        for (m in members) {
            val g = LinkedHashMap<Double, MutableList<MergeChapter>>()
            for (c in m.chapters) {
                val k = chapterKey(c.chapterNumber, c.title)
                keyOf[m.memberId to c.id] = k
                if (k != null) g.getOrPut(k) { mutableListOf() }.add(c)
            }
            groups[m.memberId] = g
        }
        val existingById = existing.associateBy { it.chapterId }
        fun existingKey(r: ExistingRow): Double? =
            if (keyOf.containsKey(r.servingMemberId to r.chapterId)) keyOf[r.servingMemberId to r.chapterId]
            else chapterKey(r.chapterNumber, r.title)
        val existingByKey: Map<Double, List<ExistingRow>> =
            existing.sortedBy { it.number }.mapNotNull { r -> existingKey(r)?.let { it to r } }
                .groupBy({ it.first }, { it.second })

        val allKeys = (groups.values.flatMap { it.keys } + existingByKey.keys).toSortedSet()
        val keyedRows = LinkedHashMap<Double, List<Pair<String, String>>>() // key -> (chapterId, memberId)
        for (key in allKeys) {
            val candidates = members.filter { groups.getValue(it.memberId).containsKey(key) }
            val old = existingByKey[key].orEmpty()
            val oldDownloaded = old.firstOrNull { it.isDownloaded }
            val oldMember = (oldDownloaded ?: old.firstOrNull())?.servingMemberId
            val pinned = candidates.firstOrNull { m ->
                groups.getValue(m.memberId).getValue(key).any { it.id in m.pinnedChapterIds }
            }
            val current = candidates.firstOrNull { it.memberId == oldMember }
            val winner: MergeMember? = when {
                oldDownloaded != null -> current // null: dropped upstream, keep the downloaded rows as they are
                pinned != null -> pinned
                current != null -> current
                else -> candidates.firstOrNull()
            }
            val rows = if (winner != null) {
                val listed = groups.getValue(winner.memberId).getValue(key).map { it.id to winner.memberId }
                val listedIds = listed.map { it.first }.toSet()
                val orphans = old.filter { it.isDownloaded && it.servingMemberId == winner.memberId && it.chapterId !in listedIds }
                    .map { it.chapterId to it.servingMemberId }
                listed + orphans
            } else {
                old.filter { it.servingMemberId == oldMember }.map { it.chapterId to it.servingMemberId }
            }
            if (rows.isNotEmpty()) keyedRows[key] = rows
        }

        // Keyless chapters: kept for the top-priority member (and for downloaded rows), anchored after the
        // previous keyed chapter of the same member. Others are hidden.
        val anchored = HashMap<Double?, MutableList<Pair<String, String>>>()
        val hidden = LinkedHashMap<String, Int>()
        for ((i, m) in members.withIndex()) {
            var last: Double? = null
            for (c in m.chapters) {
                val k = keyOf[m.memberId to c.id]
                if (k != null) { last = k; continue }
                val keep = i == 0 || existingById[c.id]?.let { (it.isDownloaded || it.keep) && it.servingMemberId == m.memberId } == true
                if (keep) anchored.getOrPut(last) { mutableListOf() }.add(c.id to m.memberId)
                else hidden.merge(m.memberId, 1, Int::plus)
            }
        }

        val ordered = mutableListOf<Triple<String, String, Double?>>()
        anchored[null]?.forEach { ordered += Triple(it.first, it.second, null) }
        for ((key, rows) in keyedRows) {
            rows.forEach { ordered += Triple(it.first, it.second, key) }
            anchored[key]?.forEach { ordered += Triple(it.first, it.second, null) }
        }
        val out = ordered.mapIndexed { i, t -> MergedRow(t.first, t.second, i + 1, t.third) }

        // Diff against the existing rows.
        val rekeys = mutableListOf<Rekey>()
        val rekeyedOld = HashSet<String>()
        val rekeyedNew = HashSet<String>()
        for ((key, newRows) in keyedRows) {
            existingByKey[key].orEmpty().zip(newRows).forEach { (o, n) ->
                if (o.chapterId != n.first && o.servingMemberId != n.second) {
                    rekeys += Rekey(o.chapterId, n.first, n.second)
                    rekeyedOld += o.chapterId
                    rekeyedNew += n.first
                }
            }
        }
        val outIds = out.map { it.chapterId }.toSet()
        val inserted = out.filter { it.chapterId !in existingById && it.chapterId !in rekeyedNew }
        val deleted = existing.map { it.chapterId }.filter { it !in outIds && it !in rekeyedOld }
        val oldNumberOf = existing.associate { it.chapterId to it.number }
        val oldOfNew = rekeys.associate { it.newChapterId to it.oldChapterId }
        val renumbered = out.mapNotNull { r ->
            val old = oldNumberOf[r.chapterId] ?: oldOfNew[r.chapterId]?.let { oldNumberOf[it] }
            if (old != null && old != r.number) Renumber(r.chapterId, old, r.number) else null
        }

        val sharedKeys = allKeys.count { k -> groups.values.count { it.containsKey(k) } >= 2 }
        val added = members.associate { m ->
            m.memberId to groups.getValue(m.memberId).keys.count { k ->
                groups.filterKeys { it != m.memberId }.values.none { it.containsKey(k) }
            }
        }
        return MergeResult.Built(out, MergeDiff(inserted, rekeys, renumbered, deleted), MergeReport(sharedKeys, added, hidden, out.size))
    }
}
