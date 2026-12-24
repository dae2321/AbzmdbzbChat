package com.abzmdbzb.chat.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegacyBridgeTest {
    @Test
    fun fernetDecryptsLegacyUpstreamKey() {
        val master = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
        val token = "gAAAAABrLPsGi3b80hzRpDYzyIQofz3JqTKvxcRVNZuHFFm_8sJHeQymBItmEvFaye5TaVaQgqaDjA1OrnWp2eXZVXztZ6N36Q=="
        assertEquals("sk-test-123", LegacyFernet.decrypt(token, master))
    }

    @Test
    fun autoRouteEditsPreserveUnknownKeysAndBackup() {
        val dir = Files.createTempDirectory("abz-legacy-auto").toFile()
        try {
            val src = """
                {
                  "_说明": "本文件 > admin_settings DB > 代码默认值",
                  "preference": ["a/b", "c/d"],
                  "flagship_models": ["a/b"],
                  "fallback_models": ["e/f"],
                  "fallback_race": false,
                  "specified_model_fallback": true,
                  "race": {
                    "keys": 3,
                    "quality_grace": true,
                    "hedge_seconds": 2.5
                  },
                  "unrelated": {"keep": 1}
                }
            """.trimIndent()
            File(dir, "auto_route.json").writeText(src)
            val bridge = LegacyBridge(dir.absolutePath)
            val loaded = bridge.loadAutoRoute()
            assertNull(loaded.error)
            val data = loaded.data
            assertNotNull(data)
            assertEquals(listOf("a/b", "c/d"), data.preference)
            assertEquals(3, data.raceFields.size)

            val saved = bridge.saveAutoRoute(
                originalRaw = data.raw,
                preference = listOf("c/d", "a/b"),
                flagshipModels = listOf("x/y"),
                fallbackModels = listOf("e/f", "g/h"),
                fallbackRace = true,
                specifiedModelFallback = false,
                raceValues = mapOf("keys" to "5", "hedge_seconds" to "1.25"),
                raceBools = mapOf("quality_grace" to false),
            )
            assertTrue(saved.isSuccess, "保存失败：${saved.exceptionOrNull()?.message}")
            assertTrue(File(dir, "auto_route.json.bak").isFile)

            val reloaded = bridge.loadAutoRoute().data
            assertNotNull(reloaded)
            assertEquals(listOf("c/d", "a/b"), reloaded.preference)
            assertEquals(listOf("x/y"), reloaded.flagshipModels)
            assertEquals(listOf("e/f", "g/h"), reloaded.fallbackModels)
            assertTrue(reloaded.fallbackRace)
            assertFalse(reloaded.specifiedModelFallback)
            assertEquals("5", reloaded.raceFields.first { it.key == "keys" }.numberText)
            assertEquals("1.25", reloaded.raceFields.first { it.key == "hedge_seconds" }.numberText)
            assertFalse(reloaded.raceFields.first { it.key == "quality_grace" }.boolValue)

            val rawObj = Json.parseToJsonElement(File(dir, "auto_route.json").readText()).jsonObject
            assertEquals("本文件 > admin_settings DB > 代码默认值", rawObj["_说明"]?.jsonPrimitive?.content)
            assertTrue(rawObj.containsKey("unrelated"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoRouteRejectsNonNumericRaceValue() {
        val dir = Files.createTempDirectory("abz-legacy-auto-bad").toFile()
        try {
            File(dir, "auto_route.json").writeText(
                """{"preference":[],"flagship_models":[],"fallback_models":[],"race":{"keys":3}}""",
            )
            val bridge = LegacyBridge(dir.absolutePath)
            val data = bridge.loadAutoRoute().data
            assertNotNull(data)
            val res = bridge.saveAutoRoute(
                originalRaw = data.raw,
                preference = emptyList(),
                flagshipModels = emptyList(),
                fallbackModels = emptyList(),
                fallbackRace = false,
                specifiedModelFallback = false,
                raceValues = mapOf("keys" to "abc"),
                raceBools = emptyMap(),
            )
            assertTrue(res.isFailure)
            assertTrue(res.exceptionOrNull()?.message?.contains("keys") == true)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun modelFilterSkipsNonChatModels() {
        assertTrue(LegacyBridge.isChatModel("moonshotai/kimi-k3.1-pro"))
        assertTrue(LegacyBridge.isChatModel("agnes-3.0-pro"))
        assertTrue(LegacyBridge.isChatModel("amd/DeepSeek-V4.1-Flash"))
        assertTrue(LegacyBridge.isChatModel("qwen/qwen4-35b-a3b"))
        assertFalse(LegacyBridge.isChatModel("agnes-image-2.1-flash"))
        assertFalse(LegacyBridge.isChatModel("amd/Clef"))
        assertFalse(LegacyBridge.isChatModel("amd/d3"))
        assertFalse(LegacyBridge.isChatModel("amd/d3-flash"))
        assertFalse(LegacyBridge.isChatModel("agnes-2.5-pro-alpha"))
        assertFalse(LegacyBridge.isChatModel("nvidia/nemotron-3.5-decision-8b"))
        assertFalse(LegacyBridge.isChatModel("agnes-video-2.0-flash"))
        assertFalse(LegacyBridge.isChatModel("nvidia/llama-3.1-nemoguard-8b-topic-control"))
        assertFalse(LegacyBridge.isChatModel("nvidia/riva-translate-4b-instruct-v2"))
        assertFalse(LegacyBridge.isChatModel("google/paligemma"))
    }
}