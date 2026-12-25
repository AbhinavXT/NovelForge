package com.abhinavxt.novelforge.data.source.plugin

// Source plugins — repositories, install/update/uninstall, persistence.
//
// Layout on disk (app-private, so other apps cannot swap a plugin's code):
//     filesDir/plugins/<pluginId>.js
//     filesDir/plugins/installed.json      [InstalledPlugin, ...]
// Repository URLs live in SharedPreferences.
//
// Repository index format (same fields as LNReader's plugins.json):
//     [ { "id": "...", "name": "...", "site": "https://...", "lang": "en",
//         "version": "1.0.0", "url": "https://.../plugin.js", "iconUrl": "..." } ]
// A relative "url" is resolved against the index URL.
//
// Bundled plugins
// ---------------
// The app ships its first-party sources as plugins in assets/plugins/
// (index.json in the same format, "url" relative to that folder). None is
// installed on a fresh install: they are listed under "Available" and install
// offline. An installed one is updated whenever the app ships a newer version.
// The only automatic install is for a library (restored or synced) that holds
// novels from a bundled source the user never removed; see installForLibrary.
//
// Bundled entries may carry "sourceId": the id of the built-in Kotlin source
// the plugin replaced. The plugin then registers under that id instead of
// "js-<id>" so novels already in users' libraries keep resolving, and may
// return explicit novel/chapter ids in the old format (see JsPluginSource).
// Only ids listed in LEGACY_SOURCES are accepted, and never from a
// downloaded repository.
//
// Most first-party plugins are no longer in the APK and come only from the
// official repository (OFFICIAL_ONLY). They keep their old source ids when
// installed from there, so libraries and restored backups still resolve.

import android.content.Context
import com.abhinavxt.novelforge.data.source.SourceHttp
import com.abhinavxt.novelforge.data.source.SourceManager
import com.abhinavxt.novelforge.util.Logger
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.abhinavxt.novelforge.data.source.net.BrowserCheck
import com.abhinavxt.novelforge.data.source.net.CloudflareInterceptor
import com.abhinavxt.novelforge.data.source.net.USER_AGENT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.net.URI

/** A plugin on disk. Persisted as JSON — keep field names stable. */
data class InstalledPlugin(
    val id: String,
    val name: String,
    val version: String,
    val site: String,
    val lang: String,
    val iconUrl: String?,
    /** Where the script was downloaded from; null when installed from a file. */
    val scriptUrl: String?,
    /** Set for bundled plugins that replaced a built-in source; see LEGACY_SOURCES. */
    val legacySourceId: String? = null,
    /** Index URL it came from, [PluginManager.BUNDLED], or null for a file install. Null in old records. */
    val repo: String? = null,
    /** Lowercase hex SHA-256 of the installed script bytes; null in old records. */
    val sha256: String? = null,
    val nsfw: Boolean = false,
    /** Host API level the plugin declared (null = PLUGIN_API_DEFAULT). */
    val api: Int? = null,
    val installedAt: Long? = null,
) {
    val sourceId: String get() = legacySourceId ?: PluginManager.sourceIdFor(id)

    /** Prefix of novel ids this plugin may hand out explicitly, or null if it may not. */
    val legacyIdPrefix: String? get() = legacySourceId?.let { PluginManager.LEGACY_SOURCES[it] }
}

/** A plugin listed by a repository index. */
data class RepoPlugin(
    val id: String,
    val name: String,
    val version: String,
    val site: String,
    val lang: String,
    val url: String,
    val iconUrl: String?,
    val repo: String,
    val legacySourceId: String? = null,
    val nsfw: Boolean = false,
    /** Host API level the entry needs; null = PLUGIN_API_DEFAULT. */
    val api: Int? = null,
    /** Lowercase hex SHA-256 of the script bytes as served; null when the index gives none. */
    val sha256: String? = null,
) {
    /** Needs a newer app than this one; cannot be installed. */
    val incompatible: Boolean get() = (api ?: PLUGIN_API_DEFAULT) > PLUGIN_API

    /**
     * Nothing trustworthy to verify the download against, and not from the app bundle: no hash in
     * the index, or the index came over plain http (a hash delivered next to the script over the
     * same unauthenticated connection proves nothing).
     */
    val unverified: Boolean get() = repo != PluginManager.BUNDLED &&
        (sha256 == null || !repo.startsWith("https://", ignoreCase = true))
}

/** Result of the last update check. All maps are keyed by plugin id. */
data class UpdateStatus(
    /** Newer version, compatible with this app. Only these are counted. */
    val updates: Map<String, RepoPlugin> = emptyMap(),
    /** Newer version that needs a newer app. */
    val needsNewerApp: Map<String, RepoPlugin> = emptyMap(),
    /** Same version, but the index hash differs from what is installed. */
    val changedUpstream: Map<String, RepoPlugin> = emptyMap(),
    /**
     * Ids in [updates] whose entry comes from the official repository but whose installed copy came
     * from somewhere else (another repo or a file). Never auto-installed; the UI should warn that
     * installing replaces a plugin from another repo.
     */
    val replacesOtherOrigin: Set<String> = emptySet(),
)

/**
 * A third-party plugin that has been downloaded or read but not run, waiting for the
 * user's approval ([PluginManager.confirm]). Nothing in it comes from executing the script.
 */
class PendingInstall internal constructor(
    /** Plugin id from the index entry; null for a file install (it is only known by running the script). */
    val id: String?,
    /** Index entry name, or the file name for a file install. */
    val name: String,
    /** Index entry version; null for a file install. */
    val version: String?,
    /** Repository index URL, or [PluginTrustStore.FILE_ORIGIN]. */
    val origin: String,
    /** SHA-256 of the exact bytes that will be installed. */
    val sha256: String,
    val nsfw: Boolean,
    /** No hash in the index to check the download against (always true for a file). */
    val unverified: Boolean,
    val fileName: String?,
    internal val bytes: ByteArray,
    internal val entry: RepoPlugin?,
)

/** [PluginManager.install] refused to run third-party code without approval; [pending] is what to show the user. */
class ApprovalRequiredException(val pending: PendingInstall) :
    Exception("'${pending.name}' is from ${pending.origin} and needs your approval before it can run")

object PluginManager {

    private const val TAG = "PluginManager"

    /** [untrustedReasons] value: the script on disk no longer matches the hash recorded at install. */
    const val REASON_FILE_CHANGED = "file changed"

    /** [untrustedReasons] value: no approval on record for this plugin and origin. */
    const val REASON_NOT_APPROVED = "not approved"
    private const val PREFS = "source_plugins"
    private const val PREF_REPOS = "repos"
    private const val MAX_SCRIPT_BYTES = 2L * 1024 * 1024
    private const val MAX_INDEX_BYTES = 4L * 1024 * 1024
    private const val PREF_DECLINED = "declined_bundled"
    private const val PREF_TRUST_MIGRATED = "trust_migrated"
    private const val PREF_LAST_AUTO_UPDATE = "last_auto_update"
    private const val PREF_OFFICIAL_IDS = "official_index_ids"
    private const val AUTO_UPDATE_INTERVAL_MS = 12L * 60 * 60 * 1000

    /**
     * The public repository NovelForge's own plugins are published to
     * (github.com/AbhinavXT/NovelForge-plugins). Listed by default and
     * removable like any other repository.
     */
    const val OFFICIAL_REPO = "https://raw.githubusercontent.com/AbhinavXT/NovelForge-plugins/main/index.json"
    private const val ASSET_DIR = "plugins"

    /** RepoPlugin.repo for plugins shipped in the APK. */
    const val BUNDLED = "bundled"

    /**
     * Built-in source ids a bundled plugin may take over, mapped to the
     * prefix of the novel ids that source wrote ("rr_12345" for royalroad).
     * The "q…" sources already used "<sourceId>_<base64url>", which is the
     * plugin default, so their prefix is the source id itself.
     */
    val LEGACY_SOURCES: Map<String, String> = mapOf(
        "royalroad" to "rr",
        "rnf" to "rnf",
        "fwn" to "fwn",
        "lr" to "lr",
        "nfn" to "nfn",
        "pr" to "pr",
        "pt" to "pt",
        "wtr" to "wtr",
    ) + listOf(
        "qanv", "qfmtl", "qgray", "qhir", "qlnt", "qlnw", "qlno", "qmtln", "qnbn",
        "qnful", "qnlig", "qrnb", "qrfn", "qrhv", "qsonic", "qwatt", "qwbox", "qwclick",
    ).associateWith { it }

    /**
     * First-party plugins that used to ship in the APK and are now installed
     * from the official repository only, with the source id each keeps.
     */
    val OFFICIAL_ONLY: Map<String, String> = mapOf(
        "readnovelfull" to "rnf", "freewebnovel" to "fwn", "libread" to "lr", "novelfull-net" to "nfn",
        "pawread" to "pr", "fanmtl" to "qfmtl", "hiraethtranslation" to "qhir", "lightnoveltranslations" to "qlnt",
        "lnori" to "qlno", "mtlnovel" to "qmtln", "nobadnovel" to "qnbn", "novelfull-com" to "qnful",
        "novellight" to "qnlig", "ranobes" to "qrnb", "readfromnet" to "qrfn", "readhive" to "qrhv",
        "sonicmtl" to "qsonic", "wattpad" to "qwatt", "wuxiabox" to "qwbox",
    )

    /**
     * Legacy source ids that SourceManager.constructNovelUrl() parses as
     * "<id>_<slug>". Their plugins must hand out explicit ids, since the
     * default "<id>_<base64url>" would be read back as a slug.
     */
    val HARDCODED_URL_PREFIXES: Set<String> = setOf("rnf", "fwn", "lr", "nfn", "pr", "pt", "wtr")

    private val gson = Gson()
    private val mutex = Mutex()

    private var appContextField: Context? = null
    private val appContext: Context get() = appContextField ?: error("PluginManager.init() was not called")
    private val pluginDir: File get() = File(appContext.filesDir, "plugins")
    private val installedFile: File get() = File(pluginDir, "installed.json")
    private var trustStoreField: PluginTrustStore? = null
    private val trustStore: PluginTrustStore get() = trustStoreField ?: error("PluginManager.init() was not called")

    private val _installed = MutableStateFlow<List<InstalledPlugin>>(emptyList())
    val installed: StateFlow<List<InstalledPlugin>> = _installed.asStateFlow()

    private val _untrusted = MutableStateFlow<List<InstalledPlugin>>(emptyList())

    /** Installed third-party plugins without a valid approval. Not registered as sources and never run; see [trust]. */
    val untrusted: StateFlow<List<InstalledPlugin>> = _untrusted.asStateFlow()

    private val _untrustedReasons = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Why each plugin in [untrusted] is there, keyed by plugin id: [REASON_FILE_CHANGED] or [REASON_NOT_APPROVED]. */
    val untrustedReasons: StateFlow<Map<String, String>> = _untrustedReasons.asStateFlow()

    private val _repos = MutableStateFlow<List<String>>(emptyList())
    val repos: StateFlow<List<String>> = _repos.asStateFlow()

    private val _available = MutableStateFlow<List<RepoPlugin>>(emptyList())
    val available: StateFlow<List<RepoPlugin>> = _available.asStateFlow()

    /** Shared transport for every plugin's fetch(). */
    val http: PluginHttp = PluginHttp { (httpForTests ?: realHttp).execute(it) }

    /** One browser (and view pool) for both page loads and images, so the two share the view cap. */
    private val browserFetcher by lazy { com.abhinavxt.novelforge.data.source.net.AndroidFetcher(appContext) }

    /** Wraps [inner] so pages of "Load through browser" sources can fall back to the browser for images. */
    internal fun browserImageHttp(inner: com.abhinavxt.novelforge.data.manga.ImageHttp): com.abhinavxt.novelforge.data.manga.ImageHttp =
        com.abhinavxt.novelforge.data.manga.BrowserFallbackImageHttp(
            inner,
            browser = { url, max ->
                val parsed = url.toHttpUrlOrNull() ?: throw java.io.IOException("invalid URL: $url")
                browserFetcher.fetchBinary(com.abhinavxt.novelforge.data.source.net.WebViewPluginHttp.originOf(parsed), url, max)
            },
            onChallenged = { host -> CloudflareInterceptor.markChallenged(host) }
        )

    /** Covers for Coil: a cover of a "Load through browser" source falls back to the browser when fetched directly fails. */
    fun browserCoverInterceptor(): okhttp3.Interceptor =
        com.abhinavxt.novelforge.data.manga.BrowserCoverInterceptor(
            isBrowserCover = { url ->
                val referer = PluginCoverHeaders.refererForUrl(url)
                referer != null && SourceManager.getAllSources().any {
                    it is JsPluginSource && PluginCoverHeaders.refererFor(it.plugin.site) == referer && it.browserFetchEnabled()
                }
            },
            browser = { url, max ->
                val parsed = url.toHttpUrlOrNull() ?: throw java.io.IOException("invalid URL: $url")
                browserFetcher.fetchBinary(com.abhinavxt.novelforge.data.source.net.WebViewPluginHttp.originOf(parsed), url, max)
            },
            onChallenged = { host -> CloudflareInterceptor.markChallenged(host) },
            recentlyChallenged = { host -> CloudflareInterceptor.wasChallengedRecently(host) }
        )

    /** Transport behind "Load through browser". */
    private val browserHttp: PluginHttp by lazy {
        com.abhinavxt.novelforge.data.source.net.WebViewPluginHttp(
            browserFetcher,
            onChallenged = { host -> CloudflareInterceptor.markChallenged(host) }
        )
    }

    private val realHttp: PluginHttp by lazy { OkHttpPluginHttp(imageClient) }

    /** The client behind fetch(), also used for manga page images: same retries, timeouts and Cloudflare handling. */
    internal val imageClient: okhttp3.OkHttpClient by lazy {
        SourceHttp.client.newBuilder()
            // Page images carry server auth headers; never let them follow a redirect off the server origin.
            .addNetworkInterceptor(com.abhinavxt.novelforge.data.server.ServerRedirectGuard.interceptor())
            .addInterceptor(CloudflareInterceptor()).build()
    }

    /** Tests only: replaces the transport behind every plugin's fetch(). */
    @androidx.annotation.VisibleForTesting
    internal var httpForTests: PluginHttp? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var bundled: List<RepoPlugin> = emptyList()

    /** Ids listed by the official repository's index the last time it was fetched (persisted across starts). */
    private var officialIndexIds: Set<String> = emptySet()

    /** Entries of the official index from the last successful fetch, by id. Memory only. */
    private var officialEntries: Map<String, RepoPlugin> = emptyMap()

    private var hashCacheField: ScriptHashCache? = null
    private val hashCache: ScriptHashCache get() = hashCacheField ?: error("PluginManager.init() was not called")

    /** Tests only: number of times a script was read and hashed by the start-up / load checks. */
    @androidx.annotation.VisibleForTesting
    internal val hashCountForTests = java.util.concurrent.atomic.AtomicInteger(0)

    /** Tests only: "afterTemp" / "afterInstalled" throws [SimulatedCrash] at that point of an install. */
    @androidx.annotation.VisibleForTesting
    internal var crashPointForTests: String? = null

    /** Tests only: when false, init() hashes on the calling thread even if it is the main thread. */
    @androidx.annotation.VisibleForTesting
    internal var deferHashingFromMain = true

    private var verification: kotlinx.coroutines.Job? = null

    private val _updateStatus = MutableStateFlow(UpdateStatus())
    val updateStatus: StateFlow<UpdateStatus> = _updateStatus.asStateFlow()

    /** Number of compatible updates available (third-party ones included; never auto-installed). Derived from [updateStatus]. */
    val updateCount: StateFlow<Int> = _updateStatus
        .map { it.updates.size }
        .stateIn(CoroutineScope(Dispatchers.Unconfined), SharingStarted.Eagerly, 0)

    private val updateLock = Any()

    /** Tests only: replaces the network. */
    @androidx.annotation.VisibleForTesting
    internal var fetcher: ((url: String, limit: Long) -> ByteArray)? = null

    /**
     * Registers every installed plugin with SourceManager. Synchronous on
     * purpose: it only reads one small JSON file (scripts compile lazily), and
     * doing it before the first screen means a novel from a plugin source can
     * be opened straight away on a cold start.
     */
    fun init(context: Context) {
        if (appContextField != null) return
        appContextField = context.applicationContext
        _repos.value = loadRepos()
        officialIndexIds = prefs().getStringSet(PREF_OFFICIAL_IDS, emptySet()).orEmpty().toSet()
        trustStoreField = PluginTrustStore(File(pluginDir, "trust.json"))
        hashCacheField = ScriptHashCache(File(pluginDir, "script_hashes.json"))
        _installed.value = readInstalled()
        migrateTrust()
        bundled = readBundledIndex()
        syncBundled()
        _available.value = bundled
        // A script is checked against the hash recorded at install before it is registered. The
        // hash of an unchanged file comes from the cache; anything that has to be read and hashed
        // is moved off the main thread, and its source is registered only once the check passes.
        val offMain = !(deferHashingFromMain && isMainThread())
        val deferred = mutableListOf<InstalledPlugin>()
        val sources = mutableListOf<JsPluginSource>()
        for (p in _installed.value.toList()) {
            recoverInterruptedWrite(p)
            val cached = if (p.sha256 == null) null else cachedHash(scriptFile(p))
            when {
                p.sha256 == null -> settle(p, true)?.let { sources += it }
                cached != null -> settle(p, cached == p.sha256)?.let { sources += it }
                // Bundled scripts are small and ship in the APK: register them without delay.
                offMain || p.repo == BUNDLED -> settle(p, hashOnDisk(scriptFile(p)) == p.sha256)?.let { sources += it }
                else -> deferred += p
            }
        }
        recomputeUpdates()
        // Compile scripts in the background so the first search, or the
        // Browse screen reading a plugin's filters, rarely waits for it.
        verification = scope.launch {
            for (p in deferred) {
                val actual = hashOnDisk(scriptFile(p))
                mutex.withLock {
                    if (_installed.value.any { it == p }) {
                        settle(p, actual == p.sha256)?.let { sources += it }
                        recomputeUpdates()
                    }
                }
            }
            sources.toList().forEach { it.warmUp() }
            autoUpdateFirstParty()
        }
    }

    /** Tests only: waits for the background part of init() (hash checks, warm-up, auto-update). */
    @androidx.annotation.VisibleForTesting
    internal suspend fun awaitInitForTests() { verification?.join() }

    private fun isMainThread(): Boolean =
        runCatching { android.os.Looper.getMainLooper()?.thread == Thread.currentThread() }.getOrDefault(false)

    /**
     * Decides what init does with [p] given whether its script matches the recorded hash: registers
     * it, or lists it as untrusted. A bundled plugin that no longer matches is restored from the
     * APK first. Returns the registered source, or null.
     */
    private fun settle(p: InstalledPlugin, hashOk: Boolean): JsPluginSource? {
        var plugin = p
        var ok = hashOk
        if (!ok && p.repo == BUNDLED) {
            restoreBundled(p)?.let { plugin = it; ok = true }
        }
        val reason = when {
            !ok -> {
                Logger.e(TAG, "${p.id}: script on disk does not match its recorded hash; not registering it")
                REASON_FILE_CHANGED
            }
            !isTrusted(plugin) -> REASON_NOT_APPROVED
            else -> null
        }
        if (reason == null) return register(plugin)
        _untrusted.value = _untrusted.value.filter { it.id != p.id } + plugin
        _untrustedReasons.value = _untrustedReasons.value + (p.id to reason)
        return null
    }

    /** Puts a bundled plugin's script back from the APK, if the asset matches what the index/record says. */
    private fun restoreBundled(p: InstalledPlugin): InstalledPlugin? = try {
        val entry = bundled.find { it.id == p.id }
        val expected = entry?.sha256 ?: p.sha256.takeIf { entry != null && entry.version == p.version }
        if (entry == null || expected == null) null
        else {
            val bytes = readAssetBytes(entry.url)
            val actual = sha256Hex(bytes)
            if (actual != expected) {
                Logger.e(TAG, "${p.id}: bundled asset does not match its recorded hash; not restoring")
                null
            } else {
                val restored = p.copy(sha256 = actual)
                writeScript(restored, bytes)
                _installed.value = _installed.value.map { if (it.id == p.id) restored else it }
                writeInstalled()
                Logger.d(TAG, "${p.id}: restored the bundled script")
                restored
            }
        }
    } catch (e: Exception) {
        Logger.e(TAG, "restoring bundled ${p.id} failed: ${e.message}")
        null
    }

    /**
     * An install that was interrupted after installed.json was updated leaves the new script as
     * <name>.js.tmp: finish it. A leftover temp file that is not what installed.json expects is dropped.
     */
    private fun recoverInterruptedWrite(p: InstalledPlugin) {
        val target = scriptFile(p)
        val tmp = File(pluginDir, target.name + ".tmp")
        if (!tmp.exists()) return
        try {
            if (p.sha256 != null && sha256Hex(tmp.readBytes()) == p.sha256 && tmp.renameTo(target)) {
                recordFingerprint(target, p.sha256)
                Logger.d(TAG, "${p.id}: finished an interrupted update")
            } else {
                tmp.delete()
            }
        } catch (e: Exception) {
            Logger.e(TAG, "${p.id}: could not recover ${tmp.name}: ${e.message}")
        }
    }

    /** Hash of [file] from the cache, or null when the file changed (size/mtime) or was never hashed. */
    private fun cachedHash(file: File): String? {
        val fp = hashCache.get(file.name) ?: return null
        return fp.sha256.takeIf { file.exists() && file.length() == fp.size && file.lastModified() == fp.mtime }
    }

    /** Reads and hashes [file], refreshing the cache. Null if it cannot be read. */
    private fun hashOnDisk(file: File): String? = try {
        hashCountForTests.incrementAndGet()
        // Stat first: if the file changes while it is read, the fingerprint is stale and it is hashed again.
        val size = file.length()
        val mtime = file.lastModified()
        val hash = sha256Hex(file.readBytes())
        hashCache.put(file.name, ScriptFingerprint(size, mtime, hash))
        hash
    } catch (e: Exception) {
        null
    }

    private fun recordFingerprint(file: File, sha256: String) {
        runCatching { hashCache.put(file.name, ScriptFingerprint(file.length(), file.lastModified(), sha256)) }
    }

    /** Tests only: forget everything init() set up, so it can run again with another Context. */
    @androidx.annotation.VisibleForTesting
    internal fun resetForTests() {
        _installed.value.forEach { SourceManager.unregisterSource(it.sourceId) }
        _installed.value = emptyList()
        _untrusted.value = emptyList()
        _untrustedReasons.value = emptyMap()
        officialIndexIds = emptySet()
        officialEntries = emptyMap()
        hashCacheField = null
        // A leftover init job must not touch the next test's state (trust store, fetcher).
        verification?.let { kotlinx.coroutines.runBlocking { it.cancelAndJoin() } }
        verification = null
        crashPointForTests = null
        trustStoreField = null
        _available.value = emptyList()
        _repos.value = emptyList()
        bundled = emptyList()
        fetcher = null
        httpForTests = null
        _updateStatus.value = UpdateStatus()
        appContextField = null
    }

    /** Built-in sources never start with "js-" and plugin source ids never contain "_". */
    fun sourceIdFor(pluginId: String): String =
        "js-" + pluginId.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    fun isPluginSourceId(sourceId: String): Boolean = sourceId.startsWith("js-")

    // ── Repositories ────────────────────────────────────────────────────

    fun addRepo(url: String): Result<Unit> {
        val clean = url.trim()
        if (clean.toHttpUrlOrNull() == null) {
            return Result.failure(IllegalArgumentException("Not a valid http(s) URL"))
        }
        if (clean !in _repos.value) {
            _repos.value = _repos.value + clean
            saveRepos()
        }
        return Result.success(Unit)
    }

    fun removeRepo(url: String) {
        _repos.value = _repos.value - url
        _available.value = _available.value.filter { it.repo != url }
        recomputeUpdates()
        saveRepos()
    }

    /** Re-fetches every repository index. Returns one message per repo that failed. */
    suspend fun refreshRepos(): List<String> = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        val all = mutableListOf<RepoPlugin>()
        var officialFetched: List<RepoPlugin>? = null
        for (repo in _repos.value) {
            try {
                val entries = fetchIndex(repo)
                all += entries
                if (repo == OFFICIAL_REPO) officialFetched = entries
            } catch (e: Exception) {
                Logger.e(TAG, "repo $repo failed: ${e.message}")
                errors += "$repo: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        // First-party ids may only come from the bundle or the official
        // repository: anything else listing them would replace a built-in
        // source (and inherit its library ids).
        officialFetched?.let { entries ->
            officialIndexIds = entries.map { it.id }.toSet()
            officialEntries = entries.associateBy { it.id }
            prefs().edit().putStringSet(PREF_OFFICIAL_IDS, officialIndexIds).apply()
        }
        val trusted = all.filter {
            val ok = it.repo == OFFICIAL_REPO || mayOccupyId(it.id, it.repo)
            if (!ok) Logger.e(TAG, "ignoring '${it.id}' from ${it.repo}: that id belongs to a first-party plugin")
            ok
        }
        // Bundled entries first so they win ties; otherwise the highest version wins, and between
        // equal versions the entry from the repo the plugin is installed from.
        val installedRepo = _installed.value.associate { it.id to originOf(it) }
        _available.value = (bundled + trusted)
            .groupBy { it.id }
            .map { (id, entries) ->
                entries.reduce { best, e ->
                    val c = compareVersions(e.version, best.version)
                    if (c > 0 || (c == 0 && e.repo == installedRepo[id] && best.repo != installedRepo[id])) e else best
                }
            }
            .sortedBy { it.name.lowercase() }
        recomputeUpdates()
        errors
    }

    private fun fetchIndex(repo: String): List<RepoPlugin> =
        parseIndex(download(repo, MAX_INDEX_BYTES), repo)

    internal fun parseIndex(body: String, repo: String): List<RepoPlugin> {
        val type = object : TypeToken<List<Map<String, Any?>>>() {}.type
        val entries: List<Map<String, Any?>> = gson.fromJson(body, type)
            ?: throw IOException("index is empty")
        return entries.mapNotNull { e ->
            fun s(k: String) = (e[k] as? String)?.trim()?.ifEmpty { null }
            val id = s("id") ?: return@mapNotNull null
            val url = s("url")?.let { runCatching { URI(repo).resolve(it).toString() }.getOrNull() }
                ?: return@mapNotNull null
            RepoPlugin(
                id = id,
                name = s("name") ?: id,
                version = s("version") ?: "0",
                site = s("site") ?: "",
                lang = s("lang") ?: "en",
                url = url,
                iconUrl = s("iconUrl")?.let { runCatching { URI(repo).resolve(it).toString() }.getOrNull() },
                repo = repo,
                nsfw = e["nsfw"] == true,
                api = (e["api"] as? Number)?.toInt(),
                sha256 = s("sha256")?.lowercase(),
            )
        }
    }

    // ── Install / uninstall ─────────────────────────────────────────────

    private fun isFirstPartyOrigin(repo: String?) = repo == BUNDLED || repo == OFFICIAL_REPO

    /** Origin a plugin counts as having for trust purposes. */
    private fun originOf(plugin: InstalledPlugin): String = plugin.repo ?: PluginTrustStore.FILE_ORIGIN

    /**
     * Whether [plugin] may run: bundled and official-repository plugins always; anything else
     * only with a record for the same origin (and, for a file install, the same script hash).
     */
    private fun isTrusted(plugin: InstalledPlugin): Boolean {
        if (isFirstPartyOrigin(plugin.repo)) return true
        val record = trustStore.get(plugin.id) ?: return false
        if (record.origin != originOf(plugin)) return false
        if (record.origin == PluginTrustStore.FILE_ORIGIN && plugin.sha256 != null && record.sha256 != plugin.sha256) {
            return false
        }
        return true
    }

    private fun setUntrustedRemoved(pluginId: String) {
        _untrusted.value = _untrusted.value.filter { it.id != pluginId }
        _untrustedReasons.value = _untrustedReasons.value - pluginId
    }

    /**
     * Whether a plugin from third-party origin [repo] (null: a file) may hold [id]. Any id that is
     * not first-party, and an id first-party only because the official index lists it, when the
     * user already has it installed from this very repo (so its own updates keep working). Never
     * a different third-party repo or a file, and never an id that ships with the app or is a
     * legacy official-only one.
     */
    private fun mayOccupyId(id: String, repo: String?): Boolean {
        if (id !in firstPartyIds()) return true
        if (repo == null || isFirstPartyOrigin(repo)) return false
        if (bundled.any { it.id == id } || id in OFFICIAL_ONLY) return false
        return _installed.value.any { it.id == id && it.repo == repo }
    }

    /** Refuses a non-first-party entry that claims a first-party plugin's id. */
    private fun checkNotImpersonating(entry: RepoPlugin) {
        if (!isFirstPartyOrigin(entry.repo) && !mayOccupyId(entry.id, entry.repo)) {
            throw PluginException("'${entry.id}' is the id of a built-in source; a plugin from elsewhere can't replace it")
        }
    }

    /**
     * Whether installing [entry] over the current state needs no approval. Call with [mutex] held
     * so the answer is about the state the install will actually change.
     */
    private fun needsNoApproval(entry: RepoPlugin): Boolean {
        if (isFirstPartyOrigin(entry.repo)) return true
        // A same-origin update of an approved plugin, and only when the index lets us verify the bytes
        // (a hash and an https origin: over http the hash could be rewritten along with the script).
        val current = _installed.value.find { it.id == entry.id } ?: return false
        return !entry.unverified && originOf(current) == entry.repo &&
            _untrusted.value.none { it.id == current.id } && isTrusted(current)
    }

    /**
     * Installs from a repository. Bundled and official entries (and a same-origin update of an
     * already approved plugin) install directly. Anything else fails with
     * [ApprovalRequiredException] carrying a [PendingInstall] and runs nothing: show it to the
     * user and call [confirm] if they approve.
     */
    suspend fun install(entry: RepoPlugin): Result<InstalledPlugin> = runCatchingIo {
        checkNotImpersonating(entry)
        val bytes = fetchVerified(entry)
        // Decided inside installScript's lock: the plugin may have been removed during the download.
        installVerified(entry, bytes) {
            if (!needsNoApproval(entry)) throw ApprovalRequiredException(pendingFor(entry, bytes))
        }
    }

    /**
     * Downloads and verifies a third-party entry without running it. Fails for bundled/official
     * entries (use [install]).
     */
    suspend fun prepareInstall(entry: RepoPlugin): Result<PendingInstall> = runCatchingIo {
        if (isFirstPartyOrigin(entry.repo)) throw PluginException("'${entry.name}' is first-party and needs no approval")
        checkNotImpersonating(entry)
        pendingFor(entry, fetchVerified(entry))
    }

    /**
     * Reads a local .js file for installation without running it. Only the file name and hash
     * are known; the plugin's own name is not available until it runs.
     */
    suspend fun prepareFromFile(bytes: ByteArray, fileName: String): Result<PendingInstall> = runCatchingIo {
        if (bytes.size > MAX_SCRIPT_BYTES) throw IOException("Script is larger than 2 MB")
        PendingInstall(
            id = null, name = fileName, version = null, origin = PluginTrustStore.FILE_ORIGIN,
            sha256 = sha256Hex(bytes), nsfw = false, unverified = true, fileName = fileName,
            bytes = bytes, entry = null,
        )
    }

    /**
     * The user approved [pending]: validates the script (this is the first time it runs), records
     * trust, writes it and registers it. On any failure the trust record and files are put back.
     */
    suspend fun confirm(pending: PendingInstall): Result<InstalledPlugin> = runCatchingIo {
        if (sha256Hex(pending.bytes) != pending.sha256) throw PluginException("The script changed after it was prepared")
        val entry = pending.entry
        if (entry != null) {
            installVerified(entry, pending.bytes)
        } else {
            installScript(
                decodeScript(pending.bytes), pending.bytes, scriptUrl = null, expectedId = null, iconUrl = null,
                firstPartyOrigin = false, repo = null, sha256 = pending.sha256, nsfw = false, api = null,
                trustOrigin = PluginTrustStore.FILE_ORIGIN,
            )
        }
    }

    /**
     * Approves an installed plugin that was left unregistered (see [untrusted]) for its current
     * origin and script hash, and registers it.
     */
    suspend fun trust(pluginId: String, expectedOrigin: String? = null): Result<InstalledPlugin> = mutex.withLock {
        runCatchingIo {
            val plugin = _installed.value.find { it.id == pluginId }
                ?: throw PluginException("'$pluginId' is not installed")
            // The user approved a specific origin (repo URL or FILE_ORIGIN); don't trust a different one.
            if (expectedOrigin != null && expectedOrigin != originOf(plugin)) {
                throw PluginException("'${plugin.name}' now comes from a different origin than the one you reviewed")
            }
            val actual = sha256Hex(scriptFile(plugin).readBytes())
            if (plugin.sha256 != null && plugin.sha256 != actual) {
                throw PluginException("'${plugin.name}' has changed on disk since it was installed")
            }
            trustStore.put(plugin.id, TrustRecord(originOf(plugin), plugin.sha256 ?: actual, System.currentTimeMillis()))
            recordFingerprint(scriptFile(plugin), actual)
            setUntrustedRemoved(pluginId)
            register(plugin)
            recomputeUpdates()
            plugin
        }
    }

    private fun fetchVerified(entry: RepoPlugin): ByteArray {
        if (entry.incompatible) {
            throw PluginException("'${entry.name}' needs a newer version of NovelForge")
        }
        val bytes = if (entry.repo == BUNDLED) readAssetBytes(entry.url) else downloadBytes(entry.url, MAX_SCRIPT_BYTES)
        if (entry.sha256 != null && entry.sha256 != sha256Hex(bytes)) {
            throw PluginException("'${entry.name}' failed verification: the download does not match the repository's checksum")
        }
        if (entry.sha256 == null && entry.repo == OFFICIAL_REPO) {
            Logger.d(TAG, "${entry.id}: official index gives no sha256")
        }
        return bytes
    }

    private fun pendingFor(entry: RepoPlugin, bytes: ByteArray) = PendingInstall(
        id = entry.id, name = entry.name, version = entry.version, origin = entry.repo,
        sha256 = sha256Hex(bytes), nsfw = entry.nsfw, unverified = entry.unverified, fileName = null,
        bytes = bytes, entry = entry,
    )

    private suspend fun installVerified(
        entry: RepoPlugin,
        bytes: ByteArray,
        approvalCheck: (() -> Unit)? = null,
    ): InstalledPlugin {
        val plugin = installScript(
            decodeScript(bytes),
            bytes,
            scriptUrl = entry.url.takeIf { entry.repo != BUNDLED },
            expectedId = entry.id,
            iconUrl = entry.iconUrl,
            firstPartyOrigin = isFirstPartyOrigin(entry.repo),
            repo = entry.repo,
            sha256 = sha256Hex(bytes),
            nsfw = entry.nsfw,
            api = entry.api,
            trustOrigin = entry.repo.takeUnless { isFirstPartyOrigin(it) },
            approvalCheck = approvalCheck,
        )
        setDeclined(entry.id, false)
        return plugin
    }

    suspend fun uninstall(pluginId: String): Result<Unit> = mutex.withLock {
        runCatchingIo {
            val plugin = _installed.value.find { it.id == pluginId } ?: return@runCatchingIo
            SourceManager.unregisterSource(plugin.sourceId)
            // Don't quietly reinstall a bundled plugin the user removed.
            if (bundled.any { it.id == pluginId }) setDeclined(pluginId, true)
            scriptFile(plugin).delete()
            hashCache.remove(scriptFile(plugin).name)
            _installed.value = _installed.value.filter { it.id != pluginId }
            setUntrustedRemoved(pluginId)
            trustStore.remove(pluginId)
            writeInstalled()
            recomputeUpdates()
        }
    }

    /** Compatible repository entries newer than the installed copy, keyed by plugin id. */
    fun updatesAvailable(): Map<String, RepoPlugin> = _updateStatus.value.updates

    private fun recomputeUpdates() = synchronized(updateLock) {
        val byId = _available.value.associateBy { it.id }
        val updates = linkedMapOf<String, RepoPlugin>()
        val newer = linkedMapOf<String, RepoPlugin>()
        val changed = linkedMapOf<String, RepoPlugin>()
        val replaces = linkedSetOf<String>()
        val notRunning = _untrusted.value.mapTo(HashSet()) { it.id }
        for (p in _installed.value) {
            // Not approved (or changed on disk): not a source the user is running, so nothing to update or announce.
            if (p.id in notRunning) continue
            val remote = byId[p.id] ?: continue
            val cmp = compareVersions(remote.version, p.version)
            when {
                cmp > 0 -> if (remote.incompatible) newer[p.id] = remote else {
                    updates[p.id] = remote
                    if (remote.repo == OFFICIAL_REPO && !isFirstPartyOrigin(p.repo)) replaces += p.id
                }
                cmp == 0 && !remote.incompatible && remote.sha256 != null && remote.repo == originOf(p) &&
                    p.sha256 != null && remote.sha256 != p.sha256 -> changed[p.id] = remote
            }
        }
        _updateStatus.value = UpdateStatus(updates, newer, changed, replaces)
    }

    /**
     * Refreshes every repository index and recomputes [updateStatus] / [updateCount].
     * With [autoUpdateFirstParty], plugins whose installed origin is bundled or the official
     * repository are updated from the official repository. A plugin installed from anywhere else
     * is never replaced here, even when the official index lists its id (see
     * [UpdateStatus.replacesOtherOrigin]), and neither are third-party or "changed upstream" entries.
     * Whenever the official index was fetched, first-party plugins whose script changed on disk
     * are re-downloaded from it and verified against its checksum.
     */
    suspend fun checkUpdates(autoUpdateFirstParty: Boolean) {
        val errors = refreshRepos()
        // Offline, or the repository is down: try again later.
        if (OFFICIAL_REPO !in _repos.value || errors.any { it.startsWith(OFFICIAL_REPO) }) return
        restoreOfficial()
        if (!autoUpdateFirstParty) return
        prefs().edit().putLong(PREF_LAST_AUTO_UPDATE, System.currentTimeMillis()).apply()
        for ((id, remote) in updatesAvailable()) {
            val current = _installed.value.find { it.id == id } ?: continue
            if (!isFirstPartyOrigin(current.repo) || remote.repo != OFFICIAL_REPO) continue
            install(remote)
                .onSuccess { Logger.d(TAG, "auto-updated $id to ${it.version}") }
                .onFailure { Logger.e(TAG, "auto-update of $id failed: ${it.message}") }
        }
    }

    /** Re-downloads official plugins left unregistered as "file changed"; only with a checksum in the index to verify against. */
    private suspend fun restoreOfficial() {
        for ((id, reason) in _untrustedReasons.value) {
            if (reason != REASON_FILE_CHANGED) continue
            val current = _installed.value.find { it.id == id } ?: continue
            if (current.repo != OFFICIAL_REPO) continue
            val entry = officialEntries[id]
            if (entry == null || entry.sha256 == null) {
                Logger.e(TAG, "$id: changed on disk, and the official index has no checksum to restore it from")
                continue
            }
            install(entry)
                .onSuccess { Logger.d(TAG, "restored $id from the official repository") }
                .onFailure { Logger.e(TAG, "restoring $id failed: ${it.message}") }
        }
    }

    private suspend fun installScript(
        script: String,
        bytes: ByteArray,
        scriptUrl: String?,
        expectedId: String?,
        iconUrl: String?,
        /** From the bundle or the official repository: may use a built-in source's id. */
        firstPartyOrigin: Boolean,
        repo: String?,
        sha256: String,
        nsfw: Boolean,
        api: Int?,
        /** Origin to record trust for once the script validates; null for first-party installs. */
        trustOrigin: String?,
        /** Runs first, with the lock held and before the script is evaluated; throws to refuse. */
        approvalCheck: (() -> Unit)? = null,
    ): InstalledPlugin = mutex.withLock {
        approvalCheck?.invoke()
        // Evaluating it is the validation: syntax, exports, required functions.
        val info = JsPlugin.load(script, "plugin.js", http).info
        if (expectedId != null && info.id != expectedId) {
            throw PluginException("Script declares id '${info.id}', repository says '$expectedId'")
        }
        if (!firstPartyOrigin && !mayOccupyId(info.id, repo)) {
            throw PluginException("'${info.id}' is the id of a built-in source; a plugin from elsewhere can't replace it")
        }
        if (sourceIdFor(info.id) == "js-") throw PluginException("Plugin id '${info.id}' has no letters or digits")
        val legacy = if (firstPartyOrigin) legacySourceIdFor(info.id) else null
        val sourceId = legacy ?: sourceIdFor(info.id)
        val clash = _installed.value.find { it.sourceId == sourceId && it.id != info.id }
        if (clash != null) {
            throw PluginException("Plugin id '${info.id}' collides with installed plugin '${clash.id}'")
        }

        val plugin = InstalledPlugin(
            id = info.id,
            name = info.name,
            version = info.version,
            site = info.site,
            lang = info.lang,
            iconUrl = iconUrl ?: info.icon,
            scriptUrl = scriptUrl,
            // An update keeps the id it replaced; only the bundle can grant one.
            legacySourceId = legacy,
            repo = repo,
            sha256 = sha256,
            nsfw = nsfw,
            api = api,
            installedAt = System.currentTimeMillis(),
        )
        val previousTrust = trustStore.get(info.id)
        val previousInstalled = _installed.value
        val previous = previousInstalled.find { it.id == info.id }
        val target = scriptFile(plugin)
        var tmp: File? = null
        try {
            if (trustOrigin != null) {
                trustStore.put(info.id, TrustRecord(trustOrigin, sha256, System.currentTimeMillis()))
            } else if (previousTrust != null) {
                // First-party now: a record from the origin it replaced would be stale.
                trustStore.remove(info.id)
            }
            // Temp file first, then installed.json, then the rename: a crash in between never
            // leaves a valid script that installed.json disagrees with (see recoverInterruptedWrite).
            tmp = writeScriptTemp(plugin, bytes)
            if (crashPointForTests == "afterTemp") throw SimulatedCrash()
            _installed.value = _installed.value.filter { it.id != info.id } + plugin
            writeInstalled()
            if (crashPointForTests == "afterInstalled") throw SimulatedCrash()
            commitScript(tmp, target, sha256)
        } catch (e: Exception) {
            // Put everything back as it was.
            trustStore.restore(info.id, previousTrust)
            _installed.value = previousInstalled
            tmp?.delete()
            runCatching { writeInstalled() }
            throw e
        }
        // A different source id (the official plugin took a legacy id): retire the old registration and file.
        if (previous != null && previous.sourceId != plugin.sourceId) {
            SourceManager.unregisterSource(previous.sourceId)
            scriptFile(previous).delete()
            hashCache.remove(scriptFile(previous).name)
        }
        setUntrustedRemoved(info.id)
        register(plugin)
        recomputeUpdates()
        plugin
    }

    private fun register(plugin: InstalledPlugin): JsPluginSource =
        JsPluginSource(plugin, scriptFile(plugin), http, prefStore = sharedPreferencesStore(appContext, plugin.sourceId), browserHttp = { browserHttp })
            .also { SourceManager.registerSource(it) }

    /**
     * Named after the source id the plugin registers under, so two
     * plugins can only share a file if they would share a source, which
     * the clash check prevents. ("royalroad.js" for the bundled Royal Road,
     * "js-<id>.js" for everything else; both are filesystem-safe.)
     */
    private fun scriptFile(plugin: InstalledPlugin) = File(pluginDir, plugin.sourceId + ".js")

    /** Writes a plugin's script atomically (temp file, then rename). */
    private fun writeScript(plugin: InstalledPlugin, bytes: ByteArray) {
        commitScript(writeScriptTemp(plugin, bytes), scriptFile(plugin), sha256Hex(bytes))
    }

    private fun writeScriptTemp(plugin: InstalledPlugin, bytes: ByteArray): File {
        pluginDir.mkdirs()
        val tmp = File(pluginDir, scriptFile(plugin).name + ".tmp")
        tmp.writeBytes(bytes)
        return tmp
    }

    private fun commitScript(tmp: File, target: File, sha256: String) {
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("Could not write ${target.name}")
        }
        recordFingerprint(target, sha256)
    }

    /**
     * Ids only first-party origins may supply: bundled, the old built-ins, anything installed from
     * the official repository, and anything its index lists.
     */
    private fun firstPartyIds(): Set<String> =
        bundled.map { it.id }.toSet() + OFFICIAL_ONLY.keys + officialIndexIds +
            _installed.value.filter { it.repo == OFFICIAL_REPO }.map { it.id }

    private fun legacySourceIdFor(pluginId: String): String? =
        bundled.find { it.id == pluginId }?.legacySourceId
            ?: _installed.value.find { it.id == pluginId }?.legacySourceId
            ?: OFFICIAL_ONLY[pluginId]

    /**
     * Keeps NovelForge's own plugins current between app releases: at most
     * every 12 hours, checks for updates and installs newer first-party ones.
     */
    private suspend fun autoUpdateFirstParty() {
        if (OFFICIAL_REPO !in _repos.value) return
        val now = System.currentTimeMillis()
        val last = prefs().getLong(PREF_LAST_AUTO_UPDATE, 0L)
        if (now - last in 0 until AUTO_UPDATE_INTERVAL_MS) return
        checkUpdates(autoUpdateFirstParty = true)
    }

    // ── Bundled plugins ─────────────────────────────────────────────────

    private fun readAssetBytes(name: String): ByteArray =
        appContext.assets.open("$ASSET_DIR/$name").use { it.readBytes() }

    private fun readAsset(name: String): String = readAssetBytes(name).toString(Charsets.UTF_8)

    private fun readBundledIndex(): List<RepoPlugin> = try {
        val type = object : TypeToken<List<Map<String, Any?>>>() {}.type
        gson.fromJson<List<Map<String, Any?>>>(readAsset("index.json"), type).orEmpty().mapNotNull { e ->
            fun s(k: String) = (e[k] as? String)?.trim()?.ifEmpty { null }
            val id = s("id") ?: return@mapNotNull null
            val legacy = s("sourceId")
            if (legacy != null && legacy !in LEGACY_SOURCES) {
                Logger.e(TAG, "bundled plugin $id claims unknown sourceId $legacy; ignored")
                return@mapNotNull null
            }
            RepoPlugin(
                id = id,
                name = s("name") ?: id,
                version = s("version") ?: "0",
                site = s("site") ?: "",
                lang = s("lang") ?: "en",
                url = s("url") ?: return@mapNotNull null,
                iconUrl = s("iconUrl"),
                repo = BUNDLED,
                legacySourceId = legacy,
                nsfw = e["nsfw"] == true,
                api = (e["api"] as? Number)?.toInt(),
                sha256 = s("sha256")?.lowercase(),
            )
        }
    } catch (e: Exception) {
        Logger.e(TAG, "bundled index unreadable: ${e.message}")
        emptyList()
    }

    /**
     * Updates installed bundled plugins that are older than the bundled copy.
     * Never installs one that isn't installed. Trusts the bundled index for
     * metadata instead of evaluating each script at startup; BundledPluginsTest
     * checks that the two agree.
     */
    private fun syncBundled() {
        var changed = false
        for (entry in bundled) {
            val current = _installed.value.find { it.id == entry.id } ?: continue
            if (compareVersions(entry.version, current.version) <= 0) continue
            if (writeBundled(entry) != null) changed = true
        }
        if (changed) writeInstalled()
    }

    /** Copies [entry] out of the APK and records it; the caller saves installed.json. Null if it failed. */
    private fun writeBundled(entry: RepoPlugin): InstalledPlugin? = try {
        val bytes = readAssetBytes(entry.url)
        val plugin = InstalledPlugin(
            id = entry.id,
            name = entry.name,
            version = entry.version,
            site = entry.site,
            lang = entry.lang,
            iconUrl = entry.iconUrl,
            scriptUrl = null,
            legacySourceId = entry.legacySourceId,
            repo = BUNDLED,
            sha256 = sha256Hex(bytes),
            nsfw = entry.nsfw,
            api = entry.api,
            installedAt = System.currentTimeMillis(),
        )
        writeScript(plugin, bytes)
        _installed.value = _installed.value.filter { it.id != entry.id } + plugin
        plugin
    } catch (e: Exception) {
        Logger.e(TAG, "bundled plugin ${entry.id} failed to install: ${e.message}")
        null
    }

    /**
     * Installs the bundled plugins that library novels came from, so a restored or synced library
     * keeps its sources. [novelIdPrefixes] are the parts of the novel ids before the first "_".
     * Skips plugins that are already installed or that the user removed. No-op before [init].
     */
    suspend fun installForLibrary(novelIdPrefixes: Collection<String>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (appContextField == null) return@withLock
            val declined = declinedIds()
            val added = bundled.filter { entry ->
                val sourceId = entry.legacySourceId ?: sourceIdFor(entry.id)
                (LEGACY_SOURCES[sourceId] ?: sourceId) in novelIdPrefixes &&
                    entry.id !in declined &&
                    _installed.value.none { it.id == entry.id || it.sourceId == sourceId }
            }.mapNotNull { writeBundled(it) }
            if (added.isEmpty()) return@withLock
            writeInstalled()
            added.forEach { register(it) }
            recomputeUpdates()
        }
    }

    /**
     * One-time, on the first start after trust was introduced: approves every third-party plugin
     * already installed so users' sources don't vanish. The origin is the plugin's stored repo,
     * else the repository whose index folder its script URL lives in, else "file".
     */
    private fun migrateTrust() {
        if (prefs().getBoolean(PREF_TRUST_MIGRATED, false)) return
        try {
            val now = System.currentTimeMillis()
            var repoFixed = false
            _installed.value = _installed.value.map { p ->
                if (isFirstPartyOrigin(p.repo) || trustStore.get(p.id) != null) return@map p
                val origin = p.repo ?: repoForScriptUrl(p.scriptUrl)
                var fixed = if (p.repo == null && origin != null) { repoFixed = true; p.copy(repo = origin) } else p
                // Official plugins are trusted implicitly: nothing to record.
                if (!isFirstPartyOrigin(fixed.repo)) {
                    val file = scriptFile(fixed)
                    val hash = fixed.sha256 ?: if (file.exists()) sha256Hex(file.readBytes()) else null
                    trustStore.put(fixed.id, TrustRecord(origin ?: PluginTrustStore.FILE_ORIGIN, hash, now))
                    // Also keep it on the plugin, so the load-time and start-up checks apply from now on.
                    if (fixed.sha256 == null && hash != null) { fixed = fixed.copy(sha256 = hash); repoFixed = true }
                }
                fixed
            }
            if (repoFixed) writeInstalled()
            prefs().edit().putBoolean(PREF_TRUST_MIGRATED, true).apply()
        } catch (e: Exception) {
            // Not marked done: it will be retried next start. Plugins stay unregistered meanwhile.
            Logger.e(TAG, "trust migration failed: ${e.message}")
        }
    }

    private fun repoForScriptUrl(scriptUrl: String?): String? {
        if (scriptUrl == null) return null
        return _repos.value.firstOrNull { repo ->
            val dir = runCatching { URI(repo).resolve(".").toString() }.getOrNull() ?: return@firstOrNull false
            scriptUrl.startsWith(dir)
        }
    }

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun declinedIds(): Set<String> = prefs().getStringSet(PREF_DECLINED, emptySet()).orEmpty()

    private fun setDeclined(pluginId: String, declined: Boolean) {
        val current = declinedIds()
        val updated = if (declined) current + pluginId else current - pluginId
        if (updated != current) prefs().edit().putStringSet(PREF_DECLINED, updated).apply()
    }

    // ── Persistence ─────────────────────────────────────────────────────

    private fun readInstalled(): List<InstalledPlugin> = try {
        if (!installedFile.exists()) emptyList()
        else {
            val type = object : TypeToken<List<InstalledPlugin>>() {}.type
            gson.fromJson<List<InstalledPlugin>>(installedFile.readText(), type).orEmpty()
                .filter { scriptFile(it).exists() }
        }
    } catch (e: Exception) {
        Logger.e(TAG, "installed.json unreadable: ${e.message}")
        emptyList()
    }

    private fun writeInstalled() {
        pluginDir.mkdirs()
        val tmp = File(pluginDir, "installed.json.tmp")
        tmp.writeText(gson.toJson(_installed.value))
        if (!tmp.renameTo(installedFile)) throw IOException("Could not write installed.json")
    }

    private fun loadRepos(): List<String> {
        // Never saved: the official repository. Once the user edits the list
        // (even to remove it), their list is used.
        val raw = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_REPOS, null)
            ?: return listOf(OFFICIAL_REPO)
        return runCatching {
            gson.fromJson<List<String>>(raw, object : TypeToken<List<String>>() {}.type).orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun saveRepos() {
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(PREF_REPOS, gson.toJson(_repos.value)).apply()
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    private suspend fun <T> runCatchingIo(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "install failed: ${e.message}")
            Result.failure(e)
        }
    }

    private fun download(url: String, limit: Long): String = decodeScript(downloadBytes(url, limit))

    private fun downloadBytes(url: String, limit: Long): ByteArray {
        fetcher?.let { return it(url, limit) }
        val request = Request.Builder().url(url).header("User-Agent", DEFAULT_USER_AGENT).build()
        SourceHttp.client.newCall(request).execute().use { response ->
            requireNoDowngrade(url, response.request.url)
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val source = (response.body ?: throw IOException("empty response")).source()
            if (source.request(limit + 1)) throw IOException("response larger than ${limit / 1024 / 1024} MB")
            return source.readByteArray()
        }
    }

    /**
     * A repo or script fetched from an https address that ended up on plain http (a redirect) was
     * never authenticated, yet would count as verified. Plain-http addresses stay allowed.
     */
    internal fun requireNoDowngrade(requested: String, finalUrl: okhttp3.HttpUrl) {
        if (requested.startsWith("https://", ignoreCase = true) && !finalUrl.isHttps) {
            throw IOException("redirected from https to plain http; refusing it")
        }
    }

    /** UTF-8 decode that drops a leading BOM; hashes are always taken over the raw bytes. */
    internal fun decodeScript(bytes: ByteArray): String = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Numeric, dot-separated comparison; non-numeric parts compare as 0. */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}

internal const val DEFAULT_USER_AGENT = USER_AGENT

private fun readLimited(body: okhttp3.ResponseBody, limit: Long): String {
    val source = body.source()
    if (source.request(limit + 1)) throw IOException("response larger than ${limit / 1024 / 1024} MB")
    return body.string()
}

/**
 * fetch() for plugins, on the shared source client (retries, timeouts,
 * pooling) plus CloudflareInterceptor: when a response is a Cloudflare
 * challenge, a hidden WebView solves it and the request is replayed.
 *
 * The call is enqueued and awaited rather than executed on the plugin's
 * thread: a blocking socket read ignores Thread.interrupt(), so a cancelled
 * search would otherwise keep its thread until the read timed out (30 s, per
 * retry). Interrupting the wait cancels the call. Plugin calls get their own
 * dispatcher so they never queue behind cover and page image loads.
 */
private class OkHttpPluginHttp(client: okhttp3.OkHttpClient) : PluginHttp {

    private val client: okhttp3.OkHttpClient = client.newBuilder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 8 })
        .build()

    override fun execute(request: PluginRequest): PluginResponse {
        val url = request.url.toHttpUrlOrNull() ?: throw IOException("invalid URL: ${request.url}")
        val builder = Request.Builder().url(url)
        request.headers.forEach { (k, v) -> builder.header(k, v) }
        if (request.headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            builder.header("User-Agent", DEFAULT_USER_AGENT)
        }
        BrowserCheck.current()?.let { builder.tag(BrowserCheck.Probe::class.java, it) }

        val method = request.method
        val body = if (method == "GET" || method == "HEAD") null else {
            val type = request.headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
                ?.toMediaTypeOrNull()
            (request.body ?: "").toRequestBody(type)
        }
        builder.method(method, body)

        val call = client.newCall(builder.build())
        val done = CountDownLatch(1)
        var result: PluginResponse? = null
        var failure: IOException? = null
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                failure = e
                done.countDown()
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                try {
                    response.use { result = toPluginResponse(it) }
                } catch (e: IOException) {
                    failure = e
                } catch (e: RuntimeException) {
                    failure = IOException(e.message ?: e.javaClass.simpleName, e)
                } finally {
                    done.countDown()
                }
            }
        })
        try {
            done.await()
        } catch (e: InterruptedException) {
            call.cancel()
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Canceled")
        }
        // The latch's countDown/await pair publishes result and failure to this thread.
        failure?.let { throw it }
        return result ?: throw IOException("no response")
    }

    private fun toPluginResponse(response: okhttp3.Response): PluginResponse {
        val text = response.body?.let { readLimited(it, MAX_BODY_BYTES) } ?: ""
        return PluginResponse(
            status = response.code,
            url = response.request.url.toString(),
            body = text,
            headers = response.headers.names().associate { name ->
                name.lowercase() to response.headers.values(name).joinToString(", ")
            },
        )
    }

    private companion object {
        const val MAX_BODY_BYTES = 10L * 1024 * 1024
    }
}

/** Tests only: stands in for the process dying; an Error so no rollback code runs. */
internal class SimulatedCrash : Error("simulated crash")
