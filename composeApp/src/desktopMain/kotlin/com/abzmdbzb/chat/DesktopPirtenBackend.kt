package com.abzmdbzb.chat

import com.abzmdbzb.chat.core.remote.PirtenBackend
import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.terminal.terminateTree
import com.abzmdbzb.chat.model.PirtenSession
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

internal class DesktopPirtenBackend : PirtenBackend {
    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.num(key: String) = str(key).toIntOrNull() ?: 0

    private val installLock = Mutex()
    private val windows = File.separatorChar == '\\'
    private val arch = when (System.getProperty("os.arch").lowercase()) {
        "amd64", "x86_64" -> "x86_64"
        "aarch64", "arm64" -> "aarch64"
        else -> ""
    }
    private val cliRoot get() = File(platformDataDir(), "pirten-cli/runtime-0.180.0-$arch")

    private fun executable(directory: File): File? {
        val name = if (windows) "codex.exe" else "codex"
        val local = File(System.getProperty("user.home"), ".local/bin")
        return (System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it) } + listOf(local, cliRoot))
            .filter { it.isAbsolute }.map { File(it, name) }
            .firstOrNull { it.isFile && !it.canonicalFile.toPath().startsWith(directory.toPath()) }
    }

    override suspend fun prepare(directory: String) = withContext(Dispatchers.IO) {
        installLock.withLock {
            val project = File(directory).canonicalFile
            check(directory.isNotBlank() && project.isDirectory) { "请先选择可公开的个人项目目录" }
            if (executable(project) != null) return@withLock
            check(windows && arch.isNotEmpty()) { "此平台无法自动安装，请使用 Windows x64 或 ARM64" }
            val root = cliRoot.canonicalFile
            check(!root.toPath().startsWith(project.toPath()) && !root.exists()) { "安装目录冲突，未覆盖已有文件" }
            val expected = if (arch == "aarch64") "23a44a66f239fbde84c226c1f7b60fd921117187b37c9081007f92a22f3051d7"
                else "d2255d6a79415c27b146af88255f6ea66844340f9d225bc1dda47be851fcf271"
            val binary = "codex-$arch-pc-windows-msvc.exe"
            val source = java.net.URI("https://github.com/openai/codex/releases/download/rust-v0.180.0/$binary.zip")
            val parent = Files.createDirectories(root.parentFile.toPath())
            val temp = Files.createTempDirectory(parent, "codex-install-")
            try {
                val archive = temp.resolve("release.zip")
                val digest = MessageDigest.getInstance("SHA-256")
                val connection = source.toURL().openConnection().apply { connectTimeout = 20000; readTimeout = 60000 }
                java.security.DigestInputStream(connection.getInputStream(), digest).use { input ->
                    Files.newOutputStream(archive).use { output ->
                        val buf = ByteArray(65536)
                        var bytes = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buf)
                            if (count < 0) break
                            bytes += count
                            check(bytes <= 230000000) { "Codex 安装包大小异常" }
                            output.write(buf, 0, count)
                        }
                    }
                }
                check(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "Codex 安装包校验失败，已终止安装" }
                val dest = Files.createDirectory(temp.resolve("bin"))
                ZipInputStream(Files.newInputStream(archive).buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val file = dest.resolve(entry.name).normalize()
                        check(file.startsWith(dest)) { "安装包路径异常" }
                        if (entry.isDirectory) Files.createDirectories(file) else {
                            Files.createDirectories(file.parent)
                            Files.copy(zip, file)
                        }
                    }
                }
                val exe = dest.toFile().walkTopDown().firstOrNull { it.isFile && it.name in setOf(binary, "codex.exe") }
                    ?: error("官方安装包未找到 Codex CLI")
                if (exe.name != "codex.exe") Files.move(exe.toPath(), exe.resolveSibling("codex.exe").toPath())
                currentCoroutineContext().ensureActive()
                Files.move(exe.parentFile.toPath(), root.toPath())
                check(executable(project) != null) { "Codex CLI 安装未完成" }
            } finally {
                temp.toFile().deleteRecursively()
            }
        }
    }

    private val instructions by lazy {
        checkNotNull(javaClass.getResourceAsStream("/pirten/AGENTS.md")) { "缺少 Pirten 官方规则适配文档，未启动 CLI" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
    private val sections by lazy {
        instructions.lineSequence().filter { it.startsWith("## ") }.toList().takeLast(5).also { check(it.size == 5) }
    }

    private fun validHandoff(content: String): Boolean {
        val lines = content.lines().map { it.trim() }
        val positions = sections.map { lines.indexOf(it) }
        if (positions.first() < 0 || positions.zipWithNext().any { (a, b) -> a >= b }) return false
        return positions.all { start ->
            lines.asSequence().drop(start + 1).takeWhile { !it.startsWith("## ") }
                .any { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("<!--") }
        }
    }

    private fun prepareInstructions(directory: File, id: String): File {
        check(directory.isDirectory && id.matches(Regex("pirten_[a-zA-Z0-9_-]+"))) { "项目目录或本地会话标识无效" }
        val home = File(platformDataDir(), "pirten-cli/$id").canonicalFile
        check(!home.toPath().startsWith(directory.toPath())) { "请选择不包含客户端数据目录的独立项目" }
        check(home.isDirectory || home.mkdirs()) { "无法创建独立 Codex 目录" }
        val target = File(home, "AGENTS.md")
        val override = File(home, "AGENTS.override.md")
        check(!Files.isSymbolicLink(target.toPath()) && !Files.isSymbolicLink(override.toPath()) &&
            (!override.exists() || override.readText().isBlank())) { "独立 Codex 目录存在指令覆盖，已保留原文件并暂停" }
        if (!target.exists()) {
            Files.writeString(target.toPath(), instructions, java.nio.file.StandardOpenOption.CREATE_NEW)
        }
        check(target.readText().trim() == instructions.trim()) { "独立 Codex 指令文档与内置规则不同，未覆盖已有文件，已暂停" }
        return target
    }

    private fun start(directory: File, home: File, token: String, model: String): Process {
        val exe = executable(directory) ?: error("未找到 Codex CLI，请重新打开 Pirten 编程入口")
        val config = listOf(
            "model_provider=\"pirten\"", "model=\"$model\"",
            "model_providers.pirten.name=\"Pirten\"",
            "model_providers.pirten.base_url=\"${PirtenBackend.URL}\"",
            "model_providers.pirten.wire_api=\"responses\"",
            "model_providers.pirten.env_key=\"PIRTEN_API_KEY\"",
            "model_providers.pirten.supports_websockets=true",
            "model_providers.pirten.request_max_retries=0",
            "model_providers.pirten.stream_max_retries=0",
            "model_auto_compact_token_limit=1000000", "approvals_reviewer=\"user\"",
            "shell_environment_policy.inherit=\"core\"",
            "shell_environment_policy.exclude=[\"PIRTEN_API_KEY\",\"OPENAI_API_KEY\",\"CODEX_API_KEY\"]",
            "features.multi_agent=false", "analytics.enabled=false",
        )
        val command = listOf(exe.absolutePath, "app-server", "--stdio") + config.flatMap { listOf("-c", it) }
        return ProcessBuilder(command).directory(directory).redirectError(ProcessBuilder.Redirect.DISCARD).apply {
            environment().apply {
                remove("OPENAI_API_KEY")
                remove("OPENAI_BASE_URL")
                remove("CODEX_API_KEY")
                put("CODEX_HOME", home.path)
                put("PIRTEN_API_KEY", token)
            }
        }.start()
    }

    override suspend fun run(
        localId: String, session: PirtenSession, key: String, text: String, readOnly: Boolean,
        model: String, effort: String,
        persist: (PirtenSession) -> Unit, render: (String, String, UsageInfo?) -> Unit,
        approve: suspend (String, String) -> Boolean,
    ): Unit = coroutineScope {
        val effectiveModel = model.ifBlank { session.model }.ifBlank { PirtenBackend.MODEL }
        val directory = File(session.directory).canonicalFile
        val handoffFile = File(directory, "HANDOFF.md")
        fun handoff(): String = if (!Files.isSymbolicLink(handoffFile.toPath()) && handoffFile.isFile &&
            handoffFile.length() in 1L..131072L) handoffFile.readText() else ""
        val previous = withContext(Dispatchers.IO) { handoff() }
        val continuing = session.handoff.isNotBlank()
        check(!continuing || previous == session.handoff) { "交接文件缺失或已变化，已暂停接续，请核对项目中的 HANDOFF.md" }
        var state = session
        check(state.calls < 95 && state.inputTokens < 230000) { "原线程已接近上游限制，未确认交接，已暂停" }
        val document = withContext(Dispatchers.IO) { prepareInstructions(directory, localId) }
        val process = start(directory, document.parentFile, key, effectiveModel)
        val lines = Channel<String>(64)
        val reader = launch(Dispatchers.IO) {
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                    while (isActive) lines.send(input.readLine() ?: break)
                }
            } catch (_: java.io.IOException) {
            } finally {
                lines.close()
            }
        }
        val output = process.outputStream.bufferedWriter(Charsets.UTF_8)
        suspend fun send(message: JsonObject) = withContext(Dispatchers.IO) {
            output.write(message.toString())
            output.newLine()
            output.flush()
        }
        suspend fun request(id: Int, method: String, params: JsonObject) = send(buildJsonObject {
            put("id", id)
            put("method", method)
            put("params", params)
        })
        val messages = linkedMapOf<String, String>()
        val changes = mutableMapOf<String, String>()
        var usage: UsageInfo? = null
        var status = "正在启动 Codex CLI"
        fun show() = render(messages.values.joinToString("\n\n").replace(key, "[已隐藏]"), status, usage)
        var turnId = ""
        var steering = false
        var lastUsage = -1L
        var finished = false
        val checkpoint = "现在按 Pirten 指令收尾，写入并回读项目根目录 HANDOFF.md。按顺序使用以下二级标题，每节写明实际内容，完成后停止。\n" +
            sections.joinToString("\n")
        fun input(value: String) = buildJsonArray {
            addJsonObject { put("type", "text"); put("text", value); putJsonArray("text_elements") {} }
        }
        suspend fun handleRequest(id: JsonElement, method: String, params: JsonObject) {
            val command = method == "item/commandExecution/requestApproval"
            val file = method == "item/fileChange/requestApproval"
            val details = listOf(params.str("reason"), params.str("cwd"), params.str("command"), params.str("grantRoot"),
                params["additionalPermissions"]?.toString().orEmpty(),
                changes[params.str("itemId")].orEmpty()).filter { it.isNotBlank() }.joinToString("\n")
            val allowed = (command || file) && !readOnly && (!command || params.str("command").isNotBlank()) &&
                params.str("threadId") == state.threadId &&
                params.str("turnId") == turnId && details.isNotBlank() &&
                approve(if (command) "run_command" else "apply_patch", details.replace(key, "[已隐藏]"))
            send(buildJsonObject {
                put("id", id)
                if (command || file) putJsonObject("result") { put("decision", if (allowed) "accept" else "decline") }
                else putJsonObject("error") { put("code", -32601); put("message", "Unsupported request") }
            })
        }
        suspend fun next(): JsonObject {
            val line = lines.receiveCatching().getOrNull()
            check(line != null) { "本机 Codex CLI 已退出，请检查版本、配置及项目权限。原会话已保留。" }
            return Json.parseToJsonElement(line).jsonObject
        }
        suspend fun result(id: Int): JsonObject = withTimeoutOrNull(60000L) {
            var response: JsonObject? = null
            while (response == null) {
                val msg = next()
                if ("method" in msg) {
                    if ("id" in msg) handleRequest(msg.getValue("id"), msg.str("method"), msg.obj("params"))
                } else if (msg.num("id") == id) {
                    check("error" !in msg) { "Codex CLI 无法完成$status，已保留原对话，未切换上游。" }
                    response = msg.obj("result")
                }
            }
            response
        } ?: error("Codex CLI 等待超时，已暂停，未自动重试")
        try {
            request(1, "initialize", buildJsonObject {
                putJsonObject("clientInfo") { put("name", "abzmdbzb_chat"); put("version", "1.0") }
                putJsonObject("capabilities") {
                    put("experimentalApi", true)
                    put("requestAttestation", false)
                    put("requiredHumanApproval", true)
                }
            })
            result(1)
            send(buildJsonObject { put("method", "initialized"); putJsonObject("params") {} })
            val resume = state.threadId.isNotBlank()
            status = if (resume) "恢复原生线程" else "建立原生线程"
            show()
            request(2, if (resume) "thread/resume" else "thread/start", buildJsonObject {
                if (resume) put("threadId", state.threadId)
                put("cwd", directory.path)
                put("model", effectiveModel)
                put("modelProvider", "pirten")
                put("sandbox", if (readOnly) "read-only" else "workspace-write")
                put("approvalPolicy", "untrusted")
                put("approvalsReviewer", "user")
                put("developerInstructions", buildString {
                    append("遵守独立 CODEX_HOME 中的 Pirten AGENTS.md 和当前项目指令。按用户授权范围完成真实开发和验证。")
                    if (continuing) append("本次接续上个线程，先完整阅读项目根目录 HANDOFF.md 和所列关键文件，核对现状后从下一步继续。")
                })
            })
            val opened = result(2)
            val sources = opened["instructionSources"] as? JsonArray
            check(sources?.any { source ->
                runCatching { Files.isSameFile(File(source.jsonPrimitive.content).toPath(), document.toPath()) }.getOrDefault(false)
            } == true) {
                "Codex CLI 未确认加载 Pirten AGENTS.md，未发送任务。请检查 CLI 版本和独立目录。"
            }
            val thread = opened.obj("thread").str("id")
            check(thread.isNotBlank() && (!resume || state.threadId == thread) &&
                opened.str("model") == effectiveModel && opened.str("modelProvider") == "pirten" &&
                opened.str("approvalsReviewer") == "user" && opened.str("approvalPolicy") == "untrusted" &&
                opened.obj("sandbox").str("type") == (if (readOnly) "readOnly" else "workspaceWrite") &&
                File(opened.str("cwd")).canonicalFile == directory) { "Codex 返回的线程、目录、模型或审批策略不匹配，未发送消息" }
            state = state.copy(threadId = thread)
            persist(state)
            status = "提交当前任务"
            request(3, "turn/start", buildJsonObject {
                put("threadId", thread)
                put("input", input(text))
                put("model", effectiveModel)
                val turnEffort = when (effort.trim().lowercase()) {
                    "", "auto" -> ""
                    "off" -> "none"
                    else -> effort.trim().lowercase()
                }
                if (turnEffort.isNotEmpty()) put("effort", turnEffort)
            })
            turnId = result(3).obj("turn").str("id")
            check(turnId.isNotBlank()) { "Codex 未返回任务标识" }
            if (continuing) {
                state = state.copy(handoff = "")
                persist(state)
            }
            status = "Codex 正在处理"
            show()
            while (isActive) {
                val msg = next()
                val method = msg.str("method")
                val p = msg.obj("params")
                if ("id" in msg && method.isNotBlank()) {
                    handleRequest(msg.getValue("id"), method, p)
                    continue
                }
                if (p.str("threadId") != thread || (p.str("turnId").isNotBlank() && p.str("turnId") != turnId)) continue
                val item = p.obj("item")
                val itemId = item.str("id")
                when (method) {
                    "item/agentMessage/delta" -> {
                        val id = p.str("itemId")
                        messages[id] = messages[id].orEmpty() + p.str("delta")
                    }
                    "item/started", "item/completed" -> when (item.str("type")) {
                        "agentMessage" -> if (method == "item/completed") messages[itemId] = item.str("text")
                        "commandExecution" -> status = if (method == "item/started") "Codex 正在执行命令" else "命令状态 · " + item.str("status")
                        "fileChange" -> {
                            changes[itemId] = item["changes"]?.toString().orEmpty()
                            status = if (method == "item/started") "Codex 正在修改文件" else "文件修改 · " + item.str("status")
                        }
                        "contextCompaction" -> error("检测到上下文压缩，已暂停，请核对 CLI 配置")
                    }
                    "thread/tokenUsage/updated" -> {
                        val tokens = p.obj("tokenUsage")
                        val last = tokens.obj("last")
                        val total = tokens.obj("total").str("totalTokens").toLongOrNull() ?: continue
                        if (total <= lastUsage || total <= 0) continue
                        lastUsage = total
                        usage = UsageInfo(last.num("inputTokens"), last.num("outputTokens"), last.num("totalTokens"), last.num("cachedInputTokens"))
                        state = state.copy(calls = state.calls + 1, inputTokens = last.num("inputTokens"))
                        persist(state)
                        if (!steering && (state.calls >= 77 || state.inputTokens >= 180000)) {
                            steering = true
                            status = "正在准备同一窗口的后台交接"
                            request(4, "turn/steer", buildJsonObject {
                                put("threadId", thread)
                                put("expectedTurnId", turnId)
                                put("input", input(checkpoint))
                            })
                        }
                        if (state.calls >= 95 || state.inputTokens >= 230000) {
                            request(5, "turn/interrupt", buildJsonObject { put("threadId", thread); put("turnId", turnId) })
                            error("原生线程接近硬上限，已停止，未强行切换")
                        }
                    }
                    "turn/completed" -> {
                        val turn = p.obj("turn")
                        if (turn.str("id") != turnId) continue
                        finished = true
                        check(turn.str("status") == "completed") { "Codex 任务未正常完成，已保留原生线程。请核对额度、授权和工具执行状态。" }
                        val saved = withContext(Dispatchers.IO) { handoff() }
                        val verified = saved.isNotBlank() && saved != previous &&
                            validHandoff(saved) &&
                            !saved.contains(key) && !PirtenBackend.secret.containsMatchIn(saved)
                        if (verified && (steering || state.calls >= 77 || state.inputTokens >= 180000)) {
                            persist(PirtenSession(session.directory, handoff = saved))
                            messages["handoff"] = "已核对 HANDOFF.md。下次在这里发送消息时，Codex 将在后台接续。"
                        } else if (steering) {
                            messages["handoff"] = "未确认有效的 HANDOFF.md，已保留原线程。请在这里补充交接要求。"
                        }
                        if (messages.isEmpty()) messages["done"] = "Codex 已结束本轮，未返回文字。"
                        show()
                        return@coroutineScope
                    }
                    else -> continue
                }
                show()
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {

                if (!finished && turnId.isNotBlank() && process.isAlive) {
                    runCatching {
                        request(6, "turn/interrupt", buildJsonObject { put("threadId", state.threadId); put("turnId", turnId) })
                    }
                }
                runCatching { output.close() }
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.terminateTree()
                reader.cancel()
                lines.cancel()
            }
        }
    }
}
