package com.abhinavxt.novelforge.data

/** Optional parts of a backup. The library, chapters and reading progress are always included. */
enum class BackupSection(val label: String) {
    CATEGORIES("Categories"),
    BOOKMARKS("Bookmarks and highlights"),
    READING_STATS("Reading stats"),
    SETTINGS("Reader and TTS settings"),
    PRONUNCIATION("Pronunciation and text replacements"),
    GLOSSARY("Translation glossaries"),
    VOCABULARY("Vocabulary"),
    SAVED_SEARCHES("Saved searches")
}

/** The optional sections to write into a backup. */
data class BackupSelection(val included: Set<BackupSection> = BackupSection.values().toSet()) {
    operator fun contains(section: BackupSection) = section in included
    fun toggled(section: BackupSection, on: Boolean) =
        BackupSelection(if (on) included + section else included - section)

    companion object {
        val ALL = BackupSelection()
    }
}

/** Nulls every excluded section. A null section is skipped by restore, so it never deletes anything. */
fun applySelection(data: BackupData, selection: BackupSelection): BackupData = data.copy(
    categories = data.categories.takeIf { BackupSection.CATEGORIES in selection },
    categoryLinks = data.categoryLinks.takeIf { BackupSection.CATEGORIES in selection },
    bookmarks = data.bookmarks.takeIf { BackupSection.BOOKMARKS in selection },
    readingStats = data.readingStats.takeIf { BackupSection.READING_STATS in selection },
    readerSettings = data.readerSettings.takeIf { BackupSection.SETTINGS in selection },
    ttsSettings = data.ttsSettings.takeIf { BackupSection.SETTINGS in selection },
    pronunciationEntries = data.pronunciationEntries.takeIf { BackupSection.PRONUNCIATION in selection },
    textReplacements = data.textReplacements.takeIf { BackupSection.PRONUNCIATION in selection },
    glossary = data.glossary.takeIf { BackupSection.GLOSSARY in selection },
    vocabulary = data.vocabulary.takeIf { BackupSection.VOCABULARY in selection },
    savedSearches = data.savedSearches.takeIf { BackupSection.SAVED_SEARCHES in selection },
    audioBookSettings = data.audioBookSettings.takeIf { BackupSection.SETTINGS in selection },
    audioExportPrefs = data.audioExportPrefs.takeIf { BackupSection.SETTINGS in selection }
)

/** Item count per section present in [data]; a section the file does not contain is absent from the map. */
fun sectionCounts(data: BackupData): Map<BackupSection, Int> = buildMap {
    data.categories?.let { put(BackupSection.CATEGORIES, it.size) }
    data.bookmarks?.let { put(BackupSection.BOOKMARKS, it.size) }
    data.readingStats?.let { put(BackupSection.READING_STATS, it.size) }
    if (data.readerSettings != null || data.ttsSettings != null) {
        put(BackupSection.SETTINGS, listOfNotNull(data.readerSettings, data.ttsSettings).size)
    }
    if (data.pronunciationEntries != null || data.textReplacements != null) {
        put(
            BackupSection.PRONUNCIATION,
            data.pronunciationEntries.orEmpty().size + data.textReplacements.orEmpty().size
        )
    }
    data.glossary?.let { put(BackupSection.GLOSSARY, it.size) }
    data.vocabulary?.let { put(BackupSection.VOCABULARY, it.size) }
    data.savedSearches?.let { put(BackupSection.SAVED_SEARCHES, it.size) }
}
