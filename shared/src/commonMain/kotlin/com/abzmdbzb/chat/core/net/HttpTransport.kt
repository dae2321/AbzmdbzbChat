package com.abzmdbzb.chat.core.net

import kotlinx.coroutines.flow.Flow

/** 一次 HTTP 请求描述（平台无关）。 */
data class HttpRequest(
    val url: String,
    val method: String = "POST",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val readTimeoutMs: Long = 180_000,
    val gatewayStream: Boolean = false,
    /** 请求体是否以 gzip 压缩发送（仅当传输层实现支持时生效）。 */
    val gzipBody: Boolean = false,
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

    /** 下载二进制文件到本地路径（客户端更新包、插件包等），返回写入字节数。 */
    suspend fun download(request: HttpRequest, destPath: String): Long {
        throw UnsupportedOperationException("当前传输层不支持文件下载")
    }

    /** 下载二进制内容到内存（图片 / 视频生成结果），返回字节数组。 */
    suspend fun downloadBytes(request: HttpRequest): ByteArray {
        throw UnsupportedOperationException("当前传输层不支持二进制下载")
    }
}

expect fun createHttpTransport(): HttpTransport

/** 通过指定 HTTP 代理（如 `http://127.0.0.1:7897`）创建传输；用于按渠道绕过被阻断的上游。 */
expect fun createHttpTransport(proxyUrl: String): HttpTransport