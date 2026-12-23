package com.abhinavxt.novelforge.data.tts.export

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/** Returns [samplesPerChar] non-silent samples per character; records every call. */
class FakeSynth(
    override val sampleRate: Int = 1000,
    private val samplesPerChar: Int = 2,
    private val onCall: (Int, String, String?) -> Unit = { _, _, _ -> },
) : ExportSynth {
    val calls = ArrayList<Pair<String, String?>>()
    var closed = false

    override suspend fun synthesize(text: String, castKey: String?): ShortArray {
        calls += text to castKey
        onCall(calls.size, text, castKey)
        return ShortArray(text.length * samplesPerChar) { 1000 }
    }

    override fun close() { closed = true }
}

class FakeEncoder(override val format: ExportFormat) : AudioEncoder {
    override fun open(sampleRate: Int, bitrateKbps: Int, tags: AudioTags, file: File): AudioEncoder.Session {
        file.parentFile?.mkdirs()
        val out = ByteArrayOutputStream()
        var samples = 0L
        return object : AudioEncoder.Session {
            override fun write(pcm: ShortArray, offset: Int, length: Int) {
                samples += length
                repeat(length) { out.write(1) }
            }
            override suspend fun finish(): Long { file.writeBytes(out.toByteArray()); return samples * 1000 / sampleRate }
            override fun close() {}
        }
    }
}

class FakeEncoders : EncoderFactory {
    override fun forFormat(f: ExportFormat): AudioEncoder = FakeEncoder(f)
}

class FakeTarget : OutputTarget {
    val files = LinkedHashMap<String, ByteArray>()
    val temps = HashSet<String>()
    var failCommitWith: IOExceptionFactory? = null
    fun interface IOExceptionFactory { fun make(): Exception }
    private var n = 0

    private inner class T(override val id: String) : TempOutput {
        val buf = ByteArrayOutputStream()
        override fun stream(): OutputStream = buf
    }

    private val open = HashMap<String, T>()
    override fun freeBytes(): Long? = null
    override fun createTemp(jobId: String, displayName: String, mime: String): TempOutput {
        val t = T("$jobId-${n++}"); open[t.id] = t; temps += t.id; return t
    }
    override fun sweepTemps(jobId: String) { temps.removeAll { it.startsWith("$jobId-") } }
    override fun existingNames(folder: String): Set<String> = files.keys.map { it.substringBeforeLast('.') }.toSet()
    override fun copyToLocal(uri: String, dest: File) { dest.writeBytes(files.getValue(uri)) }
    override fun commit(temp: TempOutput, finalName: String): String {
        failCommitWith?.let { throw it.make() }
        files[finalName] = (temp as T).buf.toByteArray(); temps -= temp.id; return finalName
    }
    override fun abort(temp: TempOutput) { temps -= temp.id }
    override fun exists(uri: String) = uri in files
    override fun findByName(name: String): String? = if (name in files) name else null
    override fun openInput(uri: String) = files.getValue(uri).inputStream()
    override fun delete(uri: String) = files.remove(uri) != null
    override fun replace(uri: String, temp: TempOutput): String { files[uri] = (temp as T).buf.toByteArray(); return uri }
}
