package com.abhinavxt.novelforge.data.tts.export

import android.app.ActivityManager
import android.content.Context
import com.abhinavxt.novelforge.data.tts.SherpaModelConfig
import com.abhinavxt.novelforge.data.tts.SherpaOnnxEngine
import com.abhinavxt.novelforge.data.tts.SherpaOnnxWrapper
import com.abhinavxt.novelforge.data.tts.VoiceCast
import com.abhinavxt.novelforge.util.Logger
import com.google.gson.Gson
import java.io.File

/** Where the factory finds models and loads them; a fake in tests. */
interface SherpaModelSource {
    /** Config of the downloaded model folder [modelId], or null if it is not (completely) installed. */
    fun configFor(modelId: String): SherpaModelConfig?

    /** Loads a model; null if the native load failed. [forExport] = use the export thread count. */
    fun load(config: SherpaModelConfig): SherpaVoice?
}

/** Real model source: the app's downloaded models folder, own native instances. */
class DiskSherpaModelSource(private val modelsDir: File) : SherpaModelSource {
    // Used only for its config detection; never initialised, so it holds no model.
    private val detector by lazy { SherpaOnnxEngine(modelsDir) }

    override fun configFor(modelId: String): SherpaModelConfig? {
        if (modelId.isBlank() || modelId.contains('/') || modelId.contains("..")) return null
        val dir = File(modelsDir, modelId)
        if (!dir.isDirectory) return null
        return detector.detectModelConfig(dir)
    }

    override fun load(config: SherpaModelConfig): SherpaVoice? {
        val threads = SherpaOnnxWrapper.exportThreads(SherpaOnnxWrapper.playbackThreads(config))
        return SherpaOnnxWrapper.create(config, threads)?.let { WrapperSherpaVoice(it) }
    }
}

/**
 * Maps a [VoiceSpec] to its own synthesiser (design D2). Never reads the reader's engine. A model or system voice that
 * is gone throws [VoiceMissingException]; a load that fails otherwise throws [ExportSynthException].
 */
class ExportSynthFactory(
    private val sherpa: SherpaModelSource,
    private val systemBackend: suspend () -> SystemTtsBackend,
    private val systemTempDir: File,
    private val memory: () -> ExportMemoryPolicy.DeviceMemory,
    /** Model folder the reader keeps resident right now (null = none); the export's models must fit next to it. */
    private val readerModelId: () -> String? = { null },
) : SynthFactory {

    override suspend fun open(voice: VoiceSpec): ExportSynth = when (voice.engine) {
        ExportEngine.SHERPA -> openSherpa(voice)
        ExportEngine.SYSTEM -> SystemExportSynth.create(systemBackend(), voice, systemTempDir)
    }

    private fun openSherpa(voice: VoiceSpec): ExportSynth {
        val id = voice.modelId?.takeIf { it.isNotBlank() } ?: throw VoiceMissingException("No voice model chosen")
        val config = sherpa.configFor(id) ?: throw VoiceMissingException("Voice $id is not installed")
        val extras = castModels(voice, id)
        val plan = ExportMemoryPolicy.planCast(
            narratorBytes = modelBytes(config),
            extraModelBytes = extras.values.map { modelBytes(it) },
            mem = memory(),
            readerModelBytes = modelBytesOf(readerModelId()),
        )
        val narrator = sherpa.load(config) ?: throw ExportSynthException("Voice $id could not be loaded")
        return SherpaExportSynth(
            narrator = narrator,
            voice = voice,
            maxResidentExtras = plan.maxResidentExtras,
            openExtra = { mid ->
                val cfg = extras[mid]
                if (cfg == null) null else sherpa.load(cfg).also { if (it == null) Logger.w(TAG, "cast model $mid failed to load") }
            },
        )
    }

    /** Installed model folders the snapshotted cast refers to (speaker numbers and gone models are skipped). */
    private fun castModels(voice: VoiceSpec, narratorId: String): Map<String, SherpaModelConfig> {
        val json = voice.castJson?.takeIf { it.isNotBlank() } ?: return emptyMap()
        val cast = try { Gson().fromJson(json, VoiceCast::class.java) } catch (e: Exception) { null }
        if (cast == null || !cast.enabled) return emptyMap()
        val ids = (cast.characters.values + listOfNotNull(cast.otherDialogue))
            .filter { it.toIntOrNull() == null && it != narratorId && it.isNotBlank() }.distinct()
        val out = LinkedHashMap<String, SherpaModelConfig>()
        for (m in ids) sherpa.configFor(m)?.let { out[m] = it }
        return out
    }

    private fun modelBytes(c: SherpaModelConfig): Long = modelFileBytes(c)

    /** File size of an installed model folder, 0 if unknown or gone. */
    fun modelBytesOf(modelId: String?): Long =
        modelId?.takeIf { it.isNotBlank() }?.let { sherpa.configFor(it) }?.let { modelFileBytes(it) } ?: 0L

    companion object {
        private const val TAG = "ExportSynthFactory"

        /** Production wiring: models under filesDir/tts_models (same place the downloader writes), system TTS in cache. */
        fun deviceMemory(am: ActivityManager): ExportMemoryPolicy.DeviceMemory {
            val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            return ExportMemoryPolicy.DeviceMemory(info.availMem, am.memoryClass, am.isLowRamDevice)
        }

        fun modelFileBytes(c: SherpaModelConfig): Long =
            listOfNotNull(c.modelPath, c.vocoderPath, c.voicesPath).sumOf { File(it).length() }

        fun forContext(context: Context, readerModelId: () -> String? = { null }): ExportSynthFactory {
            val app = context.applicationContext
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            return ExportSynthFactory(
                sherpa = DiskSherpaModelSource(File(app.filesDir, "tts_models")),
                systemBackend = { AndroidSystemTts.open(app) },
                systemTempDir = File(app.cacheDir, "export_tts"),
                memory = { deviceMemory(am) },
                readerModelId = readerModelId,
            )
        }
    }
}
