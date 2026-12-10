package com.abhinavxt.novelforge.ui.viewmodel

import com.abhinavxt.novelforge.data.database.RecDismissalEntity
import com.abhinavxt.novelforge.data.database.RecommendationDao
import com.abhinavxt.novelforge.data.database.RecommendationEntity
import kotlinx.coroutines.flow.Flow

/** What the Home rail and the settings group need from the recommendation tables; lets tests use a fake. */
interface RecsStore {
    fun observe(type: String): Flow<List<RecommendationEntity>>
    suspend fun dismiss(row: RecDismissalEntity)
    suspend fun undismiss(key: String)
    fun observeDismissalCount(): Flow<Int>
    suspend fun clearDismissals()
    suspend fun recordShown(key: String, batchAt: Long, now: Long)
    suspend fun markOpened(key: String, batchAt: Long, now: Long)
    /** Genre names from the library and the cached recommendations, as stored (unsorted, may repeat). */
    suspend fun knownGenres(): List<String> = emptyList()
}

class DaoRecsStore(private val dao: RecommendationDao) : RecsStore {
    override fun observe(type: String) = dao.observe(type)
    override suspend fun dismiss(row: RecDismissalEntity) = dao.dismiss(row)
    override suspend fun undismiss(key: String) = dao.undismiss(key)
    override fun observeDismissalCount() = dao.observeDismissalCount()
    override suspend fun clearDismissals() = dao.clearDismissals()
    override suspend fun recordShown(key: String, batchAt: Long, now: Long) = dao.recordShown(key, batchAt, now)
    override suspend fun markOpened(key: String, batchAt: Long, now: Long) = dao.markOpened(key, batchAt, now)
    override suspend fun knownGenres() = dao.getKnownGenreRows().flatMap { it.split('\n') }.filter { it.isNotBlank() }
}
