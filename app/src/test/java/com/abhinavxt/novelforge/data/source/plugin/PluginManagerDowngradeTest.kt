package com.abhinavxt.novelforge.data.source.plugin

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class PluginManagerDowngradeTest {
    @Test fun httpsRedirectedToHttpIsRejected() {
        try {
            PluginManager.requireNoDowngrade("https://repo.example.com/index.json", "http://evil.example.com/index.json".toHttpUrl())
            fail("expected IOException")
        } catch (_: IOException) {
        }
    }

    @Test fun httpsStayingHttpsIsFine() {
        PluginManager.requireNoDowngrade("https://repo.example.com/index.json", "https://cdn.example.com/index.json".toHttpUrl())
    }

    @Test fun plainHttpRepoStillWorks() {
        PluginManager.requireNoDowngrade("http://lan.example/index.json", "http://lan.example/index.json".toHttpUrl())
    }
}
