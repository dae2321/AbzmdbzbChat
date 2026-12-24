package com.abzmdbzb.chat.core.store

/** 是否为桌面端（Windows / Linux / macOS），用于启用桌面布局与窗口尺寸。 */
expect val isDesktopPlatform: Boolean

/** 应用私有数据目录（Android: filesDir；Desktop: ~/.abzmdbzb-chat）。 */
expect fun platformDataDir(): String

/** Agent 默认工作目录（Desktop: 用户主目录；Android: 应用数据目录下 workspace）。 */
expect fun defaultWorkspaceDir(): String

/** 当前墙钟毫秒时间戳。 */
expect fun nowMillis(): Long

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