package com.abhinavxt.novelforge.data.tts.export

/**
 * Decides whether a running export job should park as WAITING(LOW_MEMORY): the reader is speaking with a Sherpa model
 * and the job's own model is heavy while memory is short ([ExportMemoryPolicy.shouldPause]). Pure glue over
 * lambdas so tests use fakes; the worker polls it through its stop signal and stays the only writer of job status.
 */
class ExportMemoryGate(
    /** Model folder the reader is speaking with right now; null = reader silent or not on Sherpa. */
    private val readerPlayingModelId: () -> String?,
    /** File size of an installed model folder (0 if unknown). */
    private val modelBytes: (String) -> Long,
    private val memory: () -> ExportMemoryPolicy.DeviceMemory,
) {
    private val sizes = HashMap<String, Long>()

    /** True when the job with [specJson] must wait now. System-voice jobs and unreadable specs never pause. */
    fun shouldPause(specJson: String?): Boolean {
        if (readerPlayingModelId() == null) return false
        val voice = ExportSpec.fromJson(specJson)?.voice ?: return false
        if (voice.engine != ExportEngine.SHERPA) return false
        val id = voice.modelId?.takeIf { it.isNotBlank() } ?: return false
        val bytes = synchronized(sizes) { sizes.getOrPut(id) { modelBytes(id) } }
        return ExportMemoryPolicy.shouldPause(readerPlaying = true, modelFileBytes = bytes, mem = memory())
    }
}
