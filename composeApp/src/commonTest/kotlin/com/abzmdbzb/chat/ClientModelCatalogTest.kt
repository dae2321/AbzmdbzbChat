package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.remote.RemoteModelsResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientModelCatalogTest {
    @Test
    fun autoIsNotExposedAsSelectableOrDefaultModel() {
        val catalog = ClientModelCatalog(
            RemoteModelsResponse(
                models = listOf(
                    RemoteModelInfo(id = "auto"),
                    RemoteModelInfo(id = "amd/DeepSeek-V4-Flash", provider = "AMD"),
                    RemoteModelInfo(id = "z-ai/glm-5.3-flash", provider = "NVIDIA"),
                ),
                defaultModel = "auto",
            )
        )
        assertTrue(catalog.models.none { it.id == "auto" })
        assertEquals("amd/DeepSeek-V4-Flash", catalog.defaultModel)
    }

    @Test
    fun storedAutoSelectionFallsBackToRealDefault() {
        val catalog = ClientModelCatalog(
            RemoteModelsResponse(
                models = listOf(RemoteModelInfo(id = "auto"), RemoteModelInfo(id = "qwen/qwen4-35b-a3b")),
                defaultModel = "qwen/qwen4-35b-a3b",
            )
        )
        assertEquals("qwen/qwen4-35b-a3b", catalog.selection(com.abzmdbzb.chat.core.model.GatewayConfig(defaultModel = "auto")))
        assertTrue(catalog.options(com.abzmdbzb.chat.core.model.GatewayConfig()).none { it.key == "auto" })
    }
}
