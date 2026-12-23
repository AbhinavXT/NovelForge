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
        h.onJobStopped("j", "t", JobOutcome.Done())
    }

    @Test fun waitReasonMapping() {
        assertEquals(ExportWaitReason.VOICE_MISSING, VoiceMissingException("gone").toWaitReason())
        assertEquals(ExportWaitReason.STORAGE_FULL, java.io.IOException("ENOSPC").toWaitReason())
        assertNull(ExportSynthException("boom").toWaitReason())
    }

    @Test fun audioTagsEqualityUsesCoverContent() {
        assertEquals(AudioTags(title = "a", coverJpeg = byteArrayOf(1, 2)), AudioTags(title = "a", coverJpeg = byteArrayOf(1, 2)))
        assertNotEquals(AudioTags(coverJpeg = byteArrayOf(1)), AudioTags(coverJpeg = byteArrayOf(2)))
        assertEquals(AudioTags(coverJpeg = byteArrayOf(1)).hashCode(), AudioTags(coverJpeg = byteArrayOf(1)).hashCode())
    }

    @Test fun outputsJsonRoundTripAndTolerance() {
        val l = listOf(ExportOutput("content://a", 1, 1, 10, 99L), ExportOutput("file:///b", 0, 3, 3, 1L))
        assertEquals(l, ExportOutput.listFromJson(ExportOutput.listToJson(l)))
        assertTrue(ExportOutput.listFromJson(null).isEmpty())
        assertTrue(ExportOutput.listFromJson("garbage").isEmpty())
        assertTrue(ExportOutput.listFromJson("[null]").isEmpty())
    }

    @Test fun segmentStore() {
        val root = java.nio.file.Files.createTempDirectory("seg").toFile()
        val st = FileSegmentStore(root)
        val f = st.segmentFile("job1", "ch/../1"); f.writeText("x")
        assertTrue(f.canonicalPath.startsWith(root.canonicalPath + "/job1/"))
        st.segmentFile("job2", "c").writeText("y")
        st.sweepOrphans(setOf("job1"))
        assertTrue(f.exists()); assertFalse(java.io.File(root, "job2").exists())
        st.delete("job1"); assertFalse(f.exists())
        root.deleteRecursively()
    }
}
