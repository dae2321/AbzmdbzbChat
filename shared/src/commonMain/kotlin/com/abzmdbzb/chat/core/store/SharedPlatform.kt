package com.abzmdbzb.chat.core.store

import androidx.compose.ui.text.font.FontFamily

/** 按系统已安装字体族名加载字体（仅桌面端支持，Android 回退到 fallback）。 */
expect fun systemNamedFont(name: String, fallback: FontFamily): FontFamily

/** 是否为桌面端（Windows / Linux / macOS），用于启用桌面布局与窗口尺寸。 */
expect val isDesktopPlatform: Boolean

/** 应用私有数据目录（Android: filesDir；Desktop: 安装目录下的 data，系统安装版即与安装位置一致）。 */
expect fun platformDataDir(): String

/** 当前墙钟毫秒时间戳。 */
expect fun nowMillis(): Long

expect fun readTextFile(path: String): String?

expect fun writeTextFile(path: String, content: String)


/** 仅追加写文本文件（用于 Trajectory 事件流，不重写已有内容）。 */
expect fun appendTextFile(path: String, content: String)expect fun writeAtomicTextFile(path: String, content: String)
expect fun writeAtomicBytesFile(path: String, bytes: ByteArray)
expect fun readBinaryFile(path: String): ByteArray?
