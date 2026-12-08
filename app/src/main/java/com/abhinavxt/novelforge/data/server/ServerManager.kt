package com.abhinavxt.novelforge.data.server

import android.content.Context
import com.abhinavxt.novelforge.data.source.SourceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Entry point for the Servers UI and start-up: add, test and remove servers, and keep
 * [SourceManager] in step. Removing a server leaves its titles in the library.
 */
object ServerManager {
    private lateinit var store: ServerStore
    private lateinit var secrets: ServerSecrets
    private val _servers = MutableStateFlow<List<ServerConfig>>(emptyList())
    val servers: StateFlow<List<ServerConfig>> = _servers.asStateFlow()

    /** Loads stored servers and registers their sources. Call once from Application.onCreate. */
    fun init(context: Context) {
        store = ServerStore(context)
        secrets = ServerSecrets(context)
        val list = store.load().filter { isAllowedServerUrl(it.baseUrl).ok }
        _servers.value = list
        list.forEach { register(it) }
    }

    /** User-facing problem with these inputs, or null when they are acceptable. */
    fun validate(name: String, url: String, secret: String): String? {
        isAllowedServerUrl(url).error?.let { return it }
        if (name.isBlank()) return "Give the server a name."
        if (secret.isBlank()) return "Enter a password or API key."
        return null
    }

    /** The id a server would get, so an edit dialog can tell whether the id changes (then remove the old one). */
    fun idFor(kind: ServerKind, url: String): String = serverSourceId(kind, url)

    /** Checks the connection without saving anything; returns the server's libraries. Throws [ServerException]. */
    suspend fun testConnection(kind: ServerKind, url: String, username: String, secret: String): List<ServerLibrary> =
        withContext(Dispatchers.IO) {
            isAllowedServerUrl(url).error?.let { throw ServerException(ServerException.Reason.INSECURE_URL, it) }
            val cfg = ServerConfig(
                serverSourceId(kind, url), kind, "Test", normalizeBaseUrl(url),
                if (kind == ServerKind.KAVITA) "" else username.trim(),
            )
            createApi(cfg) { secret }.libraries()
        }

    /** Saves and registers a server (replacing one with the same id). Throws [ServerException] on a rejected URL. */
    fun addServer(kind: ServerKind, name: String, url: String, username: String, secret: String): ServerConfig {
        isAllowedServerUrl(url).error?.let { throw ServerException(ServerException.Reason.INSECURE_URL, it) }
        val cfg = ServerConfig(
            id = serverSourceId(kind, url),
            kind = kind,
            name = name.trim(),
            baseUrl = normalizeBaseUrl(url),
            // Kavita always uses an API key.
            username = if (kind == ServerKind.KAVITA) "" else username.trim(),
        )
        secrets.put(cfg.id, secret)
        _servers.value = _servers.value.filter { it.id != cfg.id } + cfg
        store.save(_servers.value)
        register(cfg)
        return cfg
    }

    fun removeServer(id: String) {
        _servers.value = _servers.value.filter { it.id != id }
        store.save(_servers.value)
        secrets.remove(id)
        SourceManager.unregisterSource(id)
    }

    private fun register(cfg: ServerConfig) {
        SourceManager.registerSource(ServerSource(cfg, createApi(cfg) { secrets.get(cfg.id) }))
        SourceManager.notifySourceChanged(cfg.id)
    }

    internal fun createApi(cfg: ServerConfig, secret: () -> String?): ServerApi = when (cfg.kind) {
        ServerKind.KOMGA -> KomgaApi(cfg.baseUrl, cfg.id, cfg.name, cfg.username, secret)
        ServerKind.KAVITA -> KavitaApi(cfg.baseUrl, cfg.id, cfg.name, secret)
    }
}

/** Auth headers for image requests (covers) that go to a configured server, and only to it. */
object ServerAuthHeaders {
    fun forUrl(url: String): Map<String, String>? {
        val origin = originOf(url) ?: return null
        val source = SourceManager.getAllSources().filterIsInstance<ServerSource>()
            .firstOrNull { originOf(it.baseUrl) == origin } ?: return null
        return try { source.api.authHeaders() } catch (e: Exception) { null }
    }
}

/**
 * Redirect rule for server image requests: credentials may only travel to a configured server's own
 * origin. OkHttp drops Authorization on a cross-host redirect but not X-API-Key, so a network
 * interceptor applies this to every hop, including redirected ones.
 */
object ServerRedirectGuard {
    private val authHeaders = listOf("X-API-Key", "Authorization")

    /** Names of credential headers that must be removed from a request to [url]. */
    fun headersToStrip(url: String, serverOrigins: Set<String>): List<String> =
        if (originOf(url) in serverOrigins) emptyList() else authHeaders

    /** Strips credentials from any request (every hop when installed as a network interceptor) off a server origin. */
    fun interceptor(origins: () -> Set<String> = ::serverOrigins): okhttp3.Interceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        val strip = headersToStrip(request.url.toString(), origins()).filter { request.header(it) != null }
        if (strip.isEmpty()) chain.proceed(request)
        else chain.proceed(request.newBuilder().apply { strip.forEach { removeHeader(it) } }.build())
    }

    fun serverOrigins(): Set<String> = SourceManager.getAllSources().filterIsInstance<ServerSource>()
        .mapNotNull { originOf(it.baseUrl) }.toSet()
}
