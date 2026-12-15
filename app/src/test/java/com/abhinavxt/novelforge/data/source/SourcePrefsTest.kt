package com.abhinavxt.novelforge.data.source

import com.abhinavxt.novelforge.data.server.KomgaApi
import com.abhinavxt.novelforge.data.server.ServerConfig
import com.abhinavxt.novelforge.data.server.ServerKind
import com.abhinavxt.novelforge.data.server.ServerSource
import com.abhinavxt.novelforge.data.translation.AiProvider
import com.abhinavxt.novelforge.data.translation.TranslationConfig
import com.abhinavxt.novelforge.data.translation.TranslationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePrefsTest {
    private val filters = BrowseFilters(
        categories = listOf(FilterOption("Fantasy", "fantasy")),
        orderBys = listOf(FilterOption("Latest", "latest")),
        tags = listOf(FilterOption("Magic", "magic")),
    )

    @Test fun isRaw_comparesBaseLanguages() {
        assertTrue(isRaw("ja", "en"))
        assertTrue(isRaw("zh-CN", "en-US"))
        assertTrue(isRaw("zh_CN", "en"))
        assertFalse(isRaw("en_US", "en-GB"))
        assertFalse(isRaw("en", "en-GB"))
        assertFalse(isRaw("", "en"))
        assertFalse(isRaw("multi", "en"))
        assertFalse(isRaw("all", "en"))
    }

    @Test fun autoTranslate_needsRawBookAndReadyEngine() {
        val onDevice = TranslationConfig(engine = TranslationEngine.ON_DEVICE)
        assertTrue(shouldAutoTranslate("ja", onDevice))
        assertFalse(shouldAutoTranslate("en", onDevice))
        // AI engine with no key: not ready
        assertFalse(shouldAutoTranslate("ja", TranslationConfig()))
        val ai = TranslationConfig(provider = AiProvider.CLAUDE, apiKey = "k")
        assertTrue(shouldAutoTranslate("ko", ai))
    }

    @Test fun globalScope_excludedNeverRun() {
        val r = globalSearchSources(listOf("a", "b", "c"), { it }, setOf("a"), setOf("b"), false)
        assertEquals(listOf("a", "c"), r)
    }

    @Test fun globalScope_pinnedOnly() {
        val r = globalSearchSources(listOf("a", "b", "c"), { it }, setOf("a", "b"), setOf("b"), true)
        assertEquals(listOf("a"), r)
    }

    @Test fun globalScope_pinnedOnlyWithNoPins_isEmpty() {
        assertTrue(globalSearchSources(listOf("a"), { it }, emptySet(), emptySet(), true).isEmpty())
    }

    @Test fun resolvePreset_validValuesKept() {
        val r = resolvePreset(BrowsePreset("x", "fantasy", "latest", null), filters)
        assertEquals(ResolvedPreset("fantasy", "latest", null, false), r)
    }

    @Test fun resolvePreset_missingValueDroppedAndFlagged() {
        val r = resolvePreset(BrowsePreset("x", "gone", "latest", "magic"), filters)
        assertEquals(ResolvedPreset(null, "latest", "magic", true), r)
    }

    @Test fun upsertPreset_replacesSameNameIgnoringCase() {
        val l = upsertPreset(listOf(BrowsePreset("Top", "a")), BrowsePreset(" top ", "b"))
        assertEquals(listOf(BrowsePreset("top", "b")), l)
    }

    @Test fun upsertPreset_blankNameIgnored() {
        assertTrue(upsertPreset(emptyList(), BrowsePreset("  ")).isEmpty())
    }

    @Test fun presetsRoundTrip() {
        val m = mapOf("s1" to listOf(BrowsePreset("A", "c", null, "t")))
        assertEquals(m, decodePresets(encodePresets(m)))
    }

    @Test fun decodePresets_corruptOrEmpty() {
        assertTrue(decodePresets(null).isEmpty())
        assertTrue(decodePresets("").isEmpty())
        assertTrue(decodePresets("{not json").isEmpty())
        assertTrue(decodePresets("""{"s":[null,{"name":""}]}""")["s"]!!.isEmpty())
    }

    @Test fun filterSourcesByType_skipsOtherTypes_unknownOnlyInAll() {
        val src = listOf("n" to false, "c" to true, "u" to null)
        val f = { t: SearchTypeFilter -> filterSourcesByType(src, t) { it.second }.map { it.first } }
        assertEquals(listOf("n", "c", "u"), f(SearchTypeFilter.ALL))
        assertEquals(listOf("n"), f(SearchTypeFilter.NOVELS))
        assertEquals(listOf("c"), f(SearchTypeFilter.COMICS))
    }

    @Test fun sourceIsComic_komgaKavitaServerIsComic() {
        val api = KomgaApi("https://komga.example", "srv-komga-1", "My Komga", "", { "k" })
        val server = ServerSource(ServerConfig("srv-komga-1", ServerKind.KOMGA, "My Komga", "https://komga.example"), api)
        assertEquals(true, sourceIsComic(server))
    }
}
