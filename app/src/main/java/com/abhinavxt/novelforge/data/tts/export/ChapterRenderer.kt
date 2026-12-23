package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.tts.Dialogue
import com.abhinavxt.novelforge.data.tts.VoiceCast
import com.google.gson.Gson
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.security.MessageDigest

/** Thrown inside the renderer when [StopSignal] asks to stop; the half-written chapter is discarded. */
class RenderStopped(val reason: ExportWaitReason) : Exception("Export stopped: $reason")

/** Writes [AudioTags] into a staged chapter file (M4A `ilst`, WAV `LIST/INFO`). Injectable so JVM tests need no real MP4. */
fun interface ChapterTagger {
    fun tag(file: File, format: ExportFormat, tags: AudioTags)
}

/** Production tagger. MP3 is tagged by the MP3 encoder (T14), so it is a no-op here. */
object DefaultChapterTagger : ChapterTagger {
    override fun tag(file: File, format: ExportFormat, tags: AudioTags) {
        when (format) {
            ExportFormat.M4A_CHAPTERS -> Mp4Tags.write(file, tags, emptyList(), asAudiobook = false)
            ExportFormat.WAV_CHAPTERS -> WavInfoTags.append(file, tags)
            ExportFormat.MP3_CHAPTERS, ExportFormat.M4B_BOOK -> Unit
        }
    }
}

/** Hashes that decide whether a finished chapter may be reused (design D3, `audio_export_chapters.specHash`). */
object ExportSpecHash {
    /**
     * Everything except the chapter text that changes the audio of a chapter. A chapter's stored hash is
     * `"<fingerprint>-<text hash>"`, so a spec change invalidates every chapter without loading any text.
     * File naming is not part of it. Tags and output location only count for per-chapter formats (an M4B is tagged
     * at assembly time). Not cryptographic; 16 hex chars of SHA-256.
     */
    fun fingerprint(spec: ExportSpec): String {
        val v = spec.voice
        val c = spec.cleanup
        val p = spec.polish
        val sb = StringBuilder("v1|")
        sb.append(v.engine).append('|').append(v.modelId).append('|').append(v.speakerId).append('|')
            .append(v.systemVoiceName).append('|').append(v.castKey).append('|').append(v.castJson).append('|')
            .append(v.speed).append('|').append(v.pitch).append('|').append(v.sentencePauseMs).append('|')
            .append(v.paragraphPauseMs).append('|').append(spec.format).append('|')
            .append(if (spec.format == ExportFormat.WAV_CHAPTERS) 0 else spec.bitrateKbps).append('|')
            .append(c.announceChapterTitles).append(c.skipRepeatedTitle).append(c.skipTranslatorNotes)
            .append(c.skipLinksAndWatermarks).append(c.separatorsToPause).append('|')
            .append(p.trimSilence).append('|').append(p.maxInternalSilenceMs).append('|')
            .append(p.normalizeLoudness).append(p.peakLimiter)
        if (spec.format.perChapter) {
            val m = spec.meta
            sb.append('|').append(spec.output.kind).append('|').append(spec.output.treeUri).append('|')
                .append(m.title).append('|').append(m.author).append('|').append(m.narrator.ifBlank { v.label }).append('|')
                .append(m.year).append('|').append(m.genre).append('|').append(m.coverSource)
        }
        return hex(sb.toString(), 16)
    }

    fun chapterHash(fingerprint: String, spokenText: String): String = fingerprint + "-" + hex(spokenText, 8)

    fun matchesFingerprint(rowHash: String?, fingerprint: String): Boolean = rowHash != null && rowHash.startsWith("$fingerprint-")

    private fun hex(s: String, chars: Int): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(chars)
}

/**
 * Renders ONE chapter: text -> [SpokenTextCleaner] -> paragraphs (<= [ExportSynth.MAX_SYNTH_CHARS]) -> [ExportSynth]
 * (character voices via the snapshotted cast) -> raw PCM staged in the [SegmentStore] -> [PcmPolish] -> encoder ->
 * output.
 *
 * Output: for per-chapter formats the staged file is tagged and streamed into [target] (committed atomically); the URI
 * is returned. For M4B the AAC segment stays local in the segment store, a 500 ms chapter gap is appended to the PCM
 * before encoding (design §4), and the segment path is returned. `durationMs` never includes that gap.
 * Paragraph pauses are added here (the synth only adds pauses between sentences).
 *
 * Cooperative: checks cancellation and [StopSignal] before every synthesis call. On stop, failure or cancellation all
 * staged files of the chapter are deleted. Only the synth is not closed here (the runner owns it).
 */
class ChapterRenderer(
    private val synth: ExportSynth,
    private val encoders: EncoderFactory,
    private val segments: SegmentStore,
    private val target: OutputTarget,
    private val tagger: ChapterTagger = DefaultChapterTagger,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Request(
        val jobId: String,
        val chapterId: String,
        val chapterTitle: String,
        /** Number to announce ("Chapter 12."), or null to announce the title only. */
        val chapterNumber: Int?,
        val novelTitle: String,
        /** Chapter plain text (paragraphs separated by newlines). */
        val text: String,
        val spec: ExportSpec,
        val fingerprint: String,
        val tags: AudioTags,
        /** Output file name without extension (per-chapter formats only). */
        val fileName: String,
    )

    sealed interface Result {
        val specHash: String
        val chars: Int

        data class Rendered(
            /** Chapter file URI (per-chapter formats) or absolute segment path (M4B). */
            val fileUri: String,
            val durationMs: Long,
            val sampleRate: Int,
            val bytes: Long,
            override val chars: Int,
            /** Time spent inside [ExportSynth.synthesize]. */
            val synthMs: Long,
            override val specHash: String,
        ) : Result

        /** Nothing speakable (blank chapter, or only notes/watermarks). No file was written. */
        data class Empty(override val specHash: String, override val chars: Int = 0) : Result
    }

    suspend fun render(req: Request, stop: StopSignal): Result {
        val spec = req.spec
        val voice = spec.voice
        val base = segments.segmentFile(req.jobId, req.chapterId)
        val pcmFile = File(base.path + ".pcm")
        val polished = File(base.path + ".pol")
        var ok = false
        try {
            pcmFile.delete(); polished.delete(); base.delete()
            val paragraphs = req.text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            val cleaned = SpokenTextCleaner.clean(
                paragraphs, req.chapterTitle, req.chapterNumber, req.novelTitle, optionsFor(spec.cleanup),
            )
            val spokenKey = cleaned.spokenParagraphs.joinToString("\n") { it.kind.name + ":" + it.text }
            val hash = ExportSpecHash.chapterHash(req.fingerprint, spokenKey)
            val chars = cleaned.spokenParagraphs.sumOf { it.text.length }
            val cast = parseCast(voice.castJson)
            val rate = synth.sampleRate

            var samples = 0L
            var synthMs = 0L
            var spokeAnything = false
            BufferedOutputStream(pcmFile.outputStream(), 65536).use { out ->
                val bytes = ByteArray(8192)
                fun write(pcm: ShortArray) {
                    var i = 0
                    while (i < pcm.size) {
                        val n = minOf(bytes.size / 2, pcm.size - i)
                        for (j in 0 until n) {
                            val s = pcm[i + j].toInt()
                            bytes[2 * j] = s.toByte(); bytes[2 * j + 1] = (s shr 8).toByte()
                        }
                        out.write(bytes, 0, n * 2)
                        i += n
                    }
                    samples += pcm.size
                }
                fun silence(ms: Int) { if (ms > 0) write(ShortArray((rate.toLong() * ms / 1000).toInt())) }

                for (p in cleaned.spokenParagraphs) {
                    if (p.kind == SpokenTextCleaner.Kind.PAUSE) {
                        if (spokeAnything) silence(voice.paragraphPauseMs * 2)
                        continue
                    }
                    for ((key, runText) in runsOf(p, cast)) {
                        for (piece in splitForSynth(runText, ExportSynth.MAX_SYNTH_CHARS)) {
                            currentCoroutineContext().ensureActive()
                            stop.stopRequested()?.let { throw RenderStopped(it) }
                            val t0 = clock()
                            val pcm = synth.synthesize(piece, key)
                            synthMs += clock() - t0
                            if (pcm.isNotEmpty()) { write(pcm); spokeAnything = true }
                        }
                    }
                    if (spokeAnything) silence(voice.paragraphPauseMs)
                }
            }
            currentCoroutineContext().ensureActive()
            if (!spokeAnything) return Result.Empty(hash, chars)

            // Polish (F1). When nothing is enabled the raw file is used as is.
            val pol = spec.polish
            val polishOn = pol.trimSilence || pol.normalizeLoudness || pol.peakLimiter
            val finalPcm = if (polishOn) {
                PcmPolish.processFile(pcmFile, polished, rate, pol)
                polished
            } else pcmFile
            val polishedSamples = finalPcm.length() / 2
            if (polishedSamples == 0L) return Result.Empty(hash, chars)
            val durationMs = polishedSamples * 1000 / rate

            val isBook = spec.format == ExportFormat.M4B_BOOK
            if (isBook) {
                // Chapter gap goes into the segment, after the polish, so durationMs stays gap-free.
                BufferedOutputStream(java.io.FileOutputStream(finalPcm, true)).use { o ->
                    o.write(ByteArray((rate.toLong() * ExportEstimator.CHAPTER_GAP_MS / 1000).toInt() * 2))
                }
            }

            currentCoroutineContext().ensureActive()
            stop.stopRequested()?.let { throw RenderStopped(it) }
            val encoder = encoders.forFormat(if (isBook) ExportFormat.M4A_CHAPTERS else spec.format)
            encodeFile(encoder, finalPcm, rate, spec.bitrateKbps, req.tags, base)

            if (isBook) {
                ok = true
                return Result.Rendered(base.absolutePath, durationMs, rate, base.length(), chars, synthMs, hash)
            }
            tagger.tag(base, spec.format, req.tags)
            val size = base.length()
            val uri = publish(req, spec.format, base)
            ok = true
            return Result.Rendered(uri, durationMs, rate, size, chars, synthMs, hash)
        } finally {
            pcmFile.delete(); polished.delete()
            if (!ok || spec.format != ExportFormat.M4B_BOOK) base.delete()
        }
    }

    private suspend fun encodeFile(enc: AudioEncoder, pcm: File, rate: Int, kbps: Int, tags: AudioTags, out: File) {
        if (enc is AacEncoder) {
            enc.encodePcmFile(pcm, rate, kbps, out)
            return
        }
        enc.open(rate, kbps, tags, out).use { session ->
            java.io.BufferedInputStream(pcm.inputStream(), 65536).use { ins ->
                val buf = ByteArray(16384)
                val shorts = ShortArray(buf.size / 2)
                var carry = -1
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    var s = 0
                    var i = 0
                    if (carry >= 0) { shorts[s++] = ((buf[0].toInt() shl 8) or carry).toShort(); i = 1; carry = -1 }
                    while (i + 1 < n) { shorts[s++] = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort(); i += 2 }
                    if (i < n) carry = buf[i].toInt() and 0xFF
                    if (s > 0) session.write(shorts, 0, s)
                    currentCoroutineContext().ensureActive()
                }
            }
            session.finish()
        }
    }

    private fun publish(req: Request, format: ExportFormat, staged: File): String {
        val temp = target.createTemp(req.jobId, req.fileName + "." + format.extension, format.mime)
        try {
            temp.stream().use { o -> staged.inputStream().use { it.copyTo(o) } }
            return target.commit(temp, req.fileName + "." + format.extension)
        } catch (e: Throwable) {
            runCatching { target.abort(temp) }
            throw e
        }
    }

    // ---- text helpers ----

    private fun optionsFor(c: CleanupOptions) = SpokenTextCleaner.Options(
        dropRepeatedTitle = c.skipRepeatedTitle,
        announceTitle = c.announceChapterTitles,
        separatorsToPause = c.separatorsToPause,
        dropNotes = c.skipTranslatorNotes,
        dropUrls = c.skipLinksAndWatermarks,
        dropWatermarks = c.skipLinksAndWatermarks,
    )

    private fun parseCast(json: String?): VoiceCast? {
        if (json.isNullOrBlank()) return null
        return try { Gson().fromJson(json, VoiceCast::class.java)?.takeIf { it.enabled } } catch (_: Exception) { null }
    }

    /** Consecutive pieces with the same voice are merged back into one synth call; null key = narrator. */
    private fun runsOf(p: SpokenTextCleaner.SpokenParagraph, cast: VoiceCast?): List<Pair<String?, String>> {
        if (cast == null || p.kind != SpokenTextCleaner.Kind.TEXT) return listOf(null to p.text)
        val pieces = Dialogue.pieces(p.text, cast.characters.keys.toList(), voiced = true)
        if (pieces.isEmpty()) return listOf(null to p.text)
        val runs = ArrayList<Pair<String?, StringBuilder>>()
        for (piece in pieces) {
            val key = cast.voiceFor(piece).takeIf { it != cast.narrator }
            val last = runs.lastOrNull()
            if (last != null && last.first == key) last.second.append(' ').append(piece.text)
            else runs += key to StringBuilder(piece.text)
        }
        return runs.map { it.first to it.second.toString() }
    }

    companion object {
        private val SENTENCE_GAP = Regex("(?<=[.!?。！？])\\s+")

        /** Splits [text] into pieces of at most [max] chars: at sentence ends, else at whitespace, else hard. */
        fun splitForSynth(text: String, max: Int): List<String> {
            val t = text.trim()
            if (t.isEmpty()) return emptyList()
            if (t.length <= max) return listOf(t)
            val out = ArrayList<String>()
            val cur = StringBuilder()
            fun flush() { if (cur.isNotBlank()) out += cur.toString().trim(); cur.clear() }
            for (sentence in t.split(SENTENCE_GAP)) {
                if (sentence.length > max) {
                    flush()
                    var rest = sentence
                    while (rest.length > max) {
                        val cut = rest.lastIndexOf(' ', max).takeIf { it > max / 2 } ?: max
                        out += rest.substring(0, cut).trim()
                        rest = rest.substring(cut).trim()
                    }
                    if (rest.isNotEmpty()) cur.append(rest)
                    continue
                }
                if (cur.isNotEmpty() && cur.length + 1 + sentence.length > max) flush()
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(sentence)
            }
            flush()
            return out.filter { it.isNotEmpty() }
        }
    }
}
