package com.abzmdbzb.chat.core.store

/** Agent 默认工作目录（Desktop: 安装目录 data/workspace；Android: 应用数据目录下 workspace）。 */
expect fun defaultWorkspaceDir(): String

/** 旧版桌面端默认工作区（用户主目录）；Android 无旧默认工作区，返回空字符串。 */
expect fun legacyDefaultWorkspaceDir(): String

/** 当前本地日期时间（含星期、时区），用于纯对话注入“当前时间”，避免模型靠命令查日期。 */
expect fun currentDateTimeText(): String

/** 本地时区的「yyyy年M月d日 HH:mm」，用于统计界面副标题等。 */
expect fun formatLocalDateTime(ms: Long): String

/** 本地时区的「MM/dd HH:mm」，用于消息时间列。 */
expect fun formatLocalMonthDayTime(ms: Long): String

expect fun withSnapshotLock(path: String, write: () -> Unit)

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

/** 当前客户端是否为安装包安装的安装版（Windows 安装版为 true，免安装版与 Android 为 false）。 */
expect fun isInstalledDesktopApp(): Boolean

/** 执行已下载更新：桌面端拉起安装程序/解压覆盖后由调用方重启，Android 拉起系统安装器。 */
expect fun installDownloadedUpdate(path: String): Result<Unit>

/** 退出当前客户端进程（更新重启时调用）。 */
expect fun exitAppNow(): Unit
