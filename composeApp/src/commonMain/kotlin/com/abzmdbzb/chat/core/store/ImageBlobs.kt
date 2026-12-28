package com.abzmdbzb.chat.core.store

import com.abzmdbzb.chat.model.ChatMessage
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * 会话图片外置存储助手：大图落为 `<dataDir>/media_blobs/<hash>.<ext>`，JSON 和内存只保留 `blob:<hash>.<ext>` 短引用。
 * 只有真正需要发送给模型或打开原图时才通过 [resolveBytes]（带小缓存）读取字节，避免 10MB base64 字符串在内存里反复复制。
 */
@OptIn(ExperimentalEncodingApi::class)
object ImageBlobs {
    const val BLOB_PREFIX = "blob:"
    const val MIN_EXTERNALIZE_CHARS = 256 * 1024

    private val lock = Any()
    private val byteCache = LinkedHashMap<String, ByteArray>()
    private fun blobsDir(baseDir: String) = baseDir + "/media_blobs"

    fun isRef(value: String): Boolean = value.startsWith(BLOB_PREFIX)

    private fun extFor(mime: String): String = when {
        mime.startsWith("video/") -> "mp4"
        mime.startsWith("audio/") -> "bin"
        mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
        mime.contains("webp") -> "webp"
        else -> "png"
    }

    private fun putBytes(raw: ByteArray, mime: String, baseDir: String): String? = runCatching {
        val dir = blobsDir(baseDir)
        val hex = sha256Hex(raw).take(32)
        val fileName = "$hex.${extFor(mime)}"
        val p = "$dir/$fileName"
        if (!fileExists(p)) writeAtomicBytesFile(p, raw)
        synchronized(lock) {
            byteCache[fileName] = raw
            while (byteCache.size > 4) byteCache.remove(byteCache.keys.first())
        }
        BLOB_PREFIX + fileName
    }.getOrNull()

    fun externalize(messages: List<ChatMessage>, baseDir: String = platformDataDir()): List<ChatMessage> = messages.map { m ->
        val na = m.attachments.map { a ->
            fun store(value: String): String {
                if (value.length < MIN_EXTERNALIZE_CHARS || isRef(value)) return value
                val raw = runCatching { Base64.decode(value) }.getOrNull() ?: return value
                return putBytes(raw, a.mime, baseDir) ?: value
            }
            a.copy(imageBase64 = store(a.imageBase64), audioBase64 = store(a.audioBase64), videoBase64 = store(a.videoBase64))
        }
        val nm = m.media.map { md ->
            if (md.base64.length >= MIN_EXTERNALIZE_CHARS && !isRef(md.base64)) {
                val raw = runCatching { Base64.decode(md.base64) }.getOrNull()
                val ref = raw?.let { putBytes(it, md.mime, baseDir) }
                if (ref != null) md.copy(base64 = ref) else md
            } else md
        }
        if (na != m.attachments || nm != m.media) m.copy(attachments = na, media = nm) else m
    }

    fun resolveBytes(value: String, baseDir: String = platformDataDir()): ByteArray? {
        if (value.isBlank()) return null
        if (!isRef(value)) return runCatching { Base64.decode(value) }.getOrNull()
        val fileName = value.removePrefix(BLOB_PREFIX)
        if (!fileName.matches(Regex("[a-f0-9]{32}\\.(?:[a-z]{2,4}|mp4)"))) return null
        synchronized(lock) { byteCache[fileName]?.let { return it } }
        val bytes = readBinaryFile(blobsDir(baseDir) + "/" + fileName)
        if (bytes != null) {
            synchronized(lock) {
                byteCache[fileName] = bytes
                while (byteCache.size > 4) byteCache.remove(byteCache.keys.first())
            }
        }
        return bytes
    }

    fun hydrate(messages: List<ChatMessage>): List<ChatMessage> = messages.map { m ->
        val na = m.attachments.map { a -> a.copy(imageBase64 = toBase64(a.imageBase64), videoBase64 = toBase64(a.videoBase64), audioBase64 = toBase64(a.audioBase64)) }
        val nm = m.media.map { md -> if (isRef(md.base64)) md.copy(base64 = toBase64(md.base64)) else md }
        if (na != m.attachments || nm != m.media) m.copy(attachments = na, media = nm) else m
    }

    fun toBase64(value: String): String {
        if (!isRef(value)) return value
        val bytes = resolveBytes(value) ?: return ""
        return Base64.encode(bytes)
    }

    /** 兼容 JSON 里可能存在旧 `blob:` 引用或旧内嵌字符串的通用替换（供 JsonStore 序列化前使用）。 */
    fun externalizeData(messagesByConv: List<Pair<String, List<ChatMessage>>>): List<Pair<String, List<ChatMessage>>> =
        messagesByConv.map { (id, msgs) -> id to externalize(msgs) }
}

// --- 供图片解码器使用的外部字节解码辅助 ---
