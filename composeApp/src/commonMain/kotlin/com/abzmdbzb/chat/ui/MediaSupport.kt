package com.abzmdbzb.chat.ui

import androidx.compose.ui.graphics.ImageBitmap

/** 把图片字节解码为 Compose 图片（生成结果展示）。 */
expect fun decodeImageBytes(bytes: ByteArray): ImageBitmap?

/** 本地媒体缓存目录（视频播放前下载到这里）。 */
expect fun mediaCacheDir(): String

/** 把媒体字节写入本地缓存目录，返回完整路径。 */
expect fun writeMediaCache(fileName: String, bytes: ByteArray): String?

/** 保存媒体文件到系统相册 / 下载目录，返回保存位置描述；失败返回 null。 */
expect fun saveMediaToDownloads(fileName: String, mime: String, bytes: ByteArray): String?

/** 用系统默认应用打开本地媒体文件（视频播放）。 */
expect fun openLocalMedia(path: String, mime: String): Boolean