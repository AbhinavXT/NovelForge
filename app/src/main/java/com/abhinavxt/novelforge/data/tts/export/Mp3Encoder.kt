package com.abhinavxt.novelforge.data.tts.export

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * MP3 (CBR, mono, 16-bit PCM in) for per-chapter files, using jump3r (pure-Java LAME port, LGPL-2.1+).
 *
 * The low-level `Lame` classes are driven directly; jump3r's `LameEncoder` wrapper is not used because it depends on
 * `javax.sound.sampled`, which Android does not have. Output: ID3v2.4 tag (via [Id3Writer]), then frames written to disk as they are produced; the first frame is a LAME Info header patched in at [Session.finish].
 * A partial file is deleted on failure, cancellation or [Session.close] before [Session.finish].
 */
class Mp3Encoder : AudioEncoder {
    override val format = ExportFormat.MP3_CHAPTERS

    override fun open(sampleRate: Int, bitrateKbps: Int, tags: AudioTags, file: File): AudioEncoder.Session =
        Mp3Session(sampleRate, bitrateKbps, tags, file)

    private class Mp3Session(
        private val sampleRate: Int,
        kbps: Int,
        tags: AudioTags,
        private val file: File,
    ) : AudioEncoder.Session {
        private val lame = Lame()
        private val vbr = VBRTag()
        private val gfp: LameGlobalFlags = initLame(lame, vbr, sampleRate, kbps)
        private var tagOffset = 0L
        private val out: BufferedOutputStream
        private val mp3Buf = ByteArray(CHUNK_SAMPLES * 5 / 4 + 7200)
        private val left = IntArray(CHUNK_SAMPLES)
        private var samples = 0L
        private var finished = false
        private var closed = false

        init {
            try {
                file.parentFile?.mkdirs()
                out = BufferedOutputStream(FileOutputStream(file), 65536)
                val id3 = Id3Writer.build(tags)
                out.write(id3)
                tagOffset = id3.size.toLong()
            } catch (e: Throwable) {
                runCatching { lame.lame_close(gfp) }
                file.delete()
                throw e
            }
        }

        override fun write(pcm: ShortArray, offset: Int, length: Int) {
            check(!finished && !closed) { "finished" }
            try {
                var i = offset
                val end = offset + length
                while (i < end) {
                    if (Thread.interrupted()) {
                        Thread.currentThread().interrupt() // keep the flag for the caller
                        throw InterruptedException("MP3 encoding cancelled")
                    }
                    val n = minOf(CHUNK_SAMPLES, end - i)
                    // LAME's int input is 32-bit full scale; 16-bit samples are shifted up.
                    for (j in 0 until n) left[j] = pcm[i + j].toInt() shl 16
                    val bytes = lame.lame_encode_buffer_int(gfp, left, left, n, mp3Buf, 0, mp3Buf.size)
                    if (bytes < 0) throw java.io.IOException("MP3 encoder error $bytes")
                    out.write(mp3Buf, 0, bytes)
                    i += n
                }
                samples += length
            } catch (e: Throwable) {
                abort()
                throw e
            }
        }

        override suspend fun finish(): Long {
            if (finished) return samples * 1000 / sampleRate
            check(!closed) { "MP3 session already failed or closed" }
            try {
                currentCoroutineContext().ensureActive()
                val bytes = lame.lame_encode_flush(gfp, mp3Buf, 0, mp3Buf.size)
                if (bytes < 0) throw java.io.IOException("MP3 encoder error $bytes")
                out.write(mp3Buf, 0, bytes)
                out.close()
                currentCoroutineContext().ensureActive()
                writeLameTag()
            } catch (e: Throwable) {
                abort()
                throw e
            }
            finished = true
            release()
            return samples * 1000 / sampleRate
        }

        /** Overwrites the placeholder first frame with LAME's Info frame (frame count, delay/padding) for exact duration and gapless play. */
        private fun writeLameTag() {
            val tag = ByteArray(MAX_TAG_FRAME)
            val n = vbr.getLameTagFrame(gfp, tag)
            if (n <= 0) return
            RandomAccessFile(file, "rw").use { raf ->
                // Only patch if a frame header with room for the tag sits where the placeholder should be.
                if (raf.length() < tagOffset + n + 4) return
                raf.seek(tagOffset)
                val h = raf.readInt()
                if (h ushr 20 != 0xFFF || tag[0] != h.ushr(24).toByte()) return
                raf.seek(tagOffset); raf.write(tag, 0, n)
            }
        }

        override fun close() {
            if (!finished) abort() else release()
        }

        private fun abort() {
            runCatching { out.close() }
            release()
            file.delete()
        }

        private fun release() {
            if (!closed) { closed = true; runCatching { lame.lame_close(gfp) } }
        }
    }

    companion object {
        /** Samples per encode call; also the size of the reusable int buffer. */
        private const val CHUNK_SAMPLES = 8192
        private const val MAX_TAG_FRAME = 2880

        /** Mirrors what jump3r's LameEncoder wires up, minus the javax.sound types. Mono in, mono out, CBR. */
        private fun initLame(lame: Lame, vbr: VBRTag, sampleRate: Int, kbps: Int): LameGlobalFlags {
            val ga = GainAnalysis(); val bs = BitStream(); val p = Presets(); val qupvt = QuantizePVT()
            val qu = Quantize(); val ver = Version(); val id3 = ID3Tag()
            val rv = Reservoir(); val tak = Takehiro(); val mpg = MPGLib(); val intf = Interface(); val common = Common()
            lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg)
            bs.setModules(ga, mpg, ver, vbr)
            id3.setModules(bs, ver)
            p.setModules(lame)
            qu.setModules(bs, rv, qupvt, tak)
            qupvt.setModules(tak, rv, lame.enc.psy)
            rv.setModules(bs)
            tak.setModules(qupvt)
            vbr.setModules(lame, bs, ver)
            mpg.setModules(intf, common)
            intf.setModules(vbr, common)

            val gfp = lame.lame_init()
            gfp.num_channels = 1
            gfp.in_samplerate = sampleRate
            gfp.mode = MPEGMode.MONO
            gfp.brate = kbps
            gfp.quality = 5
            id3.id3tag_init(gfp)
            gfp.write_id3tag_automatic = false // we write our own ID3v2.4 tag
            gfp.bWriteVbrTag = true // reserves the first frame for the Info tag, written in finish()
            gfp.findReplayGain = false
            val rc = lame.lame_init_params(gfp)
            require(rc >= 0) { "MP3 parameters not supported (rate $sampleRate Hz, $kbps kbps): $rc" }
            return gfp
        }
    }
}
