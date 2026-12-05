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
 * All functions do file IO: call them off the main thread (the share/copy ones only start an intent or set the clip).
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
        else -> "image/*"
    }

    /** `Title - ch 12 - p 3.jpg`, safe as a file name. */
    fun suggestedName(title: String, ref: MangaPageRef): String {
        val ext = ref.fileName.substringAfterLast('.', "jpg").lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }
        val clean = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(60)
            .ifEmpty { "page" }
        return "$clean - ch ${ref.chapterNumber} - p ${ref.pageIndex + 1}.$ext"
    }

    /** Copies the page into the shareable cache folder (replacing earlier copies) and returns its content Uri. */
    private fun cachedUri(context: Context, source: File, name: String): Uri {
        val dir = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val copy = File(dir, name)
        source.copyTo(copy, overwrite = true)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
    }

    fun share(context: Context, source: File, name: String) {
        val uri = cachedUri(context, source, name)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeFor(name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share page").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
