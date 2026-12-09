package com.abhinavxt.novelforge.ui.viewmodel

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Constructing these view models needs a repository and Room, so this guards the
 * bug that crashed the Library tab: a property declared after `init {}` is still
 * null when a collector launched from init first runs.
 */
class InitOrderTest {
    private fun assertNoPropertiesAfterInit(name: String) {
        val file = listOf(
            "src/main/java/com/abhinavxt/novelforge/ui/viewmodel/$name.kt",
            "app/src/main/java/com/abhinavxt/novelforge/ui/viewmodel/$name.kt"
        ).map(::File).first { it.exists() }
        val lines = file.readLines()
        val init = lines.indexOfFirst { it == "    init {" }
        assertTrue("$name has no init block", init >= 0)
        val late = lines.withIndex().filter { (i, l) ->
            i > init && Regex("""^    (private |internal )?(val|var) \w+\s*(:|=)""").containsMatchIn(l)
        }.map { "${it.index + 1}: ${it.value.trim()}" }
        assertTrue("$name declares properties after init: $late", late.isEmpty())
    }

    @Test fun libraryViewModel() = assertNoPropertiesAfterInit("LibraryViewModel")
    @Test fun searchViewModel() = assertNoPropertiesAfterInit("SearchViewModel")
}
