package com.abhinavxt.novelforge.data.source.plugin

import com.abhinavxt.novelforge.data.source.net.USER_AGENT
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginCoverHeadersTest {
    @After fun reset() = PluginCoverHeaders.clear()

    @Test fun registeredHostGetsSiteRefererAndUserAgent() {
        PluginCoverHeaders.register("https://cdn.example.com/a/b.jpg?x=1", "https://mangapill.com/some/path")
        val h = PluginCoverHeaders.headersFor("https://CDN.example.com/other.webp")
        assertEquals("https://mangapill.com/", h?.get("Referer"))
        assertEquals(USER_AGENT, h?.get("User-Agent"))
    }

    @Test fun unregisteredHostGetsNothing() {
        assertNull(PluginCoverHeaders.headersFor("https://elsewhere.com/x.jpg"))
        assertNull(PluginCoverHeaders.headersFor("/data/user/0/cover.jpg"))
    }

    @Test fun badInputIsIgnored() {
        PluginCoverHeaders.register(null, "https://a.com")
        PluginCoverHeaders.register("https://cdn.x.com/a.jpg", "not a site")
        assertNull(PluginCoverHeaders.headersFor("https://cdn.x.com/a.jpg"))
    }

    @Test fun refererKeepsPortAndDropsPath() {
        assertEquals("http://h.com:8080/", PluginCoverHeaders.refererFor("http://h.com:8080/x/y"))
    }

    @Test fun storedCoversRegisterOnlyPluginSources() {
        PluginCoverHeaders.registerStored(
            listOf("Mangapill" to "https://cdn.a.com/1.jpg", "Local" to "https://cdn.b.com/2.jpg", "Mangapill" to null),
            mapOf("Mangapill" to "https://mangapill.com"),
        )
        assertEquals("https://mangapill.com/", PluginCoverHeaders.headersFor("https://cdn.a.com/x")?.get("Referer"))
        assertNull(PluginCoverHeaders.headersFor("https://cdn.b.com/2.jpg"))
    }
}
