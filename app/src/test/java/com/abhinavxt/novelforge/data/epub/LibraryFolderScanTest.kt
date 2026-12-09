package com.abhinavxt.novelforge.data.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryFolderScanTest {

    @Test
    fun selectNewSkipsImportedIgnoredAndDuplicates() {
        val result = LibraryFolderScan.selectNew(
            candidates = listOf("a", "b", "c", "d", "e"),
            alreadyImported = setOf("a"),
            ignored = setOf("b"),
            duplicates = setOf("c")
        )
        assertEquals(listOf("d", "e"), result)
    }

    @Test
    fun selectNewEmptyWhenAllKnown() {
        assertEquals(
            emptyList<String>(),
            LibraryFolderScan.selectNew(listOf("a"), setOf("a"), emptySet(), emptySet())
        )
    }

    @Test
    fun notificationOnlyWhenSomethingImported() {
        assertNull(LibraryFolderScan.notificationText(LibraryFolderScan.Summary(0, 2, 3, "x")))
        assertEquals(
            "Imported 1 new book from your library folder",
            LibraryFolderScan.notificationText(LibraryFolderScan.Summary(1, 0, 0, null))
        )
        assertEquals(
            "Imported 4 new books from your library folder",
            LibraryFolderScan.notificationText(LibraryFolderScan.Summary(4, 1, 0, "e"))
        )
    }
}
