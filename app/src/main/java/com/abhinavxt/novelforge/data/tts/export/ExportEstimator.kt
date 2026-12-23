package com.abhinavxt.novelforge.data.tts.export

/** Previously measured rates for a voice; null fields fall back to engine defaults. */
data class MeasuredRates(
    /** Spoken characters per second of audio at speed 1.0. */
    val charsPerAudioSec: Double? = null,
    /** Real-time factor: seconds of synthesis per second of audio (0.3 = 3x faster than real time). */
    val rtf: Double? = null,
)

data class ExportEstimate(
    val audioSeconds: Long,
    val bytes: Long,
    /** Wall-clock seconds to synthesise and encode on this phone. */
    val makeSeconds: Long,
)

/** Pure estimates for the dialog's estimate card, the space preflight and the first notification ETA. */
object ExportEstimator {
    /** ~150 words/min at 1.0x. */
    const val DEFAULT_CHARS_PER_AUDIO_SEC = 15.0
    const val DEFAULT_RTF_SHERPA = 0.35
    const val DEFAULT_RTF_SYSTEM = 0.6
    const val DEFAULT_SAMPLE_RATE = 22050
    /** Silence appended after each chapter (matches the M4B chapter gap). */
    const val CHAPTER_GAP_MS = 500L
    /** Encoding / assembly overhead on top of synthesis time. */
    const val ENCODE_OVERHEAD = 1.05
    /** Container overhead on compressed formats. */
    const val CONTAINER_OVERHEAD = 1.02

    fun defaultRtf(engine: ExportEngine) = if (engine == ExportEngine.SHERPA) DEFAULT_RTF_SHERPA else DEFAULT_RTF_SYSTEM

    fun estimate(
        totalChars: Long,
        chapterCount: Int,
        spec: ExportSpec,
        measured: MeasuredRates? = null,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): ExportEstimate {
        if (totalChars <= 0 || chapterCount <= 0) return ExportEstimate(0, 0, 0)
        val speed = spec.voice.speed.coerceIn(0.25f, 4f).toDouble()
        val cps = (measured?.charsPerAudioSec ?: DEFAULT_CHARS_PER_AUDIO_SEC).coerceAtLeast(1.0)
        val rtf = (measured?.rtf ?: defaultRtf(spec.voice.engine)).coerceAtLeast(0.01)
        val audioSec = totalChars / (cps * speed) + chapterCount * CHAPTER_GAP_MS / 1000.0
        val bytes = when (spec.format) {
            ExportFormat.WAV_CHAPTERS -> audioSec * sampleRate * 2 + chapterCount * 44L
            else -> audioSec * spec.bitrateKbps.coerceAtLeast(8) * 1000 / 8 * CONTAINER_OVERHEAD
        }
        val make = audioSec * rtf * ENCODE_OVERHEAD
        return ExportEstimate(Math.round(audioSec), Math.round(bytes), Math.round(make))
    }

    /**
     * Remaining time from progress so far (design §Notifications): remainingChars × (synthMsSpent / doneChars).
     * Null until there is something to extrapolate from.
     */
    fun remainingSeconds(remainingChars: Long, doneChars: Long, synthMsSpent: Long): Long? {
        if (doneChars <= 0 || synthMsSpent <= 0) return null
        return Math.round(remainingChars.coerceAtLeast(0) * (synthMsSpent / 1000.0 / doneChars))
    }
}
