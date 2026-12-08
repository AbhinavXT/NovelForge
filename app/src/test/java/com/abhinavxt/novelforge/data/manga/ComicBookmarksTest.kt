package com.abhinavxt.novelforge.data.manga

import org.junit.Assert.assertEquals
import org.junit.Test

class ComicBookmarksTest {
    @Test fun snippetIsOneBased() {
        assertEquals("Page 1", comicBookmarkSnippet(0))
        assertEquals("Page 25", comicBookmarkSnippet(24))
    }

    @Test fun labelCombinesChapterAndPage() {
        assertEquals("Ch. 12 · Page 5", comicBookmarkLabel(12, 4))
    }
}
