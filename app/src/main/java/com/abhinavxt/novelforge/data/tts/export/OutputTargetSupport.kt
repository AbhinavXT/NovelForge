package com.abhinavxt.novelforge.data.tts.export

import java.io.File
import java.io.OutputStream

/** Shared helpers of the [OutputTarget] implementations. */
internal object OutputTargetSupport {
    /** Name without its last extension ("a.b.m4a" -> "a.b"). */
    fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(dot) else ""
    }

    /** [wanted] if no entry of [taken] (lower-cased full names) equals it, else "base (n).ext" for the first free n. */
    fun uniqueName(wanted: String, taken: Set<String>): String {
        if (wanted.lowercase() !in taken) return wanted
        val base = stripExtension(wanted)
        val ext = extensionOf(wanted)
        var n = 1
        while ("$base ($n)$ext".lowercase() in taken) n++
        return "$base ($n)$ext"
    }

    fun tempName(jobId: String, counter: Int, displayName: String) = "$jobId-$counter${extensionOf(displayName)}"

    fun isTempOf(jobId: String, name: String) = name.startsWith("$jobId-")

    fun copyTo(input: java.io.InputStream, dest: File) {
        dest.parentFile?.mkdirs()
        input.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
    }

    class StreamTemp(override val id: String, private val opener: () -> OutputStream) : TempOutput {
        override fun stream(): OutputStream = opener()
    }
}
