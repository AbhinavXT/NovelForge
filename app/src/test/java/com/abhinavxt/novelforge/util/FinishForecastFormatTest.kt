package com.abhinavxt.novelforge.util

import android.app.Application
import org.robolectric.annotation.Config
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FinishForecastFormatTest {
    private val today = LocalDate.of(2026, 12, 22)

    @Test fun yearOnlyWhenNotCurrent() {
        assertEquals("3 Jan 2027", FinishForecast.format(LocalDate.of(2027, 1, 3), today, Locale.UK))
        assertEquals("28 Dec", FinishForecast.format(LocalDate.of(2026, 12, 28), today, Locale.UK))
    }

    @Test fun followsLocaleOrder() {
        assertEquals("Dec 28", FinishForecast.format(LocalDate.of(2026, 12, 28), today, Locale.US))
        assertEquals("28 déc.", FinishForecast.format(LocalDate.of(2026, 12, 28), today, Locale.FRANCE))
    }
}
