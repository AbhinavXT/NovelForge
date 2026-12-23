package com.abhinavxt.novelforge.ui.viewmodel

/**
 * Readable chapter titles for the legacy exported files of one folder
 * ("Music/NovelForge/<book>/101._The_Switch_Piper__Ryan__Medium__en-US_.wav").
 * The default file name is "{chapter}_{voice}" with every punctuation mark turned into "_", so the voice is dropped
 * from the end and the underscores become spaces ("101. The Switch"). Apostrophes are restored where a lone "s" is
 * left ("Life_s_Little_Problems" -> "Life's Little Problems"). Anything else the name lost cannot be recovered.
 */
internal object LegacyChapterTitles {
    // "Piper: Ryan (Medium, en-US)" is written as "Piper__Ryan__Medium__en-US_".
    private val engineVoice = Regex("_[A-Za-z0-9-]+(?:__[A-Za-z0-9-]+)+_?$")
    // "United States (Local)" is written as "United_States__Local_"; its words cannot be told from the title's, so
    // they are only removed when several files of the folder share them.
    private val systemMarker = Regex("__(?:Local|Online)_?$")
    private val contraction = Regex("(?<=[A-Za-z]) s(?= )")

    /** Titles for [names] (file names without extension), in the same order. */
    fun fromFileNames(names: List<String>): List<String> {
        val systemTail = commonSystemTail(names.filter { systemMarker.containsMatchIn(it) })
        return names.map { name ->
            var s = name
            if (systemMarker.containsMatchIn(s)) {
                if (systemTail != null && s.endsWith(systemTail) && s.length > systemTail.length) s = s.removeSuffix(systemTail)
                else s = s.replace(systemMarker, "")
            } else {
                engineVoice.find(s)?.let { m -> if (m.range.first > 0) s = s.substring(0, m.range.first) }
            }
            tidy(s).ifEmpty { tidy(name) }.ifEmpty { name }
        }
    }

    fun fromFileName(name: String): String = fromFileNames(listOf(name)).first()

    /** The longest shared ending (starting at a "_") of two or more system-voice names, up to and including "__Local_". */
    private fun commonSystemTail(names: List<String>): String? {
        if (names.size < 2) return null
        var common = names.first()
        for (n in names.drop(1)) common = common.commonSuffixWith(n)
        val i = common.indexOf('_')
        // The shared ending may begin mid-word; it must start at a word boundary of every name.
        val tail = if (i >= 0) common.substring(i) else return null
        return tail.takeIf { systemMarker.containsMatchIn(it) && it.length > "__Local_".length - 1 }
    }

    private fun tidy(s: String): String =
        s.replace('_', ' ').replace(Regex("\\s+"), " ").trim().replace(contraction, "'s")
}
