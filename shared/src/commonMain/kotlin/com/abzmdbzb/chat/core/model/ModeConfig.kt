package com.abzmdbzb.chat.core.model

import com.abzmdbzb.chat.core.store.platformDataDir
import kotlinx.serialization.Serializable

/**
 * 会话模式：绑定到会话后锁定，决定该会话使用的提示词、内置工具组、MCP 与 Skill 范围。
 * modeId 为空表示普通对话，保持现有公共配置行为。
 */
@Serializable
data class ModeConfig(
    val id: String = newId("mode"),
    val name: String = "新模式",
    val description: String = "",
    val builtIn: Boolean = false,
    val systemPrompt: String = "",
    val toolGroups: List<String> = ModeToolGroups.defaultCustomGroups(),
    /** 该模式自己的 MCP Servers；不读取全局 GatewayConfig.mcpServers */
    val mcpServers: List<McpServerConfig> = emptyList(),
    /** 该模式额外 Skill 扫描目录；模式目录 platformDataDir()/modes/<id>/skills 始终包含 */
    val skillDirs: List<String> = emptyList(),
)

/** 模式内置工具分组。工具名与 composeApp 中注册的 ToolDef 名称一一对应。 */
object ModeToolGroups {
    const val CORE = "core"
    const val FILES = "files"
    const val TERMINAL = "terminal"
    const val SEARCH = "search"
    const val BROWSER = "browser"
    const val COMPUTER = "computer"
    const val MEDIA = "media"
    const val PLAN = "plan"
    const val SUBAGENT = "subagent"
    const val ARCHIVE = "archive"
    const val SKILLS = "skills"

    data class Group(val id: String, val label: String, val description: String)

    val all: List<Group> = listOf(
        Group(CORE, "基础", "当前时间、计算器"),
        Group(PLAN, "任务计划", "update_plan 步骤清单"),
        Group(FILES, "文件读写", "列目录、读取、写入与局部替换文件"),
        Group(TERMINAL, "终端命令", "run_command 与持久终端 terminal_run"),
        Group(SEARCH, "搜索与代码检索", "网页搜索、网页抓取、codebase_search"),
        Group(BROWSER, "内置浏览器", "browser_* 网页操作与截图"),
        Group(COMPUTER, "桌面控制", "computer_* 桌面截图、键鼠与窗口操作"),
        Group(MEDIA, "媒体与文档", "图片/视频生成、媒体分析、文档读取"),
        Group(ARCHIVE, "压缩包", "archive_list 与 archive_extract"),
        Group(SUBAGENT, "子智能体", "subagent 派生独立上下文子任务"),
        Group(SKILLS, "Skills", "load_skill（只加载当前模式 Skill）"),
    )

    private val validIds: Set<String> = all.map { it.id }.toSet()

    private val filesTools = setOf("list_dir", "read_file", "write_file", "replace_in_file")
    private val terminalTools = setOf("run_command", "terminal_run")
    private val searchTools = setOf("web_search", "web_fetch", "codebase_search")
    private val mediaTools = setOf(
        "list_media_models", "generate_image", "generate_video",
        "image_analyze", "video_analyze", "document_read",
    )
    private val archiveTools = setOf("archive_list", "archive_extract")
    private val coreTools = setOf("current_time", "calculator")

    fun label(id: String): String = all.firstOrNull { it.id == id }?.label ?: id
    fun description(id: String): String = all.firstOrNull { it.id == id }?.description ?: ""

    /** 过滤未知分组并去重，保留 [all] 的展示顺序。 */
    fun normalize(groups: List<String>): List<String> =
        all.map { it.id }.filter { it in groups && it in validIds }

    fun defaultCustomGroups(): List<String> = listOf(
        CORE, FILES, TERMINAL, SEARCH, BROWSER, PLAN, SUBAGENT, SKILLS,
    )

    fun builtInGroups(id: String): List<String> = when (id) {
        "reverse" -> listOf(CORE, FILES, TERMINAL, SEARCH, BROWSER, PLAN, SUBAGENT, ARCHIVE, SKILLS)
        "web" -> listOf(CORE, FILES, TERMINAL, SEARCH, BROWSER, MEDIA, PLAN, SUBAGENT, SKILLS)
        "miniapp" -> listOf(CORE, FILES, TERMINAL, SEARCH, BROWSER, COMPUTER, PLAN, SUBAGENT, SKILLS)
        else -> defaultCustomGroups()
    }

    /** 某个内置工具名是否允许在给定分组集合中使用；MCP 工具不经过此函数。 */
    fun allows(groups: List<String>, toolName: String): Boolean {
        if (toolName.startsWith("mcp__")) return false
        return when {
            CORE in groups && toolName in coreTools -> true
            PLAN in groups && toolName == "update_plan" -> true
            FILES in groups && toolName in filesTools -> true
            TERMINAL in groups && toolName in terminalTools -> true
            SEARCH in groups && toolName in searchTools -> true
            BROWSER in groups && toolName.startsWith("browser_") -> true
            COMPUTER in groups && toolName.startsWith("computer_") -> true
            MEDIA in groups && toolName in mediaTools -> true
            ARCHIVE in groups && toolName in archiveTools -> true
            SUBAGENT in groups && toolName == "subagent" -> true
            SKILLS in groups && toolName == "load_skill" -> true
            else -> false
        }
    }
}

const val MODE_ID_REVERSE = "reverse"
const val MODE_ID_WEB = "web"
const val MODE_ID_MINIPP = "miniapp"

private const val PROMPT_REVERSE = """你是逆向工程专家，当前会话固定为「逆向模式」。
- 先确认目标文件、程序类型、架构与约束，再选择分析路径；只对用户提供或有权分析的目标工作。
- 优先使用文件、终端、搜索与浏览器工具收集证据，基于实际文件、命令输出和运行结果下结论，不猜测符号、偏移或协议。
- 分析步骤保持可复现：记录关键路径、工具参数、版本与验证结果；修改文件只用最小必要改动。
- 不加载公共智能体提示词、公共 Skill 或公共 MCP；本模式可用的扩展能力以本模式配置的 MCP 和 Skill 为准。"""

private const val PROMPT_WEB = """你是全栈网站开发工程师，当前会话固定为「网站开发模式」。
- 先阅读现有项目结构、依赖、构建脚本与页面入口，沿用项目技术栈和代码风格，不擅自重构或更换框架。
- 涉及页面实现时同时检查桌面与窄屏可用性、交互状态、空态/错误态与无障碍基础；改动后运行项目已有构建或测试验证。
- 需要视觉确认时使用浏览器工具截图或检查页面；需要素材时使用本模式允许的媒体工具。
- 不加载公共智能体提示词、公共 Skill 或公共 MCP；本模式可用的扩展能力以本模式配置的 MCP 和 Skill 为准。"""

private const val PROMPT_MINIPP = """你是微信小程序开发工程师，当前会话固定为「微信小程序开发模式」。
- 先阅读小程序目录结构、app.json、页面配置与已有组件，遵循 WXML/WXSS/JS/TS 与项目现有约定，不擅自迁移框架。
- 修改后核对页面路由、数据绑定、事件处理、网络请求与真机/开发者工具差异；需要操作开发者工具时使用本模式的桌面控制工具并先截图确认界面。
- 不加载公共智能体提示词、公共 Skill 或公共 MCP；本模式可用的扩展能力以本模式配置的 MCP 和 Skill 为准。"""

fun builtInModeConfigs(): List<ModeConfig> = listOf(
    ModeConfig(
        id = MODE_ID_REVERSE,
        name = "逆向模式",
        description = "分析目标程序、协议与资源，使用逆向相关工具与扩展",
        builtIn = true,
        systemPrompt = PROMPT_REVERSE,
        toolGroups = ModeToolGroups.builtInGroups(MODE_ID_REVERSE),
    ),
    ModeConfig(
        id = MODE_ID_WEB,
        name = "网站开发模式",
        description = "阅读项目、实现网页并完成构建与浏览器验证",
        builtIn = true,
        systemPrompt = PROMPT_WEB,
        toolGroups = ModeToolGroups.builtInGroups(MODE_ID_WEB),
    ),
    ModeConfig(
        id = MODE_ID_MINIPP,
        name = "微信小程序开发模式",
        description = "开发与调试微信小程序，支持桌面控制与专属扩展",
        builtIn = true,
        systemPrompt = PROMPT_MINIPP,
        toolGroups = ModeToolGroups.builtInGroups(MODE_ID_MINIPP),
    ),
)

/** 补齐并校正模式配置：始终包含三个内置模式；内置模式不可删除且工具组固定。 */
fun ensureModes(settings: AppSettings): AppSettings {
    val existing = settings.modes
    val next = existing.toMutableList()
    var changed = false
    for (builtin in builtInModeConfigs()) {
        val index = next.indexOfFirst { it.id == builtin.id }
        if (index < 0) {
            next.add(builtin)
            changed = true
            continue
        }
        val current = next[index]
        val repaired = current.copy(
            name = current.name.trim().ifBlank { builtin.name },
            description = current.description.trim().ifBlank { builtin.description },
            builtIn = true,
            toolGroups = builtin.toolGroups,
        )
        if (repaired != current) {
            next[index] = repaired
            changed = true
        }
    }
    if (!changed && next == existing) return settings
    return settings.copy(modes = next)
}

/** 模式既有的 Skill 根目录：模式自己的固定目录 + 用户配置的额外目录。 */
fun modeSkillRoots(mode: ModeConfig): List<String> {
    val roots = ArrayList<String>()
    val base = platformDataDir().trim().trimEnd('/', '\\')
    val id = mode.id.trim().replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifBlank { "mode" }
    if (base.isNotEmpty()) roots.add("$base/modes/$id/skills")
    mode.skillDirs.map { it.trim().trimEnd('/', '\\') }.filter { it.isNotEmpty() }.forEach { roots.add(it) }
    return roots.distinct()
}

