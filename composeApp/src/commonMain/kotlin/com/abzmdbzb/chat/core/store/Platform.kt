package com.abzmdbzb.chat.core.store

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