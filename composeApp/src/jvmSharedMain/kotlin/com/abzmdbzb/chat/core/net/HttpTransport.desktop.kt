package com.abzmdbzb.chat.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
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

    private val callClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .apply { clientProxy?.let { proxy(it) } }
        .build()

    private fun buildRequest(req: HttpRequest): Request {
        val builder = Request.Builder().url(req.url)
        req.headers.forEach { (k, v) -> builder.header(k, v) }
        val method = req.method.uppercase()
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(
                (req.body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType())
            )
            else -> builder.method(
                method,
                (req.body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType())
            )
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

    override fun stream(request: HttpRequest): Flow<String> = callbackFlow {
        val producerScope = this
        val call = timeoutClient(streamClient, request.readTimeoutMs).newCall(buildRequest(request))
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                close(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    if (!response.isSuccessful) {
                        val body = response.body?.string().orEmpty()
                        close(HttpStatusException(response.code, body, response.headers.toFlatMap()))
                        return
                    }
                    val source = response.body?.source()
                    if (source == null) {
                        close()
                        return
                    }
                    while (producerScope.isActive) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isNotEmpty()) {
                            if (!trySend(line).isSuccess) break
                        }
                    }
                    close()
                } catch (t: Throwable) {
                    close(t)
                } finally {
                    response.close()
                }
            }
        })
        awaitClose { call.cancel() }
    }

    override suspend fun execute(request: HttpRequest): HttpResult = withContext(Dispatchers.IO) {
        timeoutClient(callClient, request.readTimeoutMs).newCall(buildRequest(request)).execute().use { resp ->
            HttpResult(
                code = resp.code,
                body = resp.body?.string().orEmpty(),
                headers = resp.headers.toFlatMap(),
            )
        }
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