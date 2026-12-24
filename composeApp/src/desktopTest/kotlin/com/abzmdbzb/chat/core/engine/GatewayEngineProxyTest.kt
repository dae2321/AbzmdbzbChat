package com.abzmdbzb.chat.core.engine

import com.abzmdbzb.chat.core.model.KeyConfig
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.net.HttpRequest
import com.abzmdbzb.chat.core.net.HttpResult
import com.abzmdbzb.chat.core.net.HttpTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GatewayEngineProxyTest {

    private class RecordingTransport : HttpTransport {
        var executeCalls = 0
        override fun stream(request: HttpRequest): Flow<String> = emptyFlow()
        override suspend fun execute(request: HttpRequest): HttpResult {
            executeCalls++
            return HttpResult(200, """{"data":[{"id":"m1"}]}""")
        }
    }

    @Test
    fun providerProxyUrlRoutesOnlyThatProviderThroughProxiedTransport() = runBlocking {
        val direct = RecordingTransport()
        val proxied = RecordingTransport()
        val engine = GatewayEngine(direct, transportForProxy = { proxied })
        val key = KeyConfig(apiKey = "k")
        val agnes = ProviderConfig(
            name = "Agnes AI",
            baseUrl = "https://apihub.agnes-ai.com/v1",
            keys = listOf(key),
            models = listOf("m1"),
            proxyUrl = "http://127.0.0.1:7897",
        )
        val nvidia = ProviderConfig(
            name = "NVIDIA",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            keys = listOf(key),
            models = listOf("m1"),
        )

        val viaProxy = engine.fetchUpstreamModelsBody(agnes, key)
        assertTrue(viaProxy.isSuccess)
        assertEquals(1, proxied.executeCalls)
        assertEquals(0, direct.executeCalls)

        val viaDirect = engine.fetchUpstreamModelsBody(nvidia, key)
        assertTrue(viaDirect.isSuccess)
        assertEquals(1, direct.executeCalls)
        assertEquals(1, proxied.executeCalls)
    }
}