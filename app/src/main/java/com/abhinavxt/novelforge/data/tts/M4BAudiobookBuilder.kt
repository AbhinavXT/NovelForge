package com.abhinavxt.novelforge.data.tts

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Codec helpers shared by the audiobook exporter: AAC encoding of PCM into an MP4 audio file ([encodePcmFileToM4a]) and the
 * Nero `chpl` chapter atom ([buildChplAtom]). Building whole books is done by `data/tts/export/BookAssembler`.
 */
object M4BAudiobookBuilder {

    private const val TAG = "M4BBuilder"

    /** Silence between chapters in milliseconds */
    private const val CHAPTER_GAP_MS = 500

    /** MediaCodec buffer timeout in microseconds */
    private const val CODEC_TIMEOUT_US = 10_000L



    /** Raw 16-bit mono PCM in [file], after [skipBytes] of header. */
    class PcmInput(
        val file: File,
        val skipBytes: Long = 0,
        /** Bytes to read after [skipBytes]; the rest of the file when unset (a WAV may have trailing chunks). */
        val maxBytes: Long = Long.MAX_VALUE,
        /** Runs just before the input is read (lazy decode); [file] is deleted after it is consumed. */
        val prepare: (suspend () -> Unit)? = null
    )

    /** Encode one PCM file to a single-track .m4a (used by the per-chapter AAC export). */
    suspend fun encodePcmFileToM4a(pcm: File, sampleRate: Int, bitrate: Int, outputFile: File) =
        encodePcmToM4a(listOf(PcmInput(pcm)), sampleRate, bitrate, outputFile)

    /**
     * Encode PCM inputs back to back (with a silent gap between them) to one AAC stream in an
     * M4A container. [onInputStart] gets each input's index and start time in microseconds.
     */
    suspend fun encodePcmToM4a(
        inputs: List<PcmInput>,
        sampleRate: Int,
        bitrate: Int,
        outputFile: File,
        onInputStart: (index: Int, startUs: Long) -> Unit = { _, _ -> }
    ) {
        // Configure AAC encoder
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var createdMuxer: MediaMuxer? = null
        var trackIndex = -1
        var muxerStarted = false

        // Total PCM samples processed — used to calculate timestamps
        var totalSamplesWritten = 0L
        val bufferInfo = MediaCodec.BufferInfo()

        // Silence between chapters: N samples of zeros
        val silenceSamples = (sampleRate * CHAPTER_GAP_MS) / 1000
        val silenceBytes = ByteArray(silenceSamples * 2) // 16-bit = 2 bytes per sample

        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            createdMuxer = muxer
            for ((fileIndex, input) in inputs.withIndex()) {
                currentCoroutineContext().ensureActive()
                // Record chapter start timestamp
                val chapterStartUs = (totalSamplesWritten * 1_000_000L) / sampleRate
                onInputStart(fileIndex, chapterStartUs)

                // Feed PCM to encoder
                input.prepare?.invoke()
                FileInputStream(input.file).use { fis ->
                    fis.channel.position(input.skipBytes)
                    var remaining = input.maxBytes

                    val readBuffer = ByteArray(8192)
                    var bytesRead: Int
                    var inputDone = false

                    while (!inputDone) {
                        currentCoroutineContext().ensureActive()
                        // Feed input
                        val inputIndex = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val inputBuffer = encoder.getInputBuffer(inputIndex)!!
                            bytesRead = if (remaining <= 0) -1 else fis.read(readBuffer, 0, minOf(minOf(readBuffer.size, inputBuffer.remaining()).toLong(), remaining).toInt())

                            if (bytesRead <= 0) {
                                // No more data from this chapter
                                encoder.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                                inputDone = true
                            } else {
                                inputBuffer.put(readBuffer, 0, bytesRead)
                                remaining -= bytesRead
                                val presentationTimeUs = (totalSamplesWritten * 1_000_000L) / sampleRate
                                encoder.queueInputBuffer(inputIndex, 0, bytesRead, presentationTimeUs, 0)
                                totalSamplesWritten += bytesRead / 2 // 16-bit = 2 bytes per sample
                            }
                        }

                        // Drain output
                        drainEncoder(encoder, muxer, bufferInfo, trackIndex, muxerStarted).let { (ti, ms) ->
                            if (ti >= 0) trackIndex = ti
                            if (ms) muxerStarted = true
                        }
                    }
                }

                if (input.prepare != null) input.file.delete()

                // Drain any remaining output after this chapter
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val result = drainEncoder(encoder, muxer, bufferInfo, trackIndex, muxerStarted)
                    if (result.first >= 0) trackIndex = result.first
                    if (result.second) muxerStarted = true
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                    if (outIdx < 0 && outIdx != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) break
                    if (outIdx >= 0) {
                        val buf = encoder.getOutputBuffer(outIdx)!!
                        if (muxerStarted && bufferInfo.size > 0) {
                            muxer.writeSampleData(trackIndex, buf, bufferInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                    }
                }

                // Add silence between chapters (not after the last one)
                if (fileIndex < inputs.size - 1) {
                    feedPcmToEncoder(encoder, muxer, silenceBytes, totalSamplesWritten,
                        sampleRate, bufferInfo, trackIndex, muxerStarted).let { (ti, ms, sw) ->
                        if (ti >= 0) trackIndex = ti
                        if (ms) muxerStarted = true
                        totalSamplesWritten += sw
                    }
                }
            }

            // Signal end of stream
            val finalInputIdx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
            if (finalInputIdx >= 0) {
                encoder.queueInputBuffer(finalInputIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }

            // Final drain
            var draining = true
            while (draining) {
                currentCoroutineContext().ensureActive()
                val outIdx = encoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val buf = encoder.getOutputBuffer(outIdx)!!
                        if (muxerStarted && bufferInfo.size > 0) {
                            muxer.writeSampleData(trackIndex, buf, bufferInfo)
                        }
                        val isEos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        encoder.releaseOutputBuffer(outIdx, false)
                        if (isEos) draining = false
                    }
                    else -> draining = false
                }
            }

        } finally {
            // Each step guarded so a failing stop() can't skip the releases or mask a cancel.
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { createdMuxer?.stop() }
            runCatching { createdMuxer?.release() }
        }

        Logger.d(TAG, "Encoded ${inputs.size} inputs, total ${totalSamplesWritten} samples")
    }

    /**
     * Drain available output from the encoder and write to the muxer.
     * Returns (trackIndex, muxerStarted) — either or both may have changed.
     */
    private fun drainEncoder(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        trackIndex: Int,
        muxerStarted: Boolean
    ): Pair<Int, Boolean> {
        var ti = trackIndex
        var ms = muxerStarted

        val outIdx = encoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
        when {
            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                if (!ms) {
                    ti = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    ms = true
                }
            }
            outIdx >= 0 -> {
                val outputBuffer = encoder.getOutputBuffer(outIdx)!!
                if (ms && bufferInfo.size > 0) {
                    muxer.writeSampleData(ti, outputBuffer, bufferInfo)
                }
                encoder.releaseOutputBuffer(outIdx, false)
            }
        }
        return ti to ms
    }

    /**
     * Feed a block of PCM data (e.g. silence) to the encoder.
     * Returns (trackIndex, muxerStarted, samplesWritten).
     */
    private suspend fun feedPcmToEncoder(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        pcmData: ByteArray,
        currentSamples: Long,
        sampleRate: Int,
        bufferInfo: MediaCodec.BufferInfo,
        trackIndex: Int,
        muxerStarted: Boolean
    ): Triple<Int, Boolean, Long> {
        var ti = trackIndex
        var ms = muxerStarted
        var offset = 0
        var samplesWritten = 0L

        while (offset < pcmData.size) {
            currentCoroutineContext().ensureActive()
            val inputIdx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
            if (inputIdx >= 0) {
                val inputBuffer = encoder.getInputBuffer(inputIdx)!!
                val bytesToWrite = minOf(pcmData.size - offset, inputBuffer.remaining())
                inputBuffer.put(pcmData, offset, bytesToWrite)
                val pts = ((currentSamples + samplesWritten) * 1_000_000L) / sampleRate
                encoder.queueInputBuffer(inputIdx, 0, bytesToWrite, pts, 0)
                offset += bytesToWrite
                samplesWritten += bytesToWrite / 2
            }
            // Drain output while feeding
            drainEncoder(encoder, muxer, bufferInfo, ti, ms).let { (t, m) ->
                if (t >= 0) ti = t
                if (m) ms = true
            }
        }
        return Triple(ti, ms, samplesWritten)
    }

    /**
     * Nero `chpl` atom, laid out as ffmpeg reads it:
     * [size:4]['chpl'][version:1 = 1][flags:3][reserved:4][count:1] then per chapter
     * [timestamp:8, 100 ns units][titleLength:1][title UTF-8]. The count is one byte, so at most 255.
     */
    internal fun buildChplAtom(chapters: List<ChapterMark>): ByteArray {
        require(chapters.size <= M4bPlan.MAX_CHAPTERS_PER_VOLUME) { "chpl holds at most 255 chapters" }
        val titles = chapters.map { truncateUtf8(it.title, 255) }
        val totalSize = 8 + 1 + 3 + 4 + 1 + titles.sumOf { 8 + 1 + it.size }
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(totalSize)
        buf.put("chpl".toByteArray(Charsets.US_ASCII))
        buf.put(1.toByte())
        buf.put(0); buf.put(0); buf.put(0)
        buf.putInt(0)
        buf.put(chapters.size.toByte())
        for ((i, ch) in chapters.withIndex()) {
            buf.putLong(ch.timestampUs * 10L)
            buf.put(titles[i].size.toByte())
            buf.put(titles[i])
        }
        return buf.array()
    }

    /** UTF-8 bytes of [s], cut to at most [max] bytes without splitting a character. */
    private fun truncateUtf8(s: String, max: Int): ByteArray {
        val bytes = s.toByteArray(Charsets.UTF_8)
        if (bytes.size <= max) return bytes
        var end = max
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOf(end)
    }



    /** A chapter marker with its start timestamp and title. */
    internal data class ChapterMark(
        val title: String,
        val timestampUs: Long  // microseconds from start of audiobook
    )
}
