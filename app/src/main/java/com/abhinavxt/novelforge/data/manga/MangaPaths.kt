package com.abhinavxt.novelforge.data.manga

import java.io.File
import java.security.MessageDigest

/** The one place that turns a novel id into its page directory under `filesDir/manga`. */
object MangaPaths {
    private val SAFE = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")
    private const val MAX_BYTES = 150

    fun root(filesDir: File) = File(filesDir, "manga")

    /** Folder name for [novelId]: the id itself when it is a safe single segment, else a stable hash. */
    internal fun segment(novelId: String): String =
        if (novelId.length <= MAX_BYTES && SAFE.matches(novelId)) novelId
        else "h_" + MessageDigest.getInstance("SHA-256").digest(novelId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)

    /** `filesDir/manga/<segment>`; throws if it would resolve outside `filesDir/manga`. */
    fun dirFor(filesDir: File, novelId: String): File {
        val root = root(filesDir).canonicalFile
        val dir = File(root, segment(novelId)).canonicalFile
        require(dir.parentFile == root) { "Comic directory escapes the manga folder" }
        return dir
    }

    /** Total bytes of every file under [dir]; 0 when it does not exist. Blocking: call off the main thread. */
    fun sizeOf(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
