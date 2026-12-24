package com.abzmdbzb.chat.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GenerationDefaultsTest {
    @Test
    fun maxOutputFallsBackToModelMetadataThenExplicit() {
        val genDefault = ModelGenerationSettings()
        assertEquals(65536, resolveRequestMaxTokens(null, 65536, genDefault))
        assertEquals(32768, resolveRequestMaxTokens(null, 32768, genDefault.copy(maxTokens = 1024)))
        assertEquals(2048, resolveRequestMaxTokens(2048, 65536, genDefault))
        assertNull(resolveRequestMaxTokens(null, null, genDefault))
    }

    @Test
    fun contextChoicesOnlyGoSmallerThanModelLimit() {
        val million = ModelMetaFormat.contextChoices(1_048_576)
        assertEquals(524_288, million.first())
        assertTrue(million.all { it < 1_048_576 })
        val halfMillion = ModelMetaFormat.contextChoices(524_288)
        assertEquals(262_144, halfMillion.first())
        assertTrue(halfMillion.all { it < 524_288 })
    }

    @Test
    fun contextWindowClampsToModelLimitAndZeroMeansUnlimited() {
        assertEquals(0, resolveContextWindowTokens(0, 1_048_576))
        assertEquals(524_288, resolveContextWindowTokens(524_288, 1_048_576))
        assertEquals(524_288, resolveContextWindowTokens(1_048_576, 524_288))
    }

    @Test
    fun temperatureDefaultsToPointSeven() {
        assertEquals(0.7f, ModelGenerationSettings().effectiveTemperature())
        assertEquals(0.2f, ModelGenerationSettings(temperature = 0.2f).effectiveTemperature())
    }
}