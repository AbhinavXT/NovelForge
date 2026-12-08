package com.abhinavxt.novelforge.data.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerConfigTest {

    @Test fun httpsAccepted() {
        assertTrue(isAllowedServerUrl("https://comics.example.org").ok)
        assertTrue(isAllowedServerUrl("  https://comics.example.org:8443/komga/ ").ok)
    }

    @Test fun httpRejectedEvenOnPrivateHosts() {
        assertEquals(HTTPS_REQUIRED_MESSAGE, isAllowedServerUrl("http://192.168.1.5:25600").error)
        assertEquals(HTTPS_REQUIRED_MESSAGE, isAllowedServerUrl("HTTP://example.org").error)
    }

    @Test fun otherInputsRejected() {
        assertFalse(isAllowedServerUrl("").ok)
        assertFalse(isAllowedServerUrl("example.org").ok)
        assertFalse(isAllowedServerUrl("ftp://example.org").ok)
        assertFalse(isAllowedServerUrl("https://").ok)
        assertFalse(isAllowedServerUrl("https://user:pw@example.org").ok)
        assertFalse(isAllowedServerUrl("https://exa mple.org").ok)
    }

    @Test fun normalize() {
        assertEquals("https://example.org", normalizeBaseUrl("HTTPS://Example.ORG/"))
        assertEquals("https://example.org", normalizeBaseUrl("https://example.org:443"))
        assertEquals("https://example.org:8443/komga", normalizeBaseUrl("https://example.org:8443/komga///"))
        assertEquals("https://example.org", normalizeBaseUrl("https://example.org?x=1#f"))
    }

    @Test fun sourceIdStableAndDistinct() {
        val a = serverSourceId(ServerKind.KOMGA, "https://Example.org/")
        assertEquals(a, serverSourceId(ServerKind.KOMGA, "https://example.org"))
        assertTrue(Regex("srv-komga-[0-9a-f]{8}").matches(a))
        assertNotEquals(a, serverSourceId(ServerKind.KAVITA, "https://example.org"))
        assertNotEquals(a, serverSourceId(ServerKind.KOMGA, "https://other.org"))
        assertFalse(a.contains("_")) // novel ids split on the first underscore
    }

    @Test fun originMatching() {
        assertEquals("https://example.org:443", originOf("https://example.org/a/b"))
        assertEquals(originOf("https://example.org/x"), originOf("https://EXAMPLE.org:443/y"))
        assertNotEquals(originOf("https://example.org/x"), originOf("https://cdn.example.org/x"))
        assertNotEquals(originOf("https://example.org/x"), originOf("https://example.org:8443/x"))
        assertNull(originOf("not a url"))
    }

    @Test fun privateHosts() {
        listOf("127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.0.10", "169.254.1.1",
            "::1", "[::1]", "fd00::1", "fc00::5", "fe80::1", "nas.local", "box.lan", "x.home.arpa", "localhost")
            .forEach { assertTrue(it, isPrivateHost(it)) }
        listOf("8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.0.1", "example.org", "2001:db8::1",
            "300.1.1.1", "", "locall.com", "10.0.0")
            .forEach { assertFalse(it, isPrivateHost(it)) }
    }

    @Test fun storeRoundTripHasNoSecretField() {
        val list = listOf(
            ServerConfig("srv-komga-1", ServerKind.KOMGA, "Home", "https://a.example", "bob"),
            ServerConfig("srv-kavita-2", ServerKind.KAVITA, "Other", "https://b.example"),
        )
        val json = ServerStore.encode(list)
        assertEquals(list, ServerStore.decode(json))
        assertFalse(json.contains("secret", ignoreCase = true))
        assertEquals(emptyList<ServerConfig>(), ServerStore.decode("garbage"))
        assertEquals(emptyList<ServerConfig>(), ServerStore.decode(null))
    }

    @Test fun secretsAreKeyedPerServer() {
        val map = HashMap<String, String?>()
        val store = object : com.abhinavxt.novelforge.data.sync.SecretStore {
            override fun put(name: String, value: String?) { if (value == null) map.remove(name) else map[name] = value }
            override fun get(name: String) = map[name]
        }
        val s = ServerSecrets(store)
        s.put("a", "1"); s.put("b", "2")
        assertEquals("1", s.get("a"))
        s.remove("a")
        assertNull(s.get("a"))
        assertEquals("2", s.get("b"))
    }
}
