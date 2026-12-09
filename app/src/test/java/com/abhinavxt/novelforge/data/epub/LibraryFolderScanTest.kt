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
        assertNull(LibraryFolderScan.notificationText(LibraryFolderScan.Summary(0, 0, 3, null)))
        assertEquals(
            "2 files couldn't be imported",
            LibraryFolderScan.notificationText(LibraryFolderScan.Summary(0, 2, 3, "x"))
        )
        assertEquals(
            "Imported 1 new book from your library folder",
            LibraryFolderScan.notificationText(LibraryFolderScan.Summary(1, 0, 0, null))
        )
        assertEquals(
            "Imported 4 new books from your library folder. 1 file couldn't be imported",
            LibraryFolderScan.notificationText(LibraryFolderScan.Summary(4, 1, 0, "e"))
        )
    }

    @Test
    fun failureKeyChangesWithFileIdentity() {
        val a = LibraryFolderScan.failureKey("u", 10, 100)
        assertEquals(a, LibraryFolderScan.failureKey("u", 10, 100))
        org.junit.Assert.assertNotEquals(a, LibraryFolderScan.failureKey("u", 11, 100))
        org.junit.Assert.assertNotEquals(a, LibraryFolderScan.failureKey("u", 10, 101))
    }

    @org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
    @org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
    class FailureMemory {
        @Test
        fun failuresArePersistedUntilFileChanges() {
            val ctx = org.robolectric.RuntimeEnvironment.getApplication()
            val k = LibraryFolderScan.failureKey("u", 10, 100)
            LibraryFolderScan.rememberFailure(ctx, k)
            assertEquals(true, k in LibraryFolderScan.getFailedKeys(ctx))
            assertEquals(false, LibraryFolderScan.failureKey("u", 10, 200) in LibraryFolderScan.getFailedKeys(ctx))
        }
    }
}
