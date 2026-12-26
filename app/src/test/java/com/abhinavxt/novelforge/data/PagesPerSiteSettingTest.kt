package com.abhinavxt.novelforge.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.abhinavxt.novelforge.data.manga.HostLimitedImageHttp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PagesPerSiteSettingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences(DownloadManager.PREFS_NAME, Context.MODE_PRIVATE)

    @After fun reset() { HostLimitedImageHttp.cap = HostLimitedImageHttp.DEFAULT_PER_HOST }

    @Test fun defaultsToFour() {
        assertEquals(4, DownloadManager.readPagesPerSite(context))
    }

    @Test fun savedValueIsClampedAndApplied() {
        for ((saved, expected) in listOf(0 to 1, -3 to 1, 6 to 6, 99 to 8)) {
            prefs.edit().putInt(DownloadManager.PREF_PAGES_PER_SITE, saved).commit()
            DownloadManager.applyPagesPerSite(context)
            assertEquals(expected, HostLimitedImageHttp.cap)
        }
    }
}
