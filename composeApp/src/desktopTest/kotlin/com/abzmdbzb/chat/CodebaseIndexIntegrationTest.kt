package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.index.CodebaseIndexStore
import com.abzmdbzb.chat.core.model.AgentAccessMode
import com.abzmdbzb.chat.core.model.EmbeddingProviderConfig
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.platformDataDir
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CodebaseIndexIntegrationTest {
    @Test
    fun incrementalVectorCacheHybridSearchToolAndClearWorkEndToEnd() = runBlocking {
        val home = Files.createTempDirectory("abz-code-index-home").toFile()
        val priorData = System.getProperty("abzmdbzb.dataDir")
        val priorHome = System.getProperty("user.home")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val embeddedInputs = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        var controller: AppController? = null
        try {
            System.setProperty("user.home", home.absolutePath)
            System.setProperty("abzmdbzb.dataDir", File(home, ".abzmdbzb-chat").absolutePath)

            server.createContext("/v1/embeddings") { ex ->
                ex.use {
                    val body = it.requestBody.bufferedReader().readText()
                    val root = Json.parseToJsonElement(body).jsonObject
                    val inputs = root["input"]!!.jsonArray.map { el -> el.jsonPrimitive.content }
                    embeddedInputs.addAll(inputs)
                    val dataJson = inputs.mapIndexed { idx, text ->
                        val lower = text.lowercase()
                        val d0 = if (listOf("auth", "token", "login", "登录", "鉴权").any { lower.contains(it) }) 1f else 0f
                        val d1 = if (listOf("image", "bitmap", "compress").any { lower.contains(it) }) 1f else 0f
                        val vec = floatArrayOf(d0, d1, 0.2f) + FloatArray(13) { 0.01f }
                        val vecStr = vec.joinToString(",", "[", "]")
                        """{"index":$idx,"embedding":$vecStr}"""
                    }.joinToString(",")
                    val payload = """{"data":[$dataJson]}""".toByteArray(Charsets.UTF_8)
                    it.responseHeaders.set("Content-Type", "application/json")
                    it.sendResponseHeaders(200, payload.size.toLong())
                    it.responseBody.use { out -> out.write(payload) }
                }
            }
            server.start()

            val projectDir = File(home, "Project").apply { mkdirs() }
            val srcDir = File(projectDir, "src").apply { mkdirs() }
            File(srcDir, "AuthService.kt").writeText(
                "package demo\nclass AuthService {\n    fun loginWithToken(token: String): Boolean = token.isNotBlank()\n}\n",
                Charsets.UTF_8,
            )
            File(srcDir, "ImageCompressor.kt").writeText(
                "package demo\nclass ImageCompressor {\n    fun compressBitmap() = Unit\n}\n",
                Charsets.UTF_8,
            )
            File(projectDir, "build").mkdirs()
            File(projectDir, "build/Generated.kt").writeText("class BuildGeneratedShouldBeIgnored", Charsets.UTF_8)
            File(projectDir, ".env").writeText("SECRET=should-not-index", Charsets.UTF_8)

            val base = localTestConfig()
            ConfigStore().save(base.copy(
                settings = base.settings.copy(
                    agentAccessMode = AgentAccessMode.AUTO,
                    semanticMemoryEnabled = false,
                    indexModel = "custom:emb-test",
                    embeddingProviders = listOf(EmbeddingProviderConfig(
                        id = "emb-test", name = "本地测试嵌入",
                        baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                        apiKey = "k", model = "mock-embed", dimensions = 16, enabled = true,
                    )),
                ),
            ))

            val app = AppController(scope)
            controller = app
            app.createWorkspace(projectDir.absolutePath)

            app.buildCodebaseIndex(forceRebuild = false)
            until { !app.codeIndexBuilding }
            assertTrue(app.codeIndexStatus.startsWith("索引完成"), app.codeIndexStatus)
            assertTrue(app.codeIndexChunkCount >= 2, app.codeIndexStatus)
            assertTrue(embeddedInputs.isNotEmpty())

            val store = CodebaseIndexStore(projectDir.absolutePath, platformDataDir())
            val persisted = store.load()
            assertTrue(persisted.chunks.isNotEmpty())
            assertTrue(persisted.chunks.none { it.path.contains("build/") || it.path.contains(".env") || it.path.contains("node_modules") })

            // 未修改文件再次增量构建：全部向量从缓存复用，不发起新的嵌入输入请求。
            val inputCountBeforeSecond = embeddedInputs.size
            app.buildCodebaseIndex(forceRebuild = false)
            until { !app.codeIndexBuilding }
            assertEquals(inputCountBeforeSecond, embeddedInputs.size, "未变化的代码片段不应重复请求嵌入向量")

            // 修改单个文件：只增量嵌入变化文件的新片段。
            File(srcDir, "AuthService.kt").appendText("\nfun extraSessionAudit() = \"audit-trace\"\n", Charsets.UTF_8)
            app.buildCodebaseIndex(forceRebuild = false)
            until { !app.codeIndexBuilding }
            val addedInputs = embeddedInputs.size - inputCountBeforeSecond
            assertTrue(addedInputs > 0 && addedInputs < persisted.chunks.size, "增量嵌入数量应只覆盖变动文件，实际新增 $addedInputs")

            // 通过内置只读工具 codebase_search 检索代码片段。
            val registry = requireNotNull(app.pluginManager.toolRegistry)
            val searchTool = registry.get("codebase_search")
            requireNotNull(searchTool)
            assertTrue(searchTool.readOnly)
            val args = Json.parseToJsonElement("""{"query":"AuthService 登录 token","limit":5}""").jsonObject
            val result = registry.execute("codebase_search", args)
            assertTrue(result.isSuccess, result.exceptionOrNull()?.message)
            assertTrue(result.getOrThrow().contains("AuthService.kt"), result.getOrThrow())

            // 独立代码索引文件与语义记忆索引文件分开存储。
            val memoryIndexFile = File(platformDataDir(), "semantic_index.json")
            assertTrue(!memoryIndexFile.exists())

            app.clearCodebaseIndex()
            assertEquals(0, app.codeIndexChunkCount)
            assertTrue(store.load().chunks.isEmpty())
        } finally {
            controller?.shutdown()
            scope.cancel()
            server.stop(0)
            (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
            if (priorData == null) System.clearProperty("abzmdbzb.dataDir") else System.setProperty("abzmdbzb.dataDir", priorData)
            System.setProperty("user.home", priorHome)
            home.deleteRecursively()
        }
    }

    private suspend fun until(timeoutMs: Long = 15_000, condition: () -> Boolean) = withTimeout(timeoutMs) {
        while (!condition()) delay(25)
    }
}
