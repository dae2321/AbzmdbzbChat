package com.abzmdbzb.chat.core.agent

import com.abzmdbzb.chat.ModelOption
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.directModelKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmallModelResolverTest {
    private fun gw(key: String, name: String = key, provider: String = "网关") =
        ModelOption(key = key, name = name, provider = provider, group = "网关", isDirect = false)

    private fun direct(providerId: String, modelId: String) = ModelOption(
        key = directModelKey(providerId, modelId),
        name = modelId,
        provider = providerId,
        group = "直连 $providerId",
        isDirect = true,
    )

    @Test
    fun explicitOverridesSettingsAndChannelLightModel() {
        val settings = AppSettings(smallModel = "configured-flash")
        val res = SmallModelResolver.resolve(
            settings = settings,
            sessionModel = "claude-sonnet",
            candidates = listOf(gw("claude-sonnet"), gw("gemini-flash"), gw("configured-flash")),
            explicit = " explicit-haiku ",
        )
        assertEquals("explicit-haiku", res.key)
        assertEquals(SmallModelResolution.Source.EXPLICIT, res.source)
    }

    @Test
    fun settingsOverrideBeatsLightCandidateAndFallsBackWhenUnavailable() {
        val candidates = listOf(gw("claude-sonnet"), gw("gemini-flash"), gw("my-light"))
        val hit = SmallModelResolver.resolve(
            AppSettings(smallModel = "my-light"), "claude-sonnet", candidates,
        )
        assertEquals("my-light", hit.key)
        assertEquals(SmallModelResolution.Source.SETTINGS, hit.source)

        val stale = SmallModelResolver.resolve(
            AppSettings(smallModel = "removed-model"), "claude-sonnet", candidates,
        )
        assertEquals("gemini-flash", stale.key)
        assertEquals(SmallModelResolution.Source.SAME_CHANNEL_LIGHT, stale.source)
    }

    @Test
    fun sameChannelLightModelPickedWithoutCrossingDirectProviders() {
        val session = directModelKey("openai", "gpt-main")
        val candidates = listOf(
            direct("openai", "gpt-main"),
            direct("openai", "gpt-4o-mini"),
            direct("deepseek", "deepseek-flash"),
        )
        val res = SmallModelResolver.resolve(AppSettings(), session, candidates)
        assertEquals(directModelKey("openai", "gpt-4o-mini"), res.key)
        assertEquals(SmallModelResolution.Source.SAME_CHANNEL_LIGHT, res.source)
    }

    @Test
    fun flashPreferredThenHaikuThenMiniAndSessionFallback() {
        val candidates = listOf(gw("claude-3-5-haiku"), gw("claude-3-haiku-mini"), gw("gemini-2.0-flash"), gw("claude-sonnet"))
        val light = SmallModelResolver.resolve(AppSettings(), "claude-sonnet", candidates)
        assertEquals("gemini-2.0-flash", light.key)

        val noLight = SmallModelResolver.resolve(AppSettings(), "deepseek-reasoner", listOf(gw("deepseek-reasoner")))
        assertEquals("deepseek-reasoner", noLight.key)
        assertEquals(SmallModelResolution.Source.SESSION_FALLBACK, noLight.source)

        assertTrue(SmallModelResolver.isLightweight("amd/Llama-Mini-8B"))
        assertFalse(SmallModelResolver.isLightweight("qwen-max"))
    }

    @Test
    fun sanitizeTitleStripsDecorationAndQuotes() {
        assertEquals("登录故障排查", SmallModelResolver.sanitizeTitle("标题：《登录故障排查》。\n第二行解释"))
        assertEquals("OAuth Callback", SmallModelResolver.sanitizeTitle("\"OAuth Callback\""))
        assertEquals("短标题", SmallModelResolver.sanitizeTitle("“短标题”"))
    }
}
