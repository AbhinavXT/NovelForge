package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MangaPageActionsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun copiesWithSameNameDoNotClash() {
        val dir = tmp.newFolder("share")
        val a = MangaPageActions.newCopyFile(dir, "p.jpg", "one").also { it.writeText("a") }
        val b = MangaPageActions.newCopyFile(dir, "p.jpg", "two").also { it.writeText("b") }
        assertNotEquals(a, b)
        assertEquals("a", a.readText())
        assertEquals("p.jpg", b.name)
    }

    @Test fun pruneRemovesOnlyOldCopiesAndEmptyFolders() {
        val dir = tmp.newFolder("share")
        val old = MangaPageActions.newCopyFile(dir, "old.jpg", "x").also { it.writeText("o"); it.setLastModified(1_000L) }
        val fresh = MangaPageActions.newCopyFile(dir, "new.jpg", "y").also { it.writeText("n"); it.setLastModified(10_000_000L) }
        val removed = MangaPageActions.pruneCopies(dir, now = 10_000_000L + 1000L, maxAgeMs = 60_000L)
        assertEquals(1, removed)
        assertFalse(old.exists())
        assertFalse(old.parentFile!!.exists())
        assertTrue(fresh.exists())
    }

    @Test fun coverExtensionKeepsGifAndWebp() {
        assertEquals("gif", MangaPageActions.coverExtension("003.GIF"))
        assertEquals("webp", MangaPageActions.coverExtension("a.b.webp"))
        assertEquals("jpg", MangaPageActions.coverExtension("noext"))
    }

    @Test fun coverNameIsNewEachTimeSoTheReplacementIsNotCached() {
        val a = com.abhinavxt.novelforge.data.customCoverName("n1", 1L, MangaPageActions.coverExtension("p.webp"))
        val b = com.abhinavxt.novelforge.data.customCoverName("n1", 2L, "webp")
        assertTrue(a.endsWith(".webp"))
        assertNotEquals(a, b)
    }
}
