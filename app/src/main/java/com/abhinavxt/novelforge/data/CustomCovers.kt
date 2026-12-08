package com.abhinavxt.novelforge.data

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** User-chosen covers live in `filesDir/covers/custom`; see [NovelRepository.setCustomCover]. */
object CustomCovers {
    fun dir(context: Context): File = File(context.filesDir, "covers/custom")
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
