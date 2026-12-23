package com.abhinavxt.novelforge.data.tts.export

import com.abhinavxt.novelforge.data.tts.GeneratedAudioData
import com.abhinavxt.novelforge.data.tts.ModelLru
import com.abhinavxt.novelforge.data.tts.SherpaOnnxWrapper
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One loaded Sherpa model, reduced to what the export needs (a fake in tests). Not thread-safe by itself. */
interface SherpaVoice {
    val sampleRate: Int
    val speakerCount: Int

    /** Null = nothing came out (empty or failed). */
    fun generate(text: String, speakerId: Int, speed: Float): GeneratedAudioData?
    fun release()
}

/** Adapter over the real native wrapper. */
class WrapperSherpaVoice(private val w: SherpaOnnxWrapper) : SherpaVoice {
    override val sampleRate get() = w.sampleRate
    override val speakerCount get() = w.speakerCount
    override fun generate(text: String, speakerId: Int, speed: Float) = w.generate(text, speakerId, speed)
    override fun release() = w.release()
}

/**
 * Export synthesiser on its own sherpa-onnx model(s); never touches the reader's engine.
 *
 * [narrator] is the job's model (spec speaker). A cast key is, in order: the narrator's model id or blank = narrator;
 * a speaker number of the narrator's model (Kokoro/multi-speaker); else another model folder, opened on demand through
 * [openExtra] and kept in an LRU of [maxResidentExtras] (1 = swapped one at a time, see [ExportMemoryPolicy]). A model
 * that is gone or fails to load reads as the narrator, like [com.abhinavxt.novelforge.data.tts.VoiceCast.restrictedTo].
 * All output is resampled to the narrator's rate.
 */
class SherpaExportSynth(
    private val narrator: SherpaVoice,
    private val voice: VoiceSpec,
    private val maxResidentExtras: Int = 1,
    private val openExtra: (modelId: String) -> SherpaVoice? = { null },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ExportSynth {
    override val sampleRate: Int = narrator.sampleRate

    private val lock = ReentrantLock() // native generate is not thread-safe; close() waits for a running call
    private var closed = false
    private val extras = ModelLru<SherpaVoice>(maxResidentExtras.coerceAtLeast(1)) { _, v -> v.release() }
    private val failed = HashSet<String>()

    override suspend fun synthesize(text: String, castKey: String?): ShortArray {
        require(text.length <= ExportSynth.MAX_SYNTH_CHARS) { "text longer than ${ExportSynth.MAX_SYNTH_CHARS} chars" }
        val sentences = SynthText.sentences(text)
        if (sentences.isEmpty()) return ShortArray(0)
        return withContext(dispatcher) {
            val out = PcmBuilder()
            val pause = SynthText.silence(voice.sentencePauseMs, sampleRate)
            for ((i, s) in sentences.withIndex()) {
                ensureActive()
                val pcm = lock.withLock {
                    check(!closed) { "synth closed" }
                    generate(s, castKey)
                }
                if (pcm == null) {
                    if (s.any { it.isLetterOrDigit() }) throw ExportSynthException("Voice produced no audio (native error, see log) for: ${s.take(40)}")
                    continue
                }
                if (i > 0 && out.size > 0 && pause > 0) out.addSilence(pause)
                out.add(pcm)
            }
            out.toArray()
        }
    }

    private fun generate(sentence: String, castKey: String?): ShortArray? {
        var target: SherpaVoice = narrator
        var sid = voice.speakerId
        val key = castKey?.takeIf { it.isNotBlank() && it != voice.modelId }
        if (key != null) {
            val n = key.toIntOrNull()
            if (n != null) {
                if (n in 0 until narrator.speakerCount) sid = n
            } else {
                extraFor(key)?.let { target = it; sid = 0 }
            }
        }
        val data = try {
            target.generate(sentence, sid, voice.speed)
        } catch (e: Exception) {
            throw ExportSynthException("Synthesis failed: ${e.message}", e)
        } ?: return null
        if (data.samples.isEmpty()) return null
        val f = if (data.sampleRate != sampleRate) SynthText.resample(data.samples, data.sampleRate, sampleRate) else data.samples
        return SynthText.toShorts(f)
    }

    private fun extraFor(modelId: String): SherpaVoice? {
        extras.get(modelId)?.let { return it }
        if (modelId in failed) return null
        val v = try { openExtra(modelId) } catch (e: Exception) { Logger.w("SherpaExportSynth", "cast model $modelId: ${e.message}"); null }
        if (v == null) { failed += modelId; return null }
        extras.put(modelId, v)
        return v
    }

    /**
     * Releases the models. Blocks until a running native generate call returns (up to one sentence), so call it off the
     * main thread: use [closeAsync] from a coroutine. Idempotent.
     */
    override fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            extras.clear()
            narrator.release()
        }
    }

    /** [close] on the IO dispatcher. */
    suspend fun closeAsync() = withContext(Dispatchers.IO) { close() }
}
