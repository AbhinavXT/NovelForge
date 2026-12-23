package com.abhinavxt.novelforge.data.tts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import com.abhinavxt.novelforge.MainActivity
import com.abhinavxt.novelforge.R
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Exports chapter text as a WAV audio file using either:
 *  - Sherpa-ONNX (on-device neural TTS) — generates raw PCM samples
 *  - Google TTS — uses synthesizeToFile() to produce per-sentence WAVs
 *
 * Flow:
 *   1. Split chapter text into sentences
 *   2. Generate audio per sentence (engine-dependent)
 *   3. Stream PCM to a temp file (constant memory)
 *   4. Write final WAV to Music/NovelReader/ via MediaStore (Android 10+)
 *      or direct file I/O (Android 9 and below)
 *
 * Exposes [exportState] as a StateFlow for UI observation.
 */
/** Extensions of exported chapter audio: WAV, or AAC in an MP4 container. */
internal val CHAPTER_AUDIO_EXTENSIONS = setOf("wav", "m4a")

/** AAC bitrate for per-chapter .m4a exports (mono speech). */
private const val CHAPTER_AAC_BITRATE = 64_000

class AudioExporter(
    private val context: Context,
    private val ttsManager: com.abhinavxt.novelforge.data.TTSManager
) {
    companion object {
        private const val TAG = "AudioExporter"
        /** Public Music subfolder every export, M4B build and merge reads and writes (exact case matters under scoped storage). */
        internal const val SUBFOLDER = "NovelForge"

        /** The one place that resolves a novel's audio folder; [novelFolder] is already sanitized. */
        internal fun novelAudioDir(novelFolder: String): File =
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "$SUBFOLDER/$novelFolder")

        /** Same sanitization as the exported file and folder names. */
        internal fun sanitizeName(name: String): String =
            name.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").replace(Regex("\\s+"), "_").take(100)
        private const val SILENCE_BETWEEN_SENTENCES_MS = 300
        private const val SILENCE_BETWEEN_PARAGRAPHS_MS = 600

        // Export progress notification
        private const val EXPORT_CHANNEL_ID = "audio_export_channel"
        const val EXPORT_NOTIFICATION_ID = 2001
    }

    // Own scope — survives ViewModel destruction so exports continue in background
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val exportJobs = mutableSetOf<Job>() // guarded by itself; Cancel must reach every running export
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createExportNotificationChannel()
    }

    private fun createExportNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                EXPORT_CHANNEL_ID,
                "Audio Export",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows audio export progress"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    /**
     * Show or update the export progress notification.
     */
    private fun showExportNotification(chapterTitle: String, sentence: Int, total: Int, progress: Float) {
        notificationManager.notify(
            EXPORT_NOTIFICATION_ID,
            buildExportNotification("Exporting: $chapterTitle", "Sentence $sentence / $total", (progress * 100).toInt())
        )
    }

    /** The one progress notification; also used by [ExportForegroundService] as its foreground notification. */
    fun buildExportNotification(title: String, text: String, percent: Int?): android.app.Notification {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            context, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelPending = PendingIntent.getService(
            context, 1,
            Intent(context, ExportForegroundService::class.java).setAction(ExportForegroundService.ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, EXPORT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText("Novel Forge")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Cancel", cancelPending)
            .setProgress(100, percent ?: 0, percent == null)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setSilent(true)
            .build()
    }

    /**
     * Show a completion notification and dismiss the progress one.
     */
    private fun showExportCompleteNotification(chapterTitle: String) {
        // Dismiss progress notification
        notificationManager.cancel(EXPORT_NOTIFICATION_ID)

        val notification = NotificationCompat.Builder(context, EXPORT_CHANNEL_ID)
            .setContentTitle("Export Complete")
            .setContentText(chapterTitle)
            .setSubText("Novel Forge")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        notificationManager.notify(EXPORT_NOTIFICATION_ID + 1, notification)
    }

    /**
     * Dismiss export notifications (e.g. on cancel).
     */
    private fun dismissExportNotification() {
        notificationManager.cancel(EXPORT_NOTIFICATION_ID)
    }

    // ── State ────────────────────────────────────────────────────

    sealed interface ExportState {
        companion object {
            private val stamps = java.util.concurrent.atomic.AtomicLong()
            /**
             * Makes every message a distinct value: the state is a StateFlow, which drops a value equal to the current
             * one, so an identical message while the last was still on screen (a second tap on Range) showed nothing.
             */
            fun nextStamp(): Long = stamps.incrementAndGet()
        }

        object Idle : ExportState
        data class Exporting(
            val chapterId: String,
            val progress: Float,        // 0.0 to 1.0
            val currentSentence: Int,
            val totalSentences: Int
        ) : ExportState
        data class Completed(val chapterId: String, val filePath: String) : ExportState
        data class Error(val chapterId: String, val message: String, val stamp: Long = nextStamp()) : ExportState
        /** Final summary of a bulk export; one state so it cannot overwrite or be overwritten by per-chapter ones. */
        data class Message(val text: String, val isError: Boolean, val stamp: Long = nextStamp()) : ExportState
    }

    private val _exportState = MutableStateFlow<ExportState>(ExportState.Idle)
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    // Track which chapters are currently exporting
    /** Chapters saved by the bulk export in progress; reported if it is cancelled. */
    private val bulkSaved = BulkSavedCounters()

    private val _exportingChapters = MutableStateFlow<Set<String>>(emptySet())
    val exportingChapters: StateFlow<Set<String>> = _exportingChapters.asStateFlow()

    // ── Public API ───────────────────────────────────────────────

    /**
     * Check if a chapter's audio has already been exported for a specific voice.
     * If voiceName is null, checks if ANY voice export exists.
     */
    fun isChapterExported(novelTitle: String, chapterTitle: String, voiceName: String? = null): Boolean {
        val novelFolder = sanitizeFilename(novelTitle)
        val chapterPrefix = sanitizeFilename(chapterTitle)
        val novelDir = novelAudioDir(novelFolder)
        if (!novelDir.exists()) return false

        return if (voiceName != null) {
            // Check for exact voice match: "Chapter_1_Amy_Low.wav" or .m4a
            val voiceSuffix = sanitizeFilename(voiceName)
            val expectedName = "${chapterPrefix}_${voiceSuffix}"
            novelDir.listFiles()?.any {
                it.isFile && it.extension in CHAPTER_AUDIO_EXTENSIONS && it.nameWithoutExtension == expectedName
            } == true
        } else {
            // Match any voice: files starting with chapterPrefix
            novelDir.listFiles()?.any {
                it.isFile && it.extension in CHAPTER_AUDIO_EXTENSIONS && it.nameWithoutExtension.startsWith(chapterPrefix)
            } == true
        }
    }

    /**
     * Get set of chapter IDs that have exported audio for a novel with the specified voice.
     * If voiceName is null, returns chapters exported with ANY voice.
     *
     * Lists the directory ONCE and matches all chapters against the cached file list
     * to avoid O(chapters × listFiles) disk reads.
     */
    fun getExportedChapterIds(
        novelTitle: String,
        chapters: List<Pair<String, String>>,  // List of (chapterId, chapterTitle)
        voiceName: String? = null
    ): Set<String> {
        val novelFolder = sanitizeFilename(novelTitle)
        val novelDir = novelAudioDir(novelFolder)
        if (!novelDir.exists()) return emptySet()

        // List files ONCE — this is the expensive I/O call
        val wavFileNames = novelDir.listFiles()
            ?.filter { it.isFile && it.extension in CHAPTER_AUDIO_EXTENSIONS }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            ?: return emptySet()

        val voiceSuffix = voiceName?.let { sanitizeFilename(it) }

        return chapters.filter { (_, title) ->
            val chapterPrefix = sanitizeFilename(title)
            if (voiceSuffix != null) {
                // Exact match: "Chapter_1_Amy_Low"
                val expectedName = "${chapterPrefix}_${voiceSuffix}"
                expectedName in wavFileNames
            } else {
                // Any voice: any file starting with chapterPrefix
                wavFileNames.any { it.startsWith(chapterPrefix) }
            }
        }.map { (id, _) -> id }.toSet()
    }

    /**
     * Export a chapter's text as a WAV audio file.
     *
     * @param chapterId    Unique chapter identifier (for state tracking)
     * @param novelTitle   Used in the output filename
     * @param chapterTitle Used in the output filename
     * @param text         The full chapter text to convert
     * @param speakerId    Sherpa speaker ID (default 0)
     * @param speed        Speech speed multiplier (default 1.0)
     */
    suspend fun exportChapter(
        chapterId: String,
        novelTitle: String,
        chapterTitle: String,
        voiceName: String,
        text: String,
        speakerId: Int = 0,
        speed: Float = 1.0f,
        /** Character voices; when set it decides each line's voice instead of [speakerId]. */
        cast: VoiceCast? = null,
        /** A bulk export owns the "exporting" marker for this chapter (it is set before the text loads). */
        bulk: Boolean = false,
        /** The voice a bulk export started with ([TTSManager.exportVoiceKey]); null pins the voice found now. */
        pinnedVoice: String? = null
    ): Boolean = withContext(Dispatchers.Default) {

        // A voice load (startup, retry or a pick) may still be running; the engine is only settled after it.
        ttsManager.awaitVoiceLoad()
        val sherpaEngine = ttsManager.sherpaEngine
        val googleEngine = ttsManager.googleEngine
        val activeEngineId = ttsManager.activeEngineId.value

        // Determine which engine to use
        val useSherpa = activeEngineId == SherpaOnnxEngine.ENGINE_ID
                && sherpaEngine.isReady

        val useGoogle = activeEngineId == GoogleTTSEngine.ENGINE_ID
                && googleEngine.isReady

        voiceProblem(activeEngineId, voiceName)?.let { msg ->
            _exportState.value = ExportState.Error(chapterId, msg)
            return@withContext false
        }
        val pin = pinnedVoice ?: ttsManager.exportVoiceKey()
        if (ttsManager.exportVoiceKey() != pin) {
            _exportState.value = ExportState.Error(chapterId, context.getString(R.string.audio_export_voice_changed))
            return@withContext false
        }

        if (!useSherpa && !useGoogle) {
            _exportState.value = ExportState.Error(chapterId,
                "No TTS engine ready. Please select a voice first.")
            return@withContext false
        }

        _exportingChapters.update { it + chapterId }

        var googleCastUsed = false
        try {
            // 1. Split text into sentences
            val castKind = ttsManager.castVoices()?.kind
            googleCastUsed = castKind == CastKind.GOOGLE_VOICE
            val sentences = splitIntoSentences(text, cast.takeIf { castKind != null })
            if (sentences.isEmpty()) {
                _exportState.value = ExportState.Error(chapterId, "No text to export")
                return@withContext false
            }

            Logger.d(TAG, "Exporting ${sentences.size} sentences for: $chapterTitle (engine=${if (useSherpa) "Sherpa" else "Google"})")
            val startedAt = System.currentTimeMillis()

            // Sherpa: one call per sentence. System TTS: consecutive same-voice sentences share a call
            // (each call costs a thread hop and a file round trip); breaks at paragraph ends keep the longer pause.
            // The fixed sentence pause is written between calls, so while it is non-zero nothing is grouped.
            val units = if (useSherpa) sentences.map { SpeechChunk(it.text, it.voice, it.isParagraphEnd, 1) }
            else chunkSentences(sentences, TextToSpeech.getMaxSpeechInputLength() - 100, SILENCE_BETWEEN_SENTENCES_MS)
            var sentencesDone = 0

            // 2. Stream PCM to a temp file (avoids holding entire chapter in memory)
            val tempFile = File(context.cacheDir, "tts_export_${System.currentTimeMillis()}.pcm")
            tempFile.createNewFile()
            var totalPcmBytes = 0L
            var sampleRate = if (useSherpa) sherpaEngine.narratorSampleRate() else 22050
            var sampleRateKnown = useSherpa

            try {
                FileOutputStream(tempFile).use { pcmOut ->

                    // Silence buffer — computed using initial sampleRate, all zeros
                    val sentenceSilenceSamples = (sampleRate * SILENCE_BETWEEN_SENTENCES_MS) / 1000
                    val paragraphSilenceSamples = (sampleRate * SILENCE_BETWEEN_PARAGRAPHS_MS) / 1000
                    val silenceBuffer = ByteArray(paragraphSilenceSamples * 2)

                    for ((index, entry) in units.withIndex()) {
                        ensureActive()
                        // One chapter, one voice: a voice picked meanwhile must not take over half-way.
                        if (ttsManager.exportVoiceKey() != pin) throw VoiceChangedException()

                        val progress = sentencesDone.toFloat() / sentences.size
                        val shown = minOf(sentencesDone + 1, sentences.size)
                        _exportState.value = ExportState.Exporting(
                            chapterId = chapterId,
                            progress = progress,
                            currentSentence = shown,
                            totalSentences = sentences.size
                        )
                        // Update notification so progress is visible even when user leaves the screen
                        showExportNotification(chapterTitle, shown, sentences.size, progress)
                        sentencesDone += entry.sentences

                        if (useSherpa) {
                            // ── Sherpa path: generate raw samples ──
                            // Another Piper model may run at another sample rate: bring it to the narrator's.
                            val line = when (castKind) {
                                CastKind.PIPER_MODEL -> SherpaOnnxEngine.Line(
                                    entry.text, 0,
                                    entry.voice?.takeIf { it.isNotBlank() && it != sherpaEngine.getCurrentVoiceId() }
                                )
                                else -> SherpaOnnxEngine.Line(entry.text, entry.voice?.toIntOrNull() ?: speakerId)
                            }
                            val audio = sherpaEngine.synthesize(line, speed)
                            // A failed model rebuild must not end as a silent WAV reported done.
                            if (audio == null && !sherpaEngine.isReady) error("TTS model unavailable")

                            if (audio != null && audio.samples.isNotEmpty()) {
                                val samples = Resample.linear(audio.samples, audio.sampleRate, sampleRate)
                                writeSamplesToPcm(pcmOut, samples)
                                totalPcmBytes += samples.size * 2L
                            }
                        } else {
                            // ── Google TTS path: synthesize to temp WAV, extract PCM ──
                            // synthesizeToFile must be called from Main thread (Looper needed)
                            val sentenceFile = File(context.cacheDir, "tts_sentence_$index.wav")
                            try {
                                val success = withContext(Dispatchers.Main) {
                                    if (googleCastUsed) googleEngine.useVoiceForNextUtterance(
                                        entry.voice?.takeIf {
                                            it.isNotBlank() && it != googleEngine.getCurrentVoiceId()
                                        }
                                    )
                                    googleEngine.synthesizeToFile(
                                        text = entry.text,
                                        outputFile = sentenceFile,
                                        speed = speed
                                    )
                                }

                                if (success && sentenceFile.exists() && sentenceFile.length() > 44) {
                                    // The first sentence's WAV header sets the sample rate; a character's
                                    // voice at another rate is resampled to it.
                                    val rate = readWavSampleRate(sentenceFile)
                                    if (!sampleRateKnown) {
                                        sampleRate = rate
                                        sampleRateKnown = true
                                    }
                                    val pcmBytes = if (rate == sampleRate) {
                                        // Copy raw PCM data (skip 44-byte WAV header) to pcmOut
                                        copyPcmFromWav(sentenceFile, pcmOut)
                                    } else {
                                        val raw = sentenceFile.readBytes().let { it.copyOfRange(minOf(44, it.size), it.size) }
                                        val samples = Resample.linear(Resample.pcm16ToFloat(raw), rate, sampleRate)
                                        writeSamplesToPcm(pcmOut, samples)
                                        samples.size * 2L
                                    }
                                    if (pcmBytes > 0) {
                                        totalPcmBytes += pcmBytes
                                    }
                                } else {
                                    Logger.w(TAG, "Google TTS sentence $index failed (success=$success, exists=${sentenceFile.exists()})")
                                }
                            } finally {
                                sentenceFile.delete()
                            }
                        }

                        // Write silence gap
                        val silenceSamples = if (entry.isParagraphEnd)
                            paragraphSilenceSamples else sentenceSilenceSamples
                        val silenceBytes = silenceSamples * 2
                        pcmOut.write(silenceBuffer, 0, silenceBytes)
                        totalPcmBytes += silenceBytes
                    }

                    // Flush to ensure all data is on disk
                    pcmOut.flush()
                    pcmOut.fd.sync()
                }

                ensureActive()

                if (totalPcmBytes == 0L) {
                    _exportState.value = ExportState.Error(chapterId, "Generated empty audio")
                    return@withContext false
                }

                // 3. Write final WAV file (header + PCM data from temp)
                _exportState.value = ExportState.Exporting(
                    chapterId = chapterId,
                    progress = 0.95f,
                    currentSentence = sentences.size,
                    totalSentences = sentences.size
                )

                Logger.d(TAG, "Temp PCM file: ${tempFile.absolutePath}, size=${tempFile.length()}, expected=$totalPcmBytes")

                if (!tempFile.exists() || tempFile.length() == 0L) {
                    _exportState.value = ExportState.Error(chapterId, "Temp audio file missing or empty")
                    return@withContext false
                }

                val novelFolder = sanitizeFilename(novelTitle)
                val voiceSuffix = sanitizeFilename(voiceName)
                val chapterFile = sanitizeFilename(chapterTitle) + "_" + voiceSuffix
                val filePath = if (ttsManager.exportFormat == "aac")
                    writeM4aFromTempFile(novelFolder, chapterFile, tempFile, sampleRate)
                else writeWavFromTempFile(novelFolder, chapterFile, tempFile, totalPcmBytes, sampleRate)

                if (filePath != null) {
                    Logger.d(TAG, "Export complete: $filePath (${totalPcmBytes / 1024}KB PCM)")
                    Logger.d(TAG, "Export timing: ${System.currentTimeMillis() - startedAt} ms for ${totalPcmBytes / 2.0 / sampleRate} s of audio")
                    // A bulk export ends with its own summary; a per-chapter "saved" would race with it.
                    if (!bulk) _exportState.value = ExportState.Completed(chapterId, filePath)
                    showExportCompleteNotification(chapterTitle)
                    return@withContext true
                } else {
                    _exportState.value = ExportState.Error(chapterId, "Failed to save audio file")
                    dismissExportNotification()
                    return@withContext false
                }

            } finally {
                tempFile.delete()
                if (useGoogle && googleCastUsed) withContext(Dispatchers.Main + NonCancellable) { googleEngine.useVoiceForNextUtterance(null) }
            }

        } catch (e: CancellationException) {
            Logger.d(TAG, "Export cancelled for: $chapterTitle")
            // cancel() has already published the "cancelled" message; resetting here would erase it.
            dismissExportNotification()
            throw e
        } catch (e: VoiceChangedException) {
            Logger.w(TAG, "Voice changed during export of: $chapterTitle")
            _exportState.value = ExportState.Error(chapterId, context.getString(R.string.audio_export_voice_changed))
            dismissExportNotification()
            return@withContext false
        } catch (e: Exception) {
            Logger.e(TAG, "Export failed for: $chapterTitle", e)
            _exportState.value = ExportState.Error(chapterId, "Export failed: ${e.message}")
            dismissExportNotification()
            return@withContext false
        } finally {
            if (!bulk) _exportingChapters.update { it - chapterId }
        }
    }

    /** Local Piper/Kokoro exports run on more threads than playback does; see [SherpaOnnxEngine.withExportThreads]. */
    private suspend fun <T> withFastSynthesis(block: suspend () -> T): T =
        if (ttsManager.activeEngineId.value == SherpaOnnxEngine.ENGINE_ID) ttsManager.sherpaEngine.withExportThreads(block)
        else block()

    /**
     * Launch a single chapter export in the exporter's own scope.
     * Survives ViewModel destruction — export continues even if user navigates away.
     */
    fun launchExport(
        chapterId: String,
        novelTitle: String,
        chapterTitle: String,
        voiceName: String,
        text: String,
        speakerId: Int = 0,
        speed: Float = 1.0f,
        cast: VoiceCast? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        exportScope.launch {
            val success = withFastSynthesis {
                exportChapter(chapterId, novelTitle, chapterTitle, voiceName, text, speakerId, speed, cast)
            }
            onComplete?.invoke(success)
        }.also(::trackForeground)
    }

    /**
     * Launch export of multiple chapters in the exporter's own scope.
     * Skips chapter IDs in [alreadyExported].
     */
    fun launchExportAll(
        chapters: List<ExportChapterInfo>,
        novelTitle: String,
        voiceName: String,
        speakerId: Int = 0,
        speed: Float = 1.0f,
        cast: VoiceCast? = null,
        alreadyExported: Set<String> = emptySet(),
        /** Fetches the text of a chapter whose [ExportChapterInfo.content] is empty; runs just before that chapter. */
        loadContent: (suspend (chapterId: String) -> String?)? = null,
        onEachComplete: ((String) -> Unit)? = null,
        onAllDone: (() -> Unit)? = null
    ) {
        voiceProblem(ttsManager.activeEngineId.value, voiceName)?.let { msg ->
            _exportState.value = ExportState.Error("", msg)
            return
        }
        // Show "Exporting..." and Cancel now: the voice may still be loading, and nothing else would move until it is done.
        val firstId = chapters.firstOrNull { it.chapterId !in alreadyExported }?.chapterId
        if (firstId != null) _exportingChapters.update { it + firstId }
        val job = exportScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val saved = bulkSaved.open(coroutineContext[Job]!!)
            // The whole book in one voice: pinned once the voice has settled, checked before and after each chapter.
            ttsManager.awaitVoiceLoad()
            val pin = ttsManager.exportVoiceKey()
            var voiceChanged = false
            val result = try { withFastSynthesis {
                runBulkExport(
                    chapters = chapters,
                    alreadyExported = alreadyExported,
                    loadContent = loadContent,
                    setExporting = { id, on ->
                        _exportingChapters.update { if (on) it + id else it - id }
                    },
                    export = { info, text -> exportWithPinnedVoice(pin, ttsManager::exportVoiceKey, { voiceChanged = true }) {
                        exportChapter(
                            chapterId = info.chapterId,
                            novelTitle = novelTitle,
                            chapterTitle = info.chapterTitle,
                            voiceName = voiceName,
                            text = text,
                            speakerId = speakerId,
                            speed = speed,
                            cast = cast,
                            bulk = true,
                            pinnedVoice = pin
                        )
                    } },
                    onEachComplete = { id -> saved.incrementAndGet(); onEachComplete?.invoke(id) },
                    isOnline = ::isOnline
                )
            } } catch (e: CancellationException) {
                if (!voiceChanged) throw e
                val n = saved.get()
                val savedText = if (n > 0) context.resources.getQuantityString(R.plurals.audio_export_saved, n, n) + " " else ""
                _exportState.value = ExportState.Message(savedText + context.getString(R.string.audio_export_voice_changed), isError = true)
                onAllDone?.invoke()
                return@launch
            }
            _exportState.value = ExportState.Message(summaryText(result), isError = result.unavailable > 0 || result.failedExports > 0)
            onAllDone?.invoke()
        }
        job.invokeOnCompletion {
            bulkSaved.close(job)
            if (firstId != null) _exportingChapters.update { it - firstId }
        }
        trackForeground(job)
        job.start()
    }

    /** Keep [ExportForegroundService] up for as long as [job] runs (including if it is cancelled). */
    private fun trackForeground(job: Job) {
        synchronized(exportJobs) { exportJobs.add(job) }
        ExportForegroundService.begin(context)
        job.invokeOnCompletion {
            synchronized(exportJobs) { exportJobs.remove(job) }
            ExportForegroundService.end()
        }
    }

    /** Data class for batch export. Leave [content] empty to have it loaded just before the chapter is exported. */
    data class ExportChapterInfo(
        val chapterId: String,
        val chapterTitle: String,
        val content: String = ""
    )

    /** Tells the user why an export did not start; shown as a message on the novel screen. */
    fun reportError(@StringRes messageRes: Int, vararg args: Any) {
        _exportState.value = ExportState.Error("", context.getString(messageRes, *args))
    }

    /**
     * Why the chosen voice cannot export right now, or null when it can. Exports never use a stand-in voice:
     * while the chosen one is in fallback the export refuses with the reason, and a retry of the chosen voice
     * starts (unless the failure is permanent), so trying again a moment later can succeed.
     */
    private fun voiceProblem(activeEngineId: String, voiceName: String): String? {
        val fallback = ttsManager.fallback.value
        val status = exportVoiceStatus(ttsManager.settings.value.engineId, activeEngineId, ttsManager.engineLoading, fallback != null)
        return when (status) {
            ExportVoiceStatus.READY -> null
            ExportVoiceStatus.LOADING -> context.getString(
                R.string.audio_export_voice_loading, ttsManager.currentVoice.value?.displayName ?: voiceName
            )
            ExportVoiceStatus.FALLBACK -> {
                val fb = fallback ?: return null
                ttsManager.retryPreferredVoice()
                context.getString(R.string.audio_export_voice_fallback, fb.preferredVoiceName, fb.reason)
            }
        }
    }

    private fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        // INTERNET only: VALIDATED is briefly false on new networks and false behind captive portals. This is
        // asked only after a load returned nothing; with a network present, the load's own error decides.
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun summaryText(r: BulkExportResult): String {
        val res = context.resources
        if (r.unavailable == 0) {
            val saved = res.getQuantityString(R.plurals.audio_export_saved, r.saved, r.saved)
            return if (r.failedExports > 0) saved + " " + res.getQuantityString(R.plurals.audio_export_convert_failed, r.failedExports, r.failedExports) else saved
        }
        val reason = context.getString(when (r.failure) {
            ExportFailure.OFFLINE -> R.string.audio_export_reason_offline
            ExportFailure.SOURCE_ERROR -> R.string.audio_export_reason_source
            else -> R.string.audio_export_reason_no_text
        })
        val head = if (r.aborted) context.getString(R.string.audio_export_stopped, reason)
        else res.getQuantityString(R.plurals.audio_export_unavailable, r.unavailable, r.unavailable, r.firstUnavailable.orEmpty(), reason)
        return if (r.saved > 0) res.getQuantityString(R.plurals.audio_export_saved, r.saved, r.saved) + " " + head else head
    }

    /**
     * Cancel any in-progress export.
     */
    fun cancel() {
        val wasRunning = synchronized(exportJobs) { exportJobs.isNotEmpty() }
        // Read before cancelling: a cancelled job drops its counter when it completes.
        val saved = bulkSaved.total()
        synchronized(exportJobs) { exportJobs.toList() }.forEach { it.cancel() }
        _exportState.value = if (!wasRunning) ExportState.Idle else ExportState.Message(
            if (saved > 0) context.resources.getQuantityString(R.plurals.audio_export_cancelled_saved, saved, saved)
            else context.getString(R.string.audio_export_cancelled),
            isError = false
        )
        _exportingChapters.value = emptySet()
        dismissExportNotification()
    }

    /**
     * Reset state back to idle (e.g. after dismissing a completion/error message).
     */
    fun resetState() {
        _exportState.value = ExportState.Idle
    }

    // ── Text splitting ───────────────────────────────────────────

    private fun splitIntoSentences(text: String, cast: VoiceCast?): List<SentenceEntry> =
        Dialogue.pieces(text, cast?.characters?.keys?.toList().orEmpty(), voiced = cast?.enabled == true)
            .map { SentenceEntry(it.text, it.paragraphEnd, cast?.voiceFor(it)) }

    // ── Streaming PCM writing ──────────────────────────────────────

    /**
     * Convert float samples to 16-bit PCM and write to stream in chunks.
     * Uses a simple byte array to avoid ByteBuffer quirks.
     */
    private fun writeSamplesToPcm(
        out: FileOutputStream,
        samples: FloatArray
    ) {
        val buffer = ByteArray(8192)
        var bufPos = 0

        for (sample in samples) {
            val clamped = sample.coerceIn(-1.0f, 1.0f)
            val pcmVal = (clamped * 32767).toInt().toShort()
            // Little-endian: low byte first
            buffer[bufPos++] = (pcmVal.toInt() and 0xFF).toByte()
            buffer[bufPos++] = ((pcmVal.toInt() shr 8) and 0xFF).toByte()

            if (bufPos >= buffer.size) {
                out.write(buffer, 0, bufPos)
                bufPos = 0
            }
        }
        // Flush remaining
        if (bufPos > 0) {
            out.write(buffer, 0, bufPos)
        }
    }

    /**
     * Write final WAV: header + copy PCM from temp file.
     * Streams the temp file in 64KB chunks so memory stays flat.
     */
    private suspend fun writeWavFromTempFile(
        novelFolder: String,
        chapterFile: String,
        tempFile: File,
        pcmSize: Long,
        sampleRate: Int
    ): String? {
        return withContext(Dispatchers.IO) {
            if (!tempFile.exists()) {
                Logger.e(TAG, "Temp file does not exist: ${tempFile.absolutePath}")
                return@withContext null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeWavViaMediaStore(novelFolder, chapterFile, tempFile, pcmSize, sampleRate)
            } else {
                writeWavDirectly(novelFolder, chapterFile, tempFile, pcmSize, sampleRate)
            }
        }
    }

    /**
     * Encode the temp PCM straight to AAC (.m4a) in the cache, then publish it the way the WAV path does.
     * Returns the saved path, or null on failure; the partial output is deleted either way.
     */
    private suspend fun writeM4aFromTempFile(
        novelFolder: String,
        chapterFile: String,
        tempFile: File,
        sampleRate: Int
    ): String? {
        val encoded = File(context.cacheDir, "tts_export_${System.currentTimeMillis()}.m4a")
        return try {
            withContext(Dispatchers.IO) {
                M4BAudiobookBuilder.encodePcmFileToM4a(tempFile, sampleRate, CHAPTER_AAC_BITRATE, encoded)
                ensureActive()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    writeM4aViaMediaStore(novelFolder, chapterFile, encoded)
                } else {
                    writeM4aDirectly(novelFolder, chapterFile, encoded)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "AAC encode failed", e)
            null
        } finally {
            encoded.delete()
        }
    }

    private fun writeM4aViaMediaStore(novelFolder: String, chapterFile: String, encoded: File): String? {
        val contentValues = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$chapterFile.m4a")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MUSIC}/$SUBFOLDER/$novelFolder")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { copyFileToStream(encoded, it) }
            contentValues.clear()
            contentValues.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, contentValues, null, null)
            "${Environment.DIRECTORY_MUSIC}/$SUBFOLDER/$novelFolder/$chapterFile.m4a"
        } catch (e: Exception) {
            Logger.e(TAG, "MediaStore write failed", e)
            resolver.delete(uri, null, null)
            null
        }
    }

    private fun writeM4aDirectly(novelFolder: String, chapterFile: String, encoded: File): String? {
        val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val outputDir = File(musicDir, "$SUBFOLDER/$novelFolder")
        outputDir.mkdirs()
        val outputFile = File(outputDir, "$chapterFile.m4a")
        return try {
            FileOutputStream(outputFile).use { copyFileToStream(encoded, it) }
            MediaScannerConnection.scanFile(context, arrayOf(outputFile.absolutePath), arrayOf("audio/mp4"), null)
            outputFile.absolutePath
        } catch (e: Exception) {
            Logger.e(TAG, "Direct write failed", e)
            outputFile.delete()
            null
        }
    }

    private fun writeWavViaMediaStore(
        novelFolder: String,
        chapterFile: String,
        tempFile: File,
        pcmSize: Long,
        sampleRate: Int
    ): String? {
        val contentValues = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$chapterFile.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MUSIC}/$SUBFOLDER/$novelFolder")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues)
            ?: return null

        return try {
            resolver.openOutputStream(uri)?.use { out ->
                writeWavHeader(out, pcmSize.toInt(), sampleRate)
                copyFileToStream(tempFile, out)
            }

            contentValues.clear()
            contentValues.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, contentValues, null, null)

            "${Environment.DIRECTORY_MUSIC}/$SUBFOLDER/$novelFolder/$chapterFile.wav"
        } catch (e: Exception) {
            Logger.e(TAG, "MediaStore write failed", e)
            resolver.delete(uri, null, null)
            null
        }
    }

    private fun writeWavDirectly(
        novelFolder: String,
        chapterFile: String,
        tempFile: File,
        pcmSize: Long,
        sampleRate: Int
    ): String? {
        val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val outputDir = File(musicDir, "$SUBFOLDER/$novelFolder")
        outputDir.mkdirs()

        val outputFile = File(outputDir, "$chapterFile.wav")

        return try {
            FileOutputStream(outputFile).use { out ->
                writeWavHeader(out, pcmSize.toInt(), sampleRate)
                copyFileToStream(tempFile, out)
            }

            MediaScannerConnection.scanFile(
                context,
                arrayOf(outputFile.absolutePath),
                arrayOf("audio/wav"),
                null
            )

            outputFile.absolutePath
        } catch (e: Exception) {
            Logger.e(TAG, "Direct write failed", e)
            null
        }
    }

    /**
     * Copy file to output stream in 64KB chunks.
     */
    private fun copyFileToStream(file: File, out: OutputStream) {
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                out.write(buffer, 0, bytesRead)
            }
        }
    }

    /**
     * Write a standard 44-byte WAV header for mono 16-bit PCM.
     */
    private fun writeWavHeader(
        outputStream: OutputStream,
        dataSize: Int,
        sampleRate: Int
    ) {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF header
        header.put("RIFF".toByteArray())
        header.putInt(36 + dataSize)  // file size - 8
        header.put("WAVE".toByteArray())

        // fmt subchunk
        header.put("fmt ".toByteArray())
        header.putInt(16)              // subchunk1 size (PCM)
        header.putShort(1)             // audio format (1 = PCM)
        header.putShort(channels.toShort())
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(bitsPerSample.toShort())

        // data subchunk
        header.put("data".toByteArray())
        header.putInt(dataSize)

        outputStream.write(header.array())
    }

    // ── Google TTS WAV helpers ─────────────────────────────────────

    /**
     * Read sample rate from a WAV file header (bytes 24-27).
     */
    private fun readWavSampleRate(wavFile: File): Int {
        return try {
            wavFile.inputStream().use { input ->
                val header = ByteArray(44)
                input.read(header)
                ByteBuffer.wrap(header, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
            }
        } catch (e: Exception) {
            Logger.w(TAG, "Failed to read WAV sample rate, defaulting to 22050")
            22050
        }
    }

    /**
     * Copy raw PCM data from a WAV file (skipping the header) to an output stream.
     * Returns the number of bytes written.
     */
    private fun copyPcmFromWav(wavFile: File, out: FileOutputStream): Long {
        return try {
            wavFile.inputStream().use { input ->
                // Skip WAV header (44 bytes for standard PCM WAV)
                val skipped = input.skip(44)
                if (skipped < 44) return 0L

                val buffer = ByteArray(65536)
                var totalWritten = 0L
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    out.write(buffer, 0, bytesRead)
                    totalWritten += bytesRead
                }
                totalWritten
            }
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to extract PCM from WAV", e)
            0L
        }
    }

    // ── Utilities ────────────────────────────────────────────────

    private fun sanitizeFilename(name: String) = sanitizeName(name)
}

/** The voice changed while an export was running; the export stops rather than mix voices. */
class VoiceChangedException : IllegalStateException("The voice changed during the export")
