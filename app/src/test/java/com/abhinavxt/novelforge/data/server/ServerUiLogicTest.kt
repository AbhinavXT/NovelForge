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

    @Test fun interceptorDropsAuthOffOriginAndOnDowngrade() {
        val seen = mutableListOf<okhttp3.Request>()
        val client = okhttp3.OkHttpClient.Builder()
            .addInterceptor(ServerRedirectGuard.interceptor { setOf("https://a.example.com:443") })
            .addInterceptor { chain ->
                seen.add(chain.request())
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200).message("OK").body(okhttp3.ResponseBody.create(null, "")).build()
            }.build()
        fun send(url: String) = client.newCall(
            okhttp3.Request.Builder().url(url).header("X-API-Key", "k").header("Authorization", "Bearer t").build()
        ).execute().close()
        send("https://a.example.com/p/1")
        send("https://cdn.evil.com/p/1")
        send("http://a.example.com/p/1")
        assertEquals("k", seen[0].header("X-API-Key"))
        assertEquals("Bearer t", seen[0].header("Authorization"))
        assertNull(seen[1].header("X-API-Key")); assertNull(seen[1].header("Authorization"))
        assertNull(seen[2].header("X-API-Key")); assertNull(seen[2].header("Authorization"))
    }
}
