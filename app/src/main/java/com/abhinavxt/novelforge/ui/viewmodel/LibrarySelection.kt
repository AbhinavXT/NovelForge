package com.abhinavxt.novelforge.ui.viewmodel

/** Whether a category applies to all, some or none of the selected titles. */
enum class TriState { NONE, SOME, ALL }

/** Adds [id] to [selection], or removes it when already there. */
fun toggleSelection(selection: Set<String>, id: String): Set<String> =
    if (id in selection) selection - id else selection + id

/** Selects every visible title; titles selected but currently filtered out stay selected. */
fun selectAllVisible(selection: Set<String>, visible: List<String>): Set<String> =
    selection + visible

/** Flips the selection of every visible title; titles filtered out are left as they are. */
fun invertVisible(selection: Set<String>, visible: List<String>): Set<String> {
    val visibleSet = visible.toSet()
    return (selection - visibleSet) + (visibleSet - selection)
}

/** Drops selected ids that no longer exist (removed elsewhere, e.g. by sync). */
fun pruneSelection(selection: Set<String>, existing: Collection<String>): Set<String> {
    val keep = existing.toSet()
    return if (keep.containsAll(selection)) selection else selection.filterTo(HashSet()) { it in keep }
}

/**
 * For every category linked to at least one selected title, whether all of the selection has it
 * ([TriState.ALL]) or only some ([TriState.SOME]). Categories nobody has are absent (treat as NONE).
 */
fun categoryDialogState(
    selected: Set<String>,
    categoryIdsByNovel: Map<String, Set<Long>>
): Map<Long, TriState> {
    if (selected.isEmpty()) return emptyMap()
    val counts = HashMap<Long, Int>()
    for (id in selected) for (c in categoryIdsByNovel[id].orEmpty()) counts[c] = (counts[c] ?: 0) + 1
    return counts.mapValues { (_, n) -> if (n == selected.size) TriState.ALL else TriState.SOME }
}

/**
 * The change the user made in the dialog. A category left at SOME is untouched, so each title keeps
 * its own links; ALL adds it to every selected title; NONE removes it from every one.
 */
fun categoryChanges(
    initial: Map<Long, TriState>,
    final: Map<Long, TriState>
): Pair<Set<Long>, Set<Long>> {
    val add = HashSet<Long>()
    val remove = HashSet<Long>()
    for (id in initial.keys + final.keys) {
        val before = initial[id] ?: TriState.NONE
        val after = final[id] ?: TriState.NONE
        if (before == after) continue
        when (after) {
            TriState.ALL -> add += id
            TriState.NONE -> remove += id
            TriState.SOME -> Unit
        }
    }
    return add to remove
}

/** Next state when a tri-state box is tapped: ALL goes to NONE, anything else to ALL. */
fun cycleTriState(state: TriState): TriState = if (state == TriState.ALL) TriState.NONE else TriState.ALL

/**
 * Splits [novelIds] into those a bulk download can queue (titles from a source: not imported
 * books, not archived ones) and the number skipped.
 */
fun bulkDownloadable(novelIds: Collection<String>, archivedIds: Set<String>): Pair<List<String>, Int> {
    val ok = novelIds.filter { !it.startsWith("local_") && it !in archivedIds }
    return ok to (novelIds.size - ok.size)
}
