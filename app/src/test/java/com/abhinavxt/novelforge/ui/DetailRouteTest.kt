package com.abhinavxt.novelforge.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DetailRouteTest {
    @Test fun `empty url gets a placeholder segment and decodes back to empty`() {
        val route = Screen.Detail.createRoute("n1", "")
        assertFalse(route.endsWith("/"))
        assertEquals("", Screen.Detail.decodeUrl(route.substringAfterLast('/')))
    }

    @Test fun `real url round-trips`() {
        val url = "https://example.com/series/a b?x=1"
        val route = Screen.Detail.createRoute("n1", url)
        assertEquals(url, Screen.Detail.decodeUrl(route.substringAfter("detail/n1/")))
    }
}

class ReaderRouteTest {
    @Test fun `empty novel url gets a placeholder segment and decodes back to empty`() {
        val route = Screen.Reader.createRoute("n1", "c1", "https://e.com/c", "")
        assertFalse(route.contains("//"))
        assertEquals("", Screen.Detail.decodeUrl(route.split('/').last()))
    }
}
