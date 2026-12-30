package com.abzmdbzb.chat.core.model

import kotlinx.serialization.Serializable
import kotlin.random.Random

@Serializable
enum class ProtocolType(val label: String) {
    OPENAI("OpenAI 兼容"),
    ANTHROPIC("Anthropic Messages"),
    GEMINI("Gemini"),
    OLLAMA("Ollama"),
}

@Serializable
data class KeyConfig(
    val id: String = newId("key"),
    val label: String = "",
    val apiKey: String = "",
    val weight: Float = 1.0f,
    /** per-key RPM 软忙阈值；0 表示使用默认 38。 */
    val switchThreshold: Int = 0,
    val modelType: String = "any",
    val enabled: Boolean = true,
)

@Serializable
data class ProviderConfig(
    val id: String = newId("prov"),
    val name: String = "",
    val protocol: ProtocolType = ProtocolType.OPENAI,
    val baseUrl: String = "",
    val keys: List<KeyConfig> = emptyList(),
    val models: List<String> = emptyList(),
    val enabled: Boolean = true,
    val anthropicVersion: String = "2023-06-01",
    /** 发送给上游前需要剥掉的模型 ID 前缀（如 AMD Radeon 的标准 ID 为 amd/xxx，上游只认 xxx）。 */
    val upstreamModelStripPrefix: String = "",
    /** 可选：仅该渠道使用的 HTTP 代理（如 http://127.0.0.1:7897），用于直连被阻断的上游。 */
    val proxyUrl: String = "",
    /** 开启后额度/余额不足只按模型维度跳过该 Key（不影响免费模型可用），并换其它 Key 继续尝试。 */
    val quotaSkipPerModel: Boolean = false,
)

/**
 * 客户端直连的第三方模型服务（WorkBuddy、DSH 或任意 OpenAI 兼容 / Anthropic / Gemini / Ollama API）。
 * 只保存访问该 API 所需的最小配置，客户端直接请求上游，不经过网关调度。
 */
@Serializable
data class DirectProviderConfig(
    val id: String = newId("api"),
    val name: String = "",
    val protocol: ProtocolType = ProtocolType.OPENAI,
    val baseUrl: String = "",
    val apiKey: String = "",
    val models: List<String> = emptyList(),
    val anthropicVersion: String = "2023-06-01",
    val enabled: Boolean = true,
)

/** Agent 权限模式（对齐 Codex 的审批 / 沙箱档位思路）：只读 / 每次询问 / 全部自动。 */
@Serializable
enum class AgentAccessMode(val label: String, val description: String) {
    READ_ONLY("只读", "只向模型提供只读工具，写文件、改文件、执行命令与浏览器点击输入等不可用"),
    ASK("询问", "只读工具自动执行；写文件、改文件、执行命令、浏览器点击输入等每次弹窗确认"),
    REVIEW("代我审批", "由审查模型判断低风险操作自动放行，高风险操作仍逐次向你确认"),
    AUTO("自动", "所有工具自动执行，不再弹窗确认，请确认工作目录与 MCP Server 可信"),
}

/** 桌面端工作区（分组）：每个工作区对应一个本地目录，会话按工作区分组，Agent 工具在该目录下运行。 */
@Serializable
data class WorkspaceConfig(
    val id: String = newId("ws"),
    val name: String = "",
    val path: String = "",
)

const val DEFAULT_WORKSPACE_ID = "default"
const val DEFAULT_WORKSPACE_NAME = "默认工作区"

/** 智能体：可复用的角色设定，绑定到会话后覆盖默认系统提示词与可选的模型选择。 */
@Serializable
data class AgentConfig(
    val id: String = newId("agent"),
    val name: String = "新智能体",
    val description: String = "",
    val systemPrompt: String = "",
    /** 留空表示跟随当前选择的模型 */
    val model: String = "",
)

/** 客户端内置的远程网关地址；设置页不暴露网关地址编辑。 */
const val DEFAULT_REMOTE_GATEWAY_URL = "https://abzmdbzb.cc.cd"

const val CUSTOM_EMBEDDING_PREFIX = "custom:"

/** 用户自行添加的第三方 OpenAI 兼容索引 / 嵌入模型服务。 */
@Serializable
data class EmbeddingProviderConfig(
    val id: String = newId("embed"),
    val name: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val dimensions: Int = 1024,
    val enabled: Boolean = true,
)

/** 辅助任务模型高低搭配：标题、长上下文交接摘要、自动审查各自指定轻量模型。 */
@Serializable
data class AuxiliaryModels(
    val title: String = "",
    val summary: String = "",
    val review: String = "",
)

@Serializable
data class AppSettings(
    val themeMode: String = "system", // dark / light / system
    val streamResumeEnabled: Boolean = true,
    val maxRetries: Int = 6,
    val systemPrompt: String = "",
    /** Agent 模式：允许模型调用工具（多步循环）；桌面端提供文件、命令、网页工具 */
    val agentEnabled: Boolean = true,
    /** Agent 权限模式：READ_ONLY / ASK / AUTO */
    val agentAccessMode: AgentAccessMode = AgentAccessMode.ASK,
    /** 桌面端工作区（分组）列表；始终包含「默认工作区」 */
    val workspaces: List<WorkspaceConfig> = emptyList(),
    /** 当前选中的工作区 ID */
    val activeWorkspaceId: String = DEFAULT_WORKSPACE_ID,
    /** 当前工作区目录（与选中的工作区 path 保持一致）；Agent 工具的相对路径基于此解析 */
    val workspaceDir: String = "",
    /** 智能体列表；为空时自动使用默认智能体 */
    val agents: List<AgentConfig> = emptyList(),
    /** 当前选中的智能体 ID */
    val activeAgentId: String = "",
    /** 会话模式列表；内置三个模式，加载配置时由 ensureModes() 补齐 */
    val modes: List<ModeConfig> = emptyList(),
    /** 额外 Skill 扫描目录（SKILL.md 所在技能的父目录）；留空只扫默认目录 */
    val skillsDir: String = "",
    /** 远程网关服务端地址 */
    val gatewayUrl: String = DEFAULT_REMOTE_GATEWAY_URL,
    /** 远程网关访问令牌（服务端未设置令牌时留空） */
    val gatewayToken: String = "",
    /** 联网搜索：通过免费 Bing 网页搜索检索实时信息，并把结果作为上下文交给模型 */
    val webSearchEnabled: Boolean = false,
    val duckDuckGoEnabled: Boolean = false,
    /** 跨对话记忆：用嵌入模型在本地索引历史对话与长附件，新提问时自动参考相关片段 */
    val semanticMemoryEnabled: Boolean = true,
    /** 内置索引模型：留空或 auto 交由网关自动选择；也可指定网关上游嵌入模型 ID 或 custom:<id> */
    val indexModel: String = "",
    /** 轻量辅助模型：用于会话标题生成与「代我审批」审查；留空自动选择同渠道轻量模型 */
    val smallModel: String = "",
    /** 按辅助任务分别覆盖轻量模型；留空回退到 smallModel，再回退到同渠道轻量档。 */
    val auxiliaryModels: AuxiliaryModels = AuxiliaryModels(),
    /** 用户自行添加的第三方索引 / 嵌入模型服务（OpenAI 兼容 /embeddings） */
    val embeddingProviders: List<EmbeddingProviderConfig> = emptyList(),
    /** 全局兜底思考程度：auto / off / none / minimal / low / medium / high / xhigh / max */
    val reasoningEffort: String = "auto",
    /** 采样温度；null 表示使用推荐默认值 [DEFAULT_TEMPERATURE] */
    val temperature: Float? = null,
    /** 最大输出 Token；0 表示优先使用模型元数据里的最大输出，未公布时交给上游决定 */
    val maxTokens: Int = 0,
    /** 上下文携带的最近消息条数（旧配置兼容字段，不再限制；0 表示不限制） */
    val contextMessageLimit: Int = 0,
    /** 上下文长度上限（token）；0 表示不限制、直接使用模型支持的最大上下文，设置值不会超过模型上限 */
    val contextWindowTokens: Int = 0,
    /** 逐模型生成参数；未单独配置的模型回落到上面的全局默认值 */
    val modelParams: Map<String, ModelGenerationSettings> = emptyMap(),
    /** 始终允许免确认的工具名（可在智能体菜单中清除） */
    val alwaysAllowTools: List<String> = emptyList(),
    /** 启动客户端时自动向 GitHub 查询新版本 */
    val checkUpdatesOnLaunch: Boolean = true,
    /** 插件市场索引地址；默认指向 AbzmdbzbPluginMarket 仓库 */
    val pluginMarketUrl: String = com.abzmdbzb.chat.DEFAULT_PLUGIN_MARKET_URL,
    /** 图片生成：选中的模型与参数（模型为空时使用网关默认生图模型） */
    val imageModel: String = "",
    val imageAspectRatio: String = "1:1",
    val imageSize: String = "1K",
    /** 视频生成：选中的模型与参数（模型为空时使用网关默认生视频模型） */
    val videoModel: String = "",
    val videoAspectRatio: String = "16:9",
    val videoSize: String = "720P",
    val videoSeconds: Int = 5,
)

/** 通用对话场景公认最平衡的默认采样温度。 */
const val DEFAULT_TEMPERATURE: Float = 0.7f

/** 实际生效的采样温度：未单独配置时使用推荐默认值，而不是依赖各家上游不同的默认温度。 */
fun ModelGenerationSettings.effectiveTemperature(): Float = temperature ?: DEFAULT_TEMPERATURE

/** 请求层最终携带的采样温度：调用方显式传入优先，其次模型配置，最后是推荐默认值。 */
fun resolveRequestTemperature(explicit: Float?, generation: ModelGenerationSettings): Float =
    explicit ?: generation.effectiveTemperature()

/**
 * 请求层最终携带的最大输出 Token：显式传入优先；否则默认取模型元数据支持的最大输出；
 * 上游未公布最大输出时，才回落到旧配置或交给上游决定（null）。
 */
fun resolveRequestMaxTokens(explicit: Int?, modelMaxOutputTokens: Int?, generation: ModelGenerationSettings): Int? =
    explicit
        ?: modelMaxOutputTokens?.takeIf { it > 0 }
        ?: generation.maxTokens.takeIf { it > 0 }

/**
 * 实际生效的上下文窗口上限（token）：0 表示不限制、使用模型最大上下文；
 * 用户调小时不能超过模型元数据声明的上限（例如 512K 模型只能选更小的值）。
 */
fun resolveContextWindowTokens(configuredTokens: Int, modelContextLength: Int?): Int {
    val requested = configuredTokens.takeIf { it > 0 } ?: return 0
    val modelMax = modelContextLength?.takeIf { it > 0 } ?: return requested
    return minOf(requested, modelMax)
}

@Serializable
data class ModelGenerationSettings(
    val reasoningEffort: String = "auto",
    val reasoningBudget: Int? = null,
    val temperature: Float? = null,
    val maxTokens: Int = 0,
    val contextMessageLimit: Int = 0,
    val contextWindowTokens: Int = 0,
)

@Serializable
data class GatewayConfig(
    val providers: List<ProviderConfig> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val defaultModel: String = "",
    /** MCP Servers：启用后自动连接并把工具注册进 Agent */
    val mcpServers: List<McpServerConfig> = emptyList(),
    /** 客户端直连的第三方模型服务；为空时只使用远程网关 */
    val directProviders: List<DirectProviderConfig> = emptyList(),
)

fun newId(prefix: String): String {
    val hex = buildString {
        repeat(10) { append("0123456789abcdef"[Random.nextInt(16)]) }
    }
    return "${prefix}_$hex"
}

/** 取指定模型生效的生成参数；未单独设置时沿用全局默认值。 */
fun AppSettings.generationFor(model: String): ModelGenerationSettings {
    modelParams[model]?.let { return it }
    return ModelGenerationSettings(
        reasoningEffort = reasoningEffort,
        temperature = temperature,
        maxTokens = maxTokens,
        contextMessageLimit = contextMessageLimit,
        contextWindowTokens = contextWindowTokens,
    )
}

/** 把某个模型的生成参数写回 modelParams，不影响其他模型。 */
fun AppSettings.withGenerationFor(model: String, params: ModelGenerationSettings): AppSettings =
    copy(modelParams = modelParams + (model to params))
