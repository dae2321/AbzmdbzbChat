# YunRun AI

基于 Kotlin + Compose Multiplatform 的 AI 对话与 Agent 套件：

- **Abzmdbzb Gateway**（Ubuntu arm64 本机桌面程序）：独占管理上游渠道、密钥池、协议转换、调度与重试，对内网提供 HTTP API。
- **Windows 桌面端 / Android 客户端**：纯远程网关客户端，只保存网关地址与界面设置；Agent、工具、MCP、Skill、插件与浏览器能力都在本地运行，不占用服务端资源。
- 界面参考 DeepSeek 安卓版：纯白 / 炭黑中性底色 + `#4D6BFE` 品牌蓝，支持深色、浅色、跟随系统。

## 架构

```
Windows 桌面端 ─┐
Android 客户端 ─┼── HTTP NDJSON ──▶ Abzmdbzb Gateway (Ubuntu arm64 桌面程序)
其他客户端    ─┘                      ├─ 上游渠道 / 密钥池 / 协议转换
                                      ├─ 调度算法 / 重试 / 流式续传
                                      └─ 运行日志 / 服务设置
```

客户端本地保留：工作区（分组）与会话存储、Agent 多步工具循环、MCP 客户端、Skill 技能包、Cordis 微内核插件、内置浏览器与电脑操控（Windows）。

## 服务端 API

默认监听 `0.0.0.0:8787`，可在服务端「服务设置」中修改监听地址、端口与访问令牌（Bearer Token）。

| 接口 | 说明 |
| --- | --- |
| `GET /api/health` | `{ok,name,version,uptimeSec,providers,models}` |
| `GET /api/models` | `{models:[{id,provider}],defaultModel}` |
| `POST /api/chat` | 请求 `{model,messages,systemPrompt,temperature,tools}`；响应为 NDJSON 流：`{"type":"delta",...}` 与最终 `{"type":"done",success,content,reasoning,finishReason,usage,error,model,providerName,keyLabel,attempts,resumes,elapsedMs,toolCalls}` |

设置访问令牌后，API 请求需要 `Authorization: Bearer <token>`（客户端在「设置 → 连接网关」填写）。

## 客户端功能

- **连接网关**：设置页「连接网关」填写服务端 HTTP 地址（如 `http://192.168.0.109:8787`）与访问令牌，保存后自动拉取模型列表并显示在线状态。
- **工作区（分组）**：桌面端侧栏与顶栏按工作区分组展示、切换会话；点「工作区」右侧 `+` 新建工作区并选择本地文件夹，支持重命名、删除（会话归入默认工作区，不删除文件夹）和移动会话；Agent 工具、项目指令（`AGENTS.md` / `CLAUDE.md`）与 Skill 目录都跟随当前工作区。
- **桌面端布局**：左侧 296dp 侧栏（品牌、在线状态、新对话、工作区/会话列表、底部仅「设置」入口）+ 右侧对话区（顶栏会话标题/工作区/模型/Agent 权限、空状态特性卡片、消息与工具卡片、底部输入区，Enter 发送、Shift+Enter 换行）。
- **Android 布局**：单栏对话页 + 抽屉式会话列表 + 底部输入区，同样支持深色 / 浅色 / 跟随系统。
- **Agent 模式（Windows 桌面端）**：多步工具调用循环，内置 `list_dir`、`read_file`、`write_file`、`replace_in_file`、`run_command`、`web_fetch`、`load_skill`，以及 9 个内置浏览器工具与 12 个电脑操控工具；三档权限模式（只读 / 询问 / 自动），高风险操作在询问模式下弹窗确认。
- **MCP 客户端（Windows 桌面端）**：设置「MCP」分区管理 Server，支持 stdio 与 Streamable HTTP，自动握手并注册 `mcp__<服务器>__<工具>`；`readOnlyHint` 工具只读放行，也可按服务器设置自动放行。
- **Skill 技能包（Windows 桌面端）**：设置「Skill」分区查看与配置目录；自动扫描 `<数据目录>/skills`、`<工作区>/.agents/skills`、`<工作区>/skills` 与自定义目录，渐进式加载 `SKILL.md`。
- **Cordis 风格微内核插件**：`core/kernel/Kernel.kt`，设置「插件」分区可查看状态、依赖、注册的工具与页面并启停、重载、编辑配置。
- **内置浏览器与电脑操控（Windows 桌面端）**：按需启动本机 Edge / Chrome / Chromium 独立会话（无头或可见）；电脑操控支持截屏、鼠标、键盘、窗口切换、启动应用与剪贴板。

## 工程结构

```
composeApp/                 # Windows 桌面端 + Android 客户端
  src/commonMain/           # 界面、控制器、Agent / MCP / Skill / 插件 / 远程客户端
  src/androidMain/          # Android 入口与平台实现
  src/jvmSharedMain/        # Windows 本地工具实现（浏览器、电脑操控、MCP、文件选择等）
  src/desktopMain/          # Windows 入口
gatewayServer/              # Ubuntu arm64 网关服务端桌面程序（复用 commonMain + jvmSharedMain）
  src/serverMain/           # ServerMain、ServerController、GatewayHttpServer、GatewayServerScreen
  src/serverTest/           # 服务端 HTTP API 集成测试
```

## 构建与打包

环境：JDK 17+（推荐 21）、Android SDK（`local.properties` 中填写 `sdk.dir`）。

```bash
# Windows 客户端运行 / 打包（输出：composeApp/build/compose/binaries/main/app/YunRunAI）
./gradlew :composeApp:run
./gradlew :composeApp:createDistributable

# Android Debug APK（输出：composeApp/build/outputs/apk/debug/composeApp-debug.apk）
./gradlew :composeApp:assembleDebug

# 服务端本机运行（开发验证，可加 -PserverDataDir=<目录>）
./gradlew :gatewayServer:runServer

# 测试
./gradlew :composeApp:desktopTest :gatewayServer:serverTest
```

### Ubuntu arm64 服务端发布包

在开发机上下载 Linux arm64 JRE（Eclipse Temurin 21）解压到 `third_party/jre-linux-arm64`（该目录不纳入版本控制），然后执行：

```bash
./gradlew :gatewayServer:stageServerLinuxArm64
```

输出目录：`gatewayServer/build/server-dist/AbzmdbzbGateway`，包含 `bin/AbzmdbzbGateway`、`lib/`（服务端 jar 与 Linux arm64 Skiko）和内置 `jre/`。在 Ubuntu arm64 桌面环境中运行：

```bash
tar -xzf AbzmdbzbGateway-1.0.0-linux-arm64.tar.gz
cd AbzmdbzbGateway
./bin/AbzmdbzbGateway
```

若系统已有 OpenJDK 17+，也可不内置 JRE 直接运行启动脚本。

## 数据目录

- **客户端默认目录**：Windows `%USERPROFILE%\.abzmdbzb-chat`，Android 应用私有目录 `files/`；可用环境变量 `ABZMDBZB_DATA_DIR` 或 JVM 参数 `-Dabzmdbzb.dataDir=<目录>` 覆盖。包含 `gateway_config.json`（客户端只保存 `gatewayUrl` / `gatewayToken`、工作区、主题、MCP 与 Skill 设置）、`conversations.json`、`plugins.json`；浏览器配置与截图保存在 `browser-profile/`、`browser-screenshots/`、`computer-screenshots/`。
- **服务端目录**：默认 `~/.abzmdbzb-gateway`，可用 `--data-dir <目录>` 覆盖。包含 `gateway_config.json`（上游渠道、密钥池、调度算法）与 `server_config.json`（监听地址、端口、访问令牌）。

> 提示：若 Windows 安全软件拦截新编译的未签名 `YunRunAI.exe` 写入用户目录，请将其加入信任，或设置 `ABZMDBZB_DATA_DIR` 指向可写目录。

## 下载

在 [Releases](../../releases) 页面获取最新版本（以下链接始终指向最新 Release）：

- `AbzmdbzbGateway-1.2.1-linux-arm64.tar.gz`（[下载](../../releases/latest/download/AbzmdbzbGateway-1.2.1-linux-arm64.tar.gz)）：Ubuntu arm64 网关服务端（含内置 JRE），解压后运行 `AbzmdbzbGateway/bin/AbzmdbzbGateway`
- `YunRuan-1.6.1-windows-x64-setup.exe`（[安装包](../../releases/latest/download/YunRuan-1.6.1-windows-x64-setup.exe)）或 `YunRuan-1.6.1-windows-x64.zip`（[免安装](../../releases/latest/download/YunRuan-1.6.1-windows-x64.zip)）：Windows 客户端，免安装版解压后运行 `YunRuan/YunRuan.exe`
- `YunRuan-1.6.1-android-debug.apk`（[下载](../../releases/latest/download/YunRuan-1.6.1-android-debug.apk)）：Android 客户端调试安装包