package com.abhinavxt.novelforge.data.epub

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/**
 * Which importer handles a picked file.
 *
 * Detection deliberately checks the FILE EXTENSION before the MIME type.
 * Android's content providers are unreliable here: Google Drive commonly
 * reports `application/octet-stream` for .epub, some file managers report
 * `text/plain` for .md, and .md has no registered MIME type at all, so
 * `text/markdown` is far from guaranteed. The extension is what the user
 * actually sees and is the more dependable signal.
 */
enum class DocumentFormat {
    EPUB,
    TEXT,

    /** A comic book archive (.cbz, or a .zip of page images); imported as a manga book. */
    CBZ,

    /** A RAR comic archive (.cbr, RAR4 or RAR5) 7z comic archive (.cb7) or tar comic archive (.cbt); read with libarchive. */
    COMIC_ARCHIVE,
    MARKDOWN,

    /** FictionBook 2: .fb2, or .fb2.zip holding one. */
    FB2,

    /**
     * Kindle books: .mobi, .azw3, .azw and .prc. .kfx maps here too, only so the
     * user is told KFX is unsupported; the parser decides MOBI6, KF8 or refusal
     * from the file's bytes, not its extension.
     */
    MOBI,

    /**
     * Recognised but deliberately not supported.
     *
     * PDF text extraction needs a third-party library — the platform's
     * PdfRenderer only rasterises pages to bitmaps — and the usual choice
     * (PdfBox-Android) has been unmaintained since January 2023 with known
     * CVEs in its dependencies. Parsing untrusted binary input with an
     * unpatched parser was not worth it, especially since PDF has no concept
     * of a paragraph and produces visibly worse output than .txt or .md.
     *
     * Kept as its own case rather than folded into UNSUPPORTED so the user
     * gets an explanation and a workaround instead of a shrug.
     */
    PDF,

    UNSUPPORTED;

    companion object {

        /** MIME types to hand the system file picker. */
        val PICKER_MIME_TYPES = arrayOf(
            "application/epub+zip",
            "text/plain",
            "text/markdown",
            "application/vnd.comicbook+zip",
            "application/x-cbz",
            "application/zip",
            "application/vnd.comicbook-rar",
            "application/x-cbr",
            "application/x-rar-compressed",
            "application/vnd.rar",
            "application/x-7z-compressed",
            "application/x-cb7",
            "application/x-cbt",
            "application/x-tar",
            "application/x-fictionbook+xml",
            "application/x-mobipocket-ebook",
            "application/vnd.amazon.ebook",
            "application/vnd.amazon.mobi8-ebook",
            // Providers that cannot classify a file fall back to this. Without
            // it, .epub files on Google Drive are greyed out and unpickable.
            "application/octet-stream"
        )

        private val MARKDOWN_EXTENSIONS = setOf("md", "markdown", "mdown", "mkd")
        private val TEXT_EXTENSIONS = setOf("txt", "text", "log")

        /**
         * Extension-only detection. Split out from [detect] because a folder
         * scan already has the display name from its directory cursor, and
         * re-querying the provider once per file to learn what it just read
         * would turn one query into hundreds.
         *
         * Returns [UNSUPPORTED] when the extension is missing or unknown —
         * callers that can afford a provider round-trip should fall back to
         * [detect], which also consults the MIME type.
         */
        fun fromFileName(fileName: String): DocumentFormat =
            if (fileName.endsWith(".fb2.zip", ignoreCase = true)) FB2
            else when (fileName.lowercase().substringAfterLast('.', "")) {
                "epub" -> EPUB
                "fb2" -> FB2
                "mobi", "azw3", "azw", "prc", "kfx" -> MOBI
                in MARKDOWN_EXTENSIONS -> MARKDOWN
                in TEXT_EXTENSIONS -> TEXT
                "pdf" -> PDF
                "cbz", "zip" -> CBZ
                "cbr", "rar", "cb7", "7z", "cbt", "tar" -> COMIC_ARCHIVE
                else -> UNSUPPORTED
            }

        fun detect(context: Context, uri: Uri): DocumentFormat {
            val name = displayName(context, uri)
            fromFileName(name).let { if (it != UNSUPPORTED) return it }

            // Extension missing or unrecognised — fall back to the MIME type.
            return when (val mime = context.contentResolver.getType(uri)) {
                "application/epub+zip", "application/x-epub" -> EPUB
                "text/markdown", "text/x-markdown" -> MARKDOWN
                "application/x-fictionbook+xml", "application/x-fictionbook", "text/fb2+xml" -> FB2
                "application/x-mobipocket-ebook", "application/vnd.amazon.ebook",
                "application/vnd.amazon.mobi8-ebook", "application/x-mobi8-ebook" -> MOBI
                "application/pdf" -> PDF
                "application/vnd.comicbook+zip", "application/x-cbz", "application/zip",
                "application/x-zip-compressed" -> CBZ
                "application/vnd.comicbook-rar", "application/x-cbr", "application/x-rar-compressed",
                "application/vnd.rar", "application/x-7z-compressed", "application/x-cb7", "application/x-cbt", "application/x-tar" -> COMIC_ARCHIVE
                null -> UNSUPPORTED
                else -> if (mime.startsWith("text/")) TEXT else UNSUPPORTED
            }
        }

        /**
         * Human-readable file name, used both for detection and as the fallback
         * book title. Falls back to the last path segment when the provider
         * exposes no DISPLAY_NAME column.
         */
        fun displayName(context: Context, uri: Uri): String {
            runCatching {
                context.contentResolver.query(
                    uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { return it }
                        }
                    }
                }
            }
            return uri.lastPathSegment?.substringAfterLast('/') ?: "Imported Document"
        }
    }
}