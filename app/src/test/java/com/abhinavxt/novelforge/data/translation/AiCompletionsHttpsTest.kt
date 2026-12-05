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

    @Test fun uppercaseHttpsIsAccepted() {
        assertTrue(AiCompletions.isConfigured(custom("HTTPS://example.com/v1")))
    }

    @Test fun surroundingWhitespaceIsTrimmed() {
        assertTrue(AiCompletions.isConfigured(custom("  https://example.com/v1  ")))
        assertFalse(AiCompletions.isConfigured(custom("  http://example.com/v1  ")))
    }

    @Test fun builtInAndClaudeProvidersAreUnaffected() {
        val openAi = TranslationConfig(
            engine = TranslationEngine.AI, provider = AiProvider.OPENAI, model = "m", apiKey = "k", customUrl = "http://x"
        )
        assertTrue(AiCompletions.isConfigured(openAi))
        val claude = TranslationConfig(
            engine = TranslationEngine.AI, provider = AiProvider.CLAUDE, model = "m", apiKey = "k"
        )
        assertTrue(AiCompletions.isConfigured(claude))
    }

    @Test fun customHttpsEndpointIsAccepted() {
        assertTrue(AiCompletions.isConfigured(custom("https://example.com/v1")))
    }
}
