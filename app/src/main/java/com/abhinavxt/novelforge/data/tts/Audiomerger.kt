package com.abhinavxt.novelforge.data.tts

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.StatFs
import android.provider.MediaStore
import com.abhinavxt.novelforge.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Merges individual exported WAV chapter files into audiobook WAVs.
 *
 * Reads from Music/NovelForge/{novelTitle}/, orders chapters by chapter number, verifies they share
 * one audio format and streams the PCM straight into the output file (no temporary copy). WAV sizes
 * are 32-bit, so a book is split at chapter boundaries into parts of at most ~3.8 GB.
 *
 * Output: Music/NovelForge/{novelTitle}/{novelTitle}_audiobook.wav, or "..._audiobook - Part N.wav"
 * when there is more than one part.
 */
class AudioMerger(private val context: Context) {

    sealed interface MergeState {
        object Idle : MergeState
        data class Merging(
            val currentChapter: Int,
            val totalChapters: Int,
            val part: Int = 1,
            val totalParts: Int = 1
        ) : MergeState
        data class Complete(val filePath: String, val totalDurationMs: Long, val parts: Int = 1) : MergeState
        data class Error(val message: String) : MergeState
    }

    private val _state = MutableStateFlow<MergeState>(MergeState.Idle)
    val state: StateFlow<MergeState> = _state.asStateFlow()

    /** An output written during this run, so it can be removed if the run is cancelled or fails. */
    private class Written(val path: String, val discard: () -> Unit)

    /**
     * Merge all WAV files in a novel's export directory into one audiobook (or several parts).
     *
     * @param novelTitle The novel folder name under Music/NovelForge/
     * @param voiceFilter Optional voice name to filter — only merge files for this voice
     */
    suspend fun mergeChapters(
        novelTitle: String,
        voiceFilter: String? = null
    ): String? = withContext(Dispatchers.IO) {
        val written = mutableListOf<Written>()
        try {
            val baseDir = AudioExporter.novelAudioDir(AudioExporter.sanitizeName(novelTitle))

            if (!baseDir.exists() || !baseDir.isDirectory) {
                _state.value = MergeState.Error("No exported audio found for \"$novelTitle\"")
                return@withContext null
            }

            val wavFiles = baseDir.listFiles()
                ?.filter { it.isFile && it.extension == "wav" && !MergedAudiobook.isOutputName(it.name) }
                ?.filter { file ->
                    voiceFilter == null || file.nameWithoutExtension.endsWith("_$voiceFilter", ignoreCase = true)
                }
                ?.sortedWith { a, b -> ChapterFileOrder.compare(a.nameWithoutExtension, b.nameWithoutExtension) }
                ?: emptyList()

            if (wavFiles.isEmpty()) {
                _state.value = MergeState.Error("No WAV files found to merge. Merge works on WAV exports; build an M4B instead")
                return@withContext null
            }
            if (wavFiles.size == 1) {
                _state.value = MergeState.Error("Only 1 chapter found — nothing to merge")
                return@withContext null
            }

            Logger.d(TAG, "Merging ${wavFiles.size} WAV files for \"$novelTitle\"")

            // Parse every header; all chapters must share one format.
            val infos = ArrayList<WavInfo>(wavFiles.size)
            for (file in wavFiles) {
                val info = RandomAccessFile(file, "r").use { raf -> WavFormat.parse(raf.asSource()) }
                if (info == null || info.dataSize <= 0) {
                    _state.value = MergeState.Error("Could not read audio from ${file.name}. Re-export that chapter.")
                    return@withContext null
                }
                val ref = infos.firstOrNull()
                if (ref != null && !info.sameFormatAs(ref)) {
                    _state.value = MergeState.Error(
                        "${file.name} is ${info.sampleRate}Hz/${info.channels}ch/${info.bitsPerSample}bit but the book is " +
                            "${ref.sampleRate}Hz/${ref.channels}ch/${ref.bitsPerSample}bit. Re-export all chapters with the same voice."
                    )
                    return@withContext null
                }
                infos.add(info)
            }
            val format = infos.first()
            val gap = WavFormat.gapBytes(format).toLong()
            val sizes = infos.map { it.dataSize }
            val parts = WavFormat.splitParts(sizes, gap)

            if (sizes.any { it > 0xFFFFFFFFL - 36 }) {
                _state.value = MergeState.Error("A single chapter is larger than a WAV file can hold.")
                return@withContext null
            }

            // Space check before writing anything: output goes straight to the destination.
            val totalOut = parts.sumOf { WavFormat.partDataSize(sizes, it, gap) + WavFormat.HEADER_SIZE }
            val free = try { StatFs(baseDir.path).availableBytes } catch (e: Exception) { Long.MAX_VALUE }
            SpaceCheck.shortfallMessage(SpaceCheck.needed(totalOut), free, "this device's storage")?.let {
                _state.value = MergeState.Error(it)
                return@withContext null
            }

            val voiceSuffix = if (voiceFilter != null) "_$voiceFilter" else ""
            val baseName = "${novelTitle}${voiceSuffix}_audiobook"
            var totalPcm = 0L
            val buffer = ByteArray(COPY_BUFFER)
            val silence = ByteArray(gap.toInt())

            for ((partIdx, range) in parts.withIndex()) {
                val fileName = if (parts.size == 1) "$baseName.wav" else "$baseName - Part ${partIdx + 1}.wav"
                val dataSize = WavFormat.partDataSize(sizes, range, gap)
                val header = WavFormat.header(dataSize, format.sampleRate, format.channels, format.bitsPerSample)

                val target = openTarget(baseDir, fileName)
                written.add(Written(target.path, target.discard))
                target.stream.use { out ->
                    out.write(header)
                    for (i in range) {
                        currentCoroutineContext().ensureActive()
                        _state.value = MergeState.Merging(i + 1, wavFiles.size, partIdx + 1, parts.size)
                        copyPcm(wavFiles[i], infos[i], out, buffer)
                        if (i < range.last) out.write(silence)
                    }
                }
                target.finish()
                totalPcm += dataSize
            }

            val bytesPerSecond = format.sampleRate.toLong() * format.blockAlign
            val durationMs = totalPcm * 1000 / bytesPerSecond
            val firstPath = written.first().path
            Logger.d(TAG, "Audiobook created: $firstPath (${parts.size} part(s), ${totalPcm / 1024}KB, ${durationMs / 1000}s)")
            _state.value = MergeState.Complete(firstPath, durationMs, parts.size)
            firstPath
        } catch (e: CancellationException) {
            written.forEach { runCatching { it.discard() } }
            _state.value = MergeState.Idle
            throw e
        } catch (e: Exception) {
            written.forEach { runCatching { it.discard() } }
            Logger.e(TAG, "Merge failed", e)
            _state.value = MergeState.Error("Merge failed: ${e.message}")
            null
        }
    }

    fun reset() {
        _state.value = MergeState.Idle
    }

    // ── Output ───────────────────────────────────────────────────

    private class Target(
        val stream: OutputStream,
        val path: String,
        /** Called after the stream is closed successfully. */
        val finish: () -> Unit,
        /** Removes whatever was created, whether or not [finish] ran. */
        val discard: () -> Unit
    )

    private fun openTarget(baseDir: File, fileName: String): Target =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) openMediaStore(baseDir.name, fileName)
        else openDirect(baseDir, fileName)

    private fun openMediaStore(novelFolder: String, fileName: String): Target {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/${AudioExporter.SUBFOLDER}/$novelFolder")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw java.io.IOException("Could not create $fileName in Music")
        val out = resolver.openOutputStream(uri)
        if (out == null) {
            runCatching { resolver.delete(uri, null, null) }
            throw java.io.IOException("Could not open $fileName for writing")
        }
        return Target(
            stream = out.buffered(COPY_BUFFER),
            path = "Music/${AudioExporter.SUBFOLDER}/$novelFolder/$fileName",
            finish = {
                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            },
            discard = { resolver.delete(uri, null, null) }
        )
    }

    private fun openDirect(novelDir: File, fileName: String): Target {
        val outputFile = File(novelDir, fileName)
        // Write beside the target and rename on success so a cancel never destroys an existing audiobook.
        val partial = File(novelDir, "$fileName.part")
        var finished = false
        return Target(
            stream = FileOutputStream(partial).buffered(COPY_BUFFER),
            path = outputFile.absolutePath,
            finish = {
                if (!partial.renameTo(outputFile)) {
                    partial.copyTo(outputFile, overwrite = true)
                    partial.delete()
                }
                finished = true
            },
            discard = { partial.delete(); if (finished) outputFile.delete() }
        )
    }

    /** Copy exactly [info].dataSize bytes of PCM from [file]. */
    private suspend fun copyPcm(file: File, info: WavInfo, out: OutputStream, buffer: ByteArray) {
        FileInputStream(file).use { input ->
            input.channel.position(info.dataOffset)
            var left = info.dataSize
            while (left > 0) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (n < 0) throw java.io.IOException("${file.name} ended early; re-export that chapter")
                out.write(buffer, 0, n)
                left -= n
            }
        }
    }

    private fun RandomAccessFile.asSource() = object : WavFormat.Source {
        override val length: Long get() = this@asSource.length()
        override fun read(pos: Long, n: Int): ByteArray {
            this@asSource.seek(pos)
            val b = ByteArray(n)
            var got = 0
            while (got < n) {
                val r = this@asSource.read(b, got, n - got)
                if (r < 0) break
                got += r
            }
            return if (got == n) b else b.copyOf(got)
        }
    }

    companion object {
        private const val TAG = "AudioMerger"
        private const val COPY_BUFFER = 256 * 1024
    }
}
