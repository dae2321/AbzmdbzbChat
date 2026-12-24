package com.abzmdbzb.chat.core.store

import androidx.compose.ui.text.font.FontFamily

/** 按系统已安装字体族名加载字体（仅桌面端支持，Android 回退到 fallback）。 */
expect fun systemNamedFont(name: String, fallback: FontFamily): FontFamily

/** 是否为桌面端（Windows / Linux / macOS），用于启用桌面布局与窗口尺寸。 */
expect val isDesktopPlatform: Boolean

/** 应用私有数据目录（Android: filesDir；Desktop: ~/.abzmdbzb-chat）。 */
expect fun platformDataDir(): String

/** Agent 默认工作目录（Desktop: 用户主目录；Android: 应用数据目录下 workspace）。 */
expect fun defaultWorkspaceDir(): String

/** 当前墙钟毫秒时间戳。 */
expect fun nowMillis(): Long

/** 当前本地日期时间（含星期、时区），用于纯对话注入“当前时间”，避免模型靠命令查日期。 */
expect fun currentDateTimeText(): String

expect fun readTextFile(path: String): String?

expect fun writeTextFile(path: String, content: String)

expect fun fileExists(path: String): Boolean

expect fun deleteFile(path: String): Boolean

/** 目录项（用于技能扫描等需要列目录的通用逻辑）。 */
data class PlatformDirEntry(val name: String, val isDirectory: Boolean, val path: String)

/** 列出目录下的直接子项；目录不存在或不可读时返回空列表。 */
expect fun listDirectory(path: String): List<PlatformDirEntry>

/** 路径是否为已存在的目录。 */
expect fun isDirectory(path: String): Boolean

/** 递归删除目录（插件卸载时清理文件）。 */
expect fun deleteDirectoryRecursively(path: String): Boolean

/** 平台标识：android / windows / linux / macos。 */
expect fun platformName(): String

/** 用系统默认方式打开外部链接。 */
expect fun openExternalUrl(url: String): Boolean

/** 执行系统命令（桌面端 shell；Android 应用沙箱内 /system/bin/sh），返回合并输出。 */
expect fun runShellCommand(command: String, timeoutMs: Long = 20_000): String

/** 同步 HTTP 请求，供插件脚本内的同步 API 使用；返回 {ok,status,body} JSON。 */
expect fun httpRequestSync(method: String, url: String, headersJson: String, body: String?, timeoutMs: Long = 20_000): String

/** 计算字节数组的 SHA-256 十六进制摘要。 */
expect fun sha256Hex(bytes: ByteArray): String

/** 打开已下载的更新包：Android 拉起安装器，桌面端在文件管理器中选中。 */
expect fun openDownloadedUpdate(path: String): Result<Unit>