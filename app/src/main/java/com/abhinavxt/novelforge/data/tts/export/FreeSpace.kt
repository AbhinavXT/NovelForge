package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import java.io.File

/** Free-space lookups for output destinations. Every function returns null when the figure is unknown. */
object FreeSpace {
    /** Free bytes of the volume holding [path] (nearest existing parent is used), or null if it cannot be read. */
    fun ofPath(path: File): Long? {
        var f: File? = path
        while (f != null && !f.exists()) f = f.parentFile
        if (f == null) return null
        return try {
            StatFs(f.absolutePath).availableBytes
        } catch (_: Exception) {
            null
        }
    }

    /** Primary shared storage (where MediaStore Music lives). */
    fun primaryStorage(): Long? = ofPath(Environment.getExternalStorageDirectory())

    /**
     * Free bytes behind an SAF tree. Only the primary external-storage provider is answered (via StatFs); other
     * providers (SD card, cloud) expose no figure, so null: callers warn but do not block.
     */
    @Suppress("UNUSED_PARAMETER")
    fun ofTree(context: Context, treeUri: Uri): Long? {
        val docId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            return null
        }
        if (treeUri.authority != "com.android.externalstorage.documents") return null
        return if (docId.startsWith("primary:") || docId == "primary") primaryStorage() else null
    }
}
