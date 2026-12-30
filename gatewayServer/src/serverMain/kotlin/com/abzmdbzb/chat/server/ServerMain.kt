package com.abzmdbzb.chat.server

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.abzmdbzb.chat.ui.theme.AppTheme
import java.awt.GraphicsEnvironment
import com.abzmdbzb.chat.core.app.SingleInstance
import com.abzmdbzb.chat.core.net.createHttpTransport
import com.abzmdbzb.chat.core.remote.RemoteAutoRouteSaveRequest
import com.abzmdbzb.chat.core.remote.RemoteGatewayClient
import java.io.File
import java.net.Inet6Address
import java.net.NetworkInterface
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.math.min
import kotlin.system.exitProcess

internal class GatewayInstance private constructor(
    val controller: ServerController,
    private val channel: FileChannel,
) : AutoCloseable {
    @Synchronized
    override fun close() {
        if (!channel.isOpen) return
        try {
            controller.shutdown()
        } finally {
            channel.close()
        }
    }

    companion object {
        fun open(dataDir: String, headless: Boolean = false, importing: Boolean = false): GatewayInstance? {
            val directory = File(dataDir)
            require(directory.isDirectory || directory.mkdirs()) { "无法创建网关数据目录" }
            val channel = FileChannel.open(File(directory, "gateway.lock").toPath(), CREATE, WRITE)
            return try {
                val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                if (lock == null) {
                    channel.close()
                    null
                } else {
                    GatewayInstance(ServerController(dataDir, autoStart = !importing, headless = headless), channel)
                }
            } catch (t: Throwable) {
                channel.close()
                throw t
            }
        }
    }
}

internal class GatewayManager(private val dataDir: String) {
    private val client = RemoteGatewayClient(createHttpTransport())

    private suspend fun <T> query(request: suspend (String, String) -> Result<T>): Result<T> =
        withContext(Dispatchers.IO) {
            val settings = runCatching { ServerController.readServerSettings(dataDir, true) }
                .getOrElse { return@withContext Result.failure(it) }
            val host = when (settings.host.trim().lowercase()) {
                "0.0.0.0", "localhost", "127.0.0.1" -> "127.0.0.1"
                "::", "::1" -> "[::1]"
                else -> {
                    val local = NetworkInterface.getNetworkInterfaces().toList()
                        .flatMap { it.inetAddresses.toList() }
                        .firstOrNull { it.hostAddress == settings.host }
                        ?: return@withContext Result.failure(IllegalArgumentException("管理窗口只连接本机地址"))
                    if (local is Inet6Address) "[${local.hostAddress}]" else local.hostAddress
                }
            }
            request("http://$host:${settings.port}", settings.accessToken)
        }

    suspend fun health() = query(client::health)
    suspend fun models() = query(client::listModels)
    suspend fun autoRoute() = query(client::autoRoute)
    suspend fun save(request: RemoteAutoRouteSaveRequest) = query { url, token ->
        client.saveAutoRoute(url, token, request)
    }

    suspend fun proxyStatus() = query { url, token -> client.proxyStatus(url, token) }
    suspend fun saveProxyConfig(request: com.abzmdbzb.chat.core.remote.RemoteProxyConfigRequest) =
        query { url, token -> client.saveProxyConfig(url, token, request) }
    suspend fun proxyAction(request: com.abzmdbzb.chat.core.remote.RemoteProxyActionRequest) =
        query { url, token -> client.proxyAction(url, token, request) }
    suspend fun runAutomationTask(task: String) = query { url, token -> client.runAutomationTask(url, token, task) }
    suspend fun amdUsage(refresh: Boolean = false) = query { url, token -> client.amdUsage(url, token, refresh) }
}

fun main(args: Array<String>) {
    val idx = args.indexOf("--data-dir")
    if (idx >= 0) {
        val dir = args.getOrNull(idx + 1)
        if (dir.isNullOrBlank() || dir.startsWith("--")) {
            System.err.println("--data-dir 需要目录参数")
            exitProcess(2)
        }
        System.setProperty("abzmdbzb.server.dataDir", dir)
    }
    val dataDir = ServerController.resolveDataDir()
    val headless = "--headless" in args
    val importing = "--import-legacy" in args
    val status = "--status" in args
    val manage = "--manage" in args
    if (listOf(headless, importing, status, manage).count { it } > 1) {
        System.err.println("请选择一种网关启动方式")
        exitProcess(2)
    }
    if (headless || importing || status) System.setProperty("java.awt.headless", "true")
    if (status) {
        val health = runBlocking { GatewayManager(dataDir).health() }.getOrElse {
            System.err.println("本机网关不可用，请检查数据目录、监听端口与访问令牌")
            exitProcess(1)
        }
        println(Json.encodeToString(health))
        exitProcess(if (health.ok) 0 else 1)
    }
    System.getProperties().putIfAbsent("jdk.httpserver.maxConnections", "96")
    System.getProperties().putIfAbsent("sun.net.httpserver.maxReqTime", "180")
    System.getProperties().putIfAbsent("sun.net.httpserver.maxRspTime", "920")
    val mainWindowRef = AtomicReference<java.awt.Window?>(null)
    val uiGuard = if (!headless && !importing) {
        SingleInstance.acquire(File(dataDir, "gateway-ui.lock")) {
            mainWindowRef.get()?.let { SingleInstance.bringToFront(it) }
        }
    } else {
        null
    }
    if (!headless && !importing && uiGuard == null) return
    val instance = try {
        if (manage) null else GatewayInstance.open(dataDir, headless, importing)
    } catch (e: Exception) {
        System.err.println("无法打开网关数据目录或配置，请检查权限和 server_config.json")
        exitProcess(1)
    }
    if (instance == null) {
        if (headless || importing) {
            System.err.println("已有网关使用该数据目录")
            exitProcess(1)
        }
        try {
            openWindow(null, GatewayManager(dataDir), mainWindowRef)
        } finally {
            uiGuard?.close()
        }
        return
    }
    val controller = instance.controller
    Runtime.getRuntime().addShutdownHook(Thread { instance.close() })
    if (importing) {
        val result = instance.use { controller.syncLegacyProviders() }
        result.fold(
            onSuccess = { println(it.message) },
            onFailure = { System.err.println("导入失败：${it.message ?: it::class.simpleName}") },
        )
        exitProcess(if (result.isSuccess) 0 else 1)
    }
    if (headless) {
        if (!controller.serverRunning) {
            System.err.println("网关监听失败，请检查地址和端口")
            instance.close()
            exitProcess(1)
        }
        println("YunRuan Gateway ${GatewayHttpServer.VERSION} · ${controller.serverSettings.host}:${controller.serverSettings.port}")
        instance.use { CountDownLatch(1).await() }
        return
    }
    try {
        openWindow(instance, null, mainWindowRef)
    } finally {
        uiGuard?.close()
    }
}

private fun openWindow(
    instance: GatewayInstance?,
    manager: GatewayManager?,
    mainWindowRef: AtomicReference<java.awt.Window?>,
) {
    // 高分屏（如 3072×1920）上默认 1360×880 窗口与字号会显得很小：
    // 按屏幕大小等比放大窗口与内容密度，保持 1360×880 的设计布局不变。
    val screenEnv = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val screenBounds = screenEnv.maximumWindowBounds
    val systemScale = screenEnv.defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX
        .toFloat().takeIf { it > 0.1f } ?: 1f
    val fitScale = min(
        (screenBounds.width / systemScale) / 1360f,
        (screenBounds.height / systemScale) / 880f,
    ) * 0.92f
    val uiScale = fitScale.coerceIn(1f, 1.75f)
    application {
        var dark by remember { mutableStateOf(true) }
        val state = rememberWindowState(
            size = DpSize((1360f * uiScale).dp, (880f * uiScale).dp),
            position = WindowPosition(Alignment.Center),
        )
        Window(
            onCloseRequest = {
                instance?.close()
                exitApplication()
            },
            title = "YunRuan Gateway · Ubuntu arm64",
            state = state,
        ) {
            DisposableEffect(Unit) {
                mainWindowRef.set(window)
                onDispose { if (mainWindowRef.get() === window) mainWindowRef.set(null) }
            }
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density * uiScale, baseDensity.fontScale),
            ) {
                AppTheme(darkTheme = dark) {
                    if (manager != null) GatewayManagerScreen(manager)
                    else GatewayServerScreen(
                        controller = requireNotNull(instance).controller,
                        darkTheme = dark,
                        onToggleTheme = { dark = !dark },
                    )
                }
            }
        }
    }
}