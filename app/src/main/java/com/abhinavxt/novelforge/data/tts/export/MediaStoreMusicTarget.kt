package com.abhinavxt.novelforge.data.tts.export

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Default target: `Music/NovelForge/<bookFolder>/` in shared storage (same place as the pre-queue exporter).
 *
 * - API 29+: MediaStore rows. Temps are inserted with IS_PENDING=1 (invisible to other apps); commit sets the final
 *   DISPLAY_NAME and IS_PENDING=0 in ONE update, so no half file is visible under the final name.
 * - API 24-28: plain files in the public Music dir; temp file `<jobId>-<n>.<ext>` renamed on commit.
 *
 * [bookFolder] must already be sanitised (AudioExporter.sanitizeName).
 */
class MediaStoreMusicTarget(
    private val context: Context,
    private val bookFolder: String,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : OutputTarget {
    private val counter = AtomicInteger()
    private val resolver get() = context.contentResolver
    private val audioUri: Uri get() = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    private val relPath get() = "${Environment.DIRECTORY_MUSIC}/$SUBFOLDER/$bookFolder/"
    private val legacyDir get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "$SUBFOLDER/$bookFolder")
    private val scoped get() = sdk >= 29

    override fun freeBytes(): Long? = FreeSpace.primaryStorage()

    override fun createTemp(jobId: String, displayName: String, mime: String): TempOutput {
        val name = OutputTargetSupport.tempName(jobId, counter.incrementAndGet(), displayName)
        if (!scoped) {
            val dir = legacyDir.apply { mkdirs() }
            val f = File(dir, "$name$PART_MARK")
            return OutputTargetSupport.StreamTemp(f.absolutePath) { f.outputStream() }
        }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, relPath)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(audioUri, values) ?: throw IOException("MediaStore insert failed for $name")
        return OutputTargetSupport.StreamTemp(uri.toString()) {
            resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot open $uri for writing")
        }
    }

    override fun sweepTemps(jobId: String) {
        if (!scoped) {
            legacyDir.listFiles()?.filter { OutputTargetSupport.isTempOf(jobId, it.name) }?.forEach { it.delete() }
            return
        }
        for ((uri, name) in rows(pending = true)) {
            if (OutputTargetSupport.isTempOf(jobId, name)) runCatching { resolver.delete(uri, null, null) }
        }
    }

    override fun existingNames(folder: String): Set<String> {
        if (!scoped) {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "$SUBFOLDER/$folder")
            return dir.listFiles()?.filter { it.isFile && !it.name.contains(PART_MARK) }
                ?.map { OutputTargetSupport.stripExtension(it.name) }?.toSet() ?: emptySet()
        }
        return rows(pending = false, rel = "${Environment.DIRECTORY_MUSIC}/$SUBFOLDER/$folder/")
            .map { OutputTargetSupport.stripExtension(it.second) }.toSet()
    }

    override fun copyToLocal(uri: String, dest: File) = OutputTargetSupport.copyTo(openInput(uri), dest)

    override fun commit(temp: TempOutput, finalName: String): String = finish(temp, finalName)

    private fun finish(temp: TempOutput, wantedName: String): String {
        if (!scoped) {
            val src = File(temp.id)
            val taken = legacyDir.list()?.map { it.lowercase() }?.toSet().orEmpty()
            val name = OutputTargetSupport.uniqueName(wantedName, taken)
            val dst = File(legacyDir, name)
            if (!src.renameTo(dst)) throw IOException("Cannot rename ${src.name} to $name")
            scan(dst)
            return Uri.fromFile(dst).toString()
        }
        val uri = Uri.parse(temp.id)
        val taken = rows(pending = false).map { it.second.lowercase() }.toSet()
        val name = OutputTargetSupport.uniqueName(wantedName, taken)
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.IS_PENDING, 0)
        }
        if (resolver.update(uri, values, null, null) < 1) throw IOException("Commit failed: $uri is gone")
        // MediaStore may append/alter an extension that does not match the MIME (e.g. .m4b under audio/mp4).
        // The returned URI is authoritative; try once to restore the requested name.
        val actual = displayName(uri)
        if (actual != null && actual != name) {
            val fix = ContentValues().apply { put(MediaStore.Audio.Media.DISPLAY_NAME, name) }
            runCatching { resolver.update(uri, fix, null, null) }
        }
        return uri.toString()
    }

    override fun abort(temp: TempOutput) {
        if (!scoped) {
            File(temp.id).delete()
            return
        }
        runCatching { resolver.delete(Uri.parse(temp.id), null, null) }
    }

    override fun exists(uri: String): Boolean {
        val u = Uri.parse(uri)
        if (u.scheme == "file") return File(u.path.orEmpty()).isFile
        return try {
            resolver.query(u, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
        } catch (_: Exception) {
            false
        }
    }

    override fun openInput(uri: String): InputStream {
        val u = Uri.parse(uri)
        if (u.scheme == "file") return File(u.path.orEmpty()).inputStream()
        return resolver.openInputStream(u) ?: throw FileNotFoundException(uri)
    }

    override fun delete(uri: String): Boolean {
        val u = Uri.parse(uri)
        if (u.scheme == "file") {
            val f = File(u.path.orEmpty())
            return f.isFile && f.delete()
        }
        return try {
            resolver.delete(u, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    override fun replace(uri: String, temp: TempOutput): String {
        val u = Uri.parse(uri)
        if (u.scheme == "file" || !scoped) {
            val dst = File(u.path.orEmpty())
            val src = File(temp.id)
            // rename(2) replaces the destination atomically on the same filesystem.
            if (!src.renameTo(dst)) throw IOException("Cannot replace ${dst.name}")
            scan(dst)
            return Uri.fromFile(dst).toString()
        }
        val name = displayName(u) ?: throw FileNotFoundException(uri)
        // A MediaStore row cannot be swapped in place: park the old row as pending under a backup name, publish the
        // new one under the old name, then drop the backup. On failure the original is restored.
        val backup = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "${temp.idTail()}.bak${OutputTargetSupport.extensionOf(name)}")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        resolver.update(u, backup, null, null)
        try {
            val result = finish(temp, name)
            resolver.delete(u, null, null)
            return result
        } catch (e: Exception) {
            val restore = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            runCatching { resolver.update(u, restore, null, null) }
            throw e
        }
    }

    private fun TempOutput.idTail() = id.substringAfterLast('/').substringAfterLast(':').ifEmpty { "tmp" }

    private fun displayName(uri: Uri): String? = try {
        queryRows(uri, null, null, pending = true).firstOrNull()?.second
    } catch (_: Exception) {
        null
    }

    /** (uri, displayName) of rows in this book's folder (or [rel]). */
    private fun rows(pending: Boolean, rel: String = relPath): List<Pair<Uri, String>> =
        queryRows(audioUri, "${MediaStore.Audio.Media.RELATIVE_PATH}=?", arrayOf(rel), pending)

    private fun queryRows(uri: Uri, selection: String?, args: Array<String>?, pending: Boolean): List<Pair<Uri, String>> {
        var target = uri
        val extras = Bundle()
        if (selection != null) {
            extras.putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            extras.putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
        }
        if (pending) {
            if (sdk >= 30) {
                extras.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            } else {
                @Suppress("DEPRECATION")
                target = MediaStore.setIncludePending(uri)
            }
        }
        val out = ArrayList<Pair<Uri, String>>()
        resolver.query(
            target,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            extras,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val rowUri = if (uri == audioUri) ContentUris.withAppendedId(audioUri, c.getLong(0)) else uri
                out += rowUri to (c.getString(1) ?: "")
            }
        }
        return out
    }

    private fun scan(f: File) {
        runCatching { MediaScannerConnection.scanFile(context, arrayOf(f.absolutePath), null, null) }
    }

    companion object {
        /** Same public folder as AudioExporter.SUBFOLDER (exact case matters under scoped storage). */
        const val SUBFOLDER = "NovelForge"
        private const val PART_MARK = ".part"
    }
}
