package com.abhinavxt.novelforge.data.tts.export

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * [SegmentRemuxer] on MediaExtractor + MediaMuxer: copies AAC access units without decoding. All inputs must share one
 * audio format (same voice and bitrate). Timestamps are rebuilt per input from its own first sample so that segments
 * line up back to back; each input's length is the end of its last frame. Device-only (needs the Android media stack).
 */
class MediaMuxerRemuxer : SegmentRemuxer {
    override suspend fun remux(inputs: List<File>, output: File, check: () -> Unit, firstIsOldVolume: Boolean): List<Long> {
        require(inputs.isNotEmpty()) { "Nothing to remux" }
        output.delete()
        val lengths = ArrayList<Long>(inputs.size)
        var muxer: MediaMuxer? = null
        var started = false
        var track = -1
        var refMime: String? = null
        var refRate = 0
        var refChannels = 0
        var refCsd: ByteBuffer? = null
        var offsetUs = 0L
        val buf = ByteBuffer.allocate(BUFFER_BYTES)
        val info = MediaCodec.BufferInfo()
        try {
            muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            for (f in inputs) {
                currentCoroutineContext().ensureActive()
                check()
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(f.path)
                    val t = (0 until ex.trackCount).firstOrNull {
                        ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    } ?: throw IOException("${f.name} has no audio track")
                    val fmt = ex.getTrackFormat(t)
                    val mime = fmt.getString(MediaFormat.KEY_MIME)
                    val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (!started) {
                        track = muxer.addTrack(fmt)
                        muxer.start()
                        started = true
                        refMime = mime; refRate = rate; refChannels = ch
                        if (!(firstIsOldVolume && lengths.isEmpty())) refCsd = csd(fmt)
                    } else if (mime != refMime || rate != refRate || ch != refChannels) {
                        throw IOException("${f.name} was made with a different voice or format and cannot be joined")
                    }
                    // The AAC config (profile, rate, channels) must match between segments; the old volume is exempt.
                    val isOld = firstIsOldVolume && lengths.isEmpty()
                    if (!isOld) {
                        val c = csd(fmt)
                        if (refCsd == null) refCsd = c
                        else if (c != null && c != refCsd) throw IOException("${f.name} uses a different audio encoding than the other chapters and cannot be joined. Re-export the book.")
                    }
                    ex.selectTrack(t)
                    var first = -1L
                    var last = 0L
                    var prev = -1L
                    var frameUs = 1024L * 1_000_000L / rate
                    var n = 0
                    while (true) {
                        buf.clear()
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) break
                        val time = ex.sampleTime
                        if (first < 0) first = time
                        if (prev >= 0 && time > prev) frameUs = time - prev
                        prev = time
                        last = time
                        info.set(
                            0, size, offsetUs + (time - first),
                            if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0,
                        )
                        muxer.writeSampleData(track, buf, info)
                        ex.advance()
                        if (++n % 4096 == 0) { currentCoroutineContext().ensureActive(); check() }
                    }
                    if (first < 0) throw IOException("${f.name} contains no audio")
                    val lengthUs = (last - first) + frameUs
                    offsetUs += lengthUs
                    lengths += lengthUs / 1000L
                } finally {
                    ex.release()
                }
            }
            if (started) { muxer.stop(); started = false }
            return lengths
        } catch (t: Throwable) {
            output.delete()
            throw t
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    private fun csd(f: MediaFormat): ByteBuffer? = if (f.containsKey("csd-0")) f.getByteBuffer("csd-0")?.duplicate() else null

    private companion object {
        const val BUFFER_BYTES = 256 * 1024
    }
}
