package com.abhinavxt.novelforge.data.translation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCompletionsHttpsTest {
    private fun custom(url: String) = TranslationConfig(
        engine = TranslationEngine.AI, provider = AiProvider.CUSTOM, model = "m", customUrl = url
    )

    @Test fun customHttpEndpointIsRefused() {
        assertFalse(AiCompletions.isConfigured(custom("http://192.168.1.5:11434/v1")))
    }

    @Test fun customHttpsEndpointIsAccepted() {
        assertTrue(AiCompletions.isConfigured(custom("https://example.com/v1")))
    }
}
