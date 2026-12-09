package com.abhinavxt.novelforge.data.epub

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex

/**
 * The scan loop for the library folder, shared by the manual scan (Library
 * screen) and the daily background scan (LibraryFolderScanWorker).
 *
 * A process-wide [Mutex] keeps the two from overlapping. Files are never
 * deleted or modified: the folder is read-only and identity is the file's
 * URI (plus the importer's content-hash duplicate check).
 */
object LibraryFolderScan {

    private const val PREF_AUTO_SCAN = "auto_scan"
    private const val PREF_FAILED_FILES = "failed_files"
    private const val MAX_REMEMBERED_FAILURES = 2000
    private val mutex = Mutex()

    /** Kindle files a folder scan imports. .kfx is left out: it would only fail on every scan. */
    fun isScannableMobi(name: String, format: DocumentFormat): Boolean =
        format == DocumentFormat.MOBI && !name.endsWith(".kfx", ignoreCase = true)

    /** Totals of one scan. */
    data class Summary(
        val imported: Int,
        val failed: Int,
        val duplicates: Int,
        val firstError: String?,
        /** Files skipped because they failed before and have not changed since. */
        val knownFailures: Int = 0
    )

    sealed interface Outcome {
        data class Done(val summary: Summary) : Outcome
        data class Error(val message: String) : Outcome
        /** Another scan holds the lock. */
        data object AlreadyScanning : Outcome
    }

    fun isAutoScanEnabled(context: Context): Boolean =
        context.getSharedPreferences(LibraryFolder.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_AUTO_SCAN, false)

    fun setAutoScanEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(LibraryFolder.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_AUTO_SCAN, enabled).apply()
    }

    /** Identity of a file for failure memory: it changes when the file does. Pure. */
    fun failureKey(uri: String, size: Long, lastModified: Long): String =
        "$uri|$size|$lastModified"

    fun getFailedKeys(context: Context): Set<String> =
        context.getSharedPreferences(LibraryFolder.PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(PREF_FAILED_FILES, emptySet()) ?: emptySet()

    fun rememberFailure(context: Context, key: String) {
        val updated = LinkedHashSet(getFailedKeys(context)).apply { add(key) }
        // Bounded: drop arbitrary old entries rather than grow without limit.
        while (updated.size > MAX_REMEMBERED_FAILURES) updated.remove(updated.first())
        context.getSharedPreferences(LibraryFolder.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putStringSet(PREF_FAILED_FILES, updated).apply()
    }

    /** Current failure key of [uri], or null when the provider will not say. */
    private fun currentKey(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(
            uri,
            arrayOf(
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ),
            null, null, null
        )?.use { c ->
            if (c.moveToFirst()) failureKey(uri.toString(), c.getLong(0), c.getLong(1)) else null
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Scan the folder and import what is new. [alreadyImported] is read
     * after the lock is held, so the set is never stale. [onProgress] is
     * called with (index, total) before each file.
     */
    suspend fun run(
        context: Context,
        importer: EpubImporter,
        alreadyImported: suspend () -> Set<String>,
        onProgress: (index: Int, total: Int) -> Unit = { _, _ -> }
    ): Outcome {
        if (!mutex.tryLock()) return Outcome.AlreadyScanning
        try {
            val found = when (val listing = LibraryFolder.listNewBooks(context, alreadyImported())) {
                is LibraryFolder.ScanListing.Error -> return Outcome.Error(listing.message)
                is LibraryFolder.ScanListing.Found -> listing
            }
            var imported = 0
            var failed = 0
            var duplicates = 0
            var firstError: String? = null
            var knownFailures = 0
            val failedKeys = getFailedKeys(context)
            // Read once per scan so toggling it mid-run does not split the library.
            val archived = LibraryFolder.importsArchived(context)

            found.newFiles.forEachIndexed { index, file ->
                currentCoroutineContext().ensureActive()
                onProgress(index, found.newFiles.size)
                // A file that failed before and has not changed would fail again.
                val key = currentKey(context, file.uri)
                if (key != null && key in failedKeys) {
                    knownFailures++
                    return@forEachIndexed
                }
                // Not cancellable mid-file: an import writes the novel and its
                // chapters in separate steps, so stopping between them would leave
                // a half-imported title. Cancellation is honoured between files.
                val result = withContext(NonCancellable) {
                    importer.importDocument(
                        uri = file.uri,
                        rememberSource = true,
                        archived = archived
                    )
                }
                when (result) {
                    is EpubImporter.ImportResult.Success -> imported++
                    // Recorded so later scans do not re-open and re-report the file.
                    is EpubImporter.ImportResult.Duplicate -> {
                        duplicates++
                        LibraryFolder.markDuplicate(context, file.uri.toString())
                    }
                    is EpubImporter.ImportResult.Error -> {
                        failed++
                        if (key != null) rememberFailure(context, key)
                        if (firstError == null) firstError = "${file.name}: ${result.message}"
                    }
                }
            }
            LibraryFolder.setLastScanTime(context, System.currentTimeMillis())
            return Outcome.Done(Summary(imported, failed, duplicates, firstError, knownFailures))
        } finally {
            mutex.unlock()
        }
    }

    /** Subset of [candidates] that a scan should import. Pure. */
    fun selectNew(
        candidates: List<String>,
        alreadyImported: Set<String>,
        ignored: Set<String>,
        duplicates: Set<String>
    ): List<String> = candidates.filter {
        it !in alreadyImported && it !in ignored && it !in duplicates
    }

    /** Notification text, or null when nothing was imported or failed. Pure. */
    fun notificationText(summary: Summary): String? {
        val parts = mutableListOf<String>()
        if (summary.imported > 0) {
            val books = if (summary.imported == 1) "book" else "books"
            parts.add("Imported ${summary.imported} new $books from your library folder")
        }
        if (summary.failed > 0) {
            val files = if (summary.failed == 1) "file" else "files"
            parts.add("${summary.failed} $files couldn't be imported")
        }
        return parts.joinToString(". ").ifEmpty { null }
    }
}
