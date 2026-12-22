package com.abhinavxt.novelforge.data.tts.export

import org.junit.Assert.*
import org.junit.Test

class ExportContractsTest {
    @Test fun noSpaceDetectedThroughCauses() {
        assertTrue(isNoSpace(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(isNoSpace(RuntimeException("x", java.io.IOException("No space left on device"))))
        assertFalse(isNoSpace(java.io.IOException("permission denied")))
    }

    @Test fun hooksDefaultsAreNoOps() = kotlinx.coroutines.runBlocking {
        val h = object : ExportHooks {}
        h.onProgress(JobProgress("j", "t", 0, 1, null, null))
        h.onJobStopped("j", "t", JobOutcome.Done)
    }
}
