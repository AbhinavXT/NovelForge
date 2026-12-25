package com.abhinavxt.novelforge.ui

import kotlinx.coroutines.launch
import com.abhinavxt.novelforge.widget.ShortcutTarget
import android.net.Uri
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.abhinavxt.novelforge.AppConfig
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.ui.screens.*
import java.net.URLDecoder
import java.net.URLEncoder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryMusic
import com.abhinavxt.novelforge.data.BackupManager
import com.abhinavxt.novelforge.data.ChapterPrefetcher
import com.abhinavxt.novelforge.data.PronunciationManager
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.UpdateChecker
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.ui.viewmodel.AudioPlayerViewModel
import com.abhinavxt.novelforge.util.NetworkMonitor


/** Route for a launcher-shortcut target. */
fun ShortcutTarget.toRoute(): String = when (this) {
    ShortcutTarget.SEARCH -> Screen.Search.route
    ShortcutTarget.LIBRARY -> Screen.Library.route
    ShortcutTarget.UPDATES -> Screen.Updates.route
}

sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    object Home : Screen("home", "Home", Icons.Default.Home)
    object Search : Screen("search", "Search", Icons.Default.Search)
    object Library : Screen("library", "Library", Icons.Default.MenuBook)
    object Settings : Screen("settings", "Settings", Icons.Default.Settings)

    object Detail : Screen(
        route = "detail/{novelId}/{novelUrl}",
        title = "Detail",
        icon = Icons.Default.MenuBook
    ) {
        fun createRoute(novelId: String, novelUrl: String): String {
            // An empty path segment matches no route (and crashes navigate), e.g. a library book
            // whose source plugin was uninstalled has no URL; send a placeholder instead.
            val encoded = if (novelUrl.isEmpty()) NO_URL else URLEncoder.encode(novelUrl, "UTF-8")
            return "detail/$novelId/$encoded"
        }

        /** Route placeholder for "no URL"; never produced by URLEncoder for a real URL. */
        const val NO_URL = "_"

        fun decodeUrl(arg: String): String =
            if (arg == NO_URL) "" else URLDecoder.decode(arg, "UTF-8")
    }

    object Reader : Screen(
        // targetParagraph is an optional deep-jump used by full-text
        // search ("open the reader AT the match"); -1 = no jump,
        // normal progress restore. Optional query args don't affect
        // existing callers.
        route = "reader/{novelId}/{chapterId}/{chapterUrl}/{novelUrl}?targetParagraph={targetParagraph}",
        title = "Reader",
        icon = Icons.Default.MenuBook
    ) {
        fun createRoute(
            novelId: String,
            chapterId: String,
            chapterUrl: String,
            novelUrl: String,
            targetParagraph: Int = -1
        ): String {
            // Empty segments crash navigate (uninstalled source plugin); see Detail.NO_URL.
            val encodedChapterUrl = if (chapterUrl.isEmpty()) Detail.NO_URL else URLEncoder.encode(chapterUrl, "UTF-8")
            val encodedNovelUrl = if (novelUrl.isEmpty()) Detail.NO_URL else URLEncoder.encode(novelUrl, "UTF-8")
            return "reader/$novelId/$chapterId/$encodedChapterUrl/$encodedNovelUrl" +
                    if (targetParagraph >= 0) "?targetParagraph=$targetParagraph" else ""
        }
    }

    object Highlights : Screen(
        route = "highlights",
        title = "Highlights",
        icon = Icons.Default.MenuBook
    )

    object Charts : Screen(
        route = "charts",
        title = "Charts",
        icon = Icons.Default.Search
    )

    object AudioExports : Screen(
        route = "audio_exports",
        title = "Audiobook exports",
        icon = Icons.Default.LibraryMusic
    )

    object Watches : Screen(
        route = "watches",
        title = "Saved searches",
        icon = Icons.Default.Search
    )

    object ReadingListImport : Screen(
        route = "reading_list_import",
        title = "Import reading list",
        icon = Icons.Default.Search
    )

    object Vocabulary : Screen(
        route = "vocabulary",
        title = "Vocabulary",
        icon = Icons.Default.MenuBook
    )

    object TextSearch : Screen(
        route = "text_search",
        title = "Search in Books",
        icon = Icons.Default.Search
    )

    object Codex : Screen(
        route = "codex/{novelId}?name={name}",
        title = "Codex",
        icon = Icons.Default.Search
    ) {
        // name: an entry to open straight away (from the reader's Define sheet).
        fun createRoute(novelId: String, name: String? = null) =
            "codex/$novelId" + (name?.let { "?name=${URLEncoder.encode(it, "UTF-8")}" } ?: "")
    }

    object MakeAudiobook : Screen(
        route = "make_audiobook/{novelId}?from={from}&to={to}",
        title = "Make audiobook",
        icon = Icons.Default.MenuBook
    ) {
        // from/to: optional 1-based list positions to preset the chapter range.
        fun createRoute(novelId: String, from: Int = 0, to: Int = 0) =
            "make_audiobook/" + URLEncoder.encode(novelId, "UTF-8") + (if (from > 0 && to >= from) "?from=$from&to=$to" else "")
    }

    object CodexGraph : Screen(
        route = "codex_graph/{novelId}",
        title = "Relationship Graph",
        icon = Icons.Default.Search
    ) {
        fun createRoute(novelId: String) = "codex_graph/$novelId"
    }

    object Downloads : Screen(
        route = "downloads",
        title = "Downloads",
        icon = Icons.Default.Download
    )

    object Updates : Screen(
        route = "updates",
        title = "Updates",
        icon = Icons.Default.MenuBook
    )

    object History : Screen(
        route = "history?tab={tab}",
        title = "Reading History",
        icon = Icons.Default.MenuBook
    ) {
        /** [tab] is "chapters" or "comics". */
        fun createRoute(tab: String = "chapters") = "history?tab=$tab"
    }

    object AudioLibrary : Screen(
        route = "audio_library",
        title = "Audio",
        icon = Icons.Default.LibraryMusic
    )

    object AudioChapters : Screen(
        route = "audio_chapters/{folderName}",
        title = "Audio Chapters",
        icon = Icons.Default.LibraryMusic
    ) {
        fun createRoute(folderName: String): String {
            val encoded = URLEncoder.encode(folderName, "UTF-8")
            return "audio_chapters/$encoded"
        }
    }

    object AudioPlayer : Screen(
        route = "audio_player/{folderName}/{filePath}",
        title = "Audio Player",
        icon = Icons.Default.LibraryMusic
    ) {
        fun createRoute(folderName: String, filePath: String): String {
            val encodedFolder = URLEncoder.encode(folderName, "UTF-8")
            val encodedPath = URLEncoder.encode(filePath, "UTF-8")
            return "audio_player/$encodedFolder/$encodedPath"
        }
    }

    object Audiobook : Screen(
        route = "audiobook/{id}",
        title = "Audiobook",
        icon = Icons.Default.LibraryMusic
    ) {
        fun createRoute(id: String) = "audiobook/$id"
    }

    object Pronunciation : Screen(
        route = "pronunciation",
        title = "Pronunciation",
        icon = Icons.Default.MenuBook
    )

    object ReadingStats : Screen(
        route = "reading_stats",
        title = "Reading Stats",
        icon = Icons.Default.MenuBook
    )

    object Changelog : Screen(
        route = "changelog",
        title = "Changelog",
        icon = Icons.Default.MenuBook
    )

    object ForeignImport : Screen(
        route = "foreign_import",
        title = "Import from another app",
        icon = Icons.Default.MenuBook
    )

    object Guide : Screen(
        route = "guide",
        title = "Guide",
        icon = Icons.Default.MenuBook
    )

    object Plugins : Screen(
        route = "plugins",
        title = "Extensions",
        icon = Icons.Default.MenuBook
    )

    object SourceSettings : Screen(
        route = "source_settings/{sourceId}",
        title = "Source settings",
        icon = Icons.Default.Settings
    ) {
        fun createRoute(sourceId: String): String =
            "source_settings/${Uri.encode(sourceId)}"
    }

    object AnnasArchive : Screen(
        route = "annas_archive?q={q}",
        title = "Anna's Archive",
        icon = Icons.Default.MenuBook
    ) {
        /** @param query searched as soon as the screen opens, when not blank. */
        fun createRoute(query: String = ""): String =
            if (query.isBlank()) "annas_archive"
            else "annas_archive?q=${URLEncoder.encode(query.trim(), "UTF-8")}"
    }

    object Opds : Screen(
        route = "opds",
        title = "Book catalogs",
        icon = Icons.Default.MenuBook
    )

    object WebView : Screen(
        route = "webview?url={url}&title={title}",
        title = "Browser",
        icon = Icons.Default.MenuBook
    ) {
        /** Opens [url] (https only) in the in-app browser; [title] shows until the page names itself. */
        fun createRoute(url: String, title: String = ""): String =
            "webview?url=${Uri.encode(url)}&title=${Uri.encode(title)}"
    }

    object Browse : Screen(
        route = "browse",
        title = "Browse",
        icon = Icons.Default.MenuBook
    )

    object Feed : Screen(
        route = "feed",
        title = "Latest",
        icon = Icons.Default.MenuBook
    )

    object Tag : Screen(
        route = "tag/{contentType}/{tag}",
        title = "Tag",
        icon = Icons.Default.MenuBook
    ) {
        fun createRoute(tag: String, contentType: String) = "tag/$contentType/${android.net.Uri.encode(tag)}"
    }

    object UpdateErrors : Screen(
        route = "update_errors",
        title = "Failed updates",
        icon = Icons.Default.MenuBook
    )

    object ImportFromUrl : Screen(
        route = "import_from_url/{url}",
        title = "Add Novel",
        icon = Icons.Default.MenuBook
    ) {
        fun createRoute(url: String): String {
            // URL must be URL-encoded because the raw URL contains ':/' etc.
            // Route-arg encoding is standard for any user-supplied strings.
            val encoded = URLEncoder.encode(url, "UTF-8")
            return "import_from_url/$encoded"
        }
    }
}

private fun constructNovelUrl(novelId: String): String {
    return SourceManager.constructNovelUrl(novelId)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun NavigationHost(
    navController: NavHostController,
    repository: NovelRepository,
    downloadManager: DownloadManager,
    ttsManager: TTSManager,
    backupManager: BackupManager,
    themePreferences: ThemePreferences,
    pronunciationManager: PronunciationManager,
    readingStatsTracker: ReadingStatsTracker,
    chapterPrefetcher: ChapterPrefetcher,
    audioPlayerViewModel: AudioPlayerViewModel,
    updateChecker: UpdateChecker,
    networkMonitor: NetworkMonitor,
    modifier: Modifier = Modifier
) {
    val startRoute = if (AppConfig.ONLINE_SOURCES_ENABLED) Screen.Home.route else Screen.Library.route
    val openHighlight: OpenHighlight = { novelId, chapterId, chapterUrl, paragraph ->
        navController.navigate(
            Screen.Reader.createRoute(novelId, chapterId, chapterUrl, constructNovelUrl(novelId), paragraph)
        )
    }

    val eink = com.abhinavxt.novelforge.ui.theme.LocalEinkMode.current
    androidx.compose.animation.SharedTransitionLayout(modifier = modifier) {
        androidx.compose.runtime.CompositionLocalProvider(
            com.abhinavxt.novelforge.ui.components.LocalSharedTransitionScope provides this@SharedTransitionLayout,
            com.abhinavxt.novelforge.ui.components.LocalOpenUpdateErrors provides {
                navController.navigate(Screen.UpdateErrors.route)
            }
        ) {
            NavHost(
                navController = navController,
                startDestination = startRoute,
                // ── Default screen transitions ──────────────────────────
                // Slide in from right + fade in when navigating forward.
                // Slide out to right + fade out when navigating back.
                // 250ms feels snappy without being jarring.
                enterTransition = {
                    if (eink) androidx.compose.animation.EnterTransition.None else slideInHorizontally(
                        initialOffsetX = { fullWidth -> fullWidth / 4 },
                        animationSpec = tween(250)
                    ) + fadeIn(animationSpec = tween(250))
                },
                exitTransition = {
                    if (eink) androidx.compose.animation.ExitTransition.None else slideOutHorizontally(
                        targetOffsetX = { fullWidth -> -fullWidth / 4 },
                        animationSpec = tween(250)
                    ) + fadeOut(animationSpec = tween(150))
                },
                popEnterTransition = {
                    if (eink) androidx.compose.animation.EnterTransition.None else slideInHorizontally(
                        initialOffsetX = { fullWidth -> -fullWidth / 4 },
                        animationSpec = tween(250)
                    ) + fadeIn(animationSpec = tween(250))
                },
                popExitTransition = {
                    if (eink) androidx.compose.animation.ExitTransition.None else slideOutHorizontally(
                        targetOffsetX = { fullWidth -> fullWidth / 4 },
                        animationSpec = tween(250)
                    ) + fadeOut(animationSpec = tween(150))
                }
            ) {
                // ── Online source screens (Browse/Search/Home) ────────────
                // Only registered when online sources are enabled

                if (AppConfig.ONLINE_SOURCES_ENABLED) {
                    composable(Screen.Home.route) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            com.abhinavxt.novelforge.ui.components.LocalNavAnimatedVisibilityScope provides this@composable
                        ) {

                            HomeScreen(
                                repository = repository,
                                readingStatsTracker = readingStatsTracker,
                                onBrowseClick = {
                                    navController.navigate(Screen.Search.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                onNovelClick = { novelId ->
                                    val url = constructNovelUrl(novelId)
                                    navController.navigate(Screen.Detail.createRoute(novelId, url))
                                },
                                onOpenAudiobook = { id -> navController.navigate(Screen.Audiobook.createRoute(id)) },
                                onContinueReading = { novelId, chapterId, chapterUrl, novelUrl ->
                                    navController.navigate(
                                        Screen.Reader.createRoute(
                                            novelId = novelId,
                                            chapterId = chapterId,
                                            chapterUrl = chapterUrl,
                                            novelUrl = novelUrl
                                        )
                                    )
                                },
                                onSeeLibrary = {
                                    navController.navigate(Screen.Library.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                onSeeUpdates = {
                                    navController.navigate(Screen.Updates.route)
                                },
                                onSeeHighlights = {
                                    navController.navigate(Screen.Highlights.route)
                                },
                                onOpenHighlight = openHighlight,
                                networkMonitor = networkMonitor
                            )

                        }
                    }

                    composable(Screen.Search.route) {
                        com.abhinavxt.novelforge.ui.components.ProvideMergedMemberIds(repository) {
                        SearchScreen(
                            repository = repository,
                            onNovelClick = { novelPreview ->
                                val url = constructNovelUrl(novelPreview.id)
                                navController.navigate(Screen.Detail.createRoute(novelPreview.id, url))
                            },
                            networkMonitor = networkMonitor,
                            onBrowseClick = {
                                navController.navigate(Screen.Browse.route)
                            },
                            onAnnasArchiveClick = { query ->
                                navController.navigate(Screen.AnnasArchive.createRoute(query))
                            },
                            onCatalogsClick = {
                                navController.navigate(Screen.Opds.route)
                            },
                            onLatestClick = {
                                navController.navigate(Screen.Feed.route)
                            },
                            onChartsClick = { navController.navigate(Screen.Charts.route) },
                            onWatchesClick = { navController.navigate(Screen.Watches.route) },
                            onOpenWebView = { url, title ->
                                navController.navigate(Screen.WebView.createRoute(url, title))
                            },
                            onNavigateToPlugins = { navController.navigate(Screen.Plugins.route) }
                        )
                        }
                    }

                    composable(
                        route = Screen.Tag.route,
                        arguments = listOf(
                            navArgument("contentType") { type = NavType.StringType },
                            navArgument("tag") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        com.abhinavxt.novelforge.ui.screens.TagScreen(
                            repository = repository,
                            tag = backStackEntry.arguments?.getString("tag").orEmpty(),
                            contentType = backStackEntry.arguments?.getString("contentType").orEmpty(),
                            onBackClick = { navController.popBackStack() },
                            onOpenNovel = { id ->
                                navController.navigate(Screen.Detail.createRoute(id, constructNovelUrl(id)))
                            }
                        )
                    }

                    composable(Screen.UpdateErrors.route) {
                        UpdateErrorsScreen(
                            repository = repository,
                            onBackClick = { navController.popBackStack() },
                            onNovelClick = { id ->
                                navController.navigate(Screen.Detail.createRoute(id, constructNovelUrl(id)))
                            },
                            onOpenWebView = { url, title ->
                                navController.navigate(Screen.WebView.createRoute(url, title))
                            }
                        )
                    }

                    composable(Screen.Feed.route) {
                        FeedScreen(
                            onBackClick = { navController.popBackStack() },
                            onNovelClick = { novelPreview ->
                                val url = constructNovelUrl(novelPreview.id)
                                navController.navigate(Screen.Detail.createRoute(novelPreview.id, url))
                            },
                            onOpenWebView = { url, title ->
                                navController.navigate(Screen.WebView.createRoute(url, title))
                            }
                        )
                    }

                    // ── Filterable per-source catalog browsing ───────────
                    composable(Screen.Browse.route) {
                        com.abhinavxt.novelforge.ui.components.ProvideMergedMemberIds(repository) {
                        BrowseScreen(
                            onBackClick = { navController.popBackStack() },
                            onNavigateToPlugins = { navController.navigate(Screen.Plugins.route) },
                            onNovelClick = { novelPreview ->
                                val url = constructNovelUrl(novelPreview.id)
                                navController.navigate(
                                    Screen.Detail.createRoute(novelPreview.id, url)
                                )
                            },
                            onOpenWebView = { url, title ->
                                navController.navigate(Screen.WebView.createRoute(url, title))
                            }
                        )
                        }
                    }


                    composable(
                        route = Screen.History.route,
                        arguments = listOf(
                            navArgument("tab") { type = NavType.StringType; defaultValue = "chapters" }
                        )
                    ) { backStackEntry ->
                        HistoryScreen(
                            repository = repository,
                            initialTab = if (backStackEntry.arguments?.getString("tab") == "comics") 1 else 0,
                            onComicClick = { row ->
                                navController.navigate(
                                    Screen.Reader.createRoute(
                                        novelId = row.novelId,
                                        chapterId = row.chapterId,
                                        chapterUrl = row.chapterUrl,
                                        novelUrl = constructNovelUrl(row.novelId)
                                    )
                                )
                            },
                            onBackClick = { navController.popBackStack() },
                            onNovelClick = { novelId ->
                                val url = constructNovelUrl(novelId)
                                navController.navigate(Screen.Detail.createRoute(novelId, url))
                            }
                        )
                    }

                    composable(Screen.Updates.route) {
                        UpdatesScreen(
                            repository = repository,
                            onBackClick = { navController.popBackStack() },
                            onNovelClick = { novelId ->
                                val url = constructNovelUrl(novelId)
                                navController.navigate(Screen.Detail.createRoute(novelId, url))
                            }
                        )
                    }

                    composable(Screen.Downloads.route) {
                        DownloadsScreen(
                            repository = repository,
                            downloadManager = downloadManager,
                            onBackClick = { navController.popBackStack() },
                            onNovelClick = { novelId ->
                                val url = constructNovelUrl(novelId)
                                navController.navigate(Screen.Detail.createRoute(novelId, url))
                            },
                            networkMonitor = networkMonitor,
                            onOpenWebView = { url, title ->
                                navController.navigate(Screen.WebView.createRoute(url, title))
                            }
                        )
                    }
                }

                composable(Screen.Library.route) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        com.abhinavxt.novelforge.ui.components.LocalNavAnimatedVisibilityScope provides this@composable
                    ) {

                        LibraryScreen(
                            repository = repository,
                            themePreferences = themePreferences,
                            onNovelClick = { novelId ->
                                val url = constructNovelUrl(novelId)
                                navController.navigate(Screen.Detail.createRoute(novelId, url))
                            },
                            onTextSearchClick = {
                                navController.navigate(Screen.TextSearch.route)
                            },
                            onHighlightsClick = {
                                navController.navigate(Screen.Highlights.route)
                            },
                            onImportReadingListClick = {
                                navController.navigate(Screen.ReadingListImport.route)
                            },
                            onVocabularyClick = {
                                navController.navigate(Screen.Vocabulary.route)
                            },
                            onImportUrlClick = { url ->
                                navController.navigate(Screen.ImportFromUrl.createRoute(url))
                            },
                            onAnnasArchiveClick = {
                                navController.navigate(Screen.AnnasArchive.createRoute())
                            },
                            onCatalogsClick = {
                                navController.navigate(Screen.Opds.route)
                            },
                            onComicHistoryClick = {
                                navController.navigate(Screen.History.createRoute("comics"))
                            },
                            networkMonitor = networkMonitor
                        )

                    }
                }

                composable(Screen.Charts.route) {
                    com.abhinavxt.novelforge.ui.screens.ChartsScreen(onBack = { navController.popBackStack() })
                }
                composable(Screen.AudioExports.route) {
                    val exportsScope = androidx.compose.runtime.rememberCoroutineScope()
                    val exportsContext = androidx.compose.ui.platform.LocalContext.current
                    com.abhinavxt.novelforge.ui.screens.AudioExportsScreen(
                        onBack = { navController.popBackStack() },
                        onOpenAudio = { novelId -> exportsScope.launch { openExportedAudiobook(exportsContext, navController, novelId) } },
                    )
                }
                composable(Screen.Watches.route) {
                    com.abhinavxt.novelforge.ui.screens.WatchesScreen(
                        onBack = { navController.popBackStack() },
                        onOpenNovel = { id -> navController.navigate(Screen.Detail.createRoute(id, constructNovelUrl(id))) }
                    )
                }
                composable(Screen.ReadingListImport.route) {
                    com.abhinavxt.novelforge.ui.screens.ReadingListImportScreen(onBack = { navController.popBackStack() })
                }

                composable(Screen.Vocabulary.route) {
                    VocabularyScreen(repository = repository, onBackClick = { navController.popBackStack() })
                }

                composable(Screen.Highlights.route) {
                    HighlightsScreen(
                        repository = repository,
                        onBackClick = { navController.popBackStack() },
                        onOpen = openHighlight
                    )
                }

                // ── Full-text search over downloaded chapters ────────
                composable(Screen.TextSearch.route) {
                    TextSearchScreen(
                        repository = repository,
                        onBackClick = { navController.popBackStack() },
                        onHitClick = { novelId, chapterId, chapterUrl, paragraphIndex ->
                            navController.navigate(
                                Screen.Reader.createRoute(
                                    novelId = novelId,
                                    chapterId = chapterId,
                                    chapterUrl = chapterUrl,
                                    novelUrl = constructNovelUrl(novelId),
                                    targetParagraph = paragraphIndex
                                )
                            )
                        }
                    )
                }

                composable(Screen.Settings.route) {
                    SettingsScreen(
                        backupManager = backupManager,
                        themePreferences = themePreferences,
                        onNavigateToPronunciation = {
                            navController.navigate(Screen.Pronunciation.route)
                        },
                        onNavigateToReadingStats = {
                            navController.navigate(Screen.ReadingStats.route)
                        },
                        onNavigateToChangelog = {
                            navController.navigate(Screen.Changelog.route)
                        },
                        onNavigateToGuide = {
                            navController.navigate(Screen.Guide.route)
                        },
                        onNavigateToPlugins = {
                            navController.navigate(Screen.Plugins.route)
                        },
                        onNavigateToDownloads = {
                            navController.navigate(Screen.Downloads.route)
                        },
                        onNavigateToAudioExports = {
                            navController.navigate(Screen.AudioExports.route) { launchSingleTop = true }
                        },
                        onNavigateToForeignImport = {
                            navController.navigate(Screen.ForeignImport.route)
                        },
                        updateChecker = updateChecker,
                    )
                }

                composable(Screen.Pronunciation.route) {
                    PronunciationScreen(
                        pronunciationManager = pronunciationManager,
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(Screen.ReadingStats.route) {
                    ReadingStatsScreen(
                        readingStatsTracker = readingStatsTracker,
                        repository = repository,
                        onBackClick = { navController.popBackStack() },
                        onHistoryClick = { navController.navigate(Screen.History.createRoute()) }
                    )
                }

                composable(Screen.Guide.route) {
                    GuideScreen(onBackClick = { navController.popBackStack() })
                }

                composable(Screen.ForeignImport.route) {
                    ForeignImportScreen(onBackClick = { navController.popBackStack() })
                }

                composable(Screen.Changelog.route) {
                    ChangelogScreen(
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Screen.AnnasArchive.route,
                    arguments = listOf(
                        navArgument("q") {
                            type = NavType.StringType
                            defaultValue = ""
                        }
                    )
                ) { backStackEntry ->
                    AnnasArchiveScreen(
                        initialQuery = URLDecoder.decode(
                            backStackEntry.arguments?.getString("q").orEmpty(), "UTF-8"
                        ),
                        networkMonitor = networkMonitor,
                        onBackClick = { navController.popBackStack() },
                        onOpenNovel = { novelId ->
                            navController.navigate(
                                Screen.Detail.createRoute(novelId, constructNovelUrl(novelId))
                            )
                        }
                    )
                }

                composable(Screen.Opds.route) {
                    OpdsScreen(
                        networkMonitor = networkMonitor,
                        onBackClick = { navController.popBackStack() },
                        onOpenNovel = { novelId ->
                            navController.navigate(
                                Screen.Detail.createRoute(novelId, constructNovelUrl(novelId))
                            )
                        }
                    )
                }

                composable(Screen.Plugins.route) {
                    PluginsScreen(
                        onBackClick = { navController.popBackStack() },
                        onOpenSourceSettings = { navController.navigate(Screen.SourceSettings.createRoute(it)) },
                    )
                }

                composable(
                    route = Screen.SourceSettings.route,
                    arguments = listOf(navArgument("sourceId") { type = NavType.StringType })
                ) { backStackEntry ->
                    SourceSettingsScreen(
                        // Navigation already percent-decodes path arguments (matching Uri.encode above).
                        sourceId = backStackEntry.arguments?.getString("sourceId").orEmpty(),
                        onBackClick = { navController.popBackStack() },
                        onOpenWebView = { url, title ->
                            navController.navigate(Screen.WebView.createRoute(url, title))
                        }
                    )
                }

                composable(
                    route = Screen.WebView.route,
                    arguments = listOf(
                        navArgument("url") { type = NavType.StringType; defaultValue = "" },
                        navArgument("title") { type = NavType.StringType; defaultValue = "" },
                    )
                ) { backStackEntry ->
                    com.abhinavxt.novelforge.ui.screens.WebViewScreen(
                        url = backStackEntry.arguments?.getString("url").orEmpty(),
                        title = backStackEntry.arguments?.getString("title").orEmpty(),
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Screen.Detail.route,
                    arguments = listOf(
                        navArgument("novelId") { type = NavType.StringType },
                        navArgument("novelUrl") { type = NavType.StringType }
                    )
                ) { backStackEntry ->
                    androidx.compose.runtime.CompositionLocalProvider(
                        com.abhinavxt.novelforge.ui.components.LocalNavAnimatedVisibilityScope provides this@composable
                    ) {
                        val novelId = backStackEntry.arguments?.getString("novelId")!!
                        val novelUrl = Screen.Detail.decodeUrl(
                            backStackEntry.arguments?.getString("novelUrl")!!
                        )

                        val detailContext = androidx.compose.ui.platform.LocalContext.current
                        val detailScope = androidx.compose.runtime.rememberCoroutineScope()
                        val hasAudiobook by androidx.compose.runtime.remember(novelId) {
                            val id = com.abhinavxt.novelforge.data.audiobook.AudiobookRepository.idForExport(novelId)
                            com.abhinavxt.novelforge.data.database.AppDatabase.getDatabase(detailContext.applicationContext)
                                .audiobookDao().observeImported().map { list -> list.any { it.id == id } }
                        }.collectAsState(initial = false)

                        NovelDetailScreen(
                            novelId = novelId,
                            novelUrl = novelUrl,
                            repository = repository,
                            downloadManager = downloadManager,
                            ttsManager = ttsManager,
                            readingStatsTracker = readingStatsTracker,
                            networkMonitor = networkMonitor,
                            onBackClick = { navController.popBackStack() },
                            onChapterClick = { chapterId, chapterUrl ->
                                navController.navigate(
                                    Screen.Reader.createRoute(
                                        novelId = novelId,
                                        chapterId = chapterId,
                                        chapterUrl = chapterUrl,
                                        novelUrl = novelUrl
                                    )
                                )
                            },
                            onOpenChapterAt = { chapterId, chapterUrl, page ->
                                navController.navigate(
                                    Screen.Reader.createRoute(
                                        novelId = novelId,
                                        chapterId = chapterId,
                                        chapterUrl = chapterUrl,
                                        novelUrl = novelUrl,
                                        targetParagraph = page
                                    )
                                )
                            },
                            onOpenWebView = { url, title ->
                                navController.navigate(Screen.WebView.createRoute(url, title))
                            },
                            onOpenNovel = { id, url ->
                                navController.navigate(Screen.Detail.createRoute(id, url))
                            },
                            onOpenTag = { tag, type ->
                                navController.navigate(Screen.Tag.createRoute(tag, type))
                            },
                            onFindElsewhere = {
                                navController.navigate(Screen.Search.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            onCodexClick = {
                                navController.navigate(Screen.Codex.createRoute(novelId))
                            },
                            onMakeAudiobook = {
                                navController.navigate(Screen.MakeAudiobook.createRoute(novelId))
                            },
                            onMakeAudiobookRange = { from, to ->
                                navController.navigate(Screen.MakeAudiobook.createRoute(novelId, from, to))
                            },
                            onOpenAudiobook = if (hasAudiobook) {
                                { detailScope.launch { openExportedAudiobook(detailContext, navController, novelId) } }
                            } else null
                        )

                    }
                }

                // ── Make audiobook ───────────────────────────────────
                composable(
                    route = Screen.MakeAudiobook.route,
                    arguments = listOf(
                        navArgument("novelId") { type = NavType.StringType },
                        navArgument("from") { type = NavType.IntType; defaultValue = 0 },
                        navArgument("to") { type = NavType.IntType; defaultValue = 0 },
                    )
                ) { backStackEntry ->
                    val novelId = backStackEntry.arguments?.getString("novelId")!!
                    val rangeFrom = backStackEntry.arguments?.getInt("from") ?: 0
                    val rangeTo = backStackEntry.arguments?.getInt("to") ?: 0
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val gateway = androidx.compose.runtime.remember(novelId) {
                        com.abhinavxt.novelforge.ui.viewmodel.MakeAudiobookGatewayImpl(ctx, repository, ttsManager)
                    }
                    com.abhinavxt.novelforge.ui.screens.MakeAudiobookScreen(
                        novelId = novelId,
                        gateway = gateway,
                        onBack = { navController.popBackStack() },
                        onViewProgress = {
                            navController.navigate(Screen.AudioExports.route) {
                                popUpTo(Screen.MakeAudiobook.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        },
                        initialRange = com.abhinavxt.novelforge.ui.viewmodel.MakeAudiobookViewModel.rangeOf(rangeFrom, rangeTo),
                    )
                }

                // ── Character Codex ──────────────────────────────────
                composable(
                    route = Screen.Codex.route,
                    arguments = listOf(
                        navArgument("novelId") { type = NavType.StringType },
                        navArgument("name") { type = NavType.StringType; nullable = true; defaultValue = null }
                    )
                ) { backStackEntry ->
                    val novelId = backStackEntry.arguments?.getString("novelId")!!
                    CodexScreen(
                        repository = repository,
                        novelId = novelId,
                        openName = backStackEntry.arguments?.getString("name"),
                        onBackClick = { navController.popBackStack() },
                        onMentionClick = { chapterId, chapterUrl, paragraphIndex ->
                            navController.navigate(
                                Screen.Reader.createRoute(
                                    novelId = novelId,
                                    chapterId = chapterId,
                                    chapterUrl = chapterUrl,
                                    novelUrl = constructNovelUrl(novelId),
                                    targetParagraph = paragraphIndex
                                )
                            )
                        },
                        onGraphClick = {
                            navController.navigate(Screen.CodexGraph.createRoute(novelId))
                        }
                    )
                }

                // ── Character relationship graph ─────────────────────
                composable(
                    route = Screen.CodexGraph.route,
                    arguments = listOf(
                        navArgument("novelId") { type = NavType.StringType }
                    )
                ) { backStackEntry ->
                    val novelId = backStackEntry.arguments?.getString("novelId")!!
                    CodexGraphScreen(
                        repository = repository,
                        novelId = novelId,
                        onBackClick = { navController.popBackStack() },
                        onChapterClick = { chapterId, chapterUrl, paragraphIndex ->
                            navController.navigate(
                                Screen.Reader.createRoute(
                                    novelId = novelId,
                                    chapterId = chapterId,
                                    chapterUrl = chapterUrl,
                                    novelUrl = constructNovelUrl(novelId),
                                    targetParagraph = paragraphIndex
                                )
                            )
                        }
                    )
                }

                composable(
                    route = Screen.Reader.route,
                    arguments = listOf(
                        navArgument("novelId") { type = NavType.StringType },
                        navArgument("chapterId") { type = NavType.StringType },
                        navArgument("chapterUrl") { type = NavType.StringType },
                        navArgument("novelUrl") { type = NavType.StringType },
                        navArgument("targetParagraph") {
                            type = NavType.IntType
                            defaultValue = -1
                        }
                    )
                ) { backStackEntry ->
                    val novelId = backStackEntry.arguments?.getString("novelId")!!
                    val chapterId = backStackEntry.arguments?.getString("chapterId")!!
                    val chapterUrl = Screen.Detail.decodeUrl(
                        backStackEntry.arguments?.getString("chapterUrl")!!
                    )
                    val novelUrl = Screen.Detail.decodeUrl(
                        backStackEntry.arguments?.getString("novelUrl")!!
                    )
                    val targetParagraph = backStackEntry.arguments?.getInt("targetParagraph") ?: -1

                    // Manga books open the page reader; everything else the text reader.
                    val contentType by produceState<String?>(initialValue = null, novelId) {
                        value = runCatching { repository.getContentType(novelId) }.getOrDefault("NOVEL")
                    }
                    when (contentType) {
                        null -> Box(Modifier.fillMaxSize())
                        "MANGA" -> com.abhinavxt.novelforge.ui.screens.MangaReaderScreen(
                            novelId = novelId,
                            chapterId = chapterId,
                            targetPage = targetParagraph,
                            repository = repository,
                            statsTracker = readingStatsTracker,
                            onBackClick = { navController.popBackStack() },
                            downloadManager = downloadManager,
                            onOpenNovel = { id -> navController.navigate(Screen.Detail.createRoute(id, constructNovelUrl(id))) }
                        )
                        else -> ReaderScreen(
                            novelId = novelId,
                            chapterId = chapterId,
                            chapterUrl = chapterUrl,
                            novelUrl = novelUrl,
                            targetParagraph = targetParagraph,
                            repository = repository,
                            ttsManager = ttsManager,
                            pronunciationManager = pronunciationManager,
                            themePreferences = themePreferences,
                            statsTracker = readingStatsTracker,
                            chapterPrefetcher = chapterPrefetcher,
                            onBackClick = { navController.popBackStack() },
                            onOpenCodex = { name -> navController.navigate(Screen.Codex.createRoute(novelId, name)) },
                            onOpenWebView = { url, title ->
                                navController.navigate(Screen.WebView.createRoute(url, title))
                            },
                            onOpenNovel = { id -> navController.navigate(Screen.Detail.createRoute(id, constructNovelUrl(id))) }
                        )
                    }
                }

                // ── Audio screens ────────────────────────────────────────

                composable(Screen.AudioLibrary.route) {
                    val hiddenIds by repository.hiddenNovelIds().collectAsState(initial = null)
                    val shown by com.abhinavxt.novelforge.data.HiddenLibrary.revealed.collectAsState()
                    val library by repository.getLibraryNovels().collectAsState(initial = emptyList())
                    // Until the hidden ids have loaded nothing is offered, so a hidden title never flashes up.
                    val audioLibraryBooks = androidx.compose.runtime.remember(library, hiddenIds, shown) {
                        hiddenIds?.let { h ->
                            com.abhinavxt.novelforge.data.filterHidden(library, { it.id }, h, shown).map { it.id to it.title }
                        } ?: emptyList()
                    }
                    val audioLibraryCovers = androidx.compose.runtime.remember(library) { library.associate { it.id to it.coverUrl } }
                    AudioLibraryScreen(
                        viewModel = audioPlayerViewModel,
                        onNovelClick = { folderName ->
                            navController.navigate(Screen.AudioChapters.createRoute(folderName))
                        },
                        onBookClick = { id -> navController.navigate(Screen.Audiobook.createRoute(id)) },
                        onBackClick = { navController.popBackStack() },
                        libraryBooks = audioLibraryBooks,
                        libraryCovers = audioLibraryCovers,
                        onMakeAudiobook = { id -> navController.navigate(Screen.MakeAudiobook.createRoute(id)) }
                    )
                }

                // The id is a SHA-1 hex from AudiobookRepository.idFor, so it needs no URL encoding.
                composable(
                    route = Screen.Audiobook.route,
                    arguments = listOf(navArgument("id") { type = NavType.StringType })
                ) { backStackEntry ->
                    AudiobookPlayerScreen(
                        viewModel = audioPlayerViewModel,
                        bookId = backStackEntry.arguments?.getString("id")!!,
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Screen.AudioChapters.route,
                    arguments = listOf(
                        navArgument("folderName") { type = NavType.StringType }
                    )
                ) { backStackEntry ->
                    val folderName = URLDecoder.decode(
                        backStackEntry.arguments?.getString("folderName")!!,
                        "UTF-8"
                    )

                    AudioChapterListScreen(
                        viewModel = audioPlayerViewModel,
                        novelFolderName = folderName,
                        onChapterClick = { folder, filePath ->
                            navController.navigate(Screen.AudioPlayer.createRoute(folder, filePath))
                        },
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Screen.AudioPlayer.route,
                    arguments = listOf(
                        navArgument("folderName") { type = NavType.StringType },
                        navArgument("filePath") { type = NavType.StringType }
                    )
                ) { backStackEntry ->
                    val folderName = URLDecoder.decode(
                        backStackEntry.arguments?.getString("folderName")!!,
                        "UTF-8"
                    )
                    val filePath = URLDecoder.decode(
                        backStackEntry.arguments?.getString("filePath")!!,
                        "UTF-8"
                    )

                    AudioPlayerScreen(
                        viewModel = audioPlayerViewModel,
                        novelFolderName = folderName,
                        chapterFilePath = filePath,
                        onBackClick = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Screen.ImportFromUrl.route,
                    arguments = listOf(
                        navArgument("url") { type = NavType.StringType }
                    )
                ) { backStackEntry ->
                    val url = URLDecoder.decode(
                        backStackEntry.arguments?.getString("url") ?: "",
                        "UTF-8"
                    )
                    ImportFromUrlScreen(
                        sharedUrl = url,
                        repository = repository,
                        networkMonitor = networkMonitor,
                        onBackClick = { navController.popBackStack() },
                        onOpenNovel = { novelId, novelUrl ->
                            // Replace the import screen with the detail screen so
                            // the user doesn't see ImportFromUrl again if they hit
                            // back from the reader.
                            navController.navigate(Screen.Detail.createRoute(novelId, novelUrl)) {
                                popUpTo(Screen.ImportFromUrl.route) { inclusive = true }
                            }
                        }
                    )
                }
            }
        }
    }
}