package com.abzmdbzb.chat.core.index

/** 扫描工作区中的源码文本文件（排除依赖、构建产物、二进制、密钥与锁文件，限制单文件大小）。 */
internal expect fun platformScanCodebaseFiles(
    root: String,
    maxFiles: Int = 4000,
    maxFileBytes: Long = 320_000L,
): List<CodeSourceFile>
