package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class MakeAudiobookDefaultScopeTest {
    @Test fun startsFromReadingPastChapterOne() {
        assertEquals(ChapterScope.FROM_READING, MakeAudiobookViewModel.defaultScope(21, 109))
        assertEquals(ChapterScope.FROM_READING, MakeAudiobookViewModel.defaultScope(109, 109))
    }

    @Test fun wholeBookWhenNotStartedOrUnknown() {
        assertEquals(ChapterScope.ALL, MakeAudiobookViewModel.defaultScope(1, 109))
        assertEquals(ChapterScope.ALL, MakeAudiobookViewModel.defaultScope(5, 0))
        assertEquals(ChapterScope.ALL, MakeAudiobookViewModel.defaultScope(200, 109))
    }
}
