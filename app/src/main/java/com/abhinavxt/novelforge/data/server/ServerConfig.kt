package com.abhinavxt.novelforge.data.server

import java.net.URI
import java.security.MessageDigest

enum class ServerKind(val idPart: String, val label: String) {
    KOMGA("komga", "Komga"),
    KAVITA("kavita", "Kavita"),
}

/**
 * A user's comic server. The secret (password or API key) is never part of this;
 * it lives in [ServerSecrets]. For Komga an empty [username] means the secret is an API key.
 * Kavita always uses an API key.
 */
data class ServerConfig(
    val id: String,
    val kind: ServerKind,
    val name: String,
    val baseUrl: String,
    val username: String = "",
)

/** Why a server call failed; the message is safe to show and never contains credentials. */
class ServerException(val reason: Reason, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Reason { INSECURE_URL, INVALID_URL, UNAUTHORIZED, NOT_FOUND, SERVER_ERROR, NETWORK, BAD_RESPONSE }
}

const val HTTPS_REQUIRED_MESSAGE = "Server addresses must start with https://. Plain http is not supported."

/** Result of [isAllowedServerUrl]: a null error means the URL is acceptable. */
data class UrlCheck(val error: String?) {
    val ok: Boolean get() = error == null
}

/**
 * The single place that decides which server URLs are accepted. Currently https only;
 * a later "allow http on private hosts" change goes here (see [isPrivateHost]).
 */
fun isAllowedServerUrl(raw: String): UrlCheck {
    val uri = try { URI(raw.trim()) } catch (e: Exception) { return UrlCheck("That is not a valid address.") }
    val scheme = uri.scheme?.lowercase() ?: return UrlCheck("Start the address with https://")
    if (scheme == "http") return UrlCheck(HTTPS_REQUIRED_MESSAGE)
    if (scheme != "https") return UrlCheck("Only https:// addresses are supported.")
    if (uri.host.isNullOrBlank()) return UrlCheck("That is not a valid address.")
    if (uri.userInfo != null) return UrlCheck("Do not put a username or password in the address.")
    return UrlCheck(null)
}

/** Lowercase scheme and host, no query/fragment, no trailing slash. Assumes [isAllowedServerUrl] passed. */
fun normalizeBaseUrl(raw: String): String {
    val uri = URI(raw.trim())
    val port = if (uri.port == -1 || (uri.scheme.lowercase() == "https" && uri.port == 443)) "" else ":${uri.port}"
    val path = (uri.rawPath ?: "").trimEnd('/')
    return "${uri.scheme.lowercase()}://${uri.host.lowercase()}$port$path"
}

/** `srv-<kind>-<first 8 hex of sha1(normalized url)>`; the same URL gives the same id on every device. */
fun serverSourceId(kind: ServerKind, baseUrl: String): String {
    val digest = MessageDigest.getInstance("SHA-1").digest(normalizeBaseUrl(baseUrl).toByteArray(Charsets.UTF_8))
    return "srv-${kind.idPart}-" + digest.joinToString("") { "%02x".format(it) }.take(8)
}

/** scheme://host:port of a URL, used to decide where auth headers may go; null if unparsable. */
fun originOf(url: String): String? = try {
    val u = URI(url)
    val host = u.host?.lowercase()
    val scheme = u.scheme?.lowercase()
    if (host == null || scheme == null) null else {
        val port = if (u.port == -1) (if (scheme == "https") 443 else 80) else u.port
        "$scheme://$host:$port"
    }
} catch (e: Exception) { null }

/**
 * True for hosts on a private network: loopback, RFC1918, link-local, IPv6 ULA/loopback/link-local,
 * and the `.local`, `.lan`, `.home.arpa` suffixes. Not used while only https is accepted.
 */
fun isPrivateHost(host: String): Boolean {
    val h = host.trim().trim('[', ']').lowercase().trimEnd('.')
    if (h.isEmpty()) return false
    if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
    val v4 = h.split(".")
    if (v4.size == 4 && v4.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } }) {
        val n = v4.map { it.toInt() }
        if (n.any { it > 255 }) return false
        return n[0] == 127 || n[0] == 10 || (n[0] == 172 && n[1] in 16..31) ||
            (n[0] == 192 && n[1] == 168) || (n[0] == 169 && n[1] == 254)
    }
    if (h.contains(':')) {
        if (h == "::1") return true
        val word = h.substringBefore(':').toIntOrNull(16) ?: return false
        return (word and 0xfe00) == 0xfc00 || (word and 0xffc0) == 0xfe80
    }
    return false
}
