package com.abhinavxt.novelforge.data.source.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebCookiesTest {
    @Test fun `cookie names are parsed and deduplicated`() {
        assertEquals(listOf("a", "cf_clearance"), WebCookies.cookieNames("a=1; cf_clearance=x=y; a=2"))
        assertEquals(emptyList<String>(), WebCookies.cookieNames(null))
        assertEquals(emptyList<String>(), WebCookies.cookieNames(""))
    }

    @Test fun `domains include parents but never a bare tld`() {
        assertEquals(listOf("www.site.example.com", "site.example.com", "example.com"), WebCookies.domainsFor("www.site.example.com"))
        assertEquals(listOf("example.com"), WebCookies.domainsFor("Example.com."))
        assertEquals(listOf("localhost"), WebCookies.domainsFor("localhost"))
        assertEquals(emptyList<String>(), WebCookies.domainsFor(" "))
    }

    @Test fun `only https starts a navigation`() {
        assertTrue(WebCookies.isHttps("https://a.com"))
        assertFalse(WebCookies.isHttps("http://a.com"))
        assertFalse(WebCookies.isHttps("intent://a"))
        assertFalse(WebCookies.isHttps(null))
    }

    @Test fun `first https candidate wins`() {
        assertEquals("https://b.com", WebCookies.firstHttps(" ", "http://a.com", " https://b.com ", "https://c.com"))
        assertNull(WebCookies.firstHttps(null, "", "http://a.com"))
    }

    private fun text(key: String, title: String, default: String) =
        com.abhinavxt.novelforge.data.source.plugin.PluginPreference(
            key, com.abhinavxt.novelforge.data.source.plugin.PluginPrefType.TEXT, title, null, default
        )

    @Test fun `site address is read from the domain key`() {
        val store = com.abhinavxt.novelforge.data.source.plugin.MemoryPluginPrefStore()
        val prefs = com.abhinavxt.novelforge.data.source.plugin.PluginPreferences(
            listOf(text("other", "Site", "https://wrong.com"), text("domain", "Site address", "https://a.com")), store
        )
        assertEquals("https://a.com", WebCookies.siteAddress(prefs))
        store.put("domain", "https://mirror.com")
        assertEquals("https://mirror.com", WebCookies.siteAddress(prefs))
    }

    @Test fun `no domain setting gives null so baseUrl is used`() {
        val prefs = com.abhinavxt.novelforge.data.source.plugin.PluginPreferences(
            listOf(text("site", "Site address", "https://x.com")), com.abhinavxt.novelforge.data.source.plugin.MemoryPluginPrefStore()
        )
        assertNull(WebCookies.siteAddress(prefs))
        assertNull(WebCookies.siteAddress(null))
    }
}
