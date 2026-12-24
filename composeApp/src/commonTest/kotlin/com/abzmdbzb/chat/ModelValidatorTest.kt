package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.catalog.ModelValidator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelValidatorTest {

    private val models = listOf(
        "deepseek-ai/deepseek-v3",
        "openai/gpt-4o-mini",
        "meta/llama-3.3-70b-instruct",
    )

    @Test
    fun exactMatchIsValid() {
        val r = ModelValidator.validate("deepseek-ai/deepseek-v3", models)
        assertTrue(r.valid)
        assertEquals("deepseek-ai/deepseek-v3", r.exactId)
    }

    @Test
    fun caseMismatchIsRejectedWithSuggestion() {
        val r = ModelValidator.validate("deepseek-ai/DeepSeek-V3", models)
        assertFalse(r.valid)
        assertTrue(r.suggestions.contains("deepseek-ai/deepseek-v3"))
        assertEquals("deepseek-ai/deepseek-v3", r.exactId)
        assertTrue(r.message.contains("精确") || r.message.contains("标准"))
    }

    @Test
    fun aliasIsRejected() {
        val r = ModelValidator.validate("deepseek-v3", models)
        assertFalse(r.valid)
        assertTrue(r.suggestions.contains("deepseek-ai/deepseek-v3"))
    }

    @Test
    fun emptyAvailabilityDoesNotBlockManualModel() {
        val r = ModelValidator.validate("my-custom-model", emptyList())
        assertTrue(r.valid)
    }

    @Test
    fun blankModelIsRejected() {
        val r = ModelValidator.validate("   ", models)
        assertFalse(r.valid)
    }

    @Test
    fun suggestRanksPrefixAndContainsMatches() {
        val s = ModelValidator.suggest("gpt", models)
        assertEquals("openai/gpt-4o-mini", s.first())
        val s2 = ModelValidator.suggest("llama", models)
        assertEquals("meta/llama-3.3-70b-instruct", s2.first())
        assertTrue(ModelValidator.suggest("zzzzzz", models).isEmpty())
    }
}