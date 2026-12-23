package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity as Row

/**
 * Decides which chapters of a job still have to be rendered (design §4 "Resume planner"). Pure.
 *
 * A chapter is kept only if its row is DONE (or SKIPPED_EMPTY), its stored hash was made by the same spec
 * ([ExportSpecHash.fingerprint]) and its output still exists. Everything else is rendered again: PENDING,
 * FAILED and WAITING_CONTENT rows, a changed spec, a missing file. A killed run can leave a partial segment next to a
 * PENDING row; the runner deletes the segment of every `todo` row before rendering, so a partial file is never reused.
 */
object ResumePlanner {

    data class Plan(
        /** Rows to render, in reading order. */
        val todo: List<Row>,
        /** Rows whose output is reused as is. */
        val keep: List<Row>,
        /** Rows that had an output that is no longer valid (spec changed, file missing): replace [Row.fileUri] once the new one exists. */
        val stale: List<Row>,
        /** Finished rows whose audio is valid but whose tags changed: re-tag and republish, no re-render. */
        val retag: List<Row> = emptyList(),
    )

    /** @param exists whether the output of a DONE row is still there (target `exists`, or the segment file). */
    fun plan(rows: List<Row>, fingerprint: String, tagFingerprint: String = ExportSpecHash.NO_TAGS, exists: (Row) -> Boolean): Plan {
        val todo = ArrayList<Row>()
        val keep = ArrayList<Row>()
        val stale = ArrayList<Row>()
        val retag = ArrayList<Row>()
        for (r in rows.sortedBy { it.ord }) {
            val finished = r.status == Row.CHAPTER_DONE || r.status == Row.CHAPTER_SKIPPED_EMPTY
            val valid = finished && ExportSpecHash.matchesFingerprint(r.specHash, fingerprint) &&
                (r.status == Row.CHAPTER_SKIPPED_EMPTY || (r.fileUri != null && exists(r)))
            if (valid) {
                if (r.status == Row.CHAPTER_DONE && !ExportSpecHash.matchesTags(r.specHash, fingerprint, tagFingerprint)) retag += r
                else keep += r
            } else {
                todo += r
                if (r.fileUri != null) stale += r
            }
        }
        return Plan(todo, keep, stale, retag)
    }
}
