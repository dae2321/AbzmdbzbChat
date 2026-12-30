package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.engine.ChatRequestContext
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 诊断日志：必须能看出「哪个模型、什么错误」，否则排查 502 / 连接中断时无从下手。
 */
class GatewayDiagnosticsLogTest {

    private fun readLog(dir: File): String = File(dir, "requests.log").readText()

    @Test
    fun recordsModelAndErrorForFailedRequests() {
        val dir = Files.createTempDirectory("abz-diag").toFile()
        try {
            val diagnostics = GatewayDiagnostics(dir.absolutePath)
            diagnostics.record(
                context = ChatRequestContext("req_1", "run_1", "step_1"),
                model = "z-ai/glm-5.3-flash",
                attempt = "",
                state = "failed",
                tool = "",
                attempts = 0,
                queueMs = 1,
                first = null,
                last = 0,
                elapsed = 5,
                error = "输入内容超过模型上下文，未提交上游（估算 900000 token，窗口 1048576 token）",
            )
            val text = readLog(dir)
            assertTrue("z-ai/glm-5.3-flash" in text, text)
            assertTrue("超过模型上下文" in text, text)
            assertTrue("\"model\"" in text, text)
            assertTrue("\"error\"" in text, text)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun successfulRequestsHaveNoErrorField() {
        val dir = Files.createTempDirectory("abz-diag-ok").toFile()
        try {
            val diagnostics = GatewayDiagnostics(dir.absolutePath)
            diagnostics.record(
                context = ChatRequestContext("req_2"),
                model = "amd/DeepSeek-V4.1-Flash",
                attempt = "a1",
                state = "ok",
                tool = "valid",
                attempts = 1,
                queueMs = 2,
                first = 100,
                last = 200,
                elapsed = 210,
            )
            val text = readLog(dir)
            assertTrue("amd/DeepSeek-V4.1-Flash" in text, text)
            assertTrue("\"error\"" !in text, text)
        } finally {
            dir.deleteRecursively()
        }
    }
}
