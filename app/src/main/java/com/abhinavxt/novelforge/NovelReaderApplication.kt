package com.abhinavxt.novelforge

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.abhinavxt.novelforge.data.BackupManager
import com.abhinavxt.novelforge.data.ChapterPrefetcher
import com.abhinavxt.novelforge.data.DownloadManager
import com.abhinavxt.novelforge.data.NovelRepository
import com.abhinavxt.novelforge.data.PronunciationManager
import com.abhinavxt.novelforge.data.TextReplacementManager
import com.abhinavxt.novelforge.data.ReadingStatsTracker
import com.abhinavxt.novelforge.data.TTSManager
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.data.UpdateChecker
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.tts.AudioExporter
import com.abhinavxt.novelforge.data.tts.M4BAudiobookBuilder
import com.abhinavxt.novelforge.util.Logger
import com.abhinavxt.novelforge.util.NetworkMonitor
import com.abhinavxt.novelforge.widget.WidgetStateRepository
import com.abhinavxt.novelforge.worker.AutoBackupWorker
import com.abhinavxt.novelforge.worker.UpdateCheckerWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient


/**
 * Volume key events emitted by MainActivity.onKeyDown().
 * The ReaderScreen collects this flow and scrolls/pages accordingly
 * when volumeKeyNavigation is enabled in reader settings.
 */
enum class VolumeKeyEvent {
    UP,   // Volume up pressed — scroll up / previous page
    DOWN  // Volume down pressed — scroll down / next page
}

class NovelReaderApplication : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Database instance - created lazily
    private val database by lazy { AppDatabase.getDatabase(this) }

    // ── Widget cache ────────────────────────────────────────────
    // Owned here so the repository can push updates to it. Lazy so it
    // isn't created unless something touches it; in practice both the
    // repository's callback and the widget itself will, on first read.
    val widgetStateRepository by lazy { WidgetStateRepository(this) }

    // ── Repository ──────────────────────────────────────────────
    // The onProgressSaved callback is the widget integration hook. Every
    // successful saveReadingProgress (or removeFromLibrary) will fire
    // this, which rebuilds the widget cache from the current DB state.
    //
    // Wrapped in a try/catch inside the repository itself so widget-update
    // failures never break chapter reading. The callback itself also
    // handles its own errors internally — we're defensive in both places
    // because widget reliability shouldn't block reading reliability.
    /** Archives imported books and restores them from their files. */
    val bookArchive by lazy {
        com.abhinavxt.novelforge.data.epub.LocalBookArchive(this, database)
    }

    /** Bulk archive and database compaction, outliving any one screen. */
    val libraryStorage by lazy {
        com.abhinavxt.novelforge.data.LibraryStorage(
            archive = bookArchive,
            compactor = com.abhinavxt.novelforge.data.database.DatabaseCompactor(this, database),
            scope = appScope
        )
    }

    /** Imported books' formatting, pictures and contents. */
    val bookFormatting by lazy {
        com.abhinavxt.novelforge.data.epub.BookFormattingStore(this, database)
    }

    val repository: NovelRepository by lazy {
        NovelRepository(
            database = database,
            formatting = bookFormatting,
            mangaBytes = { id ->
                com.abhinavxt.novelforge.data.manga.MangaPaths.sizeOf(
                    com.abhinavxt.novelforge.data.manga.MangaPaths.dirFor(filesDir, id)
                )
            },
            restoreArchived = { novelId ->
                bookArchive.restore(novelId) is
                        com.abhinavxt.novelforge.data.epub.LocalBookArchive.RestoreResult.Restored
            },
            onProgressSaved = { _ ->
                // The param is the novelId that just changed — we don't
                // actually need it here because rebuildFromRepository
                // always reads the most-recent progress from the DB.
                // Kept in the callback signature for future callers that
                // might want to short-circuit when the changed novel
                // isn't the widget's current one.
                widgetStateRepository.rebuildFromRepository(repository)
                // Debounced sync after reading; a no-op unless sync is on.
                com.abhinavxt.novelforge.worker.SyncScheduler.onProgressSaved(this)
            }
        )
    }

    // Download manager - depends on database
    val downloadManager by lazy { DownloadManager(this, database, appScope) }

    val audiobookRepository by lazy {
        com.abhinavxt.novelforge.data.audiobook.AudiobookRepository(database.audiobookDao(), this)
    }

    private val audiobookPlayerLazy = lazy {
        com.abhinavxt.novelforge.data.audiobook.AudiobookPlayer(this, audiobookRepository).also { p ->
            p.serviceHook = { start ->
                val svc = com.abhinavxt.novelforge.data.audiobook.AudiobookPlaybackService
                if (start) svc.start(this) else svc.stop(this)
            }
        }
    }

    val audiobookPlayer get() = audiobookPlayerLazy.value
    /** For the TTS side: pausing a player that was never created must not construct it. */
    val audiobookPlayerIfCreated get() = if (audiobookPlayerLazy.isInitialized()) audiobookPlayerLazy.value else null

    // TTS manager
    private val ttsManagerLazy = lazy { TTSManager(this) }
    val ttsManager get() = ttsManagerLazy.value
    val ttsManagerIfCreated get() = if (ttsManagerLazy.isInitialized()) ttsManagerLazy.value else null

    // Backup manager - depends on repository
    val backupManager by lazy { BackupManager(this, repository, recDao = database.recommendationDao(), savedSearchDao = database.savedSearchDao(), audioExportDao = database.audioExportDao()) }

    // Theme preferences
    val themePreferences by lazy { ThemePreferences(this) }

    // Pronunciation manager
    val pronunciationManager by lazy { PronunciationManager(database.pronunciationDao()) }

    // Text replacement while reading (shown text and TTS)
    val textReplacements by lazy { TextReplacementManager(database.textReplacementDao()) }
    val offlineDictionaries by lazy { com.abhinavxt.novelforge.data.StarDictManager(this) }
    val readerFonts by lazy { com.abhinavxt.novelforge.data.ReaderFontManager(this) }

    // Character voices for multi-speaker TTS models
    val voiceCasting by lazy {
        com.abhinavxt.novelforge.data.tts.VoiceCasting(this, database.codexDao(), database.translationDao())
    }

    // Translation: settings (API keys, kept out of backups) and the chapter translator
    val translationSettings by lazy { com.abhinavxt.novelforge.data.translation.TranslationSettings(this) }
    val translations by lazy {
        com.abhinavxt.novelforge.data.translation.TranslationManager(database.translationDao(), translationSettings)
    }

    // Optional AI helpers (story so far, ask about a character) on the same engine and key
    val readerAssistant by lazy {
        com.abhinavxt.novelforge.data.ai.ReaderAssistant(translationSettings, database.chapterDao(), repository)
    }

    // Reading stats tracker
    val readingStatsTracker by lazy {
        ReadingStatsTracker(database.readingStatDao()).also {
            // The widget shows today's minutes against the daily goal.
            it.onSessionRecorded = { com.abhinavxt.novelforge.widget.WidgetUpdater.requestUpdate(this) }
            it.isPaused = { themePreferences.incognito.value }
        }
    }

    // Chapter pre-fetcher — caches upcoming chapters for instant navigation
    val chapterPrefetcher by lazy { ChapterPrefetcher(repository) }

    // M4B audiobook builder — encodes WAV chapters into chaptered M4B
    val m4bBuilder by lazy { M4BAudiobookBuilder(this) }

    // ── Audio exporter ──────────────────────────────────────────
    // App-scoped, same as m4bBuilder above, and for the same reason: it
    // owns a CoroutineScope that deliberately outlives the ViewModel so
    // exports keep running in the background.
    //
    // It used to be constructed per NovelDetailViewModel, which meant a
    // user who navigated away mid-export got a FRESH exporter on return --
    // showing Idle while the old one was still writing files, with its
    // scope orphaned and its cancel() unreachable. Two exporters could
    // also fight over the shared progress notification (id 2001).
    // One instance = state survives navigation and cancel() always works.
    val audioExporter by lazy { AudioExporter(this, ttsManager) }

    // ── Volume key event bus ────────────────────────────────────
    // MainActivity posts here on volume key press; ReaderScreen collects.
    // SharedFlow with replay=0 means events are only received by active collectors.
    private val _volumeKeyEvents = MutableSharedFlow<VolumeKeyEvent>(extraBufferCapacity = 1)
    val volumeKeyEvents: SharedFlow<VolumeKeyEvent> = _volumeKeyEvents.asSharedFlow()

    val updateChecker by lazy { UpdateChecker(this) }

    val networkMonitor by lazy { NetworkMonitor(this) }

    /** Called by MainActivity.onKeyDown when on the reader screen. */
    fun emitVolumeKey(event: VolumeKeyEvent) {
        _volumeKeyEvents.tryEmit(event)
    }

    override fun onCreate() {
        super.onCreate()

        // First, so everything below can log. Without it Logger stays silent
        // even in debug builds.
        Logger.init(this)

        com.abhinavxt.novelforge.data.tts.export.ExportServices.runnerFactory = { ctx ->
            com.abhinavxt.novelforge.data.tts.export.ExportWiring.productionRunner(
                ctx, repository,
                wifiOnly = { downloadManager.wifiOnly.value },
            )
        }
        com.abhinavxt.novelforge.data.tts.export.ExportServices.memoryGateFactory = { ctx ->
            val am = ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val factory = com.abhinavxt.novelforge.data.tts.export.ExportSynthFactory.forContext(ctx)
            com.abhinavxt.novelforge.data.tts.export.ExportMemoryGate(
                readerPlayingModelId = { ttsManagerIfCreated?.playingSherpaModelId() },
                modelBytes = { factory.modelBytesOf(it) },
                memory = { com.abhinavxt.novelforge.data.tts.export.ExportSynthFactory.deviceMemory(am) },
            )
        }

        // Jobs parked for the network resume as soon as a usable (and, with Wi-Fi-only, unmetered) network appears.
        com.abhinavxt.novelforge.data.tts.export.ExportNetworkWatcher(
            this, appScope,
            com.abhinavxt.novelforge.data.tts.export.AudioExportQueue.get(this),
            wifiOnly = { downloadManager.wifiOnly.value },
        ).start()

        // Audiobook export queue: kick the worker whenever the app comes to the foreground (resumes jobs parked by
        // Android's foreground-service time limit and any left over from a killed process). The job runner
        // (ExportJobRunner) is wired through ExportServices.runnerFactory.
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: android.app.Activity) {
                if (started++ == 0) appScope.launch {
                    try {
                        com.abhinavxt.novelforge.data.tts.export.AudioExportQueue.get(this@NovelReaderApplication).onAppStart()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.e("NovelReaderApp", "Audio export kick failed", e)
                    }
                }
            }
            override fun onActivityStopped(activity: android.app.Activity) { if (started > 0) started-- }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })

        // The Cloudflare solver and the WebView User-Agent need an application context.
        com.abhinavxt.novelforge.data.source.net.WebViewSupport.init(this)

        // Register installed JS source plugins. Reads one small JSON file;
        // the scripts themselves compile on first use.
        com.abhinavxt.novelforge.data.source.plugin.PluginManager.init(this)
        com.abhinavxt.novelforge.data.server.ServerManager.init(this)
        com.abhinavxt.novelforge.data.Onboarding.init(this)

        // Comic page location and shrink setting, before anything reads a page; then resume an interrupted move.
        com.abhinavxt.novelforge.data.manga.ComicStoragePrefs(this).apply(filesDir)
        com.abhinavxt.novelforge.worker.MangaStorageMoveWorker.resumeIfPending(this)

        // Chapters the manga reader fetched are temporary; drop the ones a previous run left behind.
        appScope.launch {
            try {
                com.abhinavxt.novelforge.data.manga.RemoteChapterDownloader(this@NovelReaderApplication).sweepTransient()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("NovelReaderApp", "Temporary chapter sweep failed", e)
            }
        }

        // Library and history covers from plugin sources need the plugin's Referer/User-Agent before anyone
        // browses the source, so rebuild the cover-host map from the stored covers. PluginManager.init may
        // register some plugins later (off-main hash checks), so redo it whenever the set of sources changes;
        // this also drops entries of uninstalled plugins or ones whose site changed.
        appScope.launch {
            com.abhinavxt.novelforge.data.source.SourceManager.revision.collectLatest {
                try {
                    val sites = com.abhinavxt.novelforge.data.source.SourceManager.getAllSources()
                        .filterIsInstance<com.abhinavxt.novelforge.data.source.plugin.JsPluginSource>()
                        .associate { it.name to it.baseUrl }
                    val headers = com.abhinavxt.novelforge.data.source.plugin.PluginCoverHeaders
                    headers.retainSites(sites.values)
                    headers.registerStored(
                        database.novelDao().getRemoteCovers().map { it.source to it.coverUrl }, sites
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e("NovelReaderApplication", "cover host warmup failed", e)
                }
            }
        }

        // Load pronunciation cache so substitutions work immediately
        appScope.launch {
            pronunciationManager.loadCache()
            textReplacements.loadCache()
            offlineDictionaries.loadCache()
            readerFonts.loadCache()
        }

        // Wire pronunciation manager into TTS and backup
        ttsManager.pronunciationManager = pronunciationManager
        ttsManager.textReplacements = textReplacements
        ttsManager.voiceCasting = voiceCasting

        // Export jobs parked for low memory run again once the reader has been quiet for a while.
        val lowMemoryResumer = com.abhinavxt.novelforge.data.tts.export.LowMemoryResumer(appScope) {
            com.abhinavxt.novelforge.data.tts.export.AudioExportQueue.get(this@NovelReaderApplication).resumeLowMemory()
        }
        appScope.launch {
            ttsManager.state.collect { lowMemoryResumer.onPlaying(it == com.abhinavxt.novelforge.data.TTSState.PLAYING) }
        }
        backupManager.pronunciationManager = pronunciationManager
        backupManager.textReplacements = textReplacements
        backupManager.readingStatsTracker = readingStatsTracker

        appScope.launch {
            updateChecker.check(force = false)
        }

        // Restore update checker schedule if it was enabled
        val prefs = getSharedPreferences(UpdateCheckerWorker.PREFS_NAME, MODE_PRIVATE)
        val enabled = prefs.getBoolean(UpdateCheckerWorker.PREF_ENABLED, false)
        if (enabled) {
            val interval = prefs.getLong(UpdateCheckerWorker.PREF_INTERVAL_HOURS, 12)
            UpdateCheckerWorker.schedule(this, true, interval)
        }

        com.abhinavxt.novelforge.worker.ExtensionUpdateWorker.schedule(
            this, com.abhinavxt.novelforge.worker.ExtensionUpdateWorker.isEnabled(this)
        )

        // Restore auto-backup schedule if it was enabled (Phase 7)
        AutoBackupWorker.schedule(this, AutoBackupWorker.isEnabled(this))

        com.abhinavxt.novelforge.worker.LibraryFolderScanWorker.schedule(
            this, com.abhinavxt.novelforge.data.epub.LibraryFolderScan.isAutoScanEnabled(this)
        )

        // Source health check: preload persisted results (off-main) so the
        // source picker has badges immediately, then keep probing daily.
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.abhinavxt.novelforge.data.source.health.SourceHealthStore.load(this@NovelReaderApplication)
        }
        com.abhinavxt.novelforge.worker.SourceHealthWorker.schedule(this, true)
        // Daily recommendations: only after the user's first manual run (applySettings checks).
        appScope.launch { com.abhinavxt.novelforge.data.recs.RecScheduler.applySettings(this@NovelReaderApplication) }

        // Daily saved searches: scheduled only while a watch notifies (applySettings checks).
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.abhinavxt.novelforge.data.discovery.WatchScheduler.applySettings(this@NovelReaderApplication) }

        networkMonitor.start()

        // Sync at app start: once per process, when the first activity starts (not on
        // rotation or return from another screen). Re-arms the periodic work too.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private val first = java.util.concurrent.atomic.AtomicBoolean(true)
            private val tracker = ForegroundTracker()
            override fun onActivityStarted(activity: android.app.Activity) {
                // The started-activity count going 0 -> 1 is the app coming to the foreground.
                val foreground = tracker.onStarted()
                if (first.compareAndSet(true, false)) {
                    com.abhinavxt.novelforge.worker.SyncScheduler.onAppStart(this@NovelReaderApplication)
                } else if (foreground) {
                    com.abhinavxt.novelforge.worker.SyncScheduler.onForeground(this@NovelReaderApplication)
                }
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) = tracker.onStopped(a.isChangingConfigurations)
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })

        // A queue left over from before the app was killed carries on unless it was paused.
        downloadManager.resumeIfPending()

        // Keep the "of the day" widgets fresh across midnight.
        com.abhinavxt.novelforge.widget.MidnightRefreshWorker.schedule(this)

        // ── Widget cache refresh on process start ───────────────
        // Handles the case where the app was killed, the user hadn't
        // opened the reader since, and a new chapter was pulled by the
        // background UpdateCheckerWorker. Without this, the widget
        // could be stale for days until the user next reads something.
        // Cheap: reads one row from Room + one pref write if state
        // actually changed.
        appScope.launch {
            try {
                widgetStateRepository.rebuildFromRepository(repository)
            } catch (e: Exception) {
                Logger.e("NovelReaderApplication", "widget warmup failed", e)
            }
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        ttsManager.shutdown()
        chapterPrefetcher.clear()
    }

    /**
     * Global Coil ImageLoader with Referer header interceptor.
     * Fixes cover loading for sources that reject requests without Referer.
     */
    override fun newImageLoader(): ImageLoader {
        val client = OkHttpClient.Builder()
            // Runs on every hop, redirects included: no server credentials to a host that is not a server.
            .addNetworkInterceptor(com.abhinavxt.novelforge.data.server.ServerRedirectGuard.interceptor())
            .addInterceptor { chain ->
                val request = chain.request()
                // Komga/Kavita covers: auth only for the configured server's own origin.
                val serverHeaders = com.abhinavxt.novelforge.data.server.ServerAuthHeaders
                    .forUrl(request.url.toString())
                val pluginHeaders = serverHeaders ?: com.abhinavxt.novelforge.data.source.plugin.PluginCoverHeaders
                    .headersFor(request.url.toString())
                if (pluginHeaders != null) {
                    chain.proceed(
                        request.newBuilder().apply {
                            pluginHeaders.forEach { (k, v) ->
                                if (k != "Referer" || request.header("Referer") == null) header(k, v)
                            }
                        }.build()
                    )
                } else if (request.header("Referer") == null) {
                    val url = request.url
                    val referer = "${url.scheme}://${url.host}"
                    chain.proceed(
                        request.newBuilder()
                            .header("Referer", referer)
                            .build()
                    )
                } else {
                    chain.proceed(request)
                }
            }
            .addInterceptor(com.abhinavxt.novelforge.data.source.plugin.PluginManager.browserCoverInterceptor())
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(client)
            .crossfade(true)
            .components {
                add(com.abhinavxt.novelforge.ui.components.PageSliceKeyer())
                add(com.abhinavxt.novelforge.ui.components.MangaPageFetcher.Factory())
            }
            .build()
    }
}
/**
 * Counts started activities and says when the app returns to the foreground. A stop caused by a
 * configuration change (rotation) takes the count to 0 for a moment, but the next start is the same
 * activity coming back, not a return from the background.
 */
internal class ForegroundTracker {
    private var started = 0
    private var rotating = false

    /** True when this start is the app coming to the foreground. */
    fun onStarted(): Boolean {
        started++
        val foreground = started == 1 && !rotating
        rotating = false
        return foreground
    }

    fun onStopped(changingConfigurations: Boolean) {
        if (started > 0) started--
        if (changingConfigurations) rotating = true
    }
}
