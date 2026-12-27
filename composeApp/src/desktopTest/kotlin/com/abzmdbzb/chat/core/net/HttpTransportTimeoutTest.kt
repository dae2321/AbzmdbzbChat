package com.abzmdbzb.chat.core.net

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

class HttpTransportTimeoutTest {
    @Test
    fun slowConsumerReceivesAllLinesInOrder() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val lines = (1..512).map { "data: $it" } + "data: [DONE]"
        val bytes = lines.joinToString("\n", postfix = "\n").toByteArray()
        server.createContext("/burst") { ex ->
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val received = mutableListOf<String>()
            runBlocking {
                val request = HttpRequest("http://127.0.0.1:${server.address.port}/burst", "GET")
                OkHttpTransport().stream(request).collect {
                    if (received.isEmpty()) kotlinx.coroutines.delay(100)
                    received.add(it)
                }
            }
            assertTrue(received == lines, "只收到了 ${received.size} / ${lines.size} 行")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun consecutivePostsDoNotReuseClosedHttp10ConnectionsOrResend() {
        val worker = Executors.newSingleThreadExecutor()
        val listen = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        try {
            val served = worker.submit<List<String>> {
                (1..3).map { i ->
                    listen.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream().bufferedReader()
                        var size = 0
                        while (true) {
                            val line = requireNotNull(input.readLine())
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", true)) size = line.substringAfter(':').trim().toInt()
                        }
                        val text = buildString { repeat(size) { append(input.read().toChar()) } }
                        val body = "reply$i\n"
                        val headers = "HTTP/1.0 200 OK\r\nContent-Length: ${body.length}\r\n\r\n"
                        socket.getOutputStream().write((headers + body).toByteArray())
                        text
                    }
                }
            }
            val transport = OkHttpTransport()
            runBlocking {
                for (i in 1..3) {
                    val req = HttpRequest("http://127.0.0.1:${listen.localPort}/chat", "POST", body = "request$i", readTimeoutMs = 3000)
                    assertEquals(listOf("reply$i"), transport.stream(req).toList())
                }
            }
            assertEquals(listOf("request1", "request2", "request3"), served.get(3, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            listen.close()
            worker.shutdownNow()
        }
    }

    @Test
    fun http11KeepsItsConnectionAcrossStreamingPosts() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val ports = java.util.concurrent.CopyOnWriteArrayList<Int>()
        server.createContext("/chat") { ex ->
            ports.add(ex.remoteAddress.port)
            val bytes = ex.requestBody.readBytes()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val transport = OkHttpTransport()
            runBlocking {
                for (i in 1..3) {
                    val req = HttpRequest("http://127.0.0.1:${server.address.port}/chat", "POST", body = "request$i", readTimeoutMs = 3000)
                    assertEquals(listOf("request$i"), transport.stream(req).toList())
                }
            }
            assertEquals(3, ports.size)
            assertEquals(1, ports.distinct().size)
        } finally {
            server.stop(0)
        }
    }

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