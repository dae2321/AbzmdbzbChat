package com.abzmdbzb.chat.core.store

import com.abzmdbzb.chat.model.ConversationStoreData
import kotlinx.serialization.json.Json

class ConversationStore(private val dir: String = platformDataDir()) {
    private val legacy = "$dir/conversations.json"
    private val path = "$dir/conversations.v2.json"
    private val backup = "$path.bak"
    private val json = Json { ignoreUnknownKeys = true }
    private var checked = false
    private var lastSnapshot: String? = null
    var loadError: String? = null
        private set

    private fun externalizeData(data: ConversationStoreData): ConversationStoreData =
        data.copy(conversations = data.conversations.map { it.copy(messages = ImageBlobs.externalize(it.messages, dir)) })

    fun load(): ConversationStoreData {
        checked = true
        lastSnapshot = null
        loadError = null
        val source = when {
            fileExists(path) -> path
            fileExists(backup) -> backup
            fileExists(legacy) -> legacy
            else -> return ConversationStoreData()
        }
        return runCatching {
            val text = requireNotNull(readTextFile(source))
            val data = json.decodeFromString<ConversationStoreData>(text)
            require(data.version == 2 || source == legacy && data.version == 1)
            if (source == path) lastSnapshot = text
            if (source == backup) loadError = "主记录读取失败，已打开只读备份。请核对最后的操作。"
            data
        }.getOrElse {
            loadError = "会话读取失败，原文件已保留。请检查数据目录，恢复前暂停写入。"
            if (source == path && fileExists(backup)) runCatching {
                val fb = json.decodeFromString<ConversationStoreData>(requireNotNull(readTextFile(backup)))
                require(fb.version == 2)
                fb
            }.getOrNull() ?: ConversationStoreData() else ConversationStoreData()
        }
    }

    fun save(data: ConversationStoreData): Result<Unit> = runCatching {
        if (!checked) load()
        check(loadError == null) { loadError.orEmpty() }
        val externalized = externalizeData(data)
        val snapshot = json.encodeToString(externalized.copy(version = 2))
        withSnapshotLock("$path.lock") {
            val previous = if (fileExists(path)) requireNotNull(readTextFile(path)) else null
            if (previous != lastSnapshot) {
                loadError = "磁盘会话已被其他程序更改，请重新打开客户端核对后继续。"
                error(loadError.orEmpty())
            }
            if (previous != snapshot) {
                if (previous != null) writeAtomicTextFile(backup, previous)
                writeAtomicTextFile(path, snapshot)
                lastSnapshot = snapshot
            }
        }
    }

    companion object {
        const val BLOB_PREFIX = ImageBlobs.BLOB_PREFIX
        const val MIN_EXTERNALIZE_CHARS = ImageBlobs.MIN_EXTERNALIZE_CHARS
    }
}
