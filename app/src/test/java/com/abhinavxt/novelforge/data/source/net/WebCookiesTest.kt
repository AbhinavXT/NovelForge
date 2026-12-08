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
}
