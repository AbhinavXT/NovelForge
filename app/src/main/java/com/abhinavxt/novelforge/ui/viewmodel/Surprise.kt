package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.discovery.titleKey
import com.abhinavxt.novelforge.data.model.NovelPreview
import com.abhinavxt.novelforge.data.recs.loadRecInput
import kotlin.random.Random

/** What "Surprise me" leaves out: books the user has (library, merge members, liked) and ones marked Not interested. */
data class SurpriseExclusions(
    val ownedIds: Set<String> = emptySet(),
    val ownedKeys: Set<String> = emptySet(),
    val dismissedKeys: Set<String> = emptySet(),
)

/** The answer to a tap on "Surprise me": a book to open, or nothing new in the list that was asked. */
sealed interface SurpriseOutcome {
    data class Pick(val novel: NovelPreview) : SurpriseOutcome
    object Nothing : SurpriseOutcome
    object TimedOut : SurpriseOutcome
}

const val SURPRISE_TIMEOUT_MESSAGE = "The source took too long to respond"
const val SURPRISE_NOTHING_MESSAGE = "Nothing new here; try another source"

/**
 * A random book from [items] that is not in the library (by id or by [titleKey] of its [typeOf]), not a merge member,
 * not liked, and not marked Not interested; null when nothing is left. Pure: the caller supplies [random].
 */
fun pickSurprise(
    items: List<NovelPreview>,
    typeOf: (NovelPreview) -> String,
    ownedIds: Set<String>,
    ownedKeys: Set<String>,
    dismissedKeys: Set<String>,
    random: Random = Random.Default,
): NovelPreview? = items.filter {
    it.id !in ownedIds && titleKey(typeOf(it), it.title).let { k -> k !in ownedKeys && k !in dismissedKeys }
}.let { if (it.isEmpty()) null else it[random.nextInt(it.size)] }

fun pickSurprise(items: List<NovelPreview>, typeOf: (NovelPreview) -> String, excl: SurpriseExclusions, random: Random = Random.Default) =
    pickSurprise(items, typeOf, excl.ownedIds, excl.ownedKeys, excl.dismissedKeys, random)

/** Loads the exclusions from the database (library, merge members, liked outside the library, Not interested). */
suspend fun loadSurpriseExclusions(db: AppDatabase, adultSources: Boolean): SurpriseExclusions {
    val input = loadRecInput(db, adultSources)
    return SurpriseExclusions(
        ownedIds = input.books.map { it.id }.toSet() + input.members.map { it.memberId },
        ownedKeys = (input.books.map { titleKey(it.contentType, it.title) } + input.members.map { titleKey(it.contentType, it.title) }).toSet(),
        dismissedKeys = input.dismissedKeys,
    )
}
