package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.abhinavxt.novelforge.data.tts.Resample
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/** The Android TextToSpeech instance reduced to what the export needs (a fake in tests). */
interface SystemTtsBackend {
    /** Names of the installed voices; empty when the engine can't list them. */
    val voiceNames: Set<String>

    /** Selects a voice for the following calls. False if unknown. */
    fun setVoice(name: String): Boolean

    /** Writes [text] as a WAV file. False on engine error. Must stop and return on cancellation. */
    suspend fun synthesizeToWav(text: String, file: File, speed: Float, pitch: Float): Boolean

    fun shutdown()
}

/** PCM from the WAV files `TextToSpeech.synthesizeToFile` writes. */
internal object WavPcm {
    class Audio(val sampleRate: Int, val samples: ShortArray)

    /** Parses 16-bit PCM WAV bytes (first channel only); null if it is not one. Tolerates streamed (unpatched) sizes. */
    fun parse(bytes: ByteArray): Audio? {
        if (bytes.size < 12 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 0; var channels = 1; var bits = 16
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4).toLong() and 0xFFFFFFFFL
            val body = pos + 8
            if (id == "fmt " && body + 16 <= bytes.size) {
                channels = bb.getShort(body + 2).toInt().coerceAtLeast(1)
                rate = bb.getInt(body + 4)
                bits = bb.getShort(body + 14).toInt()
            } else if (id == "data") {
                if (rate <= 0 || bits != 16) return null
                val avail = (bytes.size - body).toLong()
                val len = (if (size == 0L || size > avail) avail else size).toInt()
                val frames = len / (2 * channels)
                val out = ShortArray(frames) { bb.getShort(body + it * 2 * channels) }
                return Audio(rate, out)
            }
            pos = body + size.toInt() + (size.toInt() and 1)
            if (size > bytes.size) break
        }
        return null
    }
}

/**
 * Export synthesiser on Android's TextToSpeech (Google or any system voice), via synthesizeToFile per piece.
 * The rate is fixed by a probe at [create]; other voices' audio is resampled to it. Not thread-safe.
 */
class SystemExportSynth private constructor(
    private val backend: SystemTtsBackend,
    private val voice: VoiceSpec,
    override val sampleRate: Int,
    private val tempDir: File,
    private val maxInput: Int,
    private val dispatcher: CoroutineDispatcher,
) : ExportSynth {
    private var current: String? = voice.systemVoiceName
    private var closed = false
    private val seq = AtomicLong()

    override suspend fun synthesize(text: String, castKey: String?): ShortArray {
        require(text.length <= ExportSynth.MAX_SYNTH_CHARS) { "text longer than ${ExportSynth.MAX_SYNTH_CHARS} chars" }
        check(!closed) { "synth closed" }
        val sentences = SynthText.sentences(text)
        if (sentences.isEmpty()) return ShortArray(0)
        // With no pause between sentences several share one call (fewer engine round trips).
        val units = if (voice.sentencePauseMs > 0) sentences else group(sentences)
        val key = castKey?.takeIf { it.isNotBlank() && it in backend.voiceNames }
        selectVoice(key ?: voice.systemVoiceName)
        val out = PcmBuilder()
        val pause = SynthText.silence(voice.sentencePauseMs, sampleRate)
        for ((i, u) in units.withIndex()) {
            currentCoroutineContext().ensureActive()
            val pcm = one(u) ?: continue
            if (i > 0 && out.size > 0 && pause > 0) out.addSilence(pause)
            out.add(pcm)
        }
        return out.toArray()
    }

    private fun group(sentences: List<String>): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (s in sentences) {
            if (cur.isNotEmpty() && cur.length + 1 + s.length > maxInput) { out += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(s)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun selectVoice(name: String?) {
        if (name == null || name == current) return
        if (backend.setVoice(name)) current = name
    }

    private suspend fun one(text: String): ShortArray? {
        val file = File(tempDir, "export_sys_${seq.incrementAndGet()}.wav")
        try {
            val ok = backend.synthesizeToWav(text, file, voice.speed, voice.pitch)
            if (!ok) {
                if (text.any { it.isLetterOrDigit() }) throw ExportSynthException("System voice failed for: ${text.take(40)}")
                return null
            }
            val audio = withContext(dispatcher) { if (file.exists()) WavPcm.parse(file.readBytes()) else null }
            if (audio == null || audio.samples.isEmpty()) return null
            return if (audio.sampleRate == sampleRate) audio.samples
            else SynthText.toShorts(Resample.linear(shortsToFloat(audio.samples), audio.sampleRate, sampleRate))
        } finally {
            file.delete()
        }
    }

    private fun shortsToFloat(s: ShortArray) = FloatArray(s.size) { s[it] / 32768f }

    override fun close() {
        if (closed) return
        closed = true
        backend.shutdown()
    }

    companion object {
        private const val PROBE = "Ready."

        /**
         * Opens the narrator voice and probes the engine for its sample rate. Throws [VoiceMissingException] when the
         * named voice is not installed, [ExportSynthException] when the engine does not answer.
         */
        suspend fun create(
            backend: SystemTtsBackend,
            voice: VoiceSpec,
            tempDir: File,
            maxInput: Int = 3900,
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): SystemExportSynth {
            try {
                voice.systemVoiceName?.let { name ->
                    if (name !in backend.voiceNames || !backend.setVoice(name)) throw VoiceMissingException("System voice $name is not installed")
                }
                tempDir.mkdirs()
                val probe = File(tempDir, "export_sys_probe.wav")
                val rate = try {
                    if (!backend.synthesizeToWav(PROBE, probe, voice.speed, voice.pitch)) throw ExportSynthException("System voice did not answer")
                    withContext(dispatcher) { WavPcm.parse(probe.readBytes())?.sampleRate }
                        ?: throw ExportSynthException("System voice wrote unreadable audio")
                } finally {
                    probe.delete()
                }
                return SystemExportSynth(backend, voice, rate, tempDir, maxInput, dispatcher)
            } catch (e: Throwable) {
                backend.shutdown()
                throw e
            }
        }
    }
}

/** The real backend. Device-only: needs the TTS service. TextToSpeech is created and driven on the main thread. */
class AndroidSystemTts private constructor(private val tts: TextToSpeech) : SystemTtsBackend {
    private val waiting = ConcurrentHashMap<String, (Boolean) -> Unit>()
    private val ids = AtomicLong()

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { utteranceId?.let { waiting.remove(it) }?.invoke(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { utteranceId?.let { waiting.remove(it) }?.invoke(false) }
            override fun onError(utteranceId: String?, errorCode: Int) { utteranceId?.let { waiting.remove(it) }?.invoke(false) }
        })
    }

    override val voiceNames: Set<String>
        get() = runCatching { tts.voices?.map { it.name }?.toSet() }.getOrNull().orEmpty()

    override fun setVoice(name: String): Boolean {
        val v = runCatching { tts.voices?.firstOrNull { it.name == name } }.getOrNull() ?: return false
        return tts.setVoice(v) == TextToSpeech.SUCCESS
    }

    override suspend fun synthesizeToWav(text: String, file: File, speed: Float, pitch: Float): Boolean =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                val id = "nf_export_${ids.incrementAndGet()}"
                waiting[id] = { ok -> if (cont.isActive) cont.resume(ok) }
                tts.setSpeechRate(speed)
                tts.setPitch(pitch)
                if (tts.synthesizeToFile(text, Bundle(), file, id) == TextToSpeech.ERROR) {
                    waiting.remove(id)
                    cont.resume(false)
                }
                cont.invokeOnCancellation { waiting.remove(id); tts.stop() }
            }
        }

    override fun shutdown() {
        waiting.clear()
        runCatching { tts.shutdown() }
    }

    companion object {
        /** Binds the user's default system engine (or the platform default). Throws [ExportSynthException] if it fails. */
        suspend fun open(context: Context): AndroidSystemTts = withContext(Dispatchers.Main.immediate) {
            val app = context.applicationContext
            val engine = runCatching {
                android.provider.Settings.Secure.getString(app.contentResolver, "tts_default_synth")
            }.getOrNull()
            suspendCancellableCoroutine { cont ->
                var created: TextToSpeech? = null
                val listener = TextToSpeech.OnInitListener { status ->
                    val t = created
                    if (!cont.isActive) { t?.shutdown(); return@OnInitListener }
                    if (status == TextToSpeech.SUCCESS && t != null) cont.resume(AndroidSystemTts(t))
                    else { t?.shutdown(); cont.resumeWith(Result.failure(ExportSynthException("System TTS could not start"))) }
                }
                created = if (engine != null) TextToSpeech(app, listener, engine) else TextToSpeech(app, listener)
                cont.invokeOnCancellation { created?.shutdown() }
            }
        }
    }
}
