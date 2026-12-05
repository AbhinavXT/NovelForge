package com.abhinavxt.novelforge.data

import com.abhinavxt.novelforge.data.tts.GoogleTTSEngine
import com.abhinavxt.novelforge.data.tts.SherpaOnnxEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupSherpaDecisionTest {
    @Test
    fun activatesWhenSherpaStillChosen() {
        assertTrue(shouldActivateStartupSherpa(SherpaOnnxEngine.ENGINE_ID))
    }

    @Test
    fun doesNotActivateWhenUserSwitchedToGoogle() {
        assertFalse(shouldActivateStartupSherpa(GoogleTTSEngine.ENGINE_ID))
    }
}
