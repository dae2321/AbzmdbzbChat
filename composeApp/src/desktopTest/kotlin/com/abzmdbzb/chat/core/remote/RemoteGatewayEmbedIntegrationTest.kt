package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.net.OkHttpTransport
import kotlinx.coroutines.runBlocking
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 手动联调测试：设置环境变量 ABZ_EMBED_E2E=1 后才会真正访问公网网关，
 * 用于确认客户端协议解析与线上自动发现嵌入模型链路一致。
 */
class RemoteGatewayEmbedIntegrationTest {
    private fun cos(a: List<Float>, b: List<Float>): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        return dot / (sqrt(na) * sqrt(nb))
    }

    @Test
    fun embedThroughPublicGateway() {
        if (System.getenv("ABZ_EMBED_E2E") != "1") return
        val client = RemoteGatewayClient(OkHttpTransport())
        val base = System.getenv("ABZ_GATEWAY_URL") ?: "https://abzmdbzb.cc.cd"
        val res = runBlocking {
            client.embed(base, "", listOf("部署网站时用了什么端口", "今天中午吃什么比较好"), dimensions = 1024)
        }.getOrThrow()
        assertEquals(2, res.vectors.size)
        assertTrue(res.vectors.all { it.size == 1024 }, "应返回 1024 维向量")
        assertTrue(res.model.contains("Embedding", ignoreCase = true), "应返回真实上游模型名：${res.model}")

        val q = runBlocking {
            client.embed(
                base,
                "",
                listOf("Instruct: Given a web search query, retrieve relevant passages that answer the query\nQuery: 之前部署网站用的端口是什么"),
                dimensions = 1024,
            )
        }.getOrThrow().vectors[0]
        val related = cos(q, res.vectors[0])
        val unrelated = cos(q, res.vectors[1])
        println("embed e2e model=${res.model} related=$related unrelated=$unrelated")
        assertTrue(related > unrelated + 0.15f, "相关句应明显比无关句更接近查询：$related vs $unrelated")
    }
}