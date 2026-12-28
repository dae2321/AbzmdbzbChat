package com.abzmdbzb.chat.server

import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeAtomicTextFile
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

@Serializable
data class MihomoSettings(
    val enabled: Boolean = false,
    val subscriptionUrl: String = "",
    /** per_model = 每个模型独立直连/节点；balanced_single = 需要代理的模型共用综合最均衡单节点 */
    val policyMode: String = "per_model",
    val subscriptionIntervalSec: Int = 21600,
    val optimizeIntervalSec: Int = 1800,
    val directMaxLatencyMs: Long = 8000,
    val modelTestTimeoutMs: Long = 12000,
    val basePort: Int = 18080,
    val modelOverrides: Map<String, String> = emptyMap(),
    val manualNodes: Map<String, String> = emptyMap(),
)

@Serializable
internal data class MihomoState(
    val controllerPort: Int = 0,
    val secret: String = "",
    val slotPorts: Map<Int, Int> = emptyMap(),
    val pid: Long = 0,
)

data class ProxyNodeInfo(val name: String, val type: String = "")

/**
 * 内置 mihomo 代理内核进程管理器。
 * - 独立本地进程，仅监听 127.0.0.1；不开 TUN、不改系统代理、不触碰现有 Clash/7897 服务；
 * - 订阅通过 mihomo 原生 proxy-providers 下载与缓存（自动 YAML/base64 解析，不引入第三方 YAML 库）；
 * - 使用 JSON 写配置（YAML 超集）+ 多 HTTP listeners 绑定各自独立 select 分组，实现每个模型独立节点；
 * - 配置走本机 TCP external-controller（跨平台一致），带随机 secret。
 */
class MihomoProxyManager(val dataDir: String) {
    companion object {
        const val MIHOMO_VERSION = "v1.19.33"
        const val MODEL_SLOTS = 32
        const val PROBE_SLOTS = 4
        const val TOTAL_SLOTS = MODEL_SLOTS + PROBE_SLOTS

        /** 模型槽位 0..MODEL_SLOTS-1 -> 分组名；测速槽位 MODEL_SLOTS..TOTAL_SLOTS-1 -> PROBE-SLOT 分组名。 */
        fun groupForSlot(slot: Int): String =
            if (slot in 0 until MODEL_SLOTS) "MODEL-SLOT-${slot + 1}" else "PROBE-SLOT-${slot - MODEL_SLOTS + 1}"

        fun modelSlotGroup(slot: Int): String = "MODEL-SLOT-${slot + 1}"
        fun probeSlotGroup(probeIdx: Int): String = "PROBE-SLOT-${probeIdx + 1}"

        internal fun isRealNodeName(name: String, type: String): Boolean {
            val t = type.lowercase()
            if (t in setOf("direct", "reject", "selector", "urltest", "fallback", "loadbalance", "compatible")) return false
            return listOf("流量", "到期", "剩余", "重置", "套餐", "官网", "群聊").none { name.contains(it) }
        }

        internal fun maskSubscriptionUrl(url: String): String {
            val u = url.trim()
            if (u.length <= 24) return if (u.isBlank()) "" else "***"
            val idx = u.lastIndexOf('=')
            if (idx > 0 && u.length - idx > 8) return u.substring(0, idx + 1) + "****" + u.takeLast(4)
            return u.take(18) + "****" + u.takeLast(4)
        }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val settingsFile = File(dataDir, "proxy_config.json")
    private val stateFile = File(dataDir, "proxy_state.json")
    private val workDir = File(dataDir, "proxy-core")
    private val lock = Any()

    var settings: MihomoSettings = loadSettings()
        private set
    private var state: MihomoState = loadState()
    private var process: Process? = null
    private val operationMutex = Mutex()

    val isRunning: Boolean
        get() = synchronized(lock) { process?.isAlive == true }

    private fun loadSettings(): MihomoSettings =
        runCatching {
            val t = readTextFile(settingsFile.absolutePath)
            if (t != null) json.decodeFromString<MihomoSettings>(t) else MihomoSettings()
        }.getOrElse { MihomoSettings() }

    private fun loadState(): MihomoState =
        runCatching {
            val t = readTextFile(stateFile.absolutePath)
            if (t != null) json.decodeFromString<MihomoState>(t) else MihomoState()
        }.getOrElse { MihomoState() }

    private fun secureFile(f: File) {
        runCatching {
            f.setReadable(false, false)
            f.setReadable(true, true)
            f.setWritable(false, false)
            f.setWritable(true, true)
        }
    }

    private fun saveSettingsLocked() {
        writeAtomicTextFile(settingsFile.absolutePath, json.encodeToString(MihomoSettings.serializer(), settings))
        secureFile(settingsFile)
    }

    private fun saveStateLocked() {
        writeAtomicTextFile(stateFile.absolutePath, json.encodeToString(MihomoState.serializer(), state))
        secureFile(stateFile)
    }

    fun updateSettings(update: (MihomoSettings) -> MihomoSettings) = synchronized(lock) {
        settings = update(settings).let {
            it.copy(
                subscriptionIntervalSec = it.subscriptionIntervalSec.coerceIn(600, 86400),
                optimizeIntervalSec = it.optimizeIntervalSec.coerceIn(120, 21600),
                directMaxLatencyMs = it.directMaxLatencyMs.coerceIn(1000, 60000),
                modelTestTimeoutMs = it.modelTestTimeoutMs.coerceIn(3000, 60000),
            )
        }
        saveSettingsLocked()
    }

    fun currentSettings(): MihomoSettings = synchronized(lock) { settings }

    fun workDirPath(): String = workDir.absolutePath

    fun slotPort(slot: Int): Int? = synchronized(lock) { state.slotPorts[slot] }

    fun proxyUrlForSlot(slot: Int): String? {
        val p = slotPort(slot) ?: return null
        return "http://127.0.0.1:$p"
    }

    // ------------------------------------------------------------------
    // mihomo 二进制解析 / 自动下载
    // ------------------------------------------------------------------

    fun binaryFile(): File = File(workDir, "bin/mihomo${if (isWindows()) ".exe" else ""}")

    private fun isWindows(): Boolean = System.getProperty("os.name").lowercase().contains("win")

    fun resolveBinary(downloadProxyUrl: String = ""): File {
        System.getProperty("abz.mihomo.bin")?.trim()?.takeIf { it.isNotBlank() }?.let {
            val f = File(it)
            if (f.isFile && f.canExecute()) return f
        }
        System.getenv("ABZ_MIHOMO_BIN")?.trim()?.takeIf { it.isNotBlank() }?.let {
            val f = File(it)
            if (f.isFile && f.canExecute()) return f
        }
        val sys = System.getProperty("os.name").lowercase()
        if (sys.contains("linux")) {
            val candidates = listOf(
                "/usr/bin/verge-mihomo",
                "/usr/local/bin/mihomo",
                "/usr/bin/mihomo",
                "/opt/verge-mihomo",
            )
            for (p in candidates) {
                val f = File(p)
                if (f.isFile && f.canExecute()) return f
            }
        }
        val bin = binaryFile()
        if (bin.isFile && bin.canExecute()) return bin
        return downloadBinary(bin, downloadProxyUrl)
    }

    internal fun assetNameForPlatform(): Pair<String, String> {
        val arch = System.getProperty("os.arch").lowercase()
        return when {
            isWindows() -> "mihomo-windows-amd64-compatible-$MIHOMO_VERSION.zip" to "zip"
            System.getProperty("os.name").lowercase().contains("linux") && (arch == "aarch64" || arch == "arm64") ->
                "mihomo-linux-arm64-$MIHOMO_VERSION.gz" to "gz"
            else -> "mihomo-linux-amd64-$MIHOMO_VERSION.gz" to "gz"
        }
    }

    private fun downloadBinary(dest: File, proxyUrl: String): File {
        val (asset, ext) = assetNameForPlatform()
        val url = "https://github.com/MetaCubeX/mihomo/releases/download/$MIHOMO_VERSION/$asset"
        dest.parentFile?.mkdirs()
        workDir.mkdirs()
        val rawTmp = File(workDir, "mihomo-download.tmp")
        val urls = listOf(url)
        var lastErr: Exception? = null
        var downloaded = false
        for (u in urls) {
            val proxies = if (proxyUrl.isNotBlank()) listOf(null, proxyUrl) else listOf(null)
            for (px in proxies) {
                try {
                    val urlObj = URL(u)
                    val conn = if (px.isNullOrBlank()) urlObj.openConnection() else {
                        val purl = URL(px)
                        urlObj.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress(purl.host, purl.port)))
                    }
                    conn.connectTimeout = 30_000
                    conn.readTimeout = 180_000
                    (conn as? java.net.HttpURLConnection)?.instanceFollowRedirects = true
                    conn.getInputStream().use { input -> rawTmp.outputStream().use { output -> input.copyTo(output) } }
                    downloaded = true
                    break
                } catch (e: Exception) {
                    lastErr = e
                }
            }
            if (downloaded) break
        }
        if (!downloaded) throw IllegalStateException("下载 mihomo 内核失败：${lastErr?.message ?: "网络错误"}")
        try {
            val outTmp = File(workDir, "mihomo-bin.tmp")
            if (ext == "gz") {
                GZIPInputStream(rawTmp.inputStream()).use { gz -> outTmp.outputStream().use { gz.copyTo(it) } }
            } else {
                ZipInputStream(rawTmp.inputStream()).use { zin ->
                    var entry = zin.nextEntry
                    var copied = false
                    while (entry != null) {
                        if (!entry.isDirectory && entry.name.lowercase().endsWith(".exe")) {
                            outTmp.outputStream().use { zin.copyTo(it) }
                            copied = true
                            break
                        }
                        entry = zin.nextEntry
                    }
                    if (!copied) throw IllegalStateException("mihomo zip 内未找到 exe 可执行文件")
                }
            }
            if (!outTmp.renameTo(dest)) {
                outTmp.copyTo(dest, overwrite = true)
                outTmp.delete()
            }
            dest.setExecutable(true, false)
            return dest
        } finally {
            rawTmp.delete()
        }
    }

    // ------------------------------------------------------------------
    // 配置生成与进程生命周期
    // ------------------------------------------------------------------

    internal fun buildConfigJson(
        slotPorts: Map<Int, Int>,
        controllerPort: Int,
        secret: String,
        subUrl: String,
        subscriptionIntervalSec: Int,
    ): String {
        val root = buildJsonObject {
            put("port", 0)
            put("socks-port", 0)
            put("mixed-port", 0)
            put("redir-port", 0)
            put("tproxy-port", 0)
            put("allow-lan", false)
            put("bind-address", "127.0.0.1")
            put("mode", "rule")
            put("log-level", "warning")
            put("ipv6", false)
            put("external-controller", "127.0.0.1:$controllerPort")
            put("secret", secret)
            putJsonObject("tun") { put("enable", false) }
            putJsonObject("proxy-providers") {
                putJsonObject("sub") {
                    put("type", "http")
                    put("url", subUrl)
                    put("path", File(workDir, "providers/sub.yaml").absolutePath.replace("\\", "/"))
                    put("interval", subscriptionIntervalSec)
                    putJsonObject("header") {
                        putJsonArray("User-Agent") { add(kotlinx.serialization.json.JsonPrimitive("clash.meta")) }
                    }
                    putJsonObject("health-check") { put("enable", false) }
                }
            }
            putJsonArray("proxy-groups") {
                for (s in 0 until TOTAL_SLOTS) {
                    add(buildJsonObject {
                        put("name", groupForSlot(s))
                        put("type", "select")
                        putJsonArray("use") { add(kotlinx.serialization.json.JsonPrimitive("sub")) }
                        putJsonArray("proxies") { add(kotlinx.serialization.json.JsonPrimitive("DIRECT")) }
                    })
                }
            }
            putJsonArray("listeners") {
                for ((slot, p) in slotPorts.toSortedMap()) {
                    add(buildJsonObject {
                        put("name", "slot-$slot")
                        put("type", "http")
                        put("port", p)
                        put("proxy", groupForSlot(slot))
                    })
                }
            }
            putJsonArray("rules") { add(kotlinx.serialization.json.JsonPrimitive("MATCH,DIRECT")) }
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    private fun isPortFree(port: Int): Boolean =
        try {
            ServerSocket(port).use { true }
        } catch (_: Exception) {
            false
        }

    private fun pickFreePort(preferred: Int, reserved: MutableSet<Int>): Int {
        var p = preferred
        if (p !in 1024..65000 || p in reserved || !isPortFree(p)) {
            p = ServerSocket(0).use { it.localPort }
            while (p in reserved) p = ServerSocket(0).use { it.localPort }
        }
        reserved.add(p)
        return p
    }

    suspend fun ensureStarted(downloadProxyUrl: String = ""): Result<Unit> = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val s = currentSettings()
            if (s.subscriptionUrl.isBlank()) return@withContext Result.failure(IllegalArgumentException("未填写订阅链接"))
            val running = synchronized(lock) { process?.isAlive == true }
            if (running) {
                val ver = runCatching { apiGet("/version", 3000) }.getOrNull()
                if (ver != null && ver.first == 200) return@withContext Result.success(Unit)
                // 进程在但 API 无响应：先清理重启
                stopLocked()
            }

            workDir.mkdirs()
            File(workDir, "providers").mkdirs()
            cleanStalePidProcess()

            val bin = runCatching { resolveBinary(downloadProxyUrl) }.getOrElse {
                return@withContext Result.failure(IllegalStateException("mihomo 内核不可用：${it.message}"))
            }

            val reserved = mutableSetOf<Int>()
            val preferredController = state.controllerPort.takeIf { it > 0 } ?: s.basePort
            val ctrlPort = pickFreePort(preferredController, reserved)
            val ports = LinkedHashMap<Int, Int>()
            for (slot in 0 until TOTAL_SLOTS) {
                val pref = state.slotPorts[slot]?.takeIf { it !in reserved && isPortFree(it) } ?: (ctrlPort + 1 + slot)
                ports[slot] = pickFreePort(pref, reserved)
            }

            val secret = state.secret.ifBlank {
                Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also { java.security.SecureRandom().nextBytes(it) })
            }
            val cfgPath = File(workDir, "config.json")
            cfgPath.writeText(buildConfigJson(ports, ctrlPort, secret, s.subscriptionUrl.trim(), s.subscriptionIntervalSec), Charsets.UTF_8)
            secureFile(cfgPath)
            state = state.copy(controllerPort = ctrlPort, secret = secret, slotPorts = ports)
            synchronized(lock) { saveStateLocked() }

            val test = runCatching {
                ProcessBuilder(bin.absolutePath, "-t", "-d", workDir.absolutePath, "-f", cfgPath.absolutePath)
                    .redirectErrorStream(true).start().let { p ->
                        val out = p.inputStream.bufferedReader().readText()
                        val ok = p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0
                        ok to out.takeLast(300)
                    }
            }.getOrElse { false to (it.message ?: "执行失败") }
            if (test.first != true) {
                return@withContext Result.failure(IllegalStateException("mihomo 配置校验失败：${test.second}"))
            }

            val proc = try {
                ProcessBuilder(bin.absolutePath, "-d", workDir.absolutePath, "-f", cfgPath.absolutePath)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(File(workDir, "mihomo.log")))
                    .start()
            } catch (e: Exception) {
                return@withContext Result.failure(IllegalStateException("启动 mihomo 失败：${e.message}"))
            }
            synchronized(lock) {
                process = proc
                state = state.copy(pid = proc.pid())
                runCatching { saveStateLocked() }
            }

            val ready = runCatching { waitForApi(15_000L) }.getOrDefault(false)
            if (!ready) {
                stop()
                return@withContext Result.failure(IllegalStateException("mihomo 启动后控制器未就绪，详见 proxy-core/mihomo.log"))
            }
            Result.success(Unit)
        }
    }

    private fun cleanStalePidProcess() {
        val oldPid = state.pid
        if (oldPid <= 0) return
        runCatching {
            val procHandle = ProcessHandle.of(oldPid).orElse(null) ?: return@runCatching
            val cmd = procHandle.info().commandLine().orElse("")
            // 只清理确认是我们 proxy-core/config.json 启动的残留 mihomo，绝不误杀其它进程
            val norm = workDir.absolutePath.replace('\\', '/')
            val cmdNorm = cmd.replace('\\', '/')
            if (oldPid.toInt() != ProcessHandle.current().pid().toInt() &&
                (cmdNorm.contains("mihomo") || cmd.contains("verge-mihomo")) && cmdNorm.contains(norm)
            ) {
                procHandle.destroy()
                procHandle.onExit().get(5, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
    }

    private fun waitForApi(timeoutMs: Long): Boolean {
        val t0 = nowMillis()
        while (nowMillis() - t0 < timeoutMs) {
            val alive = synchronized(lock) { process?.isAlive == true }
            if (!alive) return false
            val r = runCatching { apiGet("/version", 2000) }.getOrNull()
            if (r != null && r.first == 200) return true
            Thread.sleep(300)
        }
        return false
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        val p = process
        process = null
        if (p != null && p.isAlive) {
            runCatching { p.destroy() }
            try {
                p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
            if (p.isAlive) runCatching { p.destroyForcibly() }
        }
        state = state.copy(pid = 0)
        runCatching { saveStateLocked() }
    }

    // ------------------------------------------------------------------
    // mihomo 控制器 API（本机直连，不走任何代理）
    // ------------------------------------------------------------------

    private fun http(method: String, pathAndQuery: String, body: String? = null, timeoutMs: Int = 8000): Pair<Int, String> {
        val port = state.controllerPort
        val url = URL("http://127.0.0.1:$port$pathAndQuery")
        val conn = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs.coerceAtMost(8000)
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Authorization", "Bearer ${state.secret}")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..399) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    fun apiGet(pathAndQuery: String, timeoutMs: Int = 8000): Pair<Int, String> = http("GET", pathAndQuery, null, timeoutMs)

    private fun urlEnc(s: String): String = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")

    suspend fun listNodes(): List<ProxyNodeInfo> = withContext(Dispatchers.IO) {
        val (code, body) = runCatching { http("GET", "/providers/proxies", null, 10_000) }.getOrElse { return@withContext emptyList() }
        if (code != 200) return@withContext emptyList()
        runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val sub = (root["providers"] as? JsonObject)?.get("sub") as? JsonObject ?: return@withContext emptyList()
            val arr = sub["proxies"]?.jsonArray ?: return@withContext emptyList()
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val name = o["name"]?.jsonPrimitive?.content.orEmpty()
                val type = o["type"]?.jsonPrimitive?.content.orEmpty()
                if (name.isNotBlank() && isRealNodeName(name, type)) ProxyNodeInfo(name, type) else null
            }
        }.getOrDefault(emptyList())
    }

    suspend fun refreshSubscription(): Result<Int> = withContext(Dispatchers.IO) {
        val (code, body) = runCatching { http("PUT", "/providers/proxies/sub", "{}", 60_000) }
            .getOrElse { return@withContext Result.failure(it) }
        if (code !in 200..299) return@withContext Result.failure(IllegalStateException("订阅更新失败 HTTP $code：${body.take(120)}"))
        Result.success(listNodes().size)
    }

    suspend fun setGroupNode(group: String, nodeName: String): Boolean = withContext(Dispatchers.IO) {
        val body = json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), buildJsonObject { put("name", nodeName) })
        runCatching { http("PUT", "/proxies/${urlEnc(group)}", body, 8000).first in 200..299 }.getOrDefault(false)
    }

    suspend fun groupNow(group: String): String? = withContext(Dispatchers.IO) {
        val (code, body) = runCatching { http("GET", "/proxies/${urlEnc(group)}", null, 5000) }.getOrElse { return@withContext null }
        if (code != 200) return@withContext null
        runCatching { json.parseToJsonElement(body).jsonObject["now"]?.jsonPrimitive?.content }.getOrNull()
    }

    suspend fun delayTest(nodeName: String, url: String = "https://www.gstatic.com/generate_204", timeoutMs: Int = 5000): Long =
        withContext(Dispatchers.IO) {
            val q = "timeout=$timeoutMs&url=" + urlEnc(url)
            val (code, body) = runCatching {
                http("GET", "/proxies/${urlEnc(nodeName)}/delay?$q", null, timeoutMs + 3000)
            }.getOrElse { return@withContext -1L }
            if (code != 200) return@withContext -1L
            runCatching {
                val d = json.parseToJsonElement(body).jsonObject["delay"]?.jsonPrimitive?.intOrNull?.toLong() ?: -1L
                if (d > 0) d else -1L
            }.getOrDefault(-1L)
        }

    suspend fun testNodeApiHealth(): Boolean = withContext(Dispatchers.IO) {
        runCatching { apiGet("/version", 3000).first == 200 }.getOrDefault(false)
    }

    fun apiPort(): Int = synchronized(lock) { state.controllerPort }
}
