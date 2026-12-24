package com.abzmdbzb.chat.core.net

import kotlinx.coroutines.flow.Flow

/** 一次 HTTP 请求描述（平台无关）。 */
data class HttpRequest(
    val url: String,
    val method: String = "POST",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val readTimeoutMs: Long = 180_000,
)

data class HttpResult(
    val code: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    val isSuccessful: Boolean get() = code in 200..299
}

/** 上游返回非 2xx 状态码。 */
class HttpStatusException(
    val code: Int,
    val responseBody: String,
    val headers: Map<String, String> = emptyMap(),
) : Exception("HTTP $code: ${responseBody.take(300)}")

/**
 * 网络传输抽象：commonMain 的网关核心只依赖这个接口，
 * Android / Desktop 各自用 OkHttp 实现。
 */
interface HttpTransport {
    /** 流式 POST/GET：逐行返回响应体（SSE 的 `data: ...` 行或 NDJSON 行）。非 2xx 时抛 [HttpStatusException]。 */
    fun stream(request: HttpRequest): Flow<String>

    /** 普通一次性请求（/models、非流式对话、连通性测试）。 */
    suspend fun execute(request: HttpRequest): HttpResult
}

expect fun createHttpTransport(): HttpTransport