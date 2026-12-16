package com.abhinavxt.novelforge.data.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "novels")
data class NovelEntity(
    @PrimaryKey
    val id: String,

    val title: String,
    val author: String,
    val coverUrl: String?,
    val description: String,
    val source: String,
    val status: String,
    val totalChapters: Int,

    val addedToLibraryAt: Long = System.currentTimeMillis(),
    val lastUpdatedAt: Long = System.currentTimeMillis(),

    // ── NEW: Tracks the chapter count at last user-viewed state ──
    // When UpdateCheckerWorker finds new chapters, totalChapters updates
    // but previousTotalChapters stays at the old value. The detail screen
    // uses the delta to show "X new chapters since you last checked."
    // Set to totalChapters when user opens the detail screen.
    val previousTotalChapters: Int = 0,

    /**
     * SAF document URI of the file this book came from, for books picked up
     * by a library-folder scan or a file import. Null for anything fetched
     * from an online source.
     *
     * This is the scan's dedupe key: a rescan skips any file whose URI is
     * already here. It is a URI rather than a path because SAF gives us no
     * path, and it is stored per novel rather than in preferences so that
     * it survives backup and restore.
     */
    val sourceUri: String? = null,

    /**
     * SHA-256 of the imported file's bytes, for books that came off disk.
     *
     * Catches the duplicate that [sourceUri] cannot: the same file reached
     * by a different route. A file picked by hand stores no URI (a picker
     * grant is transient, so the same file picked twice yields two different
     * URIs), and the same book can sit in two folders. Identical bytes are
     * identical bytes regardless of how they were reached.
     *
     * Null for online sources, for saved web pages, and for anything
     * imported before this column existed — those files are often gone, so
     * there is nothing to backfill from.
     */
    val contentHash: String? = null,

    /**
     * When the book's chapter text was dropped to save space, or null while
     * the text is in the database.
     *
     * An archived book keeps everything that is the user's — progress,
     * bookmarks, highlights, categories, codex — and loses only what the
     * file on disk can give back. Restoring re-parses [sourceUri] and writes
     * the text into the same chapter rows.
     */
    val archivedAt: Long? = null,

    /**
     * SHA-256 over the book's chapter texts, in order, as they were stored.
     *
     * Different from [contentHash] in what it vouches for. Two files can
     * differ byte for byte (re-zipped, metadata edited) and still yield the
     * same chapters, and the same file can yield different chapters if the
     * parser changes between versions. Bookmarks and progress point at
     * chapter numbers and paragraph indexes, so the text is what a restore
     * has to match — not the bytes.
     *
     * Null for online sources and for books imported before v20.
     */
    val textFingerprint: String? = null,

    /** The reader's own shelf: a [ReadingStatus] name, or null when never set. NEW in v24. */
    val readingStatus: String? = null,

    /** The reader liked this title; a strong signal for recommendations. NEW in v40. */
    val liked: Boolean = false,

    /** This book's own font, size and theme as JSON (see BookLook), or null to follow the app. NEW in v24. */
    val readerSettingsJson: String? = null,

    /** The book's language (BCP 47), for hyphenation; null = the device's. From dc:language or set by hand. NEW in v25. */
    val language: String? = null,

    /** Translate this book's chapters as they're opened. NEW in v26. */
    val translate: Boolean = false,

    /** [ContentType.NOVEL] (text) or [ContentType.MANGA] (page images). NEW in v32. */
    val contentType: String = ContentType.NOVEL,

    /** Manga reader mode (WEBTOON, PAGED_RTL, PAGED_LTR, SPREAD_RTL, SPREAD_LTR, legacy SPREAD); null follows the app default. NEW in v32. */
    val readerMode: String? = null,

    /** Device path of a user-chosen cover (v34); wins over [coverUrl] for display. Not synced. */
    val customCover: String? = null,

    /** v38: display genres joined by '\n'; null = never fetched, "" = the source has none. Not synced. */
    val genres: String? = null,

    /** The reader's star rating, 1..5; 0 = unrated. A recommendation signal. NEW in v42. */
    val rating: Int = 0
)

/** Values of [NovelEntity.contentType]. */
object ContentType {
    const val NOVEL = "NOVEL"
    const val MANGA = "MANGA"
}

/** One page image of a manga chapter; the file lives under filesDir/manga/<novelId>/. NEW in v32. */
@Entity(
    tableName = "manga_pages",
    primaryKeys = ["chapterId", "pageIndex"],
    indices = [Index("novelId")]
)
data class MangaPageEntity(
    val chapterId: String,
    val pageIndex: Int,
    val novelId: String,
    val fileName: String,
    val width: Int,
    val height: Int
)

/** Where a book sits on the reader's own shelf. Separate from the source's Ongoing/Completed. */
enum class ReadingStatus(val displayName: String) {
    READING("Reading"),
    PLAN_TO_READ("Plan to read"),
    ON_HOLD("On hold"),
    COMPLETED("Completed"),
    DROPPED("Dropped")
}

@Entity(
    tableName = "chapters",
    // novelId is the filter column for every chapter query in the app —
    // without this index each lookup is a full scan over a table that
    // holds megabytes of downloaded chapter text.
    indices = [Index("novelId")]
)
data class ChapterEntity(
    @PrimaryKey
    val id: String,
    val novelId: String,
    val number: Int,
    val title: String,
    val url: String,
    val isDownloaded: Boolean = false,
    val content: String? = null,
    val downloadedAt: Long? = null,
    /** Set while a remote comic chapter is only a reader cache (isDownloaded stays false); null otherwise. */
    val readerCacheAt: Long? = null,
    /** When the row was first inserted (v34); null for rows that predate it. */
    val fetchedAt: Long? = null,
    /** Number the source declares, for display and number sort (v36); null when none. `number` stays the ordinal. */
    val chapterNumber: Double? = null,
    /** Upload/release time, epoch ms UTC (v36); null when unknown. */
    val uploadDate: Long? = null,
    /** Merged entries (v37): the member novel whose source serves this chapter; null = the book's own source. */
    val originNovelId: String? = null
)

@Entity(tableName = "reading_progress")
data class ReadingProgressEntity(
    @PrimaryKey
    val novelId: String,
    val currentChapterId: String,
    val currentChapterNumber: Int = 0,
    val paragraphIndex: Int = 0,
    val chaptersRead: Int = 0,
    val lastReadAt: Long,
    /** Manga webtoon only: fraction of the top page's height scrolled past. NEW in v32. */
    val pageOffset: Float = 0f
)

@Entity(tableName = "reader_settings")
data class ReaderSettingsEntity(
    @PrimaryKey
    val id: Int = 1,

    val fontSize: Int = 16,
    val theme: String = "LIGHT",
    val lineSpacing: Float = 1.6f,
    val font: String = "SANS_SERIF",

    // ── NEW: reading mode, page transition, margins ─────────────
    val readingMode: String = "SCROLL",           // "SCROLL" or "PAGED"
    val pageTransition: String = "SLIDE",         // "SLIDE", "FADE", "CURL", "NONE"
    val horizontalMargin: Int = 16,               // dp, 8–40
    val keepScreenOn: Boolean = true,
    val volumeKeyNavigation: Boolean = false,

    // ── NEW: auto-scroll speed (px/sec) ─────────────────────────
    val autoScrollSpeed: Int = 60,

    // ── Reader Polish (v13) ─────────────────────────────────────
    val justifyText: Boolean = true,
    val paragraphIndent: Boolean = false,
    val customBackgroundColor: Long = 0xFFF5F0E8,
    val customTextColor: Long = 0xFF2D2A26,

    // ── Tap zones (v15) ─────────────────────────────────────────
    val tapZoneLayout: String = "SIDES",

    // ── Typography (v23) ────────────────────────────────────────
    val customFont: String? = null,
    val hyphenation: Boolean = false,
    val paragraphSpacing: Int = 16,

    // ── Drop cap (v28) ──────────────────────────────────────────
    val dropCap: Boolean = false,

    // ── Bionic reading (v30) ────────────────────────────────────
    val bionicReading: Boolean = false,
)

@Entity(
    tableName = "bookmarks",
    indices = [Index("novelId"), Index("chapterId")]
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val novelId: String,
    val chapterId: String,
    val chapterUrl: String,
    val chapterNumber: Int,
    val chapterTitle: String,

    val paragraphIndex: Int,
    val textSnippet: String,
    val note: String? = null,

    val createdAt: Long = System.currentTimeMillis()
)

// ============ Pronunciation Dictionary ============

@Entity(tableName = "pronunciation_entries")
data class PronunciationEntry(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val word: String,          // Original word (e.g. "Xiulan")
    val replacement: String,   // Phonetic replacement (e.g. "shoo-lan")

    val createdAt: Long = System.currentTimeMillis()
)

// ============ Reading Stats ============

@Entity(
    tableName = "reading_stats",
    indices = [Index("novelId"), Index("completedAt")]
)
data class ReadingStatEvent(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val novelId: String,
    val chapterId: String,
    val wordsRead: Int,           // Word count of the chapter
    val readingTimeMs: Long,      // Time spent reading this session (ms)
    val completedAt: Long = System.currentTimeMillis()
)

// ============ Highlights & Annotations ============

/**
 * A highlight is a user-selected span of text within a chapter paragraph.
 * Users can optionally attach a note (annotation) to each highlight.
 *
 * Color is stored as an enum name (YELLOW, GREEN, BLUE, PINK, PURPLE)
 * so it renders consistently across themes.
 *
 * The text snippet is stored so we can display highlights even if
 * the source content changes (e.g. web novel author edits chapter).
 *
 * Unlike bookmarks (which mark a paragraph position), highlights mark
 * specific text selections and can have multiple per paragraph.
 */
@Entity(
    tableName = "highlights",
    indices = [Index("chapterId"), Index("novelId")]
)
data class HighlightEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val novelId: String,
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,

    // Position within the chapter — which paragraph and where in it
    val paragraphIndex: Int,
    val startOffset: Int,        // Character offset within the paragraph
    val endOffset: Int,          // Character offset (exclusive) within the paragraph

    // The actual highlighted text — stored for display in highlights list
    val selectedText: String,

    // Optional user annotation
    val note: String? = null,

    // Highlight color — stored as enum name, rendered per-theme
    val color: String = "YELLOW",   // HighlightColor enum name

    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Highlight color palette. Each color has a translucent version for
 * the reader overlay and an opaque version for the highlights list.
 */
enum class HighlightColor(val displayName: String) {
    YELLOW("Yellow"),
    GREEN("Green"),
    BLUE("Blue"),
    PINK("Pink"),
    PURPLE("Purple"),
    ORANGE("Orange")
}
// ─────────────────────────────────────────────────────────────────
// Phase 6: collections (categories) + updates feed
// ─────────────────────────────────────────────────────────────────

/**
 * A user-defined library collection ("Cultivation", "Finished", ...).
 */
@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** Titles in a hidden category stay out of lists until revealed. NEW in v35. */
    val hidden: Boolean = false
)

/**
 * Many-to-many link between novels and categories. Composite primary
 * key makes duplicate assignments impossible; indexed both ways for
 * filter queries.
 */
@Entity(
    tableName = "novel_categories",
    primaryKeys = ["novelId", "categoryId"],
    indices = [Index("categoryId"), Index("novelId")]
)
data class NovelCategoryCrossRef(
    val novelId: String,
    val categoryId: Long
)

/**
 * One entry in the Updates feed: "novel X got N new chapters at time T".
 * Written by UpdateCheckerWorker whenever it finds new chapters.
 * Title/cover are denormalized so the feed renders in a single query.
 */
@Entity(
    tableName = "updates",
    indices = [Index("novelId"), Index("foundAt")]
)
data class UpdateEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val novelId: String,
    val novelTitle: String,
    val coverUrl: String?,
    val newChapters: Int,
    val latestChapterNumber: Int,
    val foundAt: Long
)

/**
 * FTS4 shadow table over chapters.content — powers library-wide
 * full-text search of downloaded chapter prose ("where did I read
 * that name?").
 *
 * External-content FTS: this table stores only the search index;
 * the actual text lives in `chapters`. Room recreates the content
 * sync triggers on every database open, so downloads, deletes and
 * EPUB imports keep the index up to date with zero code in the
 * write paths. Rows where content IS NULL (not-downloaded chapters)
 * simply index nothing and can never match.
 *
 * Default "simple" tokenizer on purpose: its CREATE statement is
 * the easiest to reproduce byte-compatibly in MIGRATION_13_14, and
 * webnovel prose is overwhelmingly ASCII romanizations anyway.
 */
@Entity(tableName = "chapters_fts")
@Fts4(contentEntity = ChapterEntity::class)
data class ChapterFtsEntity(
    val content: String?
)

// ============ Character Codex (v16) ============

/**
 * One auto-detected codex entry (character, place, faction) for a
 * novel. Populated by CodexEngine's heuristic scan of downloaded
 * chapter text; mention lookups are served live by the FTS index,
 * so this table only stores the aggregate.
 *
 * firstChapterNumber is the spoiler gate: the codex list hides
 * entries the reader hasn't reached yet.
 */
@Entity(
    tableName = "codex_names",
    primaryKeys = ["novelId", "name"],
    indices = [Index("novelId")]
)
data class CodexNameEntity(
    val novelId: String,
    val name: String,
    /** Total occurrences across all scanned chapters. */
    val occurrences: Int,
    /** Number of distinct chapters the name appears in. */
    val chapterCount: Int,
    val firstChapterNumber: Int,
    /**
     * Highest chapter number this name has been seen in. Drives the
     * "appears Ch. X–Y" range, and lets the scan prune names that
     * stopped recurring long ago instead of keeping every one-off
     * capitalized token forever.
     */
    val lastChapterNumber: Int = 0,
    /**
     * Accumulated speech-verb adjacency. Stored rather than a derived
     * type string so classification stays a pure read-time function —
     * improving the rules then costs nothing, where a persisted type
     * would need a rescan to correct.
     */
    val speechHits: Int = 0
)

/**
 * Per-novel scan watermark so codex scans are incremental: only
 * chapters with number > lastScannedNumber are processed on rescan.
 */
@Entity(tableName = "codex_scan_info")
data class CodexScanInfoEntity(
    @PrimaryKey
    val novelId: String,
    val lastScannedNumber: Int,
    val scannedChapters: Int,
    val updatedAt: Long
)
/**
 * How one chapter of an imported book looked: italics, images, footnotes.
 * A [com.abhinavxt.novelforge.data.epub.ChapterFormatting] as JSON, kept
 * apart from the chapter's text, which must stay plain. Goes with the text:
 * dropped when a book is archived, written again when it is restored.
 * NEW in v21.
 */
@Entity(tableName = "chapter_formatting", indices = [Index("novelId")])
data class ChapterFormattingEntity(
    @PrimaryKey
    val chapterId: String,
    val novelId: String,
    val json: String
)

/**
 * One line of an imported book's own table of contents, in book order.
 * Points at a chapter number and paragraph, so it survives archiving like
 * bookmarks do. NEW in v21.
 */
@Entity(tableName = "book_toc", primaryKeys = ["novelId", "position"])
data class TocEntryEntity(
    val novelId: String,
    val position: Int,
    val title: String,
    val depth: Int,
    val chapterNumber: Int,
    val paragraph: Int
)

// ============ Text replacement while reading ============

/**
 * A rule the reader applies to what it shows: [find] -> [replace]. Matching
 * follows the pronunciation dictionary (whole words, any case); an empty
 * [replace] removes the match. [novelId] null means every book.
 */
@Entity(tableName = "text_replacements", indices = [Index("novelId")])
data class TextReplacementEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val novelId: String? = null,
    val find: String,
    val replace: String,
    val createdAt: Long = System.currentTimeMillis()
)

// ============ Vocabulary ============

/**
 * A word saved from the Define sheet, with a sentence from the book that
 * uses it. [box] and [dueAt] schedule its review (see Vocabulary.next).
 * [novelTitle] is kept so the card still says where it came from after the
 * book leaves the library. NEW in v25.
 */
@Entity(tableName = "vocabulary", indices = [Index(value = ["key"], unique = true)])
data class VocabularyEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val word: String,
    /** [word] lowercased: one card per word. */
    val key: String,
    val definition: String,
    val sentence: String? = null,
    val novelId: String? = null,
    val novelTitle: String? = null,
    val chapterNumber: Int? = null,
    val box: Int = 0,
    val dueAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * A translated chapter's text as it was before translation, so it can be put back.
 * The chapter counts as translated only while its content still hashes to [translatedHash]:
 * a re-download or archive restore overwrites the text and quietly ends the translation. NEW in v26.
 */
@Entity(tableName = "chapter_originals", indices = [Index("novelId")])
data class ChapterOriginalEntity(
    @PrimaryKey
    val chapterId: String,
    val novelId: String,
    val original: String,
    val translatedHash: Int,
    /** "ai" or "on-device". */
    val engine: String,
    val translatedAt: Long = System.currentTimeMillis(),
    /** The chapter's title before translation; null when the title wasn't translated. NEW in v27. */
    val originalTitle: String? = null
)

/** One book's fixed translation for a name or term; [note] carries gender and pronouns. NEW in v26. */
@Entity(tableName = "glossary_terms", indices = [Index(value = ["novelId", "source"], unique = true)])
data class GlossaryTermEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val novelId: String,
    val source: String,
    val target: String,
    val note: String = ""
)

/** Where one queued chapter download stands; see [DownloadQueueEntity]. */
object DownloadQueueStatus {
    const val QUEUED = "QUEUED"
    const val DOWNLOADING = "DOWNLOADING"
    const val FAILED = "FAILED"
}

/**
 * A chapter waiting to be downloaded in the background. The row is deleted once the
 * chapter's text is saved, so the table only holds work that is left or has given up.
 * The novel and chapter titles are copied here so the queue can be shown and notified
 * without joining anything. NEW in v28.
 */
@Entity(tableName = "download_queue", indices = [Index("novelId")])
data class DownloadQueueEntity(
    @PrimaryKey
    val chapterId: String,
    val novelId: String,
    val novelTitle: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val chapterUrl: String,
    /** One of [DownloadQueueStatus]. */
    val status: String = DownloadQueueStatus.QUEUED,
    val attempts: Int = 0,
    val error: String? = null,
    val addedAt: Long = System.currentTimeMillis()
)

/** A title whose last update check failed; one row per title, removed on the next success. NEW in v35. */
@Entity(tableName = "update_errors")
data class UpdateErrorEntity(
    @PrimaryKey
    val novelId: String,
    val novelTitle: String,
    val message: String,
    val failedAt: Long
)

/** One source novel inside a merged entry (v37); the primary has memberId == entryId. Priority 0 is highest. */
@Entity(tableName = "merge_members", indices = [Index("entryId")])
data class MergeMemberEntity(
    @PrimaryKey
    val memberId: String,
    val entryId: String,
    val priority: Int,
    val title: String,
    val author: String = "",
    val coverUrl: String? = null,
    val status: String = "",
    val addedAt: Long,
    val lastFetchedAt: Long? = null,
    val lastError: String? = null
)

/** A member's raw chapter listing (no text), kept so merges can be rebuilt offline (v37). */
@Entity(tableName = "merge_chapters", primaryKeys = ["memberId", "chapterId"], indices = [Index("memberId")])
data class MergeChapterEntity(
    val memberId: String,
    val chapterId: String,
    val position: Int,
    val number: Int,
    val numberDecimal: Double? = null,
    val title: String,
    val url: String,
    val pinned: Boolean = false
)

/** Cached recommendation for one candidate (v38); replaced per content type on each refresh. */
@Entity(tableName = "recommendations", indices = [Index("contentType")])
data class RecommendationEntity(
    @PrimaryKey
    val id: String,
    val contentType: String,
    val sourceId: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val description: String,
    val genres: String?,
    val score: Double,
    val rank: Int,
    /** LIKED | RELATED | AUTHOR | TAG | POPULAR | LATEST */
    val reasonKind: String,
    val reasonLabel: String,
    val reasonNovelId: String?,
    val createdAt: Long
)

/** A book the user liked without adding it to the library (v43); moves onto its novels row if it is added later. */
@Entity(tableName = "liked_books")
data class LikedBookEntity(
    @PrimaryKey
    val novelId: String,
    val sourceId: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val contentType: String,
    /** Genres joined by '\n', as in [NovelEntity.genres]. */
    val genres: String?,
    val likedAt: Long
)

/** A title the user marked "Not interested" (v38); key = contentType|normalizeTitle(title). */
@Entity(tableName = "rec_dismissals")
data class RecDismissalEntity(
    @PrimaryKey
    val key: String,
    val novelId: String?,
    val title: String,
    val dismissedAt: Long
)

/** How often a recommendation card was shown without being opened (v41); ephemeral, not backed up or synced. */
@Entity(tableName = "rec_impressions")
data class RecImpressionEntity(
    @PrimaryKey
    val key: String,
    /** createdAt of the recommendation row when last counted. */
    val batchAt: Long,
    val timesShown: Int,
    val lastShownAt: Long
)

/** A user's audiobook (v39); id = sha1(rootUri). trackUri/positionMs/speed hold the resume position. */
@Entity(tableName = "audiobooks")
data class AudiobookEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val author: String?,
    val rootUri: String,
    val isFolder: Boolean,
    val origin: String,
    val trackUri: String?,
    val positionMs: Long = 0,
    val speed: Float = 1.0f,
    val addedAt: Long,
    val lastPlayedAt: Long? = null
)

/** One emoji reaction (and optional one-line note) per chapter (v44); key = chapterId, so a new reaction replaces the old. */
@Entity(tableName = "chapter_reactions", indices = [Index("novelId")])
data class ChapterReactionEntity(
    @PrimaryKey
    val chapterId: String,
    val novelId: String,
    val emoji: String,
    val note: String?,
    val createdAt: Long
)

/** A reaction joined with its chapter, for the book page and the export. */
data class ChapterReactionRow(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val emoji: String,
    val note: String?,
    val createdAt: Long
)

/**
 * A saved search or watched tag (v45). [kind] is "QUERY" (text + search type) or "TAG". [seededSources] lists the sources whose
 * first answer was recorded silently (a source's first answer never notifies); matches with firstSeenAt after [lastViewedAt] count as new.
 */
@Entity(tableName = "saved_searches")
data class SavedSearchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val query: String,
    val contentType: String?,
    val filtersJson: String?,
    val notify: Boolean,
    val createdAt: Long,
    val lastRunAt: Long?,
    val lastViewedAt: Long?,
    /** Source ids (newline separated) whose first answer for this watch has been recorded silently; null = none yet. */
    val seededSources: String? = null
)

/** A book a saved search has already shown (v45). Seeded rows have firstSeenAt 0 so they never count as new. */
@Entity(
    tableName = "saved_search_seen",
    primaryKeys = ["searchId", "itemKey"],
    foreignKeys = [ForeignKey(entity = SavedSearchEntity::class, parentColumns = ["id"], childColumns = ["searchId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("searchId")]
)
data class SavedSearchSeenEntity(
    val searchId: Long,
    val itemKey: String,
    val novelId: String,
    val sourceId: String,
    val title: String,
    val author: String,
    val coverUrl: String?,
    val firstSeenAt: Long
)
