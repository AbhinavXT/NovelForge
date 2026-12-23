package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns

/** A readable place for a finished export, e.g. "Music/NovelForge/My Book/My Book.m4b", instead of a raw content id. */
object ExportLocation {
    /** Pure part: [relativePath] and [displayName] come from MediaStore when known; otherwise the URI's own path is used. */
    fun readable(uri: String, relativePath: String?, displayName: String?): String {
        val rel = relativePath?.takeIf { it.isNotBlank() }
        val name = displayName?.takeIf { it.isNotBlank() }
        if (name != null && rel != null) return rel.trimEnd('/') + "/" + name
        // SAF document ids look like "primary:Music/Books/x.m4b" (the id is the last path segment, encoded).
        val docId = Uri.parse(uri).lastPathSegment?.takeIf { it.contains(':') }
        val path = docId?.substringAfter(':')
        if (!path.isNullOrBlank()) return path
        if (!uri.startsWith("content:")) {
            val parts = Uri.decode(uri).removePrefix("file://").split('/').filter { it.isNotBlank() }
            return parts.takeLast(3).joinToString("/")
        }
        return name ?: Uri.decode(uri).substringAfterLast('/')
    }

    fun describe(context: Context, uri: String): String {
        var rel: String? = null
        var name: String? = null
        if (uri.startsWith("content:")) {
            runCatching {
                val u = Uri.parse(uri)
                val media = u.authority == MediaStore.AUTHORITY
                val cols = if (media) arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME)
                else arrayOf(OpenableColumns.DISPLAY_NAME)
                context.contentResolver.query(u, cols, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        if (media) { rel = c.getString(0); name = c.getString(1) } else name = c.getString(0)
                    }
                }
            }
        }
        return readable(uri, rel, name)
    }
}
