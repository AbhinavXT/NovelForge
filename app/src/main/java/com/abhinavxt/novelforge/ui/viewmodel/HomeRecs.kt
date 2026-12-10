package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.RecDismissalEntity
import com.abhinavxt.novelforge.data.database.RecommendationEntity
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.recs.Recommender
import com.abhinavxt.novelforge.data.source.plugin.PluginManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class RecsState {
    /** Feature off, or not loaded yet: no row at all. */
    OFF,
    /** Nothing opened yet, so there is nothing to base suggestions on. */
    COLD,
    /** Signals exist but the user never ran it: shows "Find recommendations". */
    FIND_FIRST,
    /** No rows yet and a run is working. */
    LOADING,
    /** Ran, found nothing. */
    EMPTY,
    ROWS
}

data class RecCard(
    val id: String,
    val contentType: String,
    val title: String,
    val coverUrl: String?,
    val caption: String,
    val dismissKey: String,
    /** createdAt of the cache row: one refresh batch. */
    val batchAt: Long = 0,
    val sourceId: String = "",
    val author: String = "",
    /** Genres joined by '\n'. */
    val genres: String? = null
)

data class RecsUi(
    val state: RecsState = RecsState.OFF,
    val running: Boolean = false,
    val novels: List<RecCard> = emptyList(),
    /** Manga and comics are both stored as MANGA. */
    val manga: List<RecCard> = emptyList(),
    val lastRun: String? = null,
    val collapsed: Boolean = false
)

fun recCaption(kind: String, label: String): String = when (kind) {
    "LIKED" -> "Because you liked $label"
    "RELATED" -> "Because you read $label"
    "AUTHOR" -> "By $label"
    "TAG" -> "Popular in $label"
    "LATEST" -> "New on $label"
    else -> "Popular on $label"
}

fun RecommendationEntity.toCard() = RecCard(
    id = id, contentType = contentType, title = title, coverUrl = coverUrl,
    caption = recCaption(reasonKind, reasonLabel),
    dismissKey = Recommender.dismissalKey(contentType, title), batchAt = createdAt,
    sourceId = sourceId, author = author, genres = genres
)

/** Home's Recommended section: reads the cache only; the work itself runs in the background worker. */
class HomeRecs(
    private val scope: CoroutineScope,
    private val store: RecsStore,
    private val prefs: RecPrefs,
    running: Flow<Boolean>,
    hasSignals: Flow<Boolean>,
    private val refreshNow: () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val languages: () -> Map<String, String> = { PluginManager.installed.value.associate { it.sourceId to it.lang } }
) {
    // Prefs are not observable; bumped when Home resumes (e.g. back from Settings) and after a refresh request.
    private val tick = MutableStateFlow(0)
    // Cards being added to the library: hidden at once, since the add waits on a network fetch.
    private val pending = MutableStateFlow<Set<String>>(emptySet())
    private val _dismissed = MutableSharedFlow<RecCard>(extraBufferCapacity = 8)
    val dismissed: SharedFlow<RecCard> = _dismissed.asSharedFlow()

    val ui: StateFlow<RecsUi> = combine(
        running, tick, combine(store.observe("NOVEL"), pending) { l, p -> l.filter { it.id !in p } },
        combine(store.observe("MANGA"), pending) { l, p -> l.filter { it.id !in p } }, hasSignals
    ) { isRunning, _, novels, manga, signals ->
        val blocked = prefs.blockedGenres
        val allowed = prefs.allowedLanguages
        val langOf = if (allowed.isEmpty()) emptyMap() else languages()
        fun List<RecommendationEntity>.visible() = filter { r ->
            (allowed.isEmpty() || langOf[r.sourceId]?.let { Recommender.lang(it) in allowed } != false) && (
            blocked.isEmpty() || r.genres.orEmpty().split('\n').none { it.isNotBlank() && Recommender.genreKey(it) in blocked })
        }.map { it.toCard() }
        val n = novels.visible()
        val m = manga.visible()
        val state = when {
            !prefs.enabled -> RecsState.OFF
            n.isNotEmpty() || m.isNotEmpty() -> RecsState.ROWS
            isRunning -> RecsState.LOADING
            !prefs.firstRunDone -> if (signals) RecsState.FIND_FIRST else RecsState.COLD
            else -> RecsState.EMPTY
        }
        if (state == RecsState.OFF) RecsUi() else RecsUi(state, isRunning, n, m, prefs.lastRun, prefs.collapsed)
    }.stateIn(scope, SharingStarted.Eagerly, RecsUi())

    fun hide(id: String) { pending.value += id }

    fun unhide(id: String) { pending.value -= id }

    fun reload() { tick.value++ }

    fun setCollapsed(v: Boolean) { prefs.collapsed = v; reload() }

    fun refresh() { refreshNow(); reload() }

    fun dismiss(card: RecCard) {
        scope.launch {
            store.dismiss(RecDismissalEntity(card.dismissKey, card.id, card.title, now()))
            _dismissed.emit(card)
        }
    }

    /** Home displayed [card]; counted once per refresh batch. */
    fun shown(card: RecCard) {
        scope.launch { store.recordShown(card.dismissKey, card.batchAt, now()) }
    }

    /** The user opened [card]: interest, so it is not held back (zero shows for its batch). */
    fun opened(card: RecCard) {
        scope.launch { store.markOpened(card.dismissKey, card.batchAt, now()) }
    }

    fun undo(card: RecCard) {
        scope.launch { store.undismiss(card.dismissKey) }
    }
}

/** One line for the settings group; [fmt] formats the epoch time. Null before the first run. */
fun recsLastRunText(json: String?, fmt: (Long) -> String): String? {
    if (json.isNullOrBlank()) return null
    val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
    val time = o.optLong("time", 0L).takeIf { it > 0 } ?: return null
    val parts = mutableListOf(fmt(time))
    if (o.has("answered")) parts += "${o.optInt("answered")} sources answered"
    val browser = o.optInt("browserCheck", 0)
    if (browser > 0) parts += "$browser needs a browser check"
    return parts.joinToString(", ")
}
