package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class CatalogErrorsTest {
    @Test fun `unknown host shows host only`() {
        val m = friendlyCatalogError(UnknownHostException("Unable to resolve host \"example.com\""))
        assertEquals("No network connection.", m)
        val m2 = friendlyCatalogError(IOException("failed", UnknownHostException("https://example.com/a/b?q=secret")))
        assertEquals("Couldn't reach example.com. Check your connection.", m2)
        assertFalse(m2.contains("secret"))
    }

    @Test fun `timeout`() {
        assertEquals("The source took too long to respond.", friendlyCatalogError(SocketTimeoutException("timeout")))
    }

    @Test fun `http status`() {
        assertEquals(
            "The site returned an error (503).",
            friendlyCatalogError(Exception("HTTP 503 for https://a.com/x?token=1")),
        )
    }

    @Test fun `cloudflare`() {
        assertTrue(friendlyCatalogError(Exception("Just a moment...")).contains("Cloudflare"))
    }

    @Test fun `plugin message is stripped and capped`() {
        val m = friendlyCatalogError(Exception("popularNovels() failed at https://a.com/p?x=1 " + "z".repeat(300)))
        assertTrue(m.startsWith("The source failed: popularNovels() failed at"))
        assertFalse(m.contains("https"))
        assertTrue(m.length < 160)
    }

    @Test fun `blank message`() {
        assertEquals("The source failed.", friendlyCatalogError(Exception()))
    }
}
