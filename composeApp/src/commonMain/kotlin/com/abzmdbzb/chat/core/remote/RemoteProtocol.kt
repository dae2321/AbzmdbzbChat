package com.abzmdbzb.chat.core.remote

import com.abzmdbzb.chat.core.protocol.ToolSpec
import com.abzmdbzb.chat.model.ChatMessage
import com.abzmdbzb.chat.model.ToolCallItem
import com.abzmdbzb.chat.model.UsageInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** 远程网关 HTTP API 协议（服务端与客户端共用，JSON / NDJSON）。 */

@Serializable
data class RemoteToolSpec(
    val name: String,
    val description: String = "",
    val parameters: JsonObject = JsonObject(emptyMap()),
)

fun ToolSpec.toRemote(): RemoteToolSpec = RemoteToolSpec(name, description, parameters)

@Serializable
data class RemoteChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val systemPrompt: String = "",
    val temperature: Float? = null,
    val tools: List<RemoteToolSpec> = emptyList(),
)

@Serializable
data class RemoteDeltaEvent(
    val type: String = "delta",
    val content: String = "",
    val reasoning: String = "",
    val finishReason: String? = null,
    val usage: UsageInfo? = null,
)

@Serializable
data class RemoteDoneEvent(
    val type: String = "done",
    val success: Boolean = false,
    val content: String = "",
    val reasoning: String = "",
    val finishReason: String? = null,
    val usage: UsageInfo? = null,
    val error: String? = null,
    val model: String = "",
    val providerName: String = "",
    val keyLabel: String = "",
    val attempts: Int = 0,
    val resumes: Int = 0,
    val elapsedMs: Long = 0,
    val toolCalls: List<ToolCallItem> = emptyList(),
)

@Serializable
data class RemoteModelInfo(
    val id: String,
    val provider: String = "",
)

@Serializable
data class RemoteModelsResponse(
    val models: List<RemoteModelInfo> = emptyList(),
    val defaultModel: String = "",
)

@Serializable
data class RemoteHealth(
    val ok: Boolean = false,
    val name: String = "Abzmdbzb Gateway",
    val version: String = "",
    val uptimeSec: Long = 0,
    val providers: Int = 0,
    val models: Int = 0,
    val error: String? = null,
)