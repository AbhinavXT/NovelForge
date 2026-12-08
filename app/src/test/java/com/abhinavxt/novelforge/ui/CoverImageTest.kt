package com.abhinavxt.novelforge.ui

import com.abhinavxt.novelforge.ui.screens.CoverImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverImageTest {
    @Test fun mapsSupportedTypes() {
        assertEquals("jpg", CoverImage.extensionFor("image/jpeg"))
        assertEquals("png", CoverImage.extensionFor("IMAGE/PNG"))
        assertEquals("webp", CoverImage.extensionFor("image/webp"))
        assertEquals("gif", CoverImage.extensionFor("image/gif; charset=x"))
    }

    @Test fun rejectsOthers() {
        assertNull(CoverImage.extensionFor("image/svg+xml"))
        assertNull(CoverImage.extensionFor(null))
        assertNull(CoverImage.extensionFor("application/pdf"))
    }

    @Test fun sizeCap() {
        assertFalse(CoverImage.tooLarge(-1))
        assertFalse(CoverImage.tooLarge(CoverImage.MAX_BYTES))
        assertTrue(CoverImage.tooLarge(CoverImage.MAX_BYTES + 1))
    }
}
