package com.abhinavxt.novelforge.data.manga

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Long-press actions on one page image: share, save to a user-picked location, copy to the clipboard.
 * Sharing and copying go through a copy in the cache and the app's FileProvider; saving writes to a
 * document the user chose (Storage Access Framework), so no storage permission is needed on any API level.
 * All functions do file IO: call them off the main thread (share builds the intent, start it on the main thread).
 */
object MangaPageActions {
    private const val SHARE_DIR = "manga_share"

    /** MIME type from a page file name; pages are jpg, png, webp or gif, anything else is sent as a generic image. */
    fun mimeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "avif" -> "image/avif"
        "heic" -> "image/heic"
        "bmp" -> "image/bmp"
        else -> "image/*"
    }

    /** `Title - ch 12 - p 3.jpg`, safe as a file name. */
    fun suggestedName(title: String, ref: MangaPageRef): String {
        val ext = ref.fileName.substringAfterLast('.', "jpg").lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }
        val clean = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(60)
            .ifEmpty { "page" }
        return "$clean - ch ${ref.chapterNumber} - p ${ref.pageIndex + 1}.$ext"
    }

    /** Extension kept when a page becomes the cover: the page's own (gif and webp bytes stay as they are), `jpg` when it has none. */
    fun coverExtension(fileName: String): String =
        fileName.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }

    /** Copies are kept this long, so a copied image's Uri outlives later shares and copies. */
    internal const val KEEP_MS = 60 * 60 * 1000L

    /** Deletes copies last modified more than [maxAgeMs] before [now], and any folder this empties. Returns how many files went. */
    internal fun pruneCopies(dir: File, now: Long, maxAgeMs: Long = KEEP_MS): Int {
        var removed = 0
        dir.listFiles()?.forEach { entry ->
            if (entry.isDirectory) {
                removed += pruneCopies(entry, now, maxAgeMs)
                if (entry.listFiles().isNullOrEmpty()) entry.delete()
            } else if (now - entry.lastModified() > maxAgeMs && entry.delete()) removed++
        }
        return removed
    }

    /** A fresh file for one action: its own folder per action keeps the readable [name] without clashing with other copies. */
    internal fun newCopyFile(dir: File, name: String, unique: String): File =
        File(File(dir, unique).apply { mkdirs() }, name)

    /** Copies the page into the shareable cache folder under a unique path, pruning only old copies, and returns its content Uri. */
    private fun cachedUri(context: Context, source: File, name: String): Uri {
        val dir = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }
        pruneCopies(dir, System.currentTimeMillis())
        val copy = newCopyFile(dir, name, java.util.UUID.randomUUID().toString())
        source.copyTo(copy, overwrite = true)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
    }

    /** Copies the page (file IO: call off the main thread) and returns the chooser intent; start it on the main thread. */
    fun shareIntent(context: Context, source: File, name: String): Intent {
        val uri = cachedUri(context, source, name)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeFor(name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share page").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun copyToClipboard(context: Context, source: File, name: String) {
        val uri = cachedUri(context, source, name)
        val clip = ClipData.newUri(context.contentResolver, name, uri)
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    }

    /** Writes the page to [dest], a document the user picked. Returns false when the destination cannot be written. */
    fun saveTo(context: Context, source: File, dest: Uri): Boolean = try {
        context.contentResolver.openOutputStream(dest)?.use { out -> source.inputStream().use { it.copyTo(out) } } != null
    } catch (e: java.io.IOException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
