package com.abzmdbzb.chat.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

private fun Headers.toFlatMap(): Map<String, String> =
    names().associateWith { values(it).joinToString(",") }

private fun parseHttpProxy(proxyUrl: String): Proxy? {
    val raw = proxyUrl.trim()
    if (raw.isEmpty()) return null
    val normalized = if (raw.contains("://")) raw else "http://$raw"
    val uri = URI(normalized)
    val host = uri.host ?: return null
    val port = if (uri.port > 0) uri.port else 8080
    return Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
}

class OkHttpTransport(proxyUrl: String = "") : HttpTransport {
    private val clientProxy: Proxy? = parseHttpProxy(proxyUrl)

    private val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .apply { clientProxy?.let { proxy(it) } }
        .build()

    private val gatewayClient by lazy {
        streamClient.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
    }

    private val callClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .apply { clientProxy?.let { proxy(it) } }
        .build()

    private fun gzipBody(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = java.io.ByteArrayOutputStream(bytes.size / 4 + 64)
        java.util.zip.GZIPOutputStream(out).use { gz -> gz.write(bytes) }
        return out.toByteArray()
    }

    private fun buildRequest(req: HttpRequest): Request {
        val builder = Request.Builder().url(req.url)
        req.headers.forEach { (k, v) -> builder.header(k, v) }
        val method = req.method.uppercase()
        val raw = req.body ?: ""
        val compressed = if (req.gzipBody && raw.isNotEmpty()) gzipBody(raw) else null
        if (compressed != null) builder.header("Content-Encoding", "gzip")
        val body = (compressed ?: raw.toByteArray(Charsets.UTF_8))
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(body)
            else -> builder.method(method, body)
        }
        return builder.build()
    }

    private fun timeoutClient(base: OkHttpClient, readTimeoutMs: Long): OkHttpClient {
        val read = readTimeoutMs.coerceAtLeast(100L)
        val connect = minOf(20_000L, read)
        return base.newBuilder()
            .connectTimeout(connect, TimeUnit.MILLISECONDS)
            .readTimeout(read, TimeUnit.MILLISECONDS)
            .build()
    }

    override fun stream(request: HttpRequest): Flow<String> = responses(request)

    internal fun responses(
        request: HttpRequest,
        concurrency: Int? = null,
        whole: Boolean = false,
        singleJson: Boolean = false,
    ): Flow<String> = callbackFlow {
        val producerScope = this
        val client = if (request.gatewayStream) gatewayClient else streamClient
        if (concurrency != null) {
            val dispatcher = client.dispatcher
            if (dispatcher.maxRequests < concurrency) dispatcher.maxRequests = concurrency
            if (dispatcher.maxRequestsPerHost != concurrency) dispatcher.maxRequestsPerHost = concurrency
        }
        val call = timeoutClient(client, request.readTimeoutMs).newCall(buildRequest(request))
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                close(e)
            }

            override fun onResponse(call: Call, response: Response) {
                var failure: Throwable? = null
                try {
                    response.use {
                        if (!it.isSuccessful) {
                            val body = it.body?.string().orEmpty()
                            throw HttpStatusException(it.code, body, it.headers.toFlatMap())
                        }
                        if (whole) {
                            trySendBlocking(it.body?.string().orEmpty())
                            return
                        }
                        val source = it.body?.source() ?: return
                        val jsonBody = singleJson && it.header("Content-Type")?.substringBefore(';')?.trim().equals("application/json", true)
                        while (producerScope.isActive) {
                            val line = source.readUtf8Line() ?: break
                            if (jsonBody && line.trimStart().startsWith('{') && !line.trimEnd().endsWith('}')) {
                                trySendBlocking(line + "\n" + source.readUtf8())
                                return
                            }
                            if ((request.gatewayStream || line.isNotEmpty()) && trySendBlocking(line).isFailure) return
                        }
                    }
                } catch (t: Throwable) {
                    failure = t
                } finally {
                    if (response.protocol == Protocol.HTTP_1_0 && !response.header("Connection").equals("keep-alive", true)) {
                        streamClient.connectionPool.evictAll()
                    }
                    close(failure)
                }
            }
        })
        awaitClose { call.cancel() }
    }

    override suspend fun execute(request: HttpRequest): HttpResult = suspendCancellableCoroutine { continuation ->
        val call = timeoutClient(callClient, request.readTimeoutMs).newCall(buildRequest(request))
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use { HttpResult(it.code, it.body?.string().orEmpty(), it.headers.toFlatMap()) }
                })
            }
        })
    }

    override suspend fun download(request: HttpRequest, destPath: String): Long = withContext(Dispatchers.IO) {
        val resp = timeoutClient(callClient, request.readTimeoutMs).newCall(buildRequest(request)).execute()
        resp.use {
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, resp.body?.string().orEmpty(), resp.headers.toFlatMap())
            val file = java.io.File(destPath)
            file.parentFile?.mkdirs()
            val input = resp.body?.byteStream() ?: return@use 0L
            input.use { src ->
                file.outputStream().use { dst -> src.copyTo(dst) }
            }
            file.length()
        }
    }

    override suspend fun downloadBytes(request: HttpRequest): ByteArray = withContext(Dispatchers.IO) {
        val resp = timeoutClient(callClient, request.readTimeoutMs).newCall(buildRequest(request)).execute()
        resp.use {
            if (!resp.isSuccessful) throw HttpStatusException(resp.code, resp.body?.string().orEmpty(), resp.headers.toFlatMap())
            resp.body?.bytes() ?: ByteArray(0)
        }
    }
}

actual fun createHttpTransport(): HttpTransport = OkHttpTransport()

actual fun createHttpTransport(proxyUrl: String): HttpTransport = OkHttpTransport(proxyUrl)