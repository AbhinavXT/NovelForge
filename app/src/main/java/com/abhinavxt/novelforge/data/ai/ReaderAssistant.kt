package com.abhinavxt.novelforge.data.ai

import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.UserFacingException
import com.abhinavxt.novelforge.data.database.ChapterDao
import com.abhinavxt.novelforge.data.database.ChapterText
import com.abhinavxt.novelforge.data.translation.AiCompletions
import com.abhinavxt.novelforge.data.translation.TranslationConfig
import com.abhinavxt.novelforge.data.translation.TranslationSettings
import com.abhinavxt.novelforge.util.Logger
import com.abhinavxt.novelforge.util.ParagraphSplitter
import kotlinx.coroutines.CancellationException

/** What an assistant call came to. */
sealed interface AssistantResult {
    data class Success(val text: String) : AssistantResult
    /** No AI engine is set up; nothing was sent. */
    data object NotConfigured : AssistantResult
    /** Nothing the reader has read is stored on the device to work from; nothing was sent. */
    data object NoText : AssistantResult
    data class Failed(val message: String) : AssistantResult
}

/**
 * Two optional helpers that reuse the AI engine set up for translation: a summary of the story so
 * far, and answers about a character. Only text up to the reader's position is ever sent, and only
 * when the reader asks for it.
 */
class ReaderAssistant(
    private val settings: TranslationSettings,
    private val chapters: ChapterDao,
    private val repository: NovelRepository
) {
    val isAvailable: Boolean get() = isAvailable(settings.config.value)

    suspend fun storySoFar(novelId: String, upToChapterNumber: Int, upToParagraphIndex: Int? = null): AssistantResult {
        val config = settings.config.value
        if (!isAvailable(config)) return AssistantResult.NotConfigured
        // Only the recent chapters can fit the budget, so don't load a whole long book to pick from.
        val texts = chapters.getStoredTexts(novelId, (upToChapterNumber - STORY_CHAPTERS).coerceAtLeast(1), upToChapterNumber)
        val passages = AssistantContext.storyPassages(texts, upToChapterNumber, upToParagraphIndex)
        if (passages.isEmpty()) return AssistantResult.NoText
        return ask(config, AssistantContext.STORY_SYSTEM, AssistantContext.render(passages) + "\n\nWrite the summary.")
    }

    suspend fun askAboutCharacter(
        novelId: String,
        name: String,
        question: String,
        upToChapterNumber: Int,
        upToParagraphIndex: Int? = null
    ): AssistantResult {
        val config = settings.config.value
        if (!isAvailable(config)) return AssistantResult.NotConfigured
        // Few chapters, not hundreds: the first appearance and the most recent ones fill the budget anyway.
        val numbers = repository.getCodexMentionChapterNumbers(novelId, name, upToChapterNumber).distinct().sorted()
        val wanted = (numbers.take(1) + numbers.takeLast(MENTION_CHAPTERS)).distinct()
        val texts = wanted.flatMap { chapters.getStoredTexts(novelId, it, it) }
        val passages = AssistantContext.characterPassages(texts, name, upToChapterNumber, upToParagraphIndex)
        if (passages.isEmpty()) return AssistantResult.NoText
        val user = "Character: $name\n\nPassages:\n" + AssistantContext.render(passages) + "\n\nQuestion: ${question.trim()}"
        return ask(config, AssistantContext.CHARACTER_SYSTEM, user)
    }

    /** Answers [question] from the chapters read so far, favouring passages that share its words. */
    suspend fun askAboutBook(
        novelId: String,
        question: String,
        upToChapterNumber: Int,
        upToParagraphIndex: Int? = null
    ): AssistantResult {
        val config = settings.config.value
        if (!isAvailable(config)) return AssistantResult.NotConfigured
        // Recent chapters plus older ones that mention the question's words: never the whole book.
        val recentFrom = (upToChapterNumber - RECENT_CHAPTERS + 1).coerceAtLeast(1)
        val older = olderMatches(novelId, AssistantContext.keywords(question), recentFrom - 1)
        val texts = (older.sorted().flatMap { chapters.getStoredTexts(novelId, it, it) }) +
            chapters.getStoredTexts(novelId, recentFrom, upToChapterNumber)
        val passages = AssistantContext.askPassages(texts, question, upToChapterNumber, upToParagraphIndex)
        if (passages.isEmpty()) return AssistantResult.NoText
        val user = "Passages:\n" + AssistantContext.render(passages) + "\n\nQuestion: ${question.trim()}"
        return ask(config, AssistantContext.BOOK_SYSTEM, user)
    }

    /**
     * Numbers (newest first, at most [MATCH_CHAPTERS]) of chapters up to [to] whose text mentions any of
     * [words]. SQLite LIKE only folds ASCII case, so chapters are read in batches of [SCAN_BATCH] and
     * matched in Kotlin, which keeps memory bounded on very long books.
     */
    private suspend fun olderMatches(novelId: String, words: Set<String>, to: Int): List<Int> {
        if (words.isEmpty()) return emptyList()
        val found = mutableListOf<Int>()
        var hi = to
        while (hi >= 1 && found.size < MATCH_CHAPTERS) {
            val lo = (hi - SCAN_BATCH + 1).coerceAtLeast(1)
            found += AssistantContext.matchingChapters(chapters.getStoredTexts(novelId, lo, hi), words)
            hi = lo - 1
        }
        return found.take(MATCH_CHAPTERS)
    }

    private suspend fun ask(config: TranslationConfig, system: String, user: String): AssistantResult = try {
        val reply = AiCompletions.use(config) { complete -> complete(system, user) }?.trim()
        if (reply.isNullOrEmpty()) AssistantResult.Failed("The reply came back empty or cut off. Try again.")
        else AssistantResult.Success(reply)
    } catch (e: CancellationException) {
        throw e
    } catch (e: UserFacingException) {
        AssistantResult.Failed(e.message ?: "The request failed.")
    } catch (e: Exception) {
        // Never log the texts or the key, only what kind of failure it was.
        Logger.e("ReaderAssistant", "request failed: ${e.javaClass.simpleName}")
        AssistantResult.Failed("The request failed. Check your connection and try again.")
    }

    companion object {
        private const val MENTION_CHAPTERS = 40
        private const val STORY_CHAPTERS = 30
        private const val RECENT_CHAPTERS = 60
        private const val MATCH_CHAPTERS = 40
        private const val SCAN_BATCH = 50

        /** An AI engine with a key is set up. Offline translation doesn't count: it can't write. */
        fun isAvailable(config: TranslationConfig): Boolean = AiCompletions.isConfigured(config)
    }
}

/** One stretch of text from a chapter. */
data class Passage(val chapterNumber: Int, val text: String)

/** Choosing and framing what's sent: pure, so the reading-position and budget rules are testable. */
object AssistantContext {
    /** Characters of book text per request: roughly 6,000 tokens, within any model's window. */
    const val BUDGET = 24_000

    /** A single paragraph is cut to this, so one wall of text can't use the whole budget. */
    private const val MAX_PARAGRAPH = 1_500

    const val STORY_SYSTEM = "You summarise what has happened so far in a novel, for a reader who is " +
        "partway through it. Use only the text supplied. Do not use any outside knowledge of the book, " +
        "and do not speculate about what happens next. Write 5 to 8 short bullet points, then one final " +
        "line beginning \"Where you left off:\". Answer in the language of the text."

    const val CHARACTER_SYSTEM = "You answer a reader's question about a character in a novel, using only " +
        "the passages supplied, which are everything the reader has read that mentions them. Do not use " +
        "any outside knowledge of the book and do not speculate about what happens next. If the passages " +
        "do not contain the answer, say so in one sentence rather than guessing. Keep the answer short. " +
        "Answer in the language of the question."

    const val BOOK_SYSTEM = "You answer a reader's question about a novel they are partway through, using " +
        "only the passages supplied, which are parts of what they have already read. Do not use any outside " +
        "knowledge of the book and do not speculate about later events. If the passages do not contain the " +
        "answer, say so in one sentence rather than guessing. Keep the answer short. Answer in the language " +
        "of the question."

    private val STOP_WORDS = setOf(
        "the", "and", "that", "this", "with", "what", "who", "whom", "whose", "when", "where", "why", "how",
        "did", "does", "was", "were", "are", "is", "has", "have", "had", "about", "again", "from", "into",
        "his", "her", "their", "they", "them", "she", "him", "you", "your", "for", "not", "but", "which"
    )

    /** Lower-case words of [question] worth matching on: 3+ letters, not a stop word. */
    fun keywords(question: String): Set<String> = Regex("[\\p{L}\\p{N}]+").findAll(question.lowercase())
        .map { it.value }.filter { it.length >= 3 && it !in STOP_WORDS }.toSet()

    /**
     * Numbers of [texts] (newest first) that contain any of [words] (already lower-case), ignoring case.
     * Uses Kotlin's locale-independent lowercase(), which folds all of Unicode, not just ASCII. Limitation:
     * Turkish dotted/dotless i do not fold to each other.
     */
    fun matchingChapters(texts: List<ChapterText>, words: Set<String>): List<Int> =
        texts.filter { t -> val c = t.content.lowercase(); words.any { it in c } }
            .map { it.number }.sortedDescending()

    /**
     * How far the reader may be answered from: (chapter number, paragraph index or null for the whole chapter).
     * A finished book (shelf says Completed) allows every chapter; otherwise it is the saved position.
     */
    fun readLimit(position: Pair<Int, Int?>?, completed: Boolean, lastChapterNumber: Int?): Pair<Int, Int?>? =
        if (completed && lastChapterNumber != null) lastChapterNumber to null else position

    /**
     * Paragraphs up to the reader's position for answering [question]. A third of [budget] goes to the
     * most recent paragraphs, the rest to those sharing the most question words (newer first on ties);
     * the result is in reading order.
     */
    fun askPassages(
        texts: List<ChapterText>,
        question: String,
        upToChapter: Int,
        upToParagraph: Int?,
        budget: Int = BUDGET
    ): List<Passage> {
        val words = keywords(question)
        val all = texts.filter { it.number <= upToChapter }.sortedBy { it.number }.flatMap { chapter ->
            var paragraphs = ParagraphSplitter.split(chapter.content)
            if (chapter.number == upToChapter && upToParagraph != null) {
                paragraphs = paragraphs.take((upToParagraph + 1).coerceAtLeast(0))
            }
            paragraphs.map { Passage(chapter.number, it.take(MAX_PARAGRAPH)) }
        }
        val kept = sortedSetOf<Int>()
        var left = budget
        fun take(i: Int): Boolean {
            if (i in kept) return true
            if (all[i].text.length > left) return false
            kept += i
            left -= all[i].text.length
            return true
        }
        val recentShare = budget / 3
        for (i in all.indices.reversed()) if (budget - left >= recentShare || !take(i)) break
        if (words.isNotEmpty()) {
            all.indices
                .map { i -> i to words.count { all[i].text.lowercase().contains(it) } }
                .filter { it.second > 0 }
                .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenByDescending { it.first })
                .forEach { take(it.first) }
        }
        // Whatever is left goes to more recent text.
        for (i in all.indices.reversed()) take(i)
        return kept.map { all[it] }
    }

    /**
     * The chapters up to the reader's position, newest first until [budget] is used, then back in
     * reading order. In the chapter being read, nothing after [upToParagraph] is included. The
     * chapter that doesn't fully fit contributes its last paragraphs; nothing earlier is added after it.
     */
    fun storyPassages(
        texts: List<ChapterText>,
        upToChapter: Int,
        upToParagraph: Int?,
        budget: Int = BUDGET
    ): List<Passage> {
        val chosen = ArrayDeque<Passage>()
        var left = budget
        for (chapter in texts.filter { it.number <= upToChapter }.sortedByDescending { it.number }) {
            var paragraphs = ParagraphSplitter.split(chapter.content)
            if (chapter.number == upToChapter && upToParagraph != null) {
                paragraphs = paragraphs.take((upToParagraph + 1).coerceAtLeast(0))
            }
            if (paragraphs.isEmpty()) continue
            val whole = paragraphs.joinToString("\n\n")
            if (whole.length <= left) {
                chosen.addFirst(Passage(chapter.number, whole))
                left -= whole.length
                continue
            }
            val tail = ArrayDeque<String>()
            for (p in paragraphs.asReversed()) {
                val clipped = p.take(MAX_PARAGRAPH)
                if (clipped.length > left) break
                tail.addFirst(clipped)
                left -= clipped.length
            }
            if (tail.isNotEmpty()) chosen.addFirst(Passage(chapter.number, tail.joinToString("\n\n")))
            break
        }
        return chosen.toList()
    }

    /**
     * Paragraphs that mention [name] (whole word, any case), up to the reader's position. The first
     * appearance is always kept, then the most recent mentions fill what's left of [budget]; the
     * result is in reading order.
     */
    fun characterPassages(
        texts: List<ChapterText>,
        name: String,
        upToChapter: Int,
        upToParagraph: Int?,
        budget: Int = BUDGET
    ): List<Passage> {
        val word = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(name.trim()) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        val hits = texts.filter { it.number <= upToChapter }.sortedBy { it.number }.flatMap { chapter ->
            var paragraphs = ParagraphSplitter.split(chapter.content)
            if (chapter.number == upToChapter && upToParagraph != null) {
                paragraphs = paragraphs.take((upToParagraph + 1).coerceAtLeast(0))
            }
            paragraphs.filter { word.containsMatchIn(it) }.map { Passage(chapter.number, it.take(MAX_PARAGRAPH)) }
        }
        if (hits.isEmpty()) return emptyList()
        val kept = mutableSetOf(0)
        var left = budget - hits[0].text.length
        for (i in hits.indices.reversed()) {
            if (i == 0) continue
            if (hits[i].text.length > left) break
            kept += i
            left -= hits[i].text.length
        }
        return kept.sorted().map { hits[it] }
    }

    /** The passages as one block, each chapter under its number. */
    fun render(passages: List<Passage>): String = passages
        .groupBy { it.chapterNumber }
        .entries
        .joinToString("\n\n") { (number, group) -> "[Chapter $number]\n" + group.joinToString("\n\n") { it.text } }
}
