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

/**
 * MP3 (CBR, mono, 16-bit PCM in) for per-chapter files, using jump3r (pure-Java LAME port, LGPL-2.1+).
 *
 * The low-level `Lame` classes are driven directly; jump3r's `LameEncoder` wrapper is not used because it depends on
 * `javax.sound.sampled`, which Android does not have. No Xing/Info frame is written (CBR needs none), so the output
 * is a plain stream: ID3v2.4 tag (via [Id3Writer]) followed by frames, written to disk as they are produced.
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
        private val gfp: LameGlobalFlags = initLame(lame, sampleRate, kbps)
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
                out.write(Id3Writer.build(tags))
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
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("MP3 encoding cancelled")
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
            try {
                currentCoroutineContext().ensureActive()
                val bytes = lame.lame_encode_flush(gfp, mp3Buf, 0, mp3Buf.size)
                if (bytes < 0) throw java.io.IOException("MP3 encoder error $bytes")
                out.write(mp3Buf, 0, bytes)
                out.close()
                currentCoroutineContext().ensureActive()
            } catch (e: Throwable) {
                abort()
                throw e
            }
            finished = true
            release()
            return samples * 1000 / sampleRate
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

        /** Mirrors what jump3r's LameEncoder wires up, minus the javax.sound types. Mono in, mono out, CBR. */
        private fun initLame(lame: Lame, sampleRate: Int, kbps: Int): LameGlobalFlags {
            val ga = GainAnalysis(); val bs = BitStream(); val p = Presets(); val qupvt = QuantizePVT()
            val qu = Quantize(); val vbr = VBRTag(); val ver = Version(); val id3 = ID3Tag()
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
            gfp.bWriteVbrTag = false
            gfp.findReplayGain = false
            val rc = lame.lame_init_params(gfp)
            require(rc >= 0) { "MP3 parameters not supported (rate $sampleRate Hz, $kbps kbps): $rc" }
            return gfp
        }
    }
}
