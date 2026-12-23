package com.abhinavxt.novelforge.data.tts.export

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Target on a user-picked folder (persisted tree URI): `<tree>/<bookFolder>/`. A null/blank [bookFolder] writes
 * straight into the tree. Uses [DocumentsContract] directly (no extra dependency).
 *
 * Temps are documents named `<jobId>-<n>.part` (generic MIME so providers do not append an extension); commit
 * renames them to the final name. A rename is one provider call, so the final name never points at a partial file.
 * Providers cannot swap files atomically, so [replace] parks the old file under a backup name first.
 */
class SafTreeTarget(
    private val context: Context,
    private val treeUri: Uri,
    private val bookFolder: String? = null,
) : OutputTarget {
    private val counter = AtomicInteger()
    private val resolver get() = context.contentResolver

    private val rootDoc: Uri
        get() = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))

    override fun freeBytes(): Long? = FreeSpace.ofTree(treeUri)

    /** The destination folder document; created on demand when [create]. Null if absent and not created. */
    private fun folder(create: Boolean, name: String? = bookFolder): Uri? {
        if (name.isNullOrBlank()) return rootDoc
        child(rootDoc, name)?.let { return if (it.isDir) it.uri else null }
        if (!create) return null
        return DocumentsContract.createDocument(resolver, rootDoc, Document.MIME_TYPE_DIR, name)
            ?: throw IOException("Cannot create folder $name")
    }

    private class Child(val uri: Uri, val name: String, val mime: String, val isDir: Boolean)

    private fun children(parent: Uri): List<Child> {
        val parentId = DocumentsContract.getDocumentId(parent)
        val q = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val out = ArrayList<Child>()
        try {
            resolver.query(
                q,
                arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
                null, null, null,
            )?.use { c: Cursor ->
                while (c.moveToNext()) {
                    out += Child(
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0)),
                        c.getString(1).orEmpty(),
                        c.getString(2).orEmpty(),
                        c.getString(2) == Document.MIME_TYPE_DIR,
                    )
                }
            }
        } catch (e: SecurityException) {
            throw IOException("Folder access was removed", e)
        }
        return out
    }

    private fun child(parent: Uri, name: String) = children(parent).firstOrNull { it.name == name }

    override fun createTemp(jobId: String, displayName: String, mime: String): TempOutput {
        val dir = folder(create = true) ?: throw IOException("Output folder unavailable")
        val name = "${OutputTargetSupport.stripExtension(OutputTargetSupport.tempName(jobId, counter.incrementAndGet(), displayName))}$PART"
        // Real MIME, so the finished file keeps it through the rename.
        val doc = DocumentsContract.createDocument(resolver, dir, mime.ifBlank { GENERIC_MIME }, name)
            ?: throw IOException("Cannot create $name")
        return OutputTargetSupport.StreamTemp(doc.toString(), name) {
            resolver.openOutputStream(doc, "w") ?: throw IOException("Cannot open $doc for writing")
        }
    }

    override fun sweepTemps(jobId: String) {
        val root = folder(create = false, name = null) ?: return
        val dirs = listOf(root) + children(root).filter { it.isDir }.map { it.uri }
        for (d in dirs) {
            children(d).filter { !it.isDir && OutputTargetSupport.isTempOf(jobId, it.name) }
                .forEach { runCatching { DocumentsContract.deleteDocument(resolver, it.uri) } }
        }
    }

    override fun existingNames(folder: String): Set<String> {
        val dir = folder(create = false, name = folder.ifBlank { bookFolder }) ?: return emptySet()
        return children(dir).filter { !it.isDir && !it.name.contains(PART) && !it.name.contains(BACKUP) }
            .map { OutputTargetSupport.stripExtension(it.name) }.toSet()
    }

    override fun copyToLocal(uri: String, dest: File) = OutputTargetSupport.copyTo(openInput(uri), dest)

    override fun commit(temp: TempOutput, finalName: String): String {
        val dir = folder(create = true) ?: throw IOException("Output folder unavailable")
        val taken = children(dir).map { it.name.lowercase() }.toSet()
        val name = OutputTargetSupport.uniqueName(finalName, taken)
        return renameOrCopy(Uri.parse(temp.id), name, dir)
    }

    /** Renames [doc]; when the provider cannot (null result or unsupported) copies into a new document and deletes it. */
    private fun renameOrCopy(doc: Uri, name: String, dir: Uri): String {
        val renamed = try {
            DocumentsContract.renameDocument(resolver, doc, name)
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (renamed != null) return renamed.toString()
        val mime = mimeOf(doc) ?: GENERIC_MIME
        val copy = DocumentsContract.createDocument(resolver, dir, mime, name)
            ?: throw IOException("Cannot create $name")
        try {
            (resolver.openInputStream(doc) ?: throw FileNotFoundException(doc.toString())).use { i ->
                (resolver.openOutputStream(copy, "w") ?: throw IOException("Cannot open $copy")).use { o -> i.copyTo(o) }
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, copy) }
            throw e
        }
        runCatching { DocumentsContract.deleteDocument(resolver, doc) }
        return copy.toString()
    }

    private fun mimeOf(doc: Uri): String? = try {
        resolver.query(doc, arrayOf(Document.COLUMN_MIME_TYPE), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    override fun abort(temp: TempOutput) {
        runCatching { DocumentsContract.deleteDocument(resolver, Uri.parse(temp.id)) }
    }

    override fun exists(uri: String): Boolean = try {
        resolver.query(Uri.parse(uri), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() } == true
    } catch (_: Exception) {
        false
    }

    override fun findByName(name: String): String? {
        val dir = folder(create = false) ?: return null
        return child(dir, name)?.takeIf { !it.isDir }?.uri?.toString()
    }

    override fun openInput(uri: String): InputStream =
        resolver.openInputStream(Uri.parse(uri)) ?: throw FileNotFoundException(uri)

    override fun delete(uri: String): Boolean = try {
        exists(uri) && DocumentsContract.deleteDocument(resolver, Uri.parse(uri))
    } catch (_: Exception) {
        false
    }

    override fun replace(uri: String, temp: TempOutput): String {
        val old = Uri.parse(uri)
        val name = displayName(old) ?: throw FileNotFoundException(uri)
        val dir = folder(create = true) ?: throw IOException("Output folder unavailable")
        val backupName = OutputTargetSupport.backupName((temp as OutputTargetSupport.StreamTemp).name)
        // Park the old file under a backup name, publish the new one under the old name, then drop the backup.
        val parkedUri = try {
            DocumentsContract.renameDocument(resolver, old, backupName)
        } catch (_: Exception) {
            null
        }
        // Some providers return no/changed IDs from a rename: find the parked document by its name instead.
        val parked = parkedUri ?: child(dir, backupName)?.uri
            ?: throw IOException("Cannot replace $name: original could not be set aside")
        val result = try {
            renameOrCopy(Uri.parse(temp.id), name, dir)
        } catch (e: Exception) {
            val back = child(dir, backupName)?.uri ?: parked
            runCatching { renameOrCopy(back, name, dir) }
            throw e
        }
        // The new file is live: a failed cleanup must never undo it (sweepTemps removes the backup later).
        runCatching { DocumentsContract.deleteDocument(resolver, child(dir, backupName)?.uri ?: parked) }
        return result
    }

    private fun displayName(doc: Uri): String? = try {
        resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    companion object {
        const val PART = ".part"
        private const val BACKUP = ".bak"
        private const val GENERIC_MIME = "application/octet-stream"
    }
}
