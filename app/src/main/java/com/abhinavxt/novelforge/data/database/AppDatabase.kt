package com.abhinavxt.novelforge.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema versions are deliberately disjoint between the two builds.
 * Both share history up to 16, then the local-only build jumps to the
 * 100 range and the sources build continues from 17. They diverged for
 * real when local-only dropped `updates` and `novels.previousTotalChapters`,
 * so the same number would mean two different schemas — and a database
 * carried across builds would be handed a migration written for the
 * other one's shape. The gap makes that collision impossible rather
 * than merely unlikely.
 */
@Database(
    entities = [
        NovelEntity::class,
        ChapterEntity::class,
        ReadingProgressEntity::class,
        ReaderSettingsEntity::class,
        BookmarkEntity::class,
        PronunciationEntry::class,
        ReadingStatEvent::class,
        HighlightEntity::class,          // NEW in v9
        CategoryEntity::class,           // NEW in v12
        NovelCategoryCrossRef::class,    // NEW in v12
        UpdateEntity::class,             // NEW in v12
        ChapterFtsEntity::class,         // NEW in v14 — full-text search index
        CodexNameEntity::class,          // NEW in v16 — character codex
        CodexScanInfoEntity::class,      // NEW in v16 — codex scan watermark
        ChapterFormattingEntity::class,  // NEW in v21 — EPUB formatting beside the text
        TocEntryEntity::class,           // NEW in v21 — EPUB table of contents
        TextReplacementEntity::class,    // NEW in v22 — text replacement while reading
        VocabularyEntity::class,         // NEW in v25 — words saved from Define
        ChapterOriginalEntity::class,    // NEW in v26 — text from before translation
        GlossaryTermEntity::class,       // NEW in v26 — per-book translation glossary
        DownloadQueueEntity::class,      // NEW in v28 — background chapter download queue
        SyncRecordEntity::class,         // NEW in v31 — WebDAV sync's merged state
        MangaPageEntity::class,          // NEW in v32 — manga page images
        UpdateErrorEntity::class,        // NEW in v35 — titles whose last update check failed
        MergeMemberEntity::class,        // NEW in v37 — source novels inside a merged entry
        MergeChapterEntity::class,       // NEW in v37 — each member's raw chapter listing
        RecommendationEntity::class,     // NEW in v38 — cached recommendations
        RecDismissalEntity::class,       // NEW in v38 — "Not interested" titles
        AudiobookEntity::class,          // NEW in v39 — audiobooks and resume positions
        RecImpressionEntity::class,      // NEW in v41 — recently shown recommendation cards
        LikedBookEntity::class,          // NEW in v43 — liked books that are not in the library
        SavedSearchEntity::class,        // NEW in v45 — saved searches / watched tags
        SavedSearchSeenEntity::class,    // NEW in v45 — books a saved search has already shown
        AudioExportJobEntity::class,     // NEW in v47 — audiobook export queue
        AudioExportChapterEntity::class, // NEW in v47 — per-chapter export checkpoints
        AudioBookSettingsEntity::class   // NEW in v47 — per-book audiobook settings
    ],
    version = 47,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun novelDao(): NovelDao
    abstract fun chapterDao(): ChapterDao
    abstract fun readingProgressDao(): ReadingProgressDao
    abstract fun readerSettingsDao(): ReaderSettingsDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun pronunciationDao(): PronunciationDao
    abstract fun readingStatDao(): ReadingStatDao
    abstract fun codexDao(): CodexDao
    abstract fun highlightDao(): HighlightDao            // NEW in v9
    abstract fun categoryDao(): CategoryDao              // NEW in v12
    abstract fun updateDao(): UpdateDao                  // NEW in v12
    abstract fun bookFormattingDao(): BookFormattingDao  // NEW in v21
    abstract fun textReplacementDao(): TextReplacementDao // NEW in v22
    abstract fun vocabularyDao(): VocabularyDao          // NEW in v25
    abstract fun translationDao(): TranslationDao        // NEW in v26
    abstract fun downloadQueueDao(): DownloadQueueDao    // NEW in v28
    abstract fun syncDao(): SyncDao                      // NEW in v31
    abstract fun mangaPageDao(): MangaPageDao            // NEW in v32
    abstract fun updateErrorDao(): UpdateErrorDao        // NEW in v35
    abstract fun mergeDao(): MergeDao                    // NEW in v37
    abstract fun recommendationDao(): RecommendationDao  // NEW in v38
    abstract fun audiobookDao(): AudiobookDao            // NEW in v39
    abstract fun likedBookDao(): LikedBookDao            // NEW in v43
    abstract fun savedSearchDao(): SavedSearchDao        // NEW in v45
    abstract fun audioExportDao(): AudioExportDao        // NEW in v47

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        // #1: Proper migration instead of destructive
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS pronunciation_entries (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        word TEXT NOT NULL,
                        replacement TEXT NOT NULL,
                        createdAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS reading_stats (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        novelId TEXT NOT NULL,
                        chapterId TEXT NOT NULL,
                        wordsRead INTEGER NOT NULL,
                        readingTimeMs INTEGER NOT NULL,
                        completedAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
            }
        }

        /**
         * Migration v8 → v9 adds:
         *  1. highlights table — for text highlighting & annotations
         *  2. reader_settings new columns — readingMode, pageTransition, margins, etc.
         *  3. novels.previousTotalChapters — for update changelog badges
         *
         * All new columns have defaults so existing rows are unaffected.
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // ── 1. Create highlights table ──────────────────────
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS highlights (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        novelId TEXT NOT NULL,
                        chapterId TEXT NOT NULL,
                        chapterNumber INTEGER NOT NULL,
                        chapterTitle TEXT NOT NULL,
                        paragraphIndex INTEGER NOT NULL,
                        startOffset INTEGER NOT NULL,
                        endOffset INTEGER NOT NULL,
                        selectedText TEXT NOT NULL,
                        note TEXT,
                        color TEXT NOT NULL DEFAULT 'YELLOW',
                        createdAt INTEGER NOT NULL DEFAULT 0,
                        updatedAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())

                // ── 2. Add new reader_settings columns ──────────────
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN readingMode TEXT NOT NULL DEFAULT 'SCROLL'")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN pageTransition TEXT NOT NULL DEFAULT 'SLIDE'")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN horizontalMargin INTEGER NOT NULL DEFAULT 16")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN keepScreenOn INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN volumeKeyNavigation INTEGER NOT NULL DEFAULT 0")

                // ── 3. Add novels.previousTotalChapters ─────────────
                // Default to current totalChapters so existing novels don't show
                // a fake "X new chapters" badge on first launch after update.
                db.execSQL("ALTER TABLE novels ADD COLUMN previousTotalChapters INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE novels SET previousTotalChapters = totalChapters")
            }
        }

        /**
         * Migration v9 → v10: adds reader_settings.autoScrollSpeed
         * for the teleprompter auto-scroll feature. Default 60 px/sec.
         */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN autoScrollSpeed INTEGER NOT NULL DEFAULT 60")
            }
        }

        /**
         * Migration v10 → v11: adds indexes on all non-PK filter columns.
         *
         * Before this, every chapters/bookmarks/highlights/reading_stats
         * lookup by novelId or chapterId was a full table scan — and the
         * chapters table carries the full text of downloaded chapters, so
         * those scans walked megabytes of prose.
         *
         * IMPORTANT: index names must exactly match what Room generates
         * from the entities' `indices = [...]` annotations, i.e.
         * `index_<table>_<column>` — otherwise Room's schema validation
         * throws IllegalStateException("Migration didn't properly handle")
         * on first open.
         */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chapters_novelId ON chapters(novelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_novelId ON bookmarks(novelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_chapterId ON bookmarks(chapterId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_highlights_chapterId ON highlights(chapterId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_highlights_novelId ON highlights(novelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_reading_stats_novelId ON reading_stats(novelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_reading_stats_completedAt ON reading_stats(completedAt)")
            }
        }

        /**
         * Migration v11 → v12: collections (categories) + updates feed.
         * Table/index definitions must match what Room generates from the
         * entity annotations exactly, or schema validation fails on open.
         */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS categories (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS novel_categories (
                        novelId TEXT NOT NULL,
                        categoryId INTEGER NOT NULL,
                        PRIMARY KEY(novelId, categoryId)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_novel_categories_categoryId ON novel_categories(categoryId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_novel_categories_novelId ON novel_categories(novelId)")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS updates (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        novelId TEXT NOT NULL,
                        novelTitle TEXT NOT NULL,
                        coverUrl TEXT,
                        newChapters INTEGER NOT NULL,
                        latestChapterNumber INTEGER NOT NULL,
                        foundAt INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_updates_novelId ON updates(novelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_updates_foundAt ON updates(foundAt)")
            }
        }

        /**
         * Migration v12 → v13: Reader Polish — text alignment/indent
         * settings and CUSTOM theme colors on reader_settings.
         * Color defaults are the Paper theme (0xFFF5F0E8 / 0xFF2D2A26)
         * expressed as signed 64-bit literals.
         */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN justifyText INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN paragraphIndent INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN customBackgroundColor INTEGER NOT NULL DEFAULT 4294308072")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN customTextColor INTEGER NOT NULL DEFAULT 4281149990")
            }
        }

        /**
         * Migration v13 → v14: full-text search index over downloaded
         * chapter content.
         *
         * The CREATE VIRTUAL TABLE statement must match what Room
         * generates from @Fts4(contentEntity = ChapterEntity::class)
         * — column list plus `content=` option — or schema validation
         * fails on first open. Room re-creates the external-content
         * sync triggers itself on every open, so the migration only
         * needs the table plus a one-time 'rebuild' to index chapters
         * that were downloaded before this version.
         */
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `chapters_fts` " +
                            "USING FTS4(`content` TEXT, content=`chapters`)"
                )
                // Populate the index from existing rows. FTS4 'rebuild'
                // scans the content table once; NULL content rows
                // (not-downloaded chapters) index nothing.
                db.execSQL("INSERT INTO chapters_fts(chapters_fts) VALUES('rebuild')")
            }
        }

        /**
         * Migration v14 → v15: tap-zone layout setting on the
         * reader_settings singleton. Default 'SIDES' preserves the
         * previous hardcoded behavior for existing users.
         */
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE reader_settings " +
                            "ADD COLUMN tapZoneLayout TEXT NOT NULL DEFAULT 'SIDES'"
                )
            }
        }

        /**
         * Migration v15 → v16: character codex tables. codex_names is
         * the aggregate produced by the heuristic scan; codex_scan_info
         * is the per-novel incremental-scan watermark. Index name must
         * match Room's generated convention.
         */
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `codex_names` (" +
                            "`novelId` TEXT NOT NULL, " +
                            "`name` TEXT NOT NULL, " +
                            "`occurrences` INTEGER NOT NULL, " +
                            "`chapterCount` INTEGER NOT NULL, " +
                            "`firstChapterNumber` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`novelId`, `name`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_codex_names_novelId` " +
                            "ON `codex_names` (`novelId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `codex_scan_info` (" +
                            "`novelId` TEXT NOT NULL, " +
                            "`lastScannedNumber` INTEGER NOT NULL, " +
                            "`scannedChapters` INTEGER NOT NULL, " +
                            "`updatedAt` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`novelId`))"
                )
            }
        }

        /**
         * Migration v16 → v17: codex entries gain a range end and
         * accumulated speech evidence. Two plain ADD COLUMNs — no
         * table rebuild, since codex_names has no dropped columns and
         * its index is on novelId, which isn't touched.
         */
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `codex_names` " +
                            "ADD COLUMN `lastChapterNumber` INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE `codex_names` " +
                            "ADD COLUMN `speechHits` INTEGER NOT NULL DEFAULT 0"
                )
                // Backfill the range end from what we already know, so
                // existing entries read "Ch. 12" rather than "Ch. 12-0"
                // before their first rescan.
                db.execSQL("UPDATE `codex_names` SET `lastChapterNumber` = `firstChapterNumber`")
            }
        }

        /**
         * Migration v17 → v18: `novels.sourceUri` records the file a book
         * was imported from, so a library-folder scan can tell what it has
         * already seen. Nullable with no default — existing rows become
         * null, which is correct: nothing before this point was scanned,
         * and a null simply means "not from a file I am tracking".
         *
         * Books imported by hand before v18 therefore look new to the
         * first scan. Deduping those would need to compare titles, which
         * guesses; letting the user delete the odd duplicate does not.
         */
        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `sourceUri` TEXT")
            }
        }

        /**
         * Migration v18 → v19: `novels.contentHash` holds the SHA-256 of an
         * imported file, so the same file cannot enter the library twice.
         *
         * Nullable and unbackfilled, necessarily: the hash can only be
         * computed by reading the file, and for books imported before v19
         * that file may have been moved or deleted. Duplicate detection
         * therefore only covers books imported from this version onward,
         * and the gap closes on its own as the old ones are re-imported.
         *
         * No index. This is looked up once per imported file against a
         * table holding hundreds of rows, not millions, where the scan
         * costs less than maintaining the index would.
         */
        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `contentHash` TEXT")
            }
        }

        /**
         * Migration v19 → v20: archiving local books.
         *
         * `archivedAt` marks a book whose chapter text was dropped and can be
         * re-read from its file; `textFingerprint` lets that re-read prove it
         * produced the same chapters. Both nullable, no backfill: existing
         * books are not archived, and their fingerprint is computed the first
         * time they are archived, from the text still in the database.
         */
        internal val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `archivedAt` INTEGER")
                db.execSQL("ALTER TABLE `novels` ADD COLUMN `textFingerprint` TEXT")
            }
        }

        /**
         * v21: imported books keep their formatting (italics, images,
         * footnotes) and their own table of contents, in tables of their
         * own so chapter text stays plain. Nothing to backfill: books already
         * in the library pick it up the next time they are restored or
         * imported.
         */
        internal val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `chapter_formatting` (`chapterId` TEXT NOT NULL, " +
                        "`novelId` TEXT NOT NULL, `json` TEXT NOT NULL, PRIMARY KEY(`chapterId`))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_chapter_formatting_novelId` ON `chapter_formatting` (`novelId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_toc` (`novelId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, `depth` INTEGER NOT NULL, `chapterNumber` INTEGER NOT NULL, " +
                        "`paragraph` INTEGER NOT NULL, PRIMARY KEY(`novelId`, `position`))"
                )
            }
        }

        /**
         * v22: rules the reader applies to what it shows, for one book or
         * all of them. The chapter text itself is never rewritten.
         */
        internal val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `text_replacements` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`novelId` TEXT, `find` TEXT NOT NULL, `replace` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_text_replacements_novelId` ON `text_replacements` (`novelId`)"
                )
            }
        }

        internal val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN customFont TEXT")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN hyphenation INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN paragraphSpacing INTEGER NOT NULL DEFAULT 16")
            }
        }

        /** v24: reading status and per-book reader settings, both on the novel row so backups and migration carry them. */
        internal val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN readingStatus TEXT")
                db.execSQL("ALTER TABLE novels ADD COLUMN readerSettingsJson TEXT")
            }
        }

        /**
         * v25: the book's language, so hyphenation follows the book rather than the device.
         * Also repairs bookmarks that 2.3.0's source migration left on chapters the new source lacks,
         * and adds the vocabulary table.
         */
        internal val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN language TEXT")
                reattachStrandedBookmarks(db)
                createVocabularyTable(db)
            }
        }

        /** v26: translation — the per-book switch, originals of translated chapters, and the glossary. */
        internal val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN translate INTEGER NOT NULL DEFAULT 0")
                createTranslationTables(db)
            }
        }

        /** v27: translated chapters keep their original title, so restoring puts it back. */
        internal val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) = addOriginalTitleColumn(db)
        }

        /** v28: the background chapter download queue. */
        internal val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) = createDownloadQueueTable(db)
        }

        /** Matches what Room generates for [DownloadQueueEntity], which a test checks. */
        internal fun createDownloadQueueTable(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `download_queue` (`chapterId` TEXT NOT NULL, `novelId` TEXT NOT NULL, " +
                    "`novelTitle` TEXT NOT NULL, `chapterNumber` INTEGER NOT NULL, `chapterTitle` TEXT NOT NULL, " +
                    "`chapterUrl` TEXT NOT NULL, `status` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `error` TEXT, " +
                    "`addedAt` INTEGER NOT NULL, PRIMARY KEY(`chapterId`))"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_download_queue_novelId` ON `download_queue` (`novelId`)")
        }

        /** v29: the drop cap switch. */
        internal val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN dropCap INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v30: the bionic reading switch. */
        internal val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE reader_settings ADD COLUMN bionicReading INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v31: the sync engine's merged-state table. */
        internal val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) = createSyncRecordsTable(db)
        }

        /** v32: manga support: content type, reader mode, page offset and the page table. */
        internal val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN contentType TEXT NOT NULL DEFAULT 'NOVEL'")
                db.execSQL("ALTER TABLE novels ADD COLUMN readerMode TEXT")
                db.execSQL("ALTER TABLE reading_progress ADD COLUMN pageOffset REAL NOT NULL DEFAULT 0")
                createMangaPagesTable(db)
            }
        }

        /** v33: remote comic chapters the reader fetched are temporary; the column marks them. */
        internal val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chapters ADD COLUMN readerCacheAt INTEGER")
            }
        }

        /** v34: a user-chosen cover per novel, and when each chapter row was first seen. */
        internal val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN customCover TEXT")
                db.execSQL("ALTER TABLE chapters ADD COLUMN fetchedAt INTEGER")
            }
        }

        /** v35: hidden categories, and the list of titles that failed their last update check. */
        internal val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE categories ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `update_errors` (`novelId` TEXT NOT NULL, `novelTitle` TEXT NOT NULL, " +
                        "`message` TEXT NOT NULL, `failedAt` INTEGER NOT NULL, PRIMARY KEY(`novelId`))"
                )
            }
        }

        /** v36: the source's declared (possibly fractional) chapter number and the upload date; both null until the next refresh. */
        internal val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chapters ADD COLUMN chapterNumber REAL")
                db.execSQL("ALTER TABLE chapters ADD COLUMN uploadDate INTEGER")
            }
        }

        /** v37: merged entries. Additive only: one nullable column and two empty tables. */
        internal val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chapters ADD COLUMN originNovelId TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `merge_members` (`memberId` TEXT NOT NULL, `entryId` TEXT NOT NULL, " +
                        "`priority` INTEGER NOT NULL, `title` TEXT NOT NULL, `author` TEXT NOT NULL, `coverUrl` TEXT, " +
                        "`status` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, `lastFetchedAt` INTEGER, `lastError` TEXT, " +
                        "PRIMARY KEY(`memberId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_merge_members_entryId` ON `merge_members` (`entryId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `merge_chapters` (`memberId` TEXT NOT NULL, `chapterId` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL, `number` INTEGER NOT NULL, `numberDecimal` REAL, `title` TEXT NOT NULL, " +
                        "`url` TEXT NOT NULL, `pinned` INTEGER NOT NULL, PRIMARY KEY(`memberId`, `chapterId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_merge_chapters_memberId` ON `merge_chapters` (`memberId`)")
            }
        }

        /** v38: recommendations. Additive only: one nullable column and two empty tables. */
        internal val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN genres TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recommendations` (`id` TEXT NOT NULL, `contentType` TEXT NOT NULL, " +
                        "`sourceId` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT NOT NULL, `coverUrl` TEXT, " +
                        "`description` TEXT NOT NULL, `genres` TEXT, `score` REAL NOT NULL, `rank` INTEGER NOT NULL, " +
                        "`reasonKind` TEXT NOT NULL, `reasonLabel` TEXT NOT NULL, `reasonNovelId` TEXT, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recommendations_contentType` ON `recommendations` (`contentType`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `rec_dismissals` (`key` TEXT NOT NULL, `novelId` TEXT, " +
                        "`title` TEXT NOT NULL, `dismissedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))"
                )
            }
        }

        /** v39: audiobooks. One new empty table. */
        internal val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audiobooks` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, " +
                        "`rootUri` TEXT NOT NULL, `isFolder` INTEGER NOT NULL, `origin` TEXT NOT NULL, `trackUri` TEXT, " +
                        "`positionMs` INTEGER NOT NULL, `speed` REAL NOT NULL, `addedAt` INTEGER NOT NULL, `lastPlayedAt` INTEGER, " +
                        "PRIMARY KEY(`id`))"
                )
            }
        }

        /** v40: a liked flag on novels. */
        internal val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN liked INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v41: recently shown recommendations. One new empty table. */
        internal val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `rec_impressions` (`key` TEXT NOT NULL, `batchAt` INTEGER NOT NULL, " +
                        "`timesShown` INTEGER NOT NULL, `lastShownAt` INTEGER NOT NULL, PRIMARY KEY(`key`))"
                )
            }
        }

        /** v42: a star rating (0 = unrated) on novels. */
        internal val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE novels ADD COLUMN rating INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v43: liked books outside the library. One new empty table. */
        internal val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `liked_books` (`novelId` TEXT NOT NULL, `sourceId` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, `author` TEXT NOT NULL, `coverUrl` TEXT, `contentType` TEXT NOT NULL, " +
                        "`genres` TEXT, `likedAt` INTEGER NOT NULL, PRIMARY KEY(`novelId`))"
                )
            }
        }

        /** v44: chapter reactions. One new empty table. */
        internal val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `chapter_reactions` (`chapterId` TEXT NOT NULL, `novelId` TEXT NOT NULL, " +
                        "`emoji` TEXT NOT NULL, `note` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`chapterId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chapter_reactions_novelId` ON `chapter_reactions` (`novelId`)")
            }
        }

        /** v45: saved searches and their seen-sets. Two new empty tables. */
        internal val MIGRATION_44_45 = object : Migration(44, 45) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `saved_searches` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, " +
                        "`query` TEXT NOT NULL, `contentType` TEXT, `filtersJson` TEXT, `notify` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `lastRunAt` INTEGER, `lastViewedAt` INTEGER, `seededSources` TEXT)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `saved_search_seen` (`searchId` INTEGER NOT NULL, `itemKey` TEXT NOT NULL, " +
                        "`novelId` TEXT NOT NULL, `sourceId` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT NOT NULL, " +
                        "`coverUrl` TEXT, `firstSeenAt` INTEGER NOT NULL, PRIMARY KEY(`searchId`, `itemKey`), " +
                        "FOREIGN KEY(`searchId`) REFERENCES `saved_searches`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_search_seen_searchId` ON `saved_search_seen` (`searchId`)")
            }
        }

        /** v46: chapter reactions removed. Saved reactions are dropped with their table. */
        internal val MIGRATION_45_46 = object : Migration(45, 46) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `chapter_reactions`")
            }
        }

        /** v47: audiobook export queue, per-chapter checkpoints and per-book settings. New tables only. */
        internal val MIGRATION_46_47 = object : Migration(46, 47) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audio_export_jobs` (`id` TEXT NOT NULL, `novelId` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, `kind` TEXT NOT NULL, `status` TEXT NOT NULL, `waitReason` TEXT, " +
                        "`position` INTEGER NOT NULL, `specJson` TEXT NOT NULL, `totalChapters` INTEGER NOT NULL, " +
                        "`doneChapters` INTEGER NOT NULL, `totalChars` INTEGER NOT NULL, `doneChars` INTEGER NOT NULL, " +
                        "`audioMsDone` INTEGER NOT NULL, `synthMsSpent` INTEGER NOT NULL, `outputsJson` TEXT, " +
                        "`error` TEXT, `createdAt` INTEGER NOT NULL, `startedAt` INTEGER, `finishedAt` INTEGER, " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_export_jobs_status_position` ON `audio_export_jobs` (`status`, `position`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_export_jobs_novelId` ON `audio_export_jobs` (`novelId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audio_export_chapters` (`jobId` TEXT NOT NULL, `chapterId` TEXT NOT NULL, " +
                        "`ord` INTEGER NOT NULL, `title` TEXT NOT NULL, `status` TEXT NOT NULL, `fileUri` TEXT, " +
                        "`durationMs` INTEGER, `sampleRate` INTEGER, `bytes` INTEGER, `specHash` TEXT, `error` TEXT, " +
                        "PRIMARY KEY(`jobId`, `chapterId`), " +
                        "FOREIGN KEY(`jobId`) REFERENCES `audio_export_jobs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audio_export_chapters_jobId_ord` ON `audio_export_chapters` (`jobId`, `ord`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `audio_book_settings` (`novelId` TEXT NOT NULL, `specJson` TEXT NOT NULL, " +
                        "`autoExport` INTEGER NOT NULL DEFAULT 0, `lastOutputsJson` TEXT, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`novelId`))"
                )
            }
        }

        /** Must match what Room generates for [MangaPageEntity]; a test compares the two. */
        internal fun createMangaPagesTable(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `manga_pages` (`chapterId` TEXT NOT NULL, `pageIndex` INTEGER NOT NULL, " +
                    "`novelId` TEXT NOT NULL, `fileName` TEXT NOT NULL, `width` INTEGER NOT NULL, " +
                    "`height` INTEGER NOT NULL, PRIMARY KEY(`chapterId`, `pageIndex`))"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_pages_novelId` ON `manga_pages` (`novelId`)")
        }

        /** Must match what Room generates for [SyncRecordEntity]; a test compares the two. */
        internal fun createSyncRecordsTable(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `sync_records` (`kind` TEXT NOT NULL, `key` TEXT NOT NULL, " +
                    "`hlc` INTEGER NOT NULL, `origin` TEXT NOT NULL, `deleted` INTEGER NOT NULL, `payload` TEXT, " +
                    "`localId` TEXT, `digest` TEXT, PRIMARY KEY(`kind`, `key`))"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_records_kind_localId` ON `sync_records` (`kind`, `localId`)")
        }

        internal fun addOriginalTitleColumn(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE chapter_originals ADD COLUMN originalTitle TEXT")
        }

        /** The two v26 tables; with [addOriginalTitleColumn] they match what Room generates, which a test checks. */
        internal fun createTranslationTables(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `chapter_originals` (`chapterId` TEXT NOT NULL, `novelId` TEXT NOT NULL, " +
                    "`original` TEXT NOT NULL, `translatedHash` INTEGER NOT NULL, `engine` TEXT NOT NULL, " +
                    "`translatedAt` INTEGER NOT NULL, PRIMARY KEY(`chapterId`))"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_chapter_originals_novelId` ON `chapter_originals` (`novelId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `glossary_terms` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`novelId` TEXT NOT NULL, `source` TEXT NOT NULL, `target` TEXT NOT NULL, `note` TEXT NOT NULL)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_glossary_terms_novelId_source` ON `glossary_terms` (`novelId`, `source`)"
            )
        }

        /** Must match what Room generates for [VocabularyEntity]; a test compares the two. */
        internal fun createVocabularyTable(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `vocabulary` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`word` TEXT NOT NULL, `key` TEXT NOT NULL, `definition` TEXT NOT NULL, `sentence` TEXT, " +
                    "`novelId` TEXT, `novelTitle` TEXT, `chapterNumber` INTEGER, `box` INTEGER NOT NULL, " +
                    "`dueAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_vocabulary_key` ON `vocabulary` (`key`)")
        }

        /**
         * Points each bookmark whose chapter is gone at the book's nearest chapter (same rule as
         * closestChapter: the last one at or before its number, else the first), at its top, since
         * the paragraph belonged to other text. Books with no chapter rows are left alone.
         * SQLite evaluates every SET against the row as it was, so the subqueries see the old number.
         */
        internal fun reattachStrandedBookmarks(db: SupportSQLiteDatabase) {
            val nearest = { column: String ->
                "COALESCE(" +
                    "(SELECT c.$column FROM chapters c WHERE c.novelId = bookmarks.novelId " +
                    "AND c.number <= bookmarks.chapterNumber ORDER BY c.number DESC LIMIT 1), " +
                    "(SELECT c.$column FROM chapters c WHERE c.novelId = bookmarks.novelId ORDER BY c.number LIMIT 1))"
            }
            db.execSQL(
                "UPDATE bookmarks SET chapterId = ${nearest("id")}, chapterUrl = ${nearest("url")}, " +
                    "chapterNumber = ${nearest("number")}, chapterTitle = ${nearest("title")}, paragraphIndex = 0 " +
                    "WHERE NOT EXISTS (SELECT 1 FROM chapters c WHERE c.id = bookmarks.chapterId AND c.novelId = bookmarks.novelId) " +
                    "AND EXISTS (SELECT 1 FROM chapters c WHERE c.novelId = bookmarks.novelId)"
            )
        }

        /** The file name under the app's databases directory. */
        const val DATABASE_NAME = "novel_reader_database"

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35, MIGRATION_35_36, MIGRATION_36_37, MIGRATION_37_38, MIGRATION_38_39, MIGRATION_39_40, MIGRATION_40_41, MIGRATION_41_42, MIGRATION_42_43, MIGRATION_43_44, MIGRATION_44_45, MIGRATION_45_46, MIGRATION_46_47)
                    // No fallbackToDestructiveMigration() — if a migration is missing,
                    // the app crashes instead of silently wiping the user's library,
                    // bookmarks, reading progress, and stats. Always write migrations.
                    .build()

                INSTANCE = instance
                instance
            }
        }
    }
}