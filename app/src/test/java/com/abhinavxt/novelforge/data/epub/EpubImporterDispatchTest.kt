package com.abhinavxt.novelforge.data.epub

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubImporterDispatchTest {
    @Test
    fun `only success or duplicate ends the import`() {
        assertTrue(EpubImporter.shortCircuits(EpubImporter.ImportResult.Success("id", "t", 1)))
        assertTrue(EpubImporter.shortCircuits(EpubImporter.ImportResult.Duplicate("t")))
        assertFalse(EpubImporter.shortCircuits(EpubImporter.ImportResult.Error("boom")))
        assertFalse(EpubImporter.shortCircuits(null))
    }
}
