# YunRun AI Windows 与 Codex 的功能差距及首批实施计划

2026-12-26 · 基线为客户端 1.6.0 · 范围为 Windows 桌面端

**目标**　用户可以在项目对话旁查看 Git 仓库的真实变化，逐文件审阅和暂存，核对清单后创建本地提交。保留现有任务回执、原有安装和未提交的源码改动。

**核对方法**　下表是动工前的功能盘点，依据本地客户端入口、控制器、工具实现和测试，与 [Codex 桌面应用](https://learn.chatgpt.com/docs/app) 及各项官方指南交叉核对。已有代表存在实现，部分代表能完成部分操作，缺少代表在当前内置主流程未找到对应功能。插件可能另行提供能力。表中后续建议属于本产品的验收目标，未假设所有账号、系统或工具都开放同一能力。

## 1. 桌面端差距清单

| 使用流程 | 改造前 | 本地证据和缺口 | 验收目标 |
|---|---|---|---|
| 项目与会话 | 已有 | `AppController.kt`、`ChatScreen.kt` 可切换项目、移动会话、归档、搜索 | 项目切换后所有工具明确指向当前任务的目录 |
| 全仓库改动 | 缺少 · 本批 | `TaskOverviewPanel.kt` 的 `FileReview` 只聚合任务写入回执 | [审阅面板](https://learn.chatgpt.com/docs/code-review?surface=app) 同时覆盖手改、终端和助手写入，显示分支、已暂存、未暂存及未跟踪 |
| 文件差异 | 部分 · 本批 | `DiffView.kt` 能显示助手写入前后文本，缺少 Git 基线 | 分开查看 HEAD 到暂存区、暂存区到工作区的差异，识别新增、删除、重命名、二进制、冲突 |
| 暂存及本地提交 | 缺少 · 本批 | `DesktopTools.kt` 有通用命令执行，应用没有 Git 索引操作入口 | 按文件暂存、取消暂存，列明提交范围，只提交已暂存内容，核对新提交号 |
| 更细的代码审阅 | 部分 | 可撤销最近一次任务写入，缺少代码块级暂存、逐行评论和基线选择 | [按范围审阅](https://learn.chatgpt.com/docs/code-review?surface=app) 支持提交、分支、最近一轮；选行反馈可定位到文件和行 |
| 自动审查 | 缺少 | `CommandPalette.kt` 无独立审查入口 | 用户明确触发后只读审查当前改动，按优先级定位问题及测试缺口 |
| 分支和远程协作 | 缺少 | 没有分支切换、推送、PR 列表或 CI 检查入口 | 先显示远程目标、分支差异和检查结果，推送或提交评审另行确认。[官方评审说明](https://learn.chatgpt.com/docs/code-review?surface=app) |
| 多仓库和工作树 | 缺少 | 现有工作区关联目录，没有独立工作树的创建或交接 | [工作树](https://learn.chatgpt.com/docs/environments/git-worktrees) 中独立执行任务，保留主目录原有改动，明确选择交接范围 |
| 并行任务 | 部分 | `AgentRuntime.kt` 可并发读取，`AppController.kt` 仍只有一个 `chatJob`，`AgentWorkspace.kt` 共用执行目录 | 不同项目并行运行时，任务、审批、取消和路径互不串用，同仓库写入有冲突保护 |
| 智能体协作 | 部分 | `AgentsTab.kt` 支持切换模型、指令配置，未见独立子任务生命周期 | [子任务](https://learn.chatgpt.com/docs/agent-configuration/subagents?surface=app) 可独立查看状态、停止、汇总结果，继承权限上限 |
| 排队、引导和中断续做 | 已有基础 | `TaskContinuityTest.kt` 验证排队、追加指令、未知副作用核对、恢复时检查工作区；队列和草稿保存在控制器内存 | 退出后恢复待发草稿，逐项核对执行目标，避免自动重放有副作用的步骤 |
| 计划与验证 | 部分 | `PlanPanel.kt`、`AgentRuntime.kt` 有更新计划和回执，脚本失败与检查通过有状态；没有独立的计划确认阶段 | 先只读规划，确认后执行，每项任务可关联验证命令、失败原因和证据 |
| 对话操作与快捷键 | 部分 | `ChatScreen.kt`、`CommandPalette.kt` 有新建、搜索、重试和命令面板；缺少从任意轮分叉及并排对话 | [会话快捷操作](https://learn.chatgpt.com/docs/reference/commands) 可发现，历史编辑或分叉不会覆盖原对话 |
| 项目文件上下文 | 部分 | 可附加文件、粘贴图片并由工具读取项目，未见项目树内联引用和行区间选择 | 在输入区选文件或代码片段，发送前看清引用范围、大小和来源 |
| 上下文、指令和记忆 | 已有基础 | `InstructionsLoader.kt`、`ContextCompactor.kt`、`SemanticIndex.kt` 已处理分层指令、上下文压缩和语义检索 | 展示生效指令来源及压缩范围，能按项目排除不相关记忆 |
| 工具审批和系统隔离 | 部分 | `AgentModels.kt` 有单次、对话和常驻授权，`AgentRuntime.kt` 有只读控制；没有等价的系统级进程隔离 | 将工具授权与系统文件、网络权限分开，拒绝越界后保留任务恢复能力。[Windows 原生沙箱](https://learn.chatgpt.com/docs/windows/windows-app) · [审批](https://learn.chatgpt.com/docs/agent-approvals-security) |
| 终端、编辑器和开发环境 | 部分 | `TerminalPanel.kt`、`PersistentTerminalSession.kt` 有终端；缺少项目初始化动作、首选编辑器定位及原生与 WSL 工作流切换 | [本地环境](https://learn.chatgpt.com/docs/environments/local-environment) 支持项目初始化、构建与测试入口，明确执行目录和终端环境 |
| 技能、插件及 MCP | 已有基础 | `SkillCatalog.kt`、`PluginManager.kt`、`DesktopMcpRuntime.kt` 已有目录、插件及 MCP 接入 | 统一展示当前项目可用工具、来源、授权和最近错误，能按任务检查工具是否就绪 |
| 浏览器和桌面操作 | 部分 | `BrowserPanel.kt`、`EmbeddedBrowser.desktop.kt` 及桌面工具有浏览与操作能力 | 从 [浏览器](https://learn.chatgpt.com/docs/browser) 页面将选区交给当前任务，清楚展示控制对象及暂停入口。[桌面操作的适用范围](https://learn.chatgpt.com/docs/computer-use) |
| 定时任务与执行记录 | 缺少完整流程 | 有活动任务横幅、计划和停止按钮，未见独立的定时任务中心 | [定时执行](https://learn.chatgpt.com/docs/automations) 显示触发条件、执行位置、运行记录与停用入口，用户确认后才启用 |
| 远程环境和交接 | 缺少 | 现有网关提供模型服务，项目工具仍在本机执行 | 清楚区分模型托管、远程工作环境及本地工作树，显式确认文件范围与变更交接。[云端任务](https://learn.chatgpt.com/docs/cloud) |
| 会话整理与待处理项 | 部分 | `AppController.kt` 和 `CommandPalette.kt` 可改名、归档、检索，未见置顶、标为未读和跨项目定位待确认会话的入口 | [会话操作](https://learn.chatgpt.com/docs/reference/commands) 可覆盖常用会话、未读和等待审批的任务，点选后回到对应步骤 |
| 多标签和工作区布局 | 部分 | `DesktopChatLayout` 用单个右侧面板切换任务、终端和浏览器，未见文件标签历史 | [工作区快捷操作](https://learn.chatgpt.com/docs/reference/commands) 能在全屏、分栏和隐藏间切换，关闭、重开标签时能回到原位置 |
| 文件检索与预览 | 部分 | `FileDialogs.kt`、`MediaSupport.kt` 可选附件和处理媒体，未见项目级文件搜索、按行定位和通用预览入口 | 在当前仓库搜索路径、按行打开并 [预览文件](https://learn.chatgpt.com/docs/windows/windows-app)，可跳回改动或对话 |
| 模型、思考档位与用量 | 已有基础 | `ChatScreen.kt` 有档位控件，`ConversationInsights.kt` 有速度统计，`ClientModelCatalog.kt` 区分内置模型与直连，未见最近模型和档位的独立键盘操作 | 明确当前来源、模型、档位与用量，可用 [快捷操作](https://learn.chatgpt.com/docs/reference/commands) 在可用选项中切换，保留用户直连 |
| 搜索、图片和语音 | 部分 | `BingWebSearchClient.kt` 有搜索，`ChatScreen.kt` 接入图片与视频生成，未见 Windows 内置语音会话入口 | 明确搜索资料来源、媒体输入支持情况和生成结果位置，按服务能力展示 [语音入口](https://learn.chatgpt.com/docs/reference/commands) |
| 持续目标与完成通知 | 缺少完整流程 | 任务运行时有进度、回执及停止操作，未见以目标判定结束、跨项目提醒和系统通知的整体流程 | [长任务与通知](https://learn.chatgpt.com/docs/features) 可设完成条件、暂停与时限，执行失败或需要审批时能回到原任务 |
| 桌面偏好与键盘操作 | 部分 | `App.kt`、`SettingsScreen.kt` 支持主题等设置，`ChatScreen.kt` 固定部分按键，未见快捷键冲突检查和修改界面 | 在 [快捷键](https://learn.chatgpt.com/docs/reference/commands) 列表中查询、重设和解决冲突，按用户需要调整阅读字号 |

## 2. 分批目标

1. **本批**　整个本地仓库的文件清单、按文件审阅、暂存、取消暂存、确认提交和结果复核。
2. **后续建议**　先补分支对比、块级暂存、行内反馈和项目文件引用，再做按任务隔离的执行目录、并行会话与工作树。
3. **单独评估**　系统级沙箱、WSL、远程执行、PR 和定时任务会改变权限、网络或生命周期，需要单独确定范围。本次不实现，不更改网关、Android 或用户已装软件。

## 3. 首批实施与验收

**架构**　保持 Kotlin 与 Compose Desktop。窗口入口只在桌面端注册 Git 面板，沿用现有右侧工具栏和命令面板。Git 命令使用本机 Git 可执行程序与独立参数，文件名按字面传递，提交说明从标准输入读取。保留当前项目里的 Git 身份、签名设置和提交钩子。不会自动初始化仓库、丢弃改动、批量暂存、推送或向模型发送差异。

- [x] **仓库状态和预览**　在 `composeApp/src/desktopTest/kotlin/com/abzmdbzb/chat/core/git/GitWorkspaceTest.kt` 先建立隔离仓库，覆盖已跟踪、未跟踪、暂存后又改、重命名、删除、中文空格及特殊路径。用 `:composeApp:desktopTest --tests "*GitWorkspaceTest*"` 验证缺少能力，再在 `composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/core/git/GitWorkspace.kt` 实现仓库探测、[Git 状态记录](https://git-scm.com/docs/git-status) 解析、按范围取差异和预览限制。
- [x] **暂存和本地提交**　测试同一文件在两个范围的内容、取消暂存后磁盘数据不变、首次提交、分支或暂存区变化、冲突与钩子拒绝。用 Git 的[暂存区恢复](https://git-scm.com/docs/git-restore)和[本地提交](https://git-scm.com/docs/git-commit)语义实现。只允许对已显示的文件执行操作，确认前重新核对仓库状态。失败保留提交说明，显示具体处理建议。
- [x] **桌面交互**　在 `composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/Main.kt` 注册 `ui/GitPanel.kt`。在 `composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/ChatScreen.kt`、`CommandPalette.kt` 增加 Windows 侧栏和命令入口。逐项验证仓库路径、分支、两种变更范围、文件列表、差异预览、暂存与提交确认。切换项目时重新绑定仓库，任务回执视图保持独立。
- [x] **打包交付**　用隔离构建目录运行桌面测试、Android 共享入口编译和 `:composeApp:createDistributable`，按现有 NSIS 模板生成安装包，压缩完整运行目录作为免安装包。验证安装向导可打开并取消、免安装程序可在临时数据目录运行、原项目索引和已有安装保持不变。

验证中的暂存、取消暂存和提交仅在生成的临时仓库执行。代码工作区保留原始分支和用户修改。后文记录实际结果与未验证范围。

## 4. 本批交付与使用

**完成范围**　首批的全仓库清单、两种差异、按文件暂存和本地提交已在 Windows 实现。上表其他流程保持改造前状态。服务端继续提供内置模型，Git 直接使用 Windows 本机已有的 Git，模型服务离线时也能工作。客户端沿用 1.6.0。

1. 打开已有 Git 仓库对应的项目。点击对话右侧的 **Git**，或按 `Ctrl+Shift+G`。也可以按 `Ctrl+K`，输入 `Git` 并回车。
2. 先核对仓库根目录和分支。打开子目录时会提示整个仓库的范围。手动编辑、终端工具和助手产生的改动都会列出。未跟踪文件以单独文件列在未暂存组，Git 忽略的文件默认不出现。
3. 点击文件查看增删行及新旧行号。**未暂存**比较暂存区与工作区，**已暂存**比较当前提交与暂存区。同一文件出现在两组时，两份差异各自独立。可按文件名、路径或原路径筛选。
4. 逐项点击 **暂存文件** 或 **取消暂存**。这两项按整个文件操作，不撤销磁盘编辑。外部编辑后点右上角刷新。操作前若检出分支、提交基线、暂存清单或所选差异已变，会要求重新核对。
5. 点击 **本地提交…**，查看分支和完整清单，输入说明后点击 **确认提交**。**会包含仓库中所有已暂存版本**，包括此前由其他工具暂存和筛选隐藏的文件。若同一文件在暂存后又有编辑，清单会提示。成功后面板显示短提交号，可在本机用 `git show --stat -1` 核对。

### 使用边界

- 需要本机安装 Git，能够通过 PATH 或 Git for Windows 常用目录找到。验证环境使用 Git for Windows 2.55.0.windows.3。缺少 Git、目录未初始化或 Git 拒绝访问时，会提示处理方式，应用不自动改 Git 配置或初始化仓库。
- 未解决冲突、正在合并、变基、拣选或还原提交时禁止面板提交。分离 HEAD 时确认框会提醒保留引用。嵌套仓库和子模块需单独进入相应项目处理。历史中已有的任务回执和逐文件撤销仍在「任务」中。
- 文本预览上限为 256 KiB、4,000 行，每行最多显示 3,000 个字符。超出时显示提示，写操作会复核完整差异摘要。二进制不渲染文本。Git 状态输出超过 8 MiB 时暂停面板操作，避免只显示部分清单。
- 本批不自动推送、不调用模型写提交说明、不代替用户提交。确认提交时使用当前 Git 身份、签名和钩子配置，仓库自己的钩子可执行自定义动作。面板操作前会检查变化，外部工具仍可并发操作同一仓库，执行过程中请避免另行改动暂存区。签名、钩子或命令超时后应先核对仓库状态和提交号。
- 代码块级暂存、行内评论、分支管理、推送、PR 与工作树创建在后续范围内。本批未更改 Android 专用代码、网关配置或线上服务。

## 5. 交付验收

| 项目 | 核对结果 |
|---|---|
| 代码范围 | 新增 `GitWorkspace.kt`、`GitPanel.kt`、`GitWorkspaceTest.kt`，修改 `Main.kt`、`ChatScreen.kt`、`CommandPalette.kt`。这六个文件之外，核对的原有构建输入与开始时一致。另新增本清单。 |
| 回归 | 隔离构建最终重跑 `:composeApp:desktopTest`、`:composeApp:testDebugUnitTest` 和 `:composeApp:createDistributable`，37 个桌面测试套件共 277 项、21 个 Android 测试套件共 174 项通过。其中桌面含 17 项 Git 测试，执行用例中失败、错误和跳过均为 0。 |
| Git 与界面 | 额外两项 Compose 离屏交互测试在临时项目通过。覆盖侧栏、快捷键首次及重复打开、命令面板搜索回车、切换项目、窄屏深色与宽屏浅色、筛选、暂存、取消暂存和确认提交。只用本次生成的临时仓库执行写入。 |
| 提交实证 | 筛选只显示 `ViewConfig.kt` 时，确认框仍显示两项已暂存改动。临时提交 `e3382d0` 包含样式修改及中文重命名。提交中的样式值保持 12px，磁盘保留 16px，提交后暂存区为空，工作区仍有四项变化。 |
| 包体 | 独立解开安装包和免安装包，均与最终运行目录的 198 个运行文件逐个比对一致，校验客户端 JAR 中存在 Git 功能，未含测试类。 |
| 启动 | 正常用户 TEMP 下启动 NSIS，识别到欢迎页并只执行退出确认，返回码 1，未复现临时文件错误。解压 ZIP 后使用临时数据目录、回环服务地址启动主窗口，正常关闭返回码 0。 |
| 原有环境 | 原安装注册路径、启动程序和 6 个应用 JAR 的 SHA-256 前后一致。源码仓库的 HEAD 和 `git ls-files --stage -z` 清单摘要一致，未暂存、提交或推送该项目。 |

**验证过程中的异常**　第一轮测试隔离配置把多个用例指向同一数据目录，275 项中 22 项失败。修正临时测试配置后重跑通过。离屏主窗口测试早期遇到调度器缺失、快捷键失焦、命令面板提前请求焦点和测试点击早于 Git 读取完成。调整临时测试运行方式及产品焦点处理后，两条完整交互用例重跑通过。正式构建仍有已有提示 `AppController.kt:225:26 Redundant creation of Json format. Creating instances for each usage can be slow.`。离屏测试辅助代码因使用 Compose 内部按键转换有编译警告，仅位于隔离构建目录。

**源码核对**　`git diff --check` 通过。Git 对 `ChatScreen.kt`、`CommandPalette.kt`、`Main.kt` 显示 `LF will be replaced by CRLF the next time Git touches it`。沿用原有行尾，未更改 Git 配置。

**未验证范围**　桌面回归显式排除 `realMouseKeyboardWorkOnOwnTestWindow`、`realScreenshotAndWindowListWorkOnWindows`、`embedThroughPublicGateway`。未操作真实鼠标键盘或抓取用户屏幕，未调真实模型。未执行覆盖安装、卸载、真实签名器测试或远端推送，未安装 Android 应用。

**交付目录**　`build/release/windows-git/`。安装包与免安装包二选一。免安装版请完整解压后启动 `YunRunAI/YunRunAI.exe`，常规启动沿用现有应用数据目录。仅本次验证指定了隔离数据目录。

| 文件 | 字节 | SHA-256 |
|---|---:|---|
| YunRunAI-1.6.0-windows-x64-setup.exe | 56911007 | `E320D4865BA376E528810BED6C069738F8C078B915248F54FC2BED877A8761C5` |
| YunRunAI-1.6.0-windows-x64.zip | 68317896 | `127A806D24E0E76A5E31F99C5F8F373D43463F870661E5EF13983D77AE88A208` |

## 6. YunRuan 桌面改造及三端品牌

2026-12-27。沿用 1.6.0，交付 Windows x64 安装包、免安装包和 Android APK。保留 Windows 现有安装、历史数据、已有 Git 改动和索引。手机仅在 USB 调试已授权、原包与新包签名一致、系统允许保留数据升级时原位安装。网关只改本地源码并做模拟验证，线上不更新。

**界面目标**　浅色以白色工作面和冷灰导航区区分层次，深色用石墨灰，玉绿色指示当前操作。左侧按项目组织会话，正文突出提问、答复和待审批事项。右侧查文件或审阅改动，底部终端可与二者同时使用。通过悬停显示行操作，拖动分隔线调整可用宽度。设置、模型页与弹窗沿用相同的标题、留白、控件和焦点顺序。

**验证路径**　打开一个临时项目，搜索文件或代码，选择行段加入草稿，切换到 Git 给指定行写批注，展开终端验证工作目录，再从历史消息创建新对话。每一步核实选中项目和原对话未被意外修改。核对设置筛选、模型管理、审批、快捷键、浅色和深色布局。使用隔离数据做离屏交互及打包启动检查。

设计参照 [Codex 的本地改动审阅](https://learn.chatgpt.com/docs/code-review?surface=app) 与 [Windows 快捷键](https://learn.chatgpt.com/docs/reference/commands)。沿用产品自己的权限、模型接入和本地 Git 提交流程。

## 7. YunRuan 1.6.0 本地交付与验收

本轮 Windows 和 Android 均沿用 1.6.0。Windows 交付独立安装向导和免安装包，Android 交付调试签名 APK。按最终确认，手机保留原版，未安装或卸载任何应用。网关改动只留在本地源码，线上版本、服务、上游、域名和访问配置均未变更。

### 7.1 从项目到审阅

- Windows 左侧按项目组织会话，切换项目和搜索结果时定位到当前对话。侧栏只渲染可见行，后台任务显示运行、续传、暂停、待核对或中断状态。正文保留待授权操作、部分回复和可展开的错误详情。
- 顶栏打开文件树、Git 改动、任务进度和终端。右侧和底部可拖动。窄窗口会收起项目侧栏，避免压缩正文。设置按功能分组并支持搜索，模型服务区分网关内置与第三方直连，按工具、图片和思考能力筛选。没有公布的上限标为未提供。
- 在文件里点击首行、末行或填写行号，点击「引用到对话」将路径和代码插入当前草稿。点击 Git 差异的行号可以给新行或旧行加批注。引用、批注和新分支均需要手动发送。分支复制到选中的消息，保留原会话，不继承可执行任务、授权和撤销状态。
- 文件预览只读取当前项目内的文本，排除链接、常见密钥文件及构建目录。单文件上限 1 MiB，单次引用最多 300 行和 16,000 个字符。搜索最多检查 12,000 项、32 MiB 文本、显示 200 条结果。达到限制时有提示。
- 终端在当前项目目录启动。隐藏或打开设置会保留会话，换项目时关闭旧终端。现有整仓查看、按文件暂存及取消暂存、本地提交和逐文件撤销流程保留。批注加入草稿，不向远端发评论。
- 设置、模型选择、命令面板、历史检索、授权、提交确认等二级界面使用统一的窗口层次。品牌在 Windows、Android、本地网关源码显示为 YunRuan。应用标识和历史数据目录兼容旧版。新保存的媒体使用 YunRuan 目录，旧文件保留在原位置。

| 操作 | 快捷键 |
| --- | --- |
| 新对话、搜索历史、显示侧栏 | Ctrl+N、Ctrl+F、Ctrl+B |
| 命令面板、键盘帮助、设置 | Ctrl+K 或 Ctrl+Shift+P、Ctrl+/、Ctrl+, |
| 查文件名、搜索项目内容、Git 审阅 | Ctrl+P、Ctrl+Shift+F、Ctrl+Shift+G |
| 显示终端、回到输入框 | Ctrl+反引号、Ctrl+L |
| 发送或排队、运行中追加引导 | Enter、Ctrl+Enter |
| 停止当前任务、恢复或先核对 | Ctrl+.、Ctrl+Shift+R |
| 收起面板 | Esc |

### 7.2 对话与网关

诊断只统计时间、状态、首段和匿名请求编号。之前 23 条网关记录含探测请求，成功 16 条，失败 4 条，断开 3 条。有首段的 17 条中位数为 16.143 秒，记录中的排队耗时为 1 至 3 毫秒。两条 Windows INTERNAL_ERROR 能匹配到网关断开，其中一条网关约 12.4 秒已得到首段，客户端仍无首段。另有 4 条请求均尝试 6 次，耗时 70.049 至 85.091 秒仍无有效输出。错误里有上游超时及余额不足。这些错误早于上一次网关切换，无法据此估算当前线上故障率或断开责任方。

1. 健康检查和模型目录并行查询。上下文准备并行处理联网查找和记忆检索，给记忆、搜索、长附件检索分别设 2.5 秒、8 秒、12 秒的等待上限。首段立即显示，连续分片按约 32 毫秒合并刷新，结束、中断和停止时刷新尾部。
2. 内置模型服务启用续传时，连续 20 秒收不到任何数据，客户端按原请求编号、续传凭据及已确认序号查询缺失部分。有心跳就继续接收。旧网关仍沿用原 300 秒读超时，第三方直连沿用自身协议。主动关闭续传的用户不会触发自动续传。
3. 自动恢复只请求原流。首次恢复之后必须收到校验通过的新事件，才可再次续传，合计最多两次。不会重发原始对话或工具请求，不增加原有上游 6 次预算，不改变强模型优先级和指定模型边界。网关源码允许进度更靠后的有效读取方接替失联的旧连接。线上尚未包含这次服务器改动。
4. 续传不可用时保留已收到的内容。普通回复失败或用户停止会暂停队列。断开时重连只刷新连接与模型列表。主动继续任务会发起新的模型步骤并沿用已有回执，遇到结果不明的操作须先核对。原工作区、权限、模型及文件状态发生变化时继续受保护。审批界面可单独拒绝本次操作，也可停止整个任务。

### 7.3 验证记录

2026-12-27 在隔离构建目录 `build/v160studio` 使用项目 Gradle 包装器和本机 JDK 21 离线运行。最后构建包含 `:composeApp:desktopTest`、`:composeApp:testDebugUnitTest`、`:gatewayServer:serverTest`、`:composeApp:createDistributable` 和 `:composeApp:assembleDebug`。图标调整后重新运行 Android 测试和构建。

| 范围 | 项目测试 | 额外隔离测试 | 失败 / 错误 / 跳过 |
| --- | ---: | ---: | --- |
| Windows | 294 | 3 | 0 / 0 / 0 |
| Android JVM 单元测试 | 179 | 2 | 0 / 0 / 0 |
| 网关 | 194 | 0 | 0 / 0 / 0 |
| 合计 | 667 | 5 | 0 / 0 / 0 |

额外测试是隔离构建中的回环 HTTP 测试和 Compose 离屏交互，不包含在分发包中。测试执行前排除 `realMouseKeyboardWorkOnOwnTestWindow`、`realScreenshotAndWindowListWorkOnWindows`、`embedThroughPublicGateway`，以上计数不含这三项。没有操作真实输入设备、抓取用户桌面、向模型发送历史或文件，也未请求真实模型。Gradle 将未使用的资源生成、部分平台资源处理和 WiX 下载等任务列为 SKIPPED。Windows 向导使用 NSIS。

**断流和取消**　使用仅监听 127.0.0.1 的模拟网关，同时运行两个合成对话。一条收到首段后不再提供任何数据，另一条持续发送心跳，约 22 秒后才提供正文。两端各发出 2 次初始对话和 1 次只查尾部的请求，前缀和后缀各出现一次。下表取最终各自测试报告，计时会随本机调度略有变化。

| 端 | 无数据后查原流 | 心跳正常并成功返回 | 取消卡住的上下文请求 |
| --- | ---: | ---: | ---: |
| Windows | 20.012 秒 | 22.071 秒 | 3 毫秒 |
| Android JVM | 20.022 秒 | 22.106 秒 | 19 毫秒 |

**长任务**　先模拟写入审批，点击拒绝，收到部分回复后切断连接，使缓存续传返回 410。手动继续后，下一步能看到同一工具调用的拒绝回执，未写文件。另一组在等待批准时直接停止，只产生一轮请求，工具状态为取消，随后迟到的批准不能授权。校验中断时暂停队列、缩小窗口仍显示最新回复、手动上翻不被拉回、分支不复制授权、离线重连不自动发送草稿。Git 测试在临时仓库中验证单文件暂存、取消暂存和本地提交，未改项目索引。

**界面响应**　使用 801 条合成会话，在同尺寸离屏场景分别重复 6 次收起和打开侧栏，包含按键和绘制时间。改动前为 416、221、292、175、258、208 毫秒，改动后为 80、47、46、50、55、55 毫秒。中位数从 239.5 毫秒变为 52.5 毫秒。切换第 394 条会话和新建会话均自动定位。这组数值不能推导线上模型速度。

**复核中处理的问题**　初次编译发现布局作用域冲突，文件预览快速切换触发布局索引异常，失焦后部分快捷键未收到事件。测试还复现过已恢复仍显示中断、缩小工作区后最新回复不可见、审批窗口未响应停止、Android 上下文读取取消超时和首次离线无重连入口。修复后相关测试通过。构建仍有 `AppController.kt` 中原有插件配置解析重复创建 Json 的编译警告。没有修改这个无关逻辑。

**界面验收**　对 22 个相关界面文件运行了 `scan_ai_tells.py`，没有命中扫描词。人工检查采用浅色、深色、宽屏、窄屏及 375 × 812 移动布局。以下是当前样例检查结果，范围限于本地实际渲染的画面。

| 检查点 | 结果 |
| --- | --- |
| 品牌识别 | 石墨色导航、玉绿色选中态和文件审阅布局保持一致。去掉标志后的独立品牌识别尚未做用户盲测。 |
| 视觉重点 | 当前任务、文件行段和真实的测试仓库差异处于主要位置。 |
| 颜色、字体与图标 | 界面使用项目字体与矢量图标，没有紫蓝渐变、玻璃背景或表情图标。 |
| 真实数据 | 线上统计来自脱敏诊断。预览中 Atlas 和 local 测试模型都是隔离样例，未预置到软件。 |
| 信息分工 | 导航定位会话，正文保留回执和回复，工具区展示文件、终端或任务。恢复后旧报错不再占据顶部。 |
| 操作文案 | 使用查找文件、加入对话草稿、拒绝本次、停止任务等具体动作。 |
| 窄屏 | 375 像素移动布局未见横向溢出。Windows 使用自身窗口尺寸下限及面板收起策略。 |
| 主次 | 主要操作、错误提示、辅助信息使用不同颜色和字重。 |
| 对齐 | 对话、输入框和任务状态对齐，窄窗口和并排面板已做离屏检查。 |
| 动效 | 检查的主界面中未见多处持续装饰动画，忙碌提示和交互反馈随状态变化。 |

**预览**　[项目与文件树](../../../build/v160studio/check/work-tree-main.png) · [行段引用](../../../build/v160studio/check/quoted.png) · [工具审批](../../../build/v160studio/check/approval.png) · [Git 与终端](../../../build/v160studio/check/workspace-terminal.png) · [行批注](../../../build/v160studio/check/files-annotate.png) · [模型服务](../../../build/v160studio/check/model-library.png) · [快捷键](../../../build/v160studio/check/keys.png) · [移动主界面](../../../build/v160studio/composeApp/build/reports/desktop-review/mobile-default.png)

### 7.4 打包与边界

- 免安装版需完整解压后打开 `YunRuan/YunRuan.exe`。本地启动验证指定了全新数据目录和回环服务。第一次只看启动器，未取得窗口标题。改查同一路径的图形子进程后，取得 YunRuan 标题且窗口响应正常，测试进程已经关闭。常规启动沿用旧版数据目录，使用前建议退出旧版，避免两个进程同时写同一会话。
- 安装向导在普通临时目录中转后交付，核对没有继承低完整性标记。已进入「YunRuan 1.6.0 安装程序」窗口，未出现此前 NSIS 临时文件错误，随后关闭。未点击安装或卸载，未新增安装目录或安装注册项。精简版 7-Zip 提示 `Cannot open the file as archive`，换用本机完整版 7-Zip 解包验证通过。两个包中的 198 个应用文件均逐个比较 SHA-256 一致。安装向导另有图标和 NSIS 自身资源。
- Android 调试包使用原应用 ID `com.abzmdbzb.chat`、版本号 1.6.0、版本代码 22。通过 APK v2 签名、单签名者及对齐校验，签名与本机的 1.5.2、1.6.0 和 auto-fix 1.6.0 旧包相同。最初脚本按旧版输出解析签名行，改为匹配本机 SDK 的 V2 输出后通过。没有比对手机当前安装包。依据 [Android 自适应图标安全区](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive)，以半径 33 dp 的圆做保守检查，前景留白从 15% 调为 20% 后，安全圆外的亮色像素从 575 变为 0。最终 APK 已核对编译后的内边距。
- Windows 安装向导和免安装版二选一。共享数据目录未迁移，保留原有安装。本轮不包含网关部署、生产模型计费测试、手机安装或手机端实测。项目工作流覆盖本轮指定范围，未实现独立工作树、按差异块暂存、远程 PR 或云执行等后续能力。

| 交付文件 | 字节 | SHA-256 |
|---|---:|---|
| [YunRuan-1.6.0-windows-x64-setup.exe](../../../build/release/windows-yunruan/YunRuan-1.6.0-windows-x64-setup.exe) | 58453543 | `ed8477b2f417795995efbca6e800f31b63fa1ba469328789c083ef69727c71ee` |
| [YunRuan-1.6.0-windows-x64.zip](../../../build/release/windows-yunruan/YunRuan-1.6.0-windows-x64.zip) | 69740567 | `c312b694e50b9e0cd6bb891bda0c3056c73cea416290869055195094edc5aec9` |
| [YunRuan-1.6.0-android-debug.apk](../../../build/release/android-yunruan/YunRuan-1.6.0-android-debug.apk) | 22912439 | `c0683ad4a283cdd16ff2d328838d205e4131624d7e23618ae181783bfe9b1516` |
| [YunRuan-logo.png](../../../build/release/YunRuan-logo.png) | 1374841 | `52942fd1382684daffbb0ffd4e49154740dcb89eed5f7f6928c87532a4b52349` |

**图标原稿**　使用图像生成工具制作 Y 与 R 的组合标志。PNG 为 1254 × 1254，Windows ICO 含 16 至 256 像素的 8 个尺寸。图标生成提示原文如下。

> Create a single original desktop app icon for YunRuan, a tool for software developers. Square canvas. One very dark graphite (#18201F) solid slightly rounded square silhouette with near-edge-to-edge sizing, transparent outside corners. Inside, a bespoke forward-moving angular Y monogram intertwined with an R using negative space. Aim for a bold, self-contained silhouette with a geometric ivory Y fork and a short vivid jade/seafoam ribbon that folds into the right diagonal leg of an R. Exceptionally simple flat vector geometry, thick and optically balanced, sharp cut terminals, calm Swiss modern industrial design. Clearly legible at 16 pixels. No words, labels or other text, no grid, no bevel, no shadows, no gradients, no texture, no mockups or surrounding objects. One centered icon occupying most of the image.

### 7.5 本轮文件清单

按动工前的文件快照逐个核对。包含本计划共 55 个源文件、配置、资源和文档。其中标记为新增的是本轮首次创建的项目文件。生成物、隔离测试目录和此前已有的其他工作区改动不计入。

**composeApp**

- [composeApp/build.gradle.kts](../../../composeApp/build.gradle.kts)
- [composeApp/src/androidMain/kotlin/com/abzmdbzb/chat/core/net/HttpTransport.android.kt](../../../composeApp/src/androidMain/kotlin/com/abzmdbzb/chat/core/net/HttpTransport.android.kt)
- [composeApp/src/androidMain/kotlin/com/abzmdbzb/chat/ui/Clipboard.android.kt](../../../composeApp/src/androidMain/kotlin/com/abzmdbzb/chat/ui/Clipboard.android.kt)
- [composeApp/src/androidMain/kotlin/com/abzmdbzb/chat/ui/MediaSupport.android.kt](../../../composeApp/src/androidMain/kotlin/com/abzmdbzb/chat/ui/MediaSupport.android.kt)
- [composeApp/src/androidMain/res/mipmap-anydpi-v26/ic_launcher.xml](../../../composeApp/src/androidMain/res/mipmap-anydpi-v26/ic_launcher.xml)
- [composeApp/src/androidMain/res/mipmap-xxxhdpi/ic_launcher_foreground.png](../../../composeApp/src/androidMain/res/mipmap-xxxhdpi/ic_launcher_foreground.png)
- [composeApp/src/androidMain/res/values/colors.xml](../../../composeApp/src/androidMain/res/values/colors.xml)
- [composeApp/src/androidMain/res/values/strings.xml](../../../composeApp/src/androidMain/res/values/strings.xml)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/App.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/App.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/AppController.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/AppController.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ClientModelCatalog.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ClientModelCatalog.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/agent/AgentRuntime.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/agent/AgentRuntime.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/plugin/BuiltinPluginSkill.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/plugin/BuiltinPluginSkill.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/plugin/PluginMarketplace.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/plugin/PluginMarketplace.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/update/AppUpdateManager.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/update/AppUpdateManager.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/BrandSplash.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/BrandSplash.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/ChatScreen.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/ChatScreen.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/CommandPalette.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/CommandPalette.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/DesktopWorkspace.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/DesktopWorkspace.kt)（新增）
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/MarkdownView.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/MarkdownView.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/ModelsTab.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/ModelsTab.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/SemanticSearchDialog.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/SemanticSearchDialog.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/SettingsScreen.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/SettingsScreen.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/TaskOverviewPanel.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/TaskOverviewPanel.kt)
- [composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/TerminalPanel.kt](../../../composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/TerminalPanel.kt)
- [composeApp/src/commonTest/kotlin/com/abzmdbzb/chat/core/agent/AgentRuntimeTest.kt](../../../composeApp/src/commonTest/kotlin/com/abzmdbzb/chat/core/agent/AgentRuntimeTest.kt)
- [composeApp/src/commonTest/kotlin/com/abzmdbzb/chat/core/remote/RemoteGatewayStreamTest.kt](../../../composeApp/src/commonTest/kotlin/com/abzmdbzb/chat/core/remote/RemoteGatewayStreamTest.kt)
- [composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/Main.kt](../../../composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/Main.kt)
- [composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/ui/GitPanel.kt](../../../composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/ui/GitPanel.kt)
- [composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/ui/ProjectFiles.kt](../../../composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/ui/ProjectFiles.kt)（新增）
- [composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/ui/ProjectFilesPanel.kt](../../../composeApp/src/desktopMain/kotlin/com/abzmdbzb/chat/ui/ProjectFilesPanel.kt)（新增）
- [composeApp/src/desktopMain/resources/app-icon.ico](../../../composeApp/src/desktopMain/resources/app-icon.ico)
- [composeApp/src/desktopMain/resources/brand-icon.png](../../../composeApp/src/desktopMain/resources/brand-icon.png)
- [composeApp/src/desktopTest/kotlin/com/abzmdbzb/chat/AppControllerFeaturesTest.kt](../../../composeApp/src/desktopTest/kotlin/com/abzmdbzb/chat/AppControllerFeaturesTest.kt)
- [composeApp/src/desktopTest/kotlin/com/abzmdbzb/chat/ProjectFilesTest.kt](../../../composeApp/src/desktopTest/kotlin/com/abzmdbzb/chat/ProjectFilesTest.kt)（新增）
- [composeApp/src/desktopTest/kotlin/com/abzmdbzb/chat/TaskContinuityTest.kt](../../../composeApp/src/desktopTest/kotlin/com/abzmdbzb/chat/TaskContinuityTest.kt)
- [composeApp/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/core/terminal/LocalTerminal.desktop.kt](../../../composeApp/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/core/terminal/LocalTerminal.desktop.kt)
- [composeApp/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/core/tools/DesktopTools.kt](../../../composeApp/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/core/tools/DesktopTools.kt)
- [composeApp/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/ui/MediaSupport.desktop.kt](../../../composeApp/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/ui/MediaSupport.desktop.kt)

**gatewayServer**

- [gatewayServer/build.gradle.kts](../../../gatewayServer/build.gradle.kts)
- [gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/GatewayAutomation.kt](../../../gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/GatewayAutomation.kt)
- [gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/GatewayHttpServer.kt](../../../gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/GatewayHttpServer.kt)
- [gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/GatewayServerScreen.kt](../../../gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/GatewayServerScreen.kt)
- [gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/ServerMain.kt](../../../gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/ServerMain.kt)
- [gatewayServer/src/serverTest/kotlin/com/abzmdbzb/chat/server/GatewayFeaturesTest.kt](../../../gatewayServer/src/serverTest/kotlin/com/abzmdbzb/chat/server/GatewayFeaturesTest.kt)

**shared**

- [shared/src/commonMain/kotlin/com/abzmdbzb/chat/core/remote/RemoteGatewayClient.kt](../../../shared/src/commonMain/kotlin/com/abzmdbzb/chat/core/remote/RemoteGatewayClient.kt)
- [shared/src/commonMain/kotlin/com/abzmdbzb/chat/core/remote/RemoteProtocol.kt](../../../shared/src/commonMain/kotlin/com/abzmdbzb/chat/core/remote/RemoteProtocol.kt)
- [shared/src/commonMain/kotlin/com/abzmdbzb/chat/ui/BrandLogo.kt](../../../shared/src/commonMain/kotlin/com/abzmdbzb/chat/ui/BrandLogo.kt)
- [shared/src/commonMain/kotlin/com/abzmdbzb/chat/ui/StudioUi.kt](../../../shared/src/commonMain/kotlin/com/abzmdbzb/chat/ui/StudioUi.kt)
- [shared/src/commonMain/kotlin/com/abzmdbzb/chat/ui/theme/Theme.kt](../../../shared/src/commonMain/kotlin/com/abzmdbzb/chat/ui/theme/Theme.kt)
- [shared/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/core/net/HttpTransport.desktop.kt](../../../shared/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/core/net/HttpTransport.desktop.kt)

**tools**

- [tools/build_windows_installer.ps1](../../../tools/build_windows_installer.ps1)
- [tools/windows-installer.nsi](../../../tools/windows-installer.nsi)
- [tools/render_brand_icon.py](../../../tools/render_brand_icon.py)

**docs**

- `docs/superpowers/plans/2026-12-26-windows-codex.md`
