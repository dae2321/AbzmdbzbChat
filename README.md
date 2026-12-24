# Abzmdbzb AI

基于 Kotlin + Compose Multiplatform 的多模型 AI 对话客户端，支持 Android 与 Windows 桌面端。界面参考 DeepSeek 安卓版（纯白 / 炭黑 + `#4D6BFE` 蓝，支持深色、浅色、跟随系统）。

## 功能

- **AI 对话**：多模型选择、流式输出、Markdown 渲染、会话历史本地持久化、流式断线续传
- **桌面端专属布局**：Windows 下为左侧会话栏 + 右侧宽幅对话区（顶栏会话标题 / 模型选择 / Agent 状态，底部居中输入区，Enter 发送、Shift+Enter 换行），网关后台为左侧纵向导航 + 宽幅内容区；窗口默认 1280×820，并按屏幕 DPI 与可用工作区自适应
- **Android 界面**：保持单栏对话页 + 抽屉会话列表 + 横滑后台 Tab
- **内置网关**：本地密钥池、多协议转换（OpenAI / Anthropic / Gemini）、Surge 风格调度与重试
- **管理后台**：服务商与密钥管理、模型目录、网关参数、用量与日志
- **Cordis 风格微内核**（`core/kernel/Kernel.kt`）
  - Context / Service 的 provide / inject，按依赖自动启停
  - Fiber 状态机（loading / active / inactive / error / disposed）
  - `ctx.effect` 逆序清理、子插件级联卸载、配置热重载与 Schema 校验
  - 事件总线：`on` / `once` / `emit` / `parallel` / `serial` / `bail` / `waterfall`
- **插件化**：网关、模型、调度、存储、工具、页面均为插件，持久化在 `plugins.json`
- **后台「插件」Tab**：查看状态 / 依赖 / 提供服务 / 注册的工具与页面，支持启停、重载和 JSON 配置编辑
- **扩展能力（Windows 桌面端）**：MCP 客户端（stdio / Streamable HTTP）与 Skill 技能包，详见下方
- **Agent 模式（Windows 桌面端）**
  - 多步工具调用循环：模型可连续调用工具、读取结果后继续推理，直到给出最终回答（默认最多 12 轮）
  - 内置桌面工具：`list_dir`、`read_file`、`write_file`、`replace_in_file`、`run_command`、`web_fetch`、`load_skill`
  - 写文件、替换内容、执行命令前弹出审批对话框，可选择允许或拒绝；停止生成会中断当前 Agent 运行
  - 工具调用支持 OpenAI / Anthropic / Gemini / Ollama 协议；对话中以卡片展示每次工具调用与结果
  - 后台「设置 → Agent 模式」可开关 Agent 并配置工作目录（默认用户主目录），工具相对路径基于该目录解析
- **MCP 客户端（Windows 桌面端）**
  - 后台「MCP」Tab 添加、编辑、启停、测试与删除 MCP Server，配置随 `gateway_config.json` 的 `mcpServers` 持久化
  - 支持两种传输：本地进程 stdio（命令 + 每行一个参数 + 环境变量 + 工作目录）与远程 Streamable HTTP（URL + 可选 Bearer Token + `Mcp-Session-Id` + SSE 响应）
  - 连接后自动执行 MCP 握手（`initialize` / `notifications/initialized` / `tools/list`），把工具注册为 `mcp__<服务器>__<工具>`；`tools/call` 在后台线程执行，超时 300 秒
  - 审批策略：默认每次调用前确认；工具带 `readOnlyHint` 只读注解自动放行，或对单个服务器开启「自动放行」
  - 退出应用时自动关闭 MCP 连接与子进程；Android 端暂不提供 MCP 客户端
- **Skill 技能包（Windows 桌面端）**
  - 后台「Skill」Tab 列出已发现技能，可预览 `SKILL.md` 内容，并配置额外 Skill 目录
  - 自动扫描：`<数据目录>/skills`、`<工作区>/.agents/skills`、`<工作区>/skills` 及自定义目录；子目录或目录自身含 `SKILL.md` 即识别为技能
  - 兼容 YAML frontmatter（`name` / `description`，支持 `>`、`|` 折叠块与引号），无 frontmatter 时从一级标题与首段推断，再回退到目录名
  - 渐进式加载：Agent 系统提示词只注入技能索引（名称 + 描述），模型按需调用 `load_skill` 读取完整说明与目录资源清单
- **内置工具**：`current_time`、`calculator`（Android / Windows），桌面端另含上述 Agent 工具

## 工程结构

```
composeApp/src/
├── commonMain/kotlin/com/abzmdbzb/chat/
│   ├── App.kt / AppController.kt
│   ├── core/
│   │   ├── kernel/Kernel.kt          # Cordis 风格微内核
│   │   ├── plugin/                   # 核心服务插件 + PluginManager
│   │   ├── engine/                   # GatewayEngine
│   │   ├── scheduler/                # SurgeScheduler
│   │   ├── protocol/                 # 协议转换 + ProtocolAdapter
│   │   ├── agent/                    # AgentRuntime 多步工具调用循环
│   │   ├── mcp/                      # MCP 运行时接口（桌面端 stdio + Streamable HTTP 实现）
│   │   ├── skill/                    # SkillCatalog 扫描与解析
│   │   ├── tools/                    # ToolRegistry + 内置工具 + 桌面工具 + load_skill
│   │   └── store/                    # 平台存储抽象
│   └── ui/                           # ChatScreen、AdminScreen、PluginsTab、主题、图标
├── androidMain/                      # Android 入口与平台实现
├── desktopMain/                      # Desktop 入口与平台实现
└── commonTest/                       # 内核 / 插件 / 工具单元测试
```

## 构建

环境：JDK 17+（推荐 21）、Android SDK（compileSdk 36）。

```bash
# 运行桌面端
./gradlew :composeApp:run

# 构建 Windows 可执行目录（输出：composeApp/build/compose/binaries/main/app/AbzmdbzbAI）
./gradlew :composeApp:createDistributable

# 构建 Android Debug APK（输出：composeApp/build/outputs/apk/debug/composeApp-debug.apk）
./gradlew :composeApp:assembleDebug

# 运行单元测试
./gradlew :composeApp:desktopTest
```

本地配置 `local.properties` 中填写 `sdk.dir=<Android SDK 路径>`（该文件不纳入版本控制）。

## 数据目录

- Windows：`%USERPROFILE%\.abzmdbzb-chat`
- Android：应用私有目录 `files/`

包含 `gateway_config.json`、`conversations.json`、`plugins.json`。

## 下载

在 [Releases](../../releases) 页面获取：

- `AbzmdbzbAI-1.0.0-windows-x64.zip`：解压后运行 `AbzmdbzbAI/AbzmdbzbAI.exe`
- `composeApp-debug.apk`：Android 调试安装包