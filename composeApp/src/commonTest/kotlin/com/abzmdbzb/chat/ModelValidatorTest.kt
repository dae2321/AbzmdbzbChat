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
        assertFalse(r.corrected)
        assertEquals("exact", r.matchedBy)
    }

    @Test
    fun caseMismatchIsResolvedToCanonicalId() {
        val r = ModelValidator.validate("deepseek-ai/DeepSeek-V3", models)
        assertTrue(r.valid)
        assertEquals("deepseek-ai/deepseek-v3", r.exactId)
        assertTrue(r.corrected)
        assertEquals("normalized", r.matchedBy)
    }

    @Test
    fun omittedPrefixIsResolvedWhenUnique() {
        val r = ModelValidator.validate("deepseek-v3", models)
        assertTrue(r.valid)
        assertEquals("deepseek-ai/deepseek-v3", r.exactId)
        assertEquals("prefix", r.matchedBy)
    }

    @Test
    fun upstreamAliasIsResolvedToCanonicalId() {
        val aliases = mapOf(
            "deepseek-ai/deepseek-v3" to listOf("deepseek-ai/deepseek-v3-0324", "DeepSeek-V3-Latest"),
        )
        val r1 = ModelValidator.validate("DeepSeek-V3-Latest", models, aliases)
        assertTrue(r1.valid)
        assertEquals("deepseek-ai/deepseek-v3", r1.exactId)
        assertEquals("alias", r1.matchedBy)

        val r2 = ModelValidator.validate("deepseek-v3-0324", models, aliases)
        assertTrue(r2.valid)
        assertEquals("deepseek-ai/deepseek-v3", r2.exactId)
        assertEquals("alias", r2.matchedBy)
    }

    @Test
    fun realModelTakesPriorityOverAliasWithSameName() {
        val available = listOf("amd/Hy4-flash", "amd/Hy4.1-flash")
        val aliases = mapOf("amd/Hy4.1-flash" to listOf("amd/Hy4-flash"))
        val r = ModelValidator.validate("amd/Hy4-flash", available, aliases)
        assertTrue(r.valid)
        assertEquals("amd/Hy4-flash", r.exactId)
        assertEquals("exact", r.matchedBy)

        val r2 = ModelValidator.validate("Hy4-flash", available, aliases)
        assertTrue(r2.valid)
        assertEquals("amd/Hy4-flash", r2.exactId)
    }

    @Test
    fun oneCharLetterTypoIsAutoCorrected() {
        val r = ModelValidator.validate("deepseek-ai/deepsek-v3", models)
        assertTrue(r.valid)
        assertEquals("deepseek-ai/deepseek-v3", r.exactId)
        assertEquals("fuzzy", r.matchedBy)

        // 相邻字符写反也算一次偏差
        val r2 = ModelValidator.validate("openai/gpt-4o-mnii", models)
        assertTrue(r2.valid)
        assertEquals("openai/gpt-4o-mini", r2.exactId)
        assertEquals("fuzzy", r2.matchedBy)
    }

    @Test
    fun versionDigitChangeIsNotAutoRouted() {
        val r = ModelValidator.validate("deepseek-ai/deepseek-v4", models)
        assertFalse(r.valid)
        assertTrue(r.suggestions.contains("deepseek-ai/deepseek-v3"))
        assertTrue(r.message.contains("deepseek-ai/deepseek-v3"))
    }

    @Test
    fun ambiguousFuzzyMatchIsRejected() {
        val available = listOf("vendor/model-a1", "vendor/model-b1")
        val r = ModelValidator.validate("vendor/model-c1", available)
        assertFalse(r.valid)
        assertTrue(r.suggestions.size >= 2)
        assertTrue(r.message.contains("多个"))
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