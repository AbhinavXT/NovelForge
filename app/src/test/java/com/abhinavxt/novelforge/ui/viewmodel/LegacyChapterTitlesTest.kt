package com.abhinavxt.novelforge.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyChapterTitlesTest {
    private fun t(n: String) = LegacyChapterTitles.fromFileName(n)

    @Test fun dropsEngineVoiceSuffix() {
        assertEquals("101. The Switch", t("101._The_Switch_Piper__Ryan__Medium__en-US_"))
        assertEquals("1. Good Morning Brother", t("1._Good_Morning_Brother_Piper__Ryan__Medium__en-US_"))
    }

    @Test fun dropsSystemVoiceWordsWhenFilesShareThem() {
        val titles = LegacyChapterTitles.fromFileNames(
            listOf("2._Life_s_Little_Problems_United_States__Local_", "3._The_Bitter_Truth_United_States__Local_")
        )
        assertEquals(listOf("2. Life's Little Problems", "3. The Bitter Truth"), titles)
    }

    @Test fun aLoneSystemVoiceFileLosesOnlyTheMarker() {
        assertEquals("2. Life's Little Problems United States", t("2._Life_s_Little_Problems_United_States__Local_"))
    }

    @Test fun restoresApostropheS() {
        assertEquals("2. Life's Little Problems", t("2._Life_s_Little_Problems_Piper__Ryan__Medium__en-US_"))
    }

    @Test fun keepsNamesWithoutAVoice() {
        assertEquals("27. Cast Adrift", t("27._Cast_Adrift"))
        assertEquals("Chapter 5 Start", t("Chapter_5_Start"))
    }

    @Test fun neverReturnsEmpty() {
        assertEquals("Piper Ryan", t("Piper__Ryan"))
    }
}
