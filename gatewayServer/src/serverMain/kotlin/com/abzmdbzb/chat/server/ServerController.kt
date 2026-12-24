package com.abzmdbzb.chat.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.abzmdbzb.chat.core.catalog.ModelCatalog
import com.abzmdbzb.chat.core.engine.GatewayEngine
import com.abzmdbzb.chat.core.model.AppSettings
import com.abzmdbzb.chat.core.model.GatewayConfig
import com.abzmdbzb.chat.core.model.UpstreamBackupCodec
import com.abzmdbzb.chat.core.model.UpstreamImportMode
import com.abzmdbzb.chat.core.model.UpstreamImportSummary
import com.abzmdbzb.chat.core.model.ProviderConfig
import com.abzmdbzb.chat.core.remote.RemoteModelInfo
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.store.ConfigStore
import com.abzmdbzb.chat.core.store.nowMillis
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile
import com.abzmdbzb.chat.ui.ProviderEditorHost
import com.abzmdbzb.chat.ui.UpstreamConfigHost
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

@Serializable
data class ServerHttpSettings(
    val host: String = "0.0.0.0",
    val port: Int = 8787,
    val accessToken: String = "",
)

private val serverJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

/**
 * Ubuntu arm64 网关服务端控制器：本地负责渠道 / 密钥池 / 调度 / 日志，
 * 同时通过 [GatewayHttpServer] 向 Windows / Android 客户端提供远程对话 API。
 */
class ServerController(
    val dataDir: String = resolveDataDir(),
    autoStart: Boolean = true,
) : ProviderEditorHost, UpstreamConfigHost {
    override val catalog: ModelCatalog = ModelCatalog(dataDir)
    override val engine: GatewayEngine = GatewayEngine(createHttpTransport())
    private val configStore = ConfigStore(dataDir)

    override var config by mutableStateOf(loadConfig())
        private set

    var serverSettings by mutableStateOf(loadServerSettings())
        private set
    var serverRunning by mutableStateOf(false)
        private set
    var serverError by mutableStateOf<String?>(null)
        private set
    var ticker by mutableStateOf(0)
        private set
    var notice by mutableStateOf<String?>(null)
    val startedAt: Long = nowMillis()

    private var httpServer: GatewayHttpServer? = null

    private fun loadConfig(): GatewayConfig {
        val loaded = configStore.load()
        // 服务端只使用网关相关设置；清理客户端侧遗留字段不影响旧配置读取
        return loaded
    }

    private fun serverSettingsPath(): String = "$dataDir/server_config.json"

    private fun loadServerSettings(): ServerHttpSettings {
        val text = readTextFile(serverSettingsPath()) ?: return ServerHttpSettings()
        return runCatching { serverJson.decodeFromString<ServerHttpSettings>(text) }.getOrElse { ServerHttpSettings() }
    }

    private fun saveServerSettings(s: ServerHttpSettings) {
        runCatching { writeTextFile(serverSettingsPath(), serverJson.encodeToString(ServerHttpSettings.serializer(), s)) }
    }

    init {
        if (autoStart) startServerInternal()
    }

    override fun tick() {
        ticker++
    }

    override fun exportUpstreamBackup(): String = UpstreamBackupCodec.encode(config, nowMillis())

    override fun importUpstreamBackup(text: String, mode: UpstreamImportMode): Result<UpstreamImportSummary> {
        val backup = UpstreamBackupCodec.decode(text).getOrElse { return Result.failure(it) }
        return try {
            val result = UpstreamBackupCodec.apply(config, backup, mode)
            updateConfig(result.config)
            result.summary.providerIds.forEach { catalog.clearProvider(it) }
            val validModels = result.config.providers.filter { it.enabled }.flatMap { it.models }.distinct()
            if (config.defaultModel !in validModels) {
                updateConfig(config.copy(defaultModel = validModels.firstOrNull() ?: ""))
            }
            val s = result.summary
            notice = when (mode) {
                UpstreamImportMode.MERGE -> "已合并导入 ${s.total} 个上游（新增 ${s.added}，更新 ${s.updated}），共 ${s.keyCount} 个密钥"
                UpstreamImportMode.REPLACE -> "已覆盖导入 ${s.total} 个上游，共 ${s.keyCount} 个密钥"
            }
            tick()
            Result.success(s)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun updateConfig(newConfig: GatewayConfig) {
        config = newConfig
        runCatching { configStore.save(newConfig) }
        ticker++
    }

    fun updateSettings(settings: AppSettings) {
        updateConfig(config.copy(settings = settings))
    }

    fun saveProvider(provider: ProviderConfig) {
        val list = config.providers.toMutableList()
        val idx = list.indexOfFirst { it.id == provider.id }
        if (idx >= 0) list[idx] = provider else list.add(provider)
        updateConfig(config.copy(providers = list))
    }

    fun deleteProvider(id: String) {
        updateConfig(config.copy(providers = config.providers.filterNot { it.id == id }))
        catalog.clearProvider(id)
    }

    fun availableModels(): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        for (p in config.providers.filter { it.enabled }) {
            for (m in engine.providerModels(p, catalog)) {
                if (result.none { it.first == m }) result.add(m to p.name)
            }
        }
        return result
    }

    fun remoteModels(): List<RemoteModelInfo> =
        availableModels().map { (id, provider) -> RemoteModelInfo(id, provider) }

    /** 本机局域网 IPv4 列表（用于在界面上提示客户端该填什么地址）。 */
    fun lanAddresses(): List<String> {
        val result = ArrayList<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("169.254.")) continue
                        result.add(ip)
                    }
                }
            }
        }
        return result.distinct().ifEmpty { listOf("127.0.0.1") }
    }

    fun updateServerSettings(host: String, port: Int, accessToken: String) {
        val cleanHost = host.trim().ifBlank { "0.0.0.0" }
        val cleanPort = port.coerceIn(1024, 65535)
        val next = ServerHttpSettings(cleanHost, cleanPort, accessToken.trim())
        stopServerInternal()
        serverSettings = next
        saveServerSettings(next)
        startServerInternal()
        tick()
    }

    private fun startServerInternal() {
        stopServerInternal()
        val s = serverSettings
        try {
            val srv = GatewayHttpServer(this, s)
            srv.start()
            httpServer = srv
            serverRunning = true
            serverError = null
        } catch (t: Throwable) {
            serverRunning = false
            serverError = t.message ?: t::class.simpleName ?: "端口监听失败"
        }
    }

    private fun stopServerInternal() {
        runCatching { httpServer?.stop() }
        httpServer = null
        serverRunning = false
    }

    fun shutdown() {
        stopServerInternal()
    }

    companion object {
        fun resolveDataDir(): String {
            System.getProperty("abzmdbzb.server.dataDir")?.takeIf { it.isNotBlank() }?.let { return it }
            return File(System.getProperty("user.home"), ".abzmdbzb-gateway").absolutePath
        }
    }
}