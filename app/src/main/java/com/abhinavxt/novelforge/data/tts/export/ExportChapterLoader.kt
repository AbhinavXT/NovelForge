package com.abhinavxt.novelforge.data.tts.export

/** What the loader needs to know about a stored chapter. */
data class StoredChapter(val content: String?, val isDownloaded: Boolean, val url: String, val number: Int?)

enum class NetworkKind { OFFLINE, METERED, UNMETERED }

/**
 * Loads the text of a chapter for the export; a chapter that is not downloaded is downloaded first (manual exports keep
 * doing that), unless the network forbids it: offline, or metered while downloads are Wi-Fi only, throw
 * [NetworkRequiredException] so the job parks as WAITING(NETWORK) at once.
 */
class ExportChapterLoader(
    private val read: suspend (chapterId: String) -> StoredChapter?,
    private val download: suspend (novelId: String, chapterId: String, url: String) -> Boolean,
    private val network: () -> NetworkKind,
    private val wifiOnly: () -> Boolean,
) : ChapterTextLoader {
    override suspend fun load(novelId: String, chapterId: String): LoadedChapter {
        val row = read(chapterId) ?: return LoadedChapter(null, null)
        row.content?.takeIf { row.isDownloaded && it.isNotBlank() }?.let { return LoadedChapter(it, row.number) }
        when (network()) {
            NetworkKind.OFFLINE -> throw NetworkRequiredException("No connection: waiting to download chapters")
            NetworkKind.METERED -> if (wifiOnly()) throw NetworkRequiredException("Waiting for Wi-Fi to download chapters")
            NetworkKind.UNMETERED -> Unit
        }
        if (!download(novelId, chapterId, row.url)) return LoadedChapter(null, row.number)
        val fresh = read(chapterId)
        val text = fresh?.content?.takeIf { fresh.isDownloaded && it.isNotBlank() }
        return LoadedChapter(text, fresh?.number ?: row.number)
    }

    companion object {
        fun networkKind(context: android.content.Context): NetworkKind {
            val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return NetworkKind.UNMETERED
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return NetworkKind.OFFLINE) ?: return NetworkKind.OFFLINE
            if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) return NetworkKind.OFFLINE
            return if (cm.isActiveNetworkMetered) NetworkKind.METERED else NetworkKind.UNMETERED
        }
    }
}
