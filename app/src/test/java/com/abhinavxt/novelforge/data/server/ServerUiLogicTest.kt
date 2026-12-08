package com.abhinavxt.novelforge.data.server

import com.abhinavxt.novelforge.ui.screens.ServerForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUiLogicTest {
    @Test fun validForm() = assertNull(ServerForm.validate("Home", "https://comics.example.com", "key"))
    @Test fun httpRejected() = assertNotNull(ServerForm.validate("Home", "http://comics.example.com", "key"))
    @Test fun blankNameAndSecretRejected() {
        assertNotNull(ServerForm.validate(" ", "https://a.example.com", "key"))
        assertNotNull(ServerForm.validate("n", "https://a.example.com", ""))
    }
    @Test fun secretLabels() {
        assertEquals("API key", ServerForm.secretLabel(ServerKind.KOMGA, ""))
        assertEquals("Password", ServerForm.secretLabel(ServerKind.KOMGA, "bob"))
        assertEquals("API key", ServerForm.secretLabel(ServerKind.KAVITA, "bob"))
    }
    @Test fun staleIdOnlyWhenIdChanges() {
        val old = ServerManager.idFor(ServerKind.KOMGA, "https://a.example.com")
        assertNull(ServerForm.staleId(null, ServerKind.KOMGA, "https://a.example.com"))
        assertNull(ServerForm.staleId(old, ServerKind.KOMGA, "https://a.example.com"))
        assertEquals(old, ServerForm.staleId(old, ServerKind.KOMGA, "https://b.example.com"))
    }
    @Test fun authStrippedOffServerOrigin() {
        val origins = setOf("https://a.example.com:443")
        assertEquals(emptyList<String>(), ServerRedirectGuard.headersToStrip("https://a.example.com/api/x", origins))
        assertEquals(listOf("X-API-Key", "Authorization"), ServerRedirectGuard.headersToStrip("https://cdn.evil.com/x", origins))
        assertEquals(listOf("X-API-Key", "Authorization"), ServerRedirectGuard.headersToStrip("https://a.example.com:8443/x", origins))
    }
}
