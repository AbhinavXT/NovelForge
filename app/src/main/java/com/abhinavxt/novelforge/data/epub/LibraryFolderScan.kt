package com.abhinavxt.novelforge.data.epub

import android.content.Context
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
    private val mutex = Mutex()

    /** Totals of one scan. */
    data class Summary(
        val imported: Int,
        val failed: Int,
        val duplicates: Int,
        val firstError: String?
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
            // Read once per scan so toggling it mid-run does not split the library.
            val archived = LibraryFolder.importsArchived(context)

            found.newFiles.forEachIndexed { index, file ->
                onProgress(index, found.newFiles.size)
                when (val result = importer.importDocument(
                    uri = file.uri,
                    rememberSource = true,
                    archived = archived
                )) {
                    is EpubImporter.ImportResult.Success -> imported++
                    // Recorded so later scans do not re-open and re-report the file.
                    is EpubImporter.ImportResult.Duplicate -> {
                        duplicates++
                        LibraryFolder.markDuplicate(context, file.uri.toString())
                    }
                    is EpubImporter.ImportResult.Error -> {
                        failed++
                        if (firstError == null) firstError = "${file.name}: ${result.message}"
                    }
                }
            }
            LibraryFolder.setLastScanTime(context, System.currentTimeMillis())
            return Outcome.Done(Summary(imported, failed, duplicates, firstError))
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

    /** Notification text, or null when nothing was imported. Pure. */
    fun notificationText(summary: Summary): String? {
        if (summary.imported <= 0) return null
        val books = if (summary.imported == 1) "book" else "books"
        return "Imported ${summary.imported} new $books from your library folder"
    }
}
