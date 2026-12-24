package com.abzmdbzb.chat.core.net

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

class HttpTransportTimeoutTest {
    @Test
    fun executeAndStreamHonorPerRequestReadTimeout() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/slow") { ex ->
            Thread.sleep(900)
            val body = "ok".toByteArray()
            runCatching {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        server.start()
        val transport = OkHttpTransport()
        val url = "http://127.0.0.1:${server.address.port}/slow"
        try {
            val t0 = System.nanoTime()
            val err = runCatching {
                runBlocking { transport.execute(HttpRequest(url = url, method = "GET", readTimeoutMs = 250)) }
            }.exceptionOrNull()
            val elapsed = (System.nanoTime() - t0) / 1_000_000
            assertNotNull(err, "execute 应因读超时失败")
            assertTrue(elapsed < 700, "execute 应在 250ms 读超时附近返回，实际 ${elapsed}ms")

            val t1 = System.nanoTime()
            val streamErr = runCatching {
                runBlocking { transport.stream(HttpRequest(url = url, method = "GET", readTimeoutMs = 250)).toList() }
            }.exceptionOrNull()
            val streamElapsed = (System.nanoTime() - t1) / 1_000_000
            if (streamErr == null) fail("stream 应因读超时失败")
            assertTrue(streamElapsed < 700, "stream 应在 250ms 读超时附近返回，实际 ${streamElapsed}ms")
        } finally {
            server.stop(0)
            (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
        }
    }
}