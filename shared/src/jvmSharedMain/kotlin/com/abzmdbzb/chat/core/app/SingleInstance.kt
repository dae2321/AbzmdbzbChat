package com.abzmdbzb.chat.core.app

import java.awt.Frame
import java.awt.Window
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * 单实例保护：同一把锁只允许一个进程持有；重复启动时通知已运行实例前置窗口后退出。
 */
class SingleInstance private constructor(
    private val lockFile: RandomAccessFile,
    private val lock: FileLock?,
    private val serverSocket: ServerSocket?,
    private val portFile: File?,
    private val onActivate: () -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private var acceptThread: Thread? = null

    init {
        val socket = serverSocket
        if (socket != null) {
            acceptThread = Thread({ acceptLoop(socket) }, "single-instance-activate").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed.get()) {
            try {
                socket.accept().use { /* 收到任意连接即唤醒已有窗口 */ }
                if (!closed.get()) {
                    SwingUtilities.invokeLater {
                        if (!closed.get()) runCatching { onActivate() }
                    }
                }
            } catch (_: Throwable) {
                if (closed.get()) return
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket?.close() }
        runCatching { portFile?.delete() }
        runCatching { lock?.release() }
        runCatching { lockFile.close() }
    }

    companion object {
        private const val HOST = "127.0.0.1"

        /**
         * 获取单实例锁。成功返回持有者（需在进程存活期间保持引用）；
         * 若已有实例持有锁，则尝试唤醒它并返回 null。
         */
        fun acquire(lockPath: File, onActivate: () -> Unit): SingleInstance? {
            val absolute = lockPath.absoluteFile
            absolute.parentFile?.mkdirs()
            val raf = RandomAccessFile(absolute, "rw")
            val lock = try {
                raf.channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            } catch (t: Throwable) {
                raf.close()
                throw t
            }
            if (lock == null) {
                raf.close()
                notifyOwner(portFileFor(absolute))
                return null
            }
            val portFile = portFileFor(absolute)
            val socket = ServerSocket(0, 8, InetAddress.getByName(HOST))
            try {
                portFile.writeText(socket.localPort.toString())
            } catch (t: Throwable) {
                runCatching { socket.close() }
                runCatching { lock.release() }
                runCatching { raf.close() }
                throw t
            }
            val guard = SingleInstance(raf, lock, socket, portFile, onActivate)
            Runtime.getRuntime().addShutdownHook(Thread({ guard.close() }, "single-instance-shutdown"))
            return guard
        }

        private fun portFileFor(lockPath: File): File = File(lockPath.path + ".port")

        private fun notifyOwner(portFile: File) {
            repeat(10) { attempt ->
                val port = runCatching { portFile.readText().trim().toInt() }.getOrNull()
                if (port != null && port in 1..65535) {
                    val connected = try {
                        Socket().use { client ->
                            client.connect(InetSocketAddress(HOST, port), 300)
                            client.getOutputStream().apply {
                                write(1)
                                flush()
                            }
                        }
                        true
                    } catch (_: Throwable) {
                        false
                    }
                    if (connected) return
                }
                if (attempt < 9) Thread.sleep(50)
            }
        }

        /** 将已有窗口恢复并带到前台（应在 EDT 调用）。 */
        fun bringToFront(window: Window) {
            if (window is Frame && (window.extendedState and Frame.ICONIFIED) != 0) {
                window.extendedState = Frame.NORMAL
            }
            window.isVisible = true
            window.toFront()
            window.requestFocus()
            if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
                // Windows 前台锁定：短暂切换置顶以把已有窗口带到最前。
                val wasAlwaysOnTop = window.isAlwaysOnTop
                if (!wasAlwaysOnTop) {
                    window.isAlwaysOnTop = true
                    window.isAlwaysOnTop = false
                }
                window.toFront()
                window.requestFocus()
            }
        }
    }
}