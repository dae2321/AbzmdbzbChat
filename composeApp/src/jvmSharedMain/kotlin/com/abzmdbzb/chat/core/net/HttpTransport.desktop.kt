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
import java.util.concurrent.TimeUnit

private fun Headers.toFlatMap(): Map<String, String> =
    names().associateWith { values(it).joinToString(",") }

class OkHttpTransport : HttpTransport {
    private val streamClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val callClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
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

    override fun stream(request: HttpRequest): Flow<String> = callbackFlow {
        val producerScope = this
        val call = streamClient.newCall(buildRequest(request))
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
        callClient.newCall(buildRequest(request)).execute().use { resp ->
            HttpResult(
                code = resp.code,
                body = resp.body?.string().orEmpty(),
                headers = resp.headers.toFlatMap(),
            )
        }
    }
}

actual fun createHttpTransport(): HttpTransport = OkHttpTransport()