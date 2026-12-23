package com.abhinavxt.novelforge.ui

import android.content.Context
import androidx.navigation.NavController
import com.abhinavxt.novelforge.data.audiobook.AudiobookRepository
import com.abhinavxt.novelforge.data.database.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Route for the audiobook NovelForge made for [novelId], or the Audio tab when no entry exists (not added to the library, or removed). */
suspend fun audiobookRouteForNovel(context: Context, novelId: String): String = withContext(Dispatchers.IO) {
    val id = AudiobookRepository.idForExport(novelId)
    if (AppDatabase.getDatabase(context.applicationContext).audiobookDao().get(id) != null) Screen.Audiobook.createRoute(id)
    else Screen.AudioLibrary.route
}

/** Opens the player of the audiobook made for [novelId], else the Audio tab. */
suspend fun openExportedAudiobook(context: Context, navController: NavController, novelId: String) {
    navController.navigate(audiobookRouteForNovel(context, novelId)) { launchSingleTop = true }
}

/** Same for a finished export job (a notification only knows the job). Falls back to the exports screen if the job is gone. */
suspend fun openExportedAudiobookForJob(context: Context, navController: NavController, jobId: String) {
    val novelId = withContext(Dispatchers.IO) {
        AppDatabase.getDatabase(context.applicationContext).audioExportDao().getJob(jobId)?.novelId
    }
    if (novelId != null) openExportedAudiobook(context, navController, novelId)
    else navController.navigate(Screen.AudioExports.route) { launchSingleTop = true }
}
