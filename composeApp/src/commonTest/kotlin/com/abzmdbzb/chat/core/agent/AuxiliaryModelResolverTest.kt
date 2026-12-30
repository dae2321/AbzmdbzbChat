package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.ModelOption
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.AuxiliaryModels
import kotlin.test.Test
import kotlin.test.assertEquals

class AuxiliaryModelResolverTest {
    private val candidates = listOf(
        ModelOption("title-mini", "title-mini", "p", "g", false),
        ModelOption("global-flash", "global-flash", "p", "g", false),
        ModelOption("reviewer", "reviewer", "p", "g", false),
        ModelOption("m/flash-lite", "m/flash-lite", "p", "g", false),
        ModelOption("m/pro", "m/pro", "p", "g", false),
    )

    @Test
    fun taskOverridePrecedesGlobalAndSameChannelLight() {
        val settings = AppSettings(
            smallModel = "global-flash",
            auxiliaryModels = AuxiliaryModels(title = "title-mini", summary = "", review = "reviewer"),
        )
        assertEquals("title-mini", SmallModelResolver.resolveForTask(settings, "m/pro", candidates, AuxiliaryTask.TITLE).key)
        assertEquals("reviewer", SmallModelResolver.resolveForTask(settings, "m/pro", candidates, AuxiliaryTask.REVIEW).key)
        assertEquals("global-flash", SmallModelResolver.resolveForTask(settings, "m/pro", candidates, AuxiliaryTask.SUMMARY).key)
        assertEquals(
            SmallModelResolution.Source.SETTINGS,
            SmallModelResolver.resolveForTask(settings, "m/pro", candidates, AuxiliaryTask.SUMMARY).source,
        )
    }

    @Test
    fun emptyOverridesFallBackToSameChannelLightAndExplicitWins() {
        val settings = AppSettings(
            smallModel = "",
            auxiliaryModels = AuxiliaryModels(title = "title-mini", summary = "", review = ""),
        )
        val summary = SmallModelResolver.resolveForTask(settings, "m/pro", candidates, AuxiliaryTask.SUMMARY)
        assertEquals("global-flash", summary.key, "沿用既有轻量档优先级：按 flash 档位与名称排序")
        assertEquals(SmallModelResolution.Source.SAME_CHANNEL_LIGHT, summary.source)
        assertEquals("global-flash", SmallModelResolver.resolveForTask(settings, "m/pro", candidates, AuxiliaryTask.REVIEW).key)
        assertEquals(
            "reviewer",
            SmallModelResolver.resolveForTask(settings, "m/pro", candidates, AuxiliaryTask.REVIEW, explicit = "reviewer").key,
        )
        assertEquals("global-flash", SmallModelResolver.resolve(settings, "m/pro", candidates, "global-flash").key)
    }
}
