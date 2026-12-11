package com.abhinavxt.novelforge.worker

import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.TimeUnit

class ChapterDownloadRequestTest {
    @Test fun `any network and a short linear retry by default`() {
        val spec = ChapterDownloadWorker.request(wifiOnly = false).workSpec
        assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
        assertEquals(BackoffPolicy.LINEAR, spec.backoffPolicy)
        assertEquals(TimeUnit.SECONDS.toMillis(ChapterDownloadWorker.RETRY_DELAY_SECONDS), spec.backoffDelayDuration)
    }

    @Test fun `wifi only requires an unmetered network`() {
        val spec = ChapterDownloadWorker.request(wifiOnly = true).workSpec
        assertEquals(NetworkType.UNMETERED, spec.constraints.requiredNetworkType)
    }
}
