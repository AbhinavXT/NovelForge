package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.audiobook.ChapterMark
import com.abhinavxt.novelforge.data.database.AudioExportChapterEntity
import com.abhinavxt.novelforge.data.tts.WavFormat
import com.abhinavxt.novelforge.data.tts.WavInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Joins AAC segments (no re-encode). Writes every input's samples back to back into [output] and returns, per input,
 * how long it is in ms (end of its last sample, so the figures add up exactly to the file). Calls [check] regularly;
 * it throws to stop. Device-only implementation: [MediaMuxerRemuxer].
 */
fun interface SegmentRemuxer {
    /** [firstIsOldVolume]: input 0 is an existing volume; its AAC config is not compared with the new segments. */
    suspend fun remux(inputs: List<File>, output: File, check: () -> Unit, firstIsOldVolume: Boolean): List<Long>
}

/** Writes tags, cover and `chpl` into a finished local M4B. Default: [Mp4Tags]. */
fun interface VolumeTagger {
    fun tag(file: File, tags: AudioTags, chapters: List<ChapterMark>)
}

object Mp4VolumeTagger : VolumeTagger {
    override fun tag(file: File, tags: AudioTags, chapters: List<ChapterMark>) = Mp4Tags.write(file, tags, chapters, asAudiobook = true)
}

/**
 * Builds the finished book from the per-chapter outputs of a job (design D4/D5, T8b).
 *
 * M4B ([ExportFormat.M4B_BOOK]): the local AAC segments are remuxed into volumes of at most 255 chapters ("Part N"),
 * tagged on a LOCAL staging copy (cover, `chpl`, `ilst`) and streamed into the [OutputTarget]. If [existingVolume]
 * returns the book's last volume (auto-export of new chapters, P7) and it is still on the target, its samples and
 * chapter markers are kept (old timestamps unchanged), the new chapters follow, and the file is replaced atomically;
 * past 255 chapters a new volume starts. WAV with `mergeWav`: chapter WAVs on the target are streamed into parts under
 * ~3.8 GB with a LIST/INFO chunk; no local staging.
 *
 * Outputs: volumes have `volume >= 1`; with `keepChapterFiles` each tagged chapter file is also listed with `volume == 0`
 * (firstOrd == lastOrd); consumers that want only books must filter `volume >= 1`. Rerun after a partly finished append: the
 * chapters the old volume already holds are skipped; `existingVolume` must return the HIGHEST committed volume of the book.
 *
 * Segments are never touched except `keepChapterFiles`, which tags COPIES. A failed or cancelled run removes the new
 * files it committed (an append is atomic, so it cannot be half done). Once the first file is committed the stop signal
 * is ignored so that the book is never left half-assembled. The caller deletes the segments after this returns.
 */
class BookAssembler(
    private val stagingRoot: File,
    private val remuxer: SegmentRemuxer,
    private val covers: CoverLoader = CoverLoader { null },
    /** Last volume already on the target for this job's book, or null (a fresh book). Wired by auto-export (T12). */
    private val existingVolume: suspend (AssemblyRequest) -> ExportOutput? = { null },
    private val tagger: VolumeTagger = Mp4VolumeTagger,
    private val chapterTagger: ChapterTagger = DefaultChapterTagger,
    private val readChapters: (File) -> List<ChapterMark> = Mp4Chpl::read,
    private val localFree: (File) -> Long? = { FreeSpace.ofPath(it) },
    private val today: () -> String = { java.time.LocalDate.now().toString() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : BookAssembly {

    private class Run(val request: AssemblyRequest, val stage: File) {
        val committed = ArrayList<String>()
        var committedAny = false
        /** An append replaced the old volume: nothing committed in this run is rolled back after that. */
        var appended = false
        val outputs = ArrayList<ExportOutput>()
        val check: () -> Unit = {
            if (!committedAny) request.stop.stopRequested()?.let { throw RenderStopped(it) }
        }
    }

    override suspend fun assemble(request: AssemblyRequest): List<ExportOutput> = withContext(io) {
        val stage = File(stagingRoot, request.job.id.replace(Regex("[^A-Za-z0-9._-]"), "_")).apply { deleteRecursively(); mkdirs() }
        val run = Run(request, stage)
        if (request.chapters.isEmpty()) throw IOException("There are no chapters to assemble")
        try {
            if (request.spec.format == ExportFormat.M4B_BOOK) m4b(run) else wav(run)
            run.outputs.toList()
        } catch (t: Throwable) {
            if (!run.appended) withContext(NonCancellable) {
                run.committed.forEach { runCatching { request.target.delete(it) } }
                runCatching { reservations(run).delete() } // nothing is left committed, so nothing stays reserved
            }
            throw t
        } finally {
            withContext(NonCancellable) { stage.deleteRecursively() }
        }
    }

    // ── M4B ─────────────────────────────────────────────────────────────────────

    private suspend fun m4b(run: Run) {
        val req = run.request
        val job = req.job
        val spec = req.spec
        val target = req.target
        val allRows = req.chapters.sortedBy { it.ord }
        val allFiles = allRows.map { r ->
            val f = r.fileUri?.let(::File)
            if (f == null || !f.isFile) throw IOException("The saved audio for \"${r.title}\" is missing. Run the export again.")
            f
        }
        val cover = if (spec.meta.coverSource == CoverSource.NOVEL) runCatching { covers.load(job.novelId) }.getOrNull() else null

        // Existing last volume (append, P7)
        val ex = existingVolume(req)
        var old: File? = null
        var oldMarks = emptyList<ChapterMark>()
        var existing: AssemblyPlan.Existing? = null
        var startVolume = 1
        if (ex != null) {
            if (target.exists(ex.uri)) {
                AssemblyPlan.preflight(listOf(ex.bytes), localFree(run.stage), null)?.let { throw noSpace(it) }
                old = File(run.stage, "old.m4b")
                target.copyToLocal(ex.uri, old)
                oldMarks = runCatching { readChapters(old) }.getOrDefault(emptyList())
                if (oldMarks.isEmpty()) { old.delete(); old = null; startVolume = ex.volume + 1 }
                else existing = AssemblyPlan.Existing(ex.volume, oldMarks.size)
            } else startVolume = ex.volume
        }
        val orphan = ex != null && existing == null

        // A rerun after a partly finished append: chapters the old volume already holds are not added again.
        val already = if (existing != null) AssemblyPlan.alreadyIn(oldMarks.map { it.title }, ex!!.firstOrd, allRows.map { it.ord to it.title }) else 0
        val rows = allRows.drop(already)
        val files = allFiles.drop(already)
        if (rows.isEmpty()) {
            val uri = ex!!.uri
            run.outputs += ExportOutput(uri, ex.volume, ex.firstOrd, allRows.last().ord, old!!.length())
            return
        }
        val plan = AssemblyPlan.planM4b(
            rows.size, existing, startVolume,
            segmentBytes = rows.indices.map { rows[it].bytes ?: files[it].length() }, oldBytes = old?.length() ?: 0L,
        )

        val sizes = plan.map { v ->
            AssemblyPlan.volumeBytes((v.first..v.last).map { rows[it].bytes ?: files[it].length() }, if (v.append) old!!.length() else 0L)
        }
        val keepBytes = if (spec.keepChapterFiles) rows.indices.sumOf { rows[it].bytes ?: files[it].length() } else 0L
        AssemblyPlan.preflight(sizes, localFree(run.stage), target.freeBytes(), keepBytes)?.let { throw noSpace(it) }

        // Names are deterministic per job; a same-named file left by an earlier run of this job is replaced on commit.
        val taken = mutableSetOf<String>()
        val book = spec.meta.title.ifBlank { job.title }
        for ((i, v) in plan.withIndex()) {
            // After the first commit the book is finished in one go (stop is ignored, cancellation held off).
            if (run.committedAny) withContext(NonCancellable) { oneVolume(run, i, v, plan.size, rows, files, old, oldMarks, ex, orphan, taken, book, cover) }
            else oneVolume(run, i, v, plan.size, rows, files, old, oldMarks, ex, orphan, taken, book, cover)
        }

        if (spec.keepChapterFiles) keepChapterFiles(run, rows, files, taken, cover, book)
    }

    private suspend fun oneVolume(
        run: Run, i: Int, v: AssemblyPlan.Volume, total: Int, rows: List<AudioExportChapterEntity>, files: List<File>,
        old: File?, oldMarks: List<ChapterMark>, ex: ExportOutput?, orphan: Boolean, taken: MutableSet<String>, book: String, cover: ByteArray?,
    ) {
        val req = run.request
        val job = req.job
        val spec = req.spec
        kotlin.run {
            run.check()
            req.onPart(i + 1, total)
            val part = if (v.volume > 1 || total > 1) v.volume else null
            val slice = rows.subList(v.first, v.last + 1)
            val inputs = (if (v.append) listOf(old!!) else emptyList()) + files.subList(v.first, v.last + 1)
            val out = File(run.stage, "volume${v.volume}.m4b")
            val lengths = remuxer.remux(inputs, out, run.check, v.append)
            check(lengths.size == inputs.size) { "Remuxer returned ${lengths.size} lengths for ${inputs.size} inputs" }
            val newLengths = if (v.append) lengths.drop(1) else lengths
            val marks = (if (v.append) oldMarks else emptyList()) + AssemblyPlan.markers(
                slice.map { it.title }, newLengths, if (v.append) lengths[0] else 0L,
                slice.map { AssemblyPlan.segmentLengthMs(it.durationMs ?: 0L) },
            )
            if (marks.size > 255) throw IOException("A volume cannot hold more than 255 chapters")
            val tags = AudioTags(
                title = if (part != null) "$book - Part $part" else book,
                album = book,
                artist = spec.meta.author,
                narrator = spec.meta.narrator.ifBlank { spec.voice.label },
                trackNumber = part,
                year = spec.meta.year,
                genre = spec.meta.genre,
                coverJpeg = cover,
            )
            tagger.tag(out, tags, marks)
            run.check()

            val first = if (v.append) ex!!.firstOrd else slice.first().ord
            val size = out.length()
            if (v.append) {
                val uri = commitFile(run, out, ex!!.uri, null, spec.format.mime, replace = true)
                run.outputs += ExportOutput(uri, v.volume, first, slice.last().ord, size)
            } else {
                val whole = spec.chapters.mode == SelectionMode.ALL
                val pattern = if (!whole && spec.naming.bookPattern == NamingPattern.DEFAULT_BOOK) NamingPattern.DEFAULT_BOOK_RANGE
                else spec.naming.bookPattern
                var name = NamingPattern.render(
                    pattern,
                    NamingPattern.Values(
                        book = job.title, author = spec.meta.author, voice = spec.voice.label, part = part, date = today(),
                        range = if (whole) "" else NamingPattern.rangeText(rows.first().ord, rows.last().ord),
                    ),
                )
                if (orphan) name += " (ch ${slice.first().ord}\u2013${slice.last().ord})"
                name = NamingPattern.uniqueName(name, taken)
                taken += name
                val uri = commitFile(run, out, null, reserveName(run, name + "." + spec.format.extension), spec.format.mime, replace = false)
                run.outputs += ExportOutput(uri, v.volume, first, slice.last().ord, size)
            }
            out.delete()
        }
    }

    /** Copies COPIES of the segments, tagged as M4A chapter files, to the target next to the book. */
    private suspend fun keepChapterFiles(
        run: Run, rows: List<AudioExportChapterEntity>, files: List<File>, taken: MutableSet<String>, cover: ByteArray?, book: String,
    ) {
        val spec = run.request.spec
        val job = run.request.job
        for ((i, r) in rows.withIndex()) {
            run.check()
            val copy = File(run.stage, "chapter.m4a")
            files[i].copyTo(copy, overwrite = true)
            chapterTagger.tag(
                copy, ExportFormat.M4A_CHAPTERS,
                AudioTags(
                    title = r.title, album = book, artist = spec.meta.author,
                    narrator = spec.meta.narrator.ifBlank { spec.voice.label }, trackNumber = r.ord,
                    year = spec.meta.year, genre = spec.meta.genre, coverJpeg = cover,
                ),
            )
            val name = NamingPattern.uniqueName(
                NamingPattern.render(
                    spec.naming.chapterPattern,
                    NamingPattern.Values(
                        book = job.title, author = spec.meta.author, n = r.ord, chapter = r.title,
                        voice = spec.voice.label, date = today(),
                    ),
                ),
                taken,
            )
            taken += name
            val size = copy.length()
            val uri = commitFile(run, copy, null, "$name.m4a", ExportFormat.M4A_CHAPTERS.mime, replace = false)
            run.outputs += ExportOutput(uri, 0, r.ord, r.ord, size)
            copy.delete()
        }
    }

    /** Lives with the job's saved segments, which outlive a killed process and are removed once the job is done. */
    private fun reservations(run: Run): File {
        val dir = run.request.chapters.firstNotNullOfOrNull { it.fileUri?.let(::File)?.parentFile } ?: stagingRoot
        return File(dir, ".names-" + run.request.job.id.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    }

    /**
     * The file name this job publishes [wanted] under. A file already carrying the name belongs to another export unless
     * this job reserved that very name in an earlier attempt (a run killed after the commit), so it is only replaced in
     * that case; otherwise the name gets " (2)", " (3)"... The reservation is written BEFORE the commit and survives a kill.
     */
    private fun reserveName(run: Run, wanted: String): String {
        val file = reservations(run)
        val mine = if (file.isFile) file.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap() else emptyMap()
        mine[wanted]?.let { return it }
        val target = run.request.target
        val dot = wanted.lastIndexOf('.')
        val stem = if (dot > 0) wanted.substring(0, dot) else wanted
        val ext = if (dot > 0) wanted.substring(dot) else ""
        var candidate = wanted
        var n = 2
        while (target.findByName(candidate) != null) candidate = "$stem ($n)$ext".also { n++ }
        file.parentFile?.mkdirs()
        file.appendText("$wanted\t$candidate\n")
        return candidate
    }

    /** Streams the local [file] into a temp output and commits it (or replaces [replaceUri]). Records new URIs for rollback. */
    private fun commitFile(run: Run, file: File, replaceUri: String?, finalName: String?, mime: String, replace: Boolean): String {
        val target = run.request.target
        val temp = target.createTemp(run.request.job.id, finalName ?: file.name, mime)
        try {
            file.inputStream().use { input -> temp.stream().use { out -> copy(input, out) } }
            val uri = if (replace) target.replace(replaceUri!!, temp) else target.commitOrReplace(temp, finalName!!)
            if (!replace) run.committed += uri
            run.committedAny = true
            if (replace) run.appended = true
            return uri
        } catch (t: Throwable) {
            runCatching { target.abort(temp) }
            throw t
        }
    }

    // ── WAV merge ───────────────────────────────────────────────────────────────

    private suspend fun wav(run: Run) {
        val req = run.request
        val job = req.job
        val spec = req.spec
        val target = req.target
        val rows = req.chapters.sortedBy { it.ord }
        val infos = rows.map { r ->
            val uri = r.fileUri ?: throw IOException("\"${r.title}\" has no saved audio")
            readWavInfo(target, uri, r.bytes, r.title)
        }
        val fmt = infos.first()
        infos.forEachIndexed { i, info ->
            if (!info.sameFormatAs(fmt)) {
                throw IOException(
                    "\"${rows[i].title}\" is ${info.sampleRate} Hz but the book is ${fmt.sampleRate} Hz. Re-export all chapters with the same voice.",
                )
            }
        }
        val gap = WavFormat.gapBytes(fmt).toLong()
        val sizes = infos.map { it.dataSize }
        val parts = WavFormat.splitParts(sizes, gap)
        val book = spec.meta.title.ifBlank { job.title }
        val tagsOf = { part: Int? ->
            AudioTags(
                title = if (part != null) "$book - Part $part" else book, album = book, artist = spec.meta.author,
                narrator = spec.meta.narrator.ifBlank { spec.voice.label }, trackNumber = part,
                year = spec.meta.year, genre = spec.meta.genre,
            )
        }
        val partSizes = parts.mapIndexed { i, r ->
            WavFormat.partDataSize(sizes, r, gap) + WavFormat.HEADER_SIZE + WavInfoTags.buildChunk(tagsOf(if (parts.size > 1) i + 1 else null)).size
        }
        AssemblyPlan.preflight(partSizes, null, target.freeBytes())?.let { throw noSpace(it) }

        // Names are deterministic per job; a same-named file left by an earlier run of this job is replaced on commit.
        val taken = mutableSetOf<String>()
        val silence = ByteArray(gap.toInt())
        val buf = ByteArray(COPY_BUFFER)
        for ((pi, range) in parts.withIndex()) {
            run.check()
            req.onPart(pi + 1, parts.size)
            val part = if (parts.size > 1) pi + 1 else null
            val dataSize = WavFormat.partDataSize(sizes, range, gap)
            val chunk = WavInfoTags.buildChunk(tagsOf(part))
            val header = WavFormat.header(dataSize, fmt.sampleRate, fmt.channels, fmt.bitsPerSample)
            ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt((36L + dataSize + chunk.size).toInt())
            val name = NamingPattern.uniqueName(
                NamingPattern.render(
                    spec.naming.bookPattern,
                    NamingPattern.Values(book = job.title, author = spec.meta.author, voice = spec.voice.label, part = part, date = today()),
                ),
                taken,
            )
            taken += name
            val finalName = reserveName(run, name + "." + spec.format.extension)
            val temp = target.createTemp(job.id, finalName, spec.format.mime)
            try {
                BufferedOutputStream(temp.stream(), COPY_BUFFER).use { out ->
                    out.write(header)
                    for (i in range) {
                        run.check()
                        target.openInput(rows[i].fileUri!!).use { input ->
                            skipFully(input, infos[i].dataOffset)
                            var left = infos[i].dataSize
                            while (left > 0) {
                                run.check()
                                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) throw IOException("\"${rows[i].title}\" ended early. Re-export that chapter.")
                                out.write(buf, 0, n)
                                left -= n
                            }
                        }
                        if (i < range.last) out.write(silence)
                    }
                    out.write(chunk)
                }
                val uri = target.commitOrReplace(temp, finalName)
                run.committed += uri
                run.committedAny = true
                run.outputs += ExportOutput(uri, pi + 1, rows[range.first].ord, rows[range.last].ord, WavFormat.HEADER_SIZE + dataSize + chunk.size)
            } catch (t: Throwable) {
                runCatching { target.abort(temp) }
                throw t
            }
        }
    }

    private fun readWavInfo(target: OutputTarget, uri: String, bytes: Long?, title: String): WavInfo {
        val prefix = target.openInput(uri).use { readUpTo(it, 8192) }
        val src = object : WavFormat.Source {
            override val length: Long = bytes ?: prefix.size.toLong()
            override fun read(pos: Long, n: Int): ByteArray {
                if (pos >= prefix.size) return ByteArray(0)
                return prefix.copyOfRange(pos.toInt(), minOf(prefix.size.toLong(), pos + n).toInt())
            }
        }
        val info = WavFormat.parse(src)
        if (info == null || info.dataSize <= 0) throw IOException("\"$title\" is not a readable WAV file. Re-export that chapter.")
        return info
    }

    // ── helpers ─────────────────────────────────────────────────────────────────

    private fun noSpace(message: String) = IOException(message, IOException("ENOSPC: No space left on device"))

    private fun copy(input: InputStream, out: OutputStream) {
        val buf = ByteArray(COPY_BUFFER)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
    }

    private fun readUpTo(input: InputStream, max: Int): ByteArray {
        val b = ByteArray(max)
        var got = 0
        while (got < max) {
            val r = input.read(b, got, max - got)
            if (r < 0) break
            got += r
        }
        return b.copyOf(got)
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val s = input.skip(left)
            if (s <= 0) {
                if (input.read() < 0) throw IOException("File ended early")
                left--
            } else left -= s
        }
    }

    companion object {
        private const val COPY_BUFFER = 256 * 1024
    }
}
