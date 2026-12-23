package com.abhinavxt.novelforge.data.tts.export

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/** In-memory MediaStore.Audio stand-in (sqlite rows + files). Hides IS_PENDING=1 rows unless asked, like the real one. */
class FakeMediaProvider : ContentProvider() {
    private lateinit var db: SQLiteDatabase

    override fun onCreate(): Boolean {
        db = SQLiteDatabase.create(null)
        db.execSQL("create table t(_id integer primary key autoincrement, _display_name text, mime_type text, relative_path text, is_pending integer default 0)")
        return true
    }

    private fun file(id: Long) = File(root, "m$id")

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val v = ContentValues(values)
        var name = v.getAsString("_display_name")
        if (appendExt && name.endsWith(".m4b")) name += ".m4a"
        v.put("_display_name", name)
        v.put("relative_path", v.getAsString("relative_path").let { if (it.endsWith("/")) it else "$it/" })
        val id = db.insert("t", null, v)
        file(id).createNewFile()
        return ContentUris.withAppendedId(uri, id)
    }

    override fun query(uri: Uri, projection: Array<String>?, queryArgs: Bundle?, signal: CancellationSignal?): Cursor? {
        var sel = queryArgs?.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
        val args = queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toMutableList() ?: mutableListOf()
        val includePending = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING, 0) == MediaStore.MATCH_INCLUDE ||
            uri.getQueryParameter("includePending") == "1"
        val clauses = mutableListOf<String>()
        if (sel != null) clauses += "($sel)"
        if (uri.pathSegments.size > 3) { clauses += "_id=?"; args += uri.lastPathSegment!! }
        if (!includePending) clauses += "is_pending=0"
        return db.query("t", projection, clauses.joinToString(" AND ").ifEmpty { null }, args.toTypedArray(), null, null, null)
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? =
        query(uri, projection, Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
        }, null)

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int {
        val v = ContentValues(values)
        if (appendExt && v.getAsString("_display_name")?.endsWith(".m4b") == true) v.put("_display_name", v.getAsString("_display_name") + ".m4a")
        return db.update("t", v, "_id=?", arrayOf(uri.lastPathSegment))
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
        file(uri.lastPathSegment!!.toLong()).delete()
        return db.delete("t", "_id=?", arrayOf(uri.lastPathSegment))
    }

    override fun getType(uri: Uri): String? = null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val f = file(uri.lastPathSegment!!.toLong())
        if (!f.exists()) throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }

    fun nameOf(id: Long): String? = db.rawQuery("select _display_name from t where _id=?", arrayOf("$id")).use { if (it.moveToFirst()) it.getString(0) else null }

    companion object {
        lateinit var root: File
        var appendExt = false
    }
}

/** Minimal tree-document provider: doc id = path relative to [root] ("root" for the root itself). */
class FakeDocsProvider : ContentProvider() {
    override fun onCreate() = true

    private fun fileOf(id: String) = if (id == "root") root else File(root, id)
    private fun idOf(f: File) = if (f == root) "root" else f.relativeTo(root).path

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val cols = projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val c = MatrixCursor(cols)
        fun row(f: File) = c.addRow(cols.map {
            when (it) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> idOf(f)
                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> if (f == root) "root" else f.name
                else -> if (f.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "audio/mp4"
            }
        })
        if (uri.pathSegments.contains("children")) {
            fileOf(DocumentsContract.getDocumentId(uri)).listFiles()?.sortedBy { it.name }?.forEach { row(it) }
        } else {
            val f = fileOf(DocumentsContract.getDocumentId(uri))
            if (f.exists()) row(f)
        }
        return c
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val target = extras!!.getParcelable<Uri>("uri")!!
        val f = fileOf(DocumentsContract.getDocumentId(target))
        val tree = DocumentsContract.buildTreeDocumentUri(AUTH, "root")
        fun docUri(file: File) = DocumentsContract.buildDocumentUriUsingTree(tree, idOf(file))
        return when (method) {
            "android:createDocument" -> {
                val name = extras.getString("_display_name")!!
                val dir = f
                val n = File(dir, name)
                if (extras.getString("mime_type") == DocumentsContract.Document.MIME_TYPE_DIR) n.mkdirs() else n.createNewFile()
                Bundle().apply { putParcelable("uri", docUri(n)) }
            }
            "android:renameDocument" -> if (renameUnsupported) throw UnsupportedOperationException("rename") else {
                val to = File(f.parentFile, extras.getString("_display_name")!!)
                to.delete()
                f.renameTo(to)
                Bundle().apply { putParcelable("uri", docUri(to)) }
            }
            "android:deleteDocument" -> { f.deleteRecursively(); Bundle() }
            else -> null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val f = fileOf(DocumentsContract.getDocumentId(uri))
        if (!f.exists()) throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun getType(uri: Uri): String? = null

    companion object {
        const val AUTH = "fake.docs"
        lateinit var root: File
        var renameUnsupported = false
    }
}
