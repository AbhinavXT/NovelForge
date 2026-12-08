package com.abhinavxt.novelforge.data

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** User-chosen covers live in `filesDir/covers/custom`; see [NovelRepository.setCustomCover]. */
object CustomCovers {
    fun dir(context: Context): File = File(context.filesDir, "covers/custom")

    private val ownName = Regex("[0-9a-f]{12}_\\d+\\.[a-z0-9]+")

    /**
     * True when [path] is a file this feature created: its canonical location (symlinks resolved) is
     * directly inside [dir], or, when [dir] is unknown, inside a `covers/custom` folder, and its name
     * has the shape [customCoverName] produces. Anything else (a path from a backup or a stale row)
     * must never be restored or deleted.
     */
    fun isOwned(path: String?, dir: File? = null): Boolean {
        if (path.isNullOrBlank()) return false
        return try {
            val f = File(path).canonicalFile
            val parent = f.parentFile ?: return false
            val ok = if (dir != null) parent == dir.canonicalFile
            else parent.name == "custom" && parent.parentFile?.name == "covers"
            ok && ownName.matches(f.name)
        } catch (_: Exception) { false }
    }

    /** Deletes [path] only if [isOwned]. */
    fun deleteOwned(path: String?, dir: File? = null) {
        if (isOwned(path, dir)) try { File(path!!).delete() } catch (_: Exception) {}
    }
}

/**
 * File name for a custom cover. A new name every time (the epoch in it) so Coil's path-keyed
 * cache never shows the previous image after a change.
 */
fun customCoverName(novelId: String, now: Long, ext: String): String {
    val sha = MessageDigest.getInstance("SHA-1").digest(novelId.toByteArray())
        .joinToString("") { "%02x".format(it) }
    val clean = ext.trim().trimStart('.').lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }
    return "${sha.substring(0, 12)}_$now.$clean"
}

/** The cover to display: the user's own when set (and not blank), else the source's. */
fun effectiveCover(customCover: String?, coverUrl: String?): String? =
    customCover?.takeIf { it.isNotBlank() } ?: coverUrl
