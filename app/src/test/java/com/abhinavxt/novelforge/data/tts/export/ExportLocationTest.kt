package com.abhinavxt.novelforge.data.tts.export

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExportLocationTest {
    @Test fun mediaStoreUsesRelativePathAndName() =
        assertEquals(
            "Music/NovelForge/My Book/My Book.m4b",
            ExportLocation.readable("content://media/external/audio/media/1000000039", "Music/NovelForge/My Book/", "My Book.m4b"),
        )

    @Test fun safDocumentUsesItsPath() =
        assertEquals(
            "Audiobooks/x/b.m4b",
            ExportLocation.readable("content://com.android.externalstorage.documents/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2Fx%2Fb.m4b", null, null),
        )

    @Test fun unknownContentFallsBackToName() =
        assertEquals("b.m4b", ExportLocation.readable("content://x/y/1", null, "b.m4b"))
}
