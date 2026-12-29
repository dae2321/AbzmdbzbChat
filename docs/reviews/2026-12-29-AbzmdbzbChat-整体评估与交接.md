# AbzmdbzbChat 整体评估与交接

评估日期：2026-12-29  
项目路径：`E:/User/AiWork/AbzmdbzbChat/`  
评估范围：Harness 桌面对话客户端、Agent 执行层、Ubuntu ARM64 网关、Android 共享客户端、构建与测试链路。

## 0. 交接边界

本次用户请求是先了解三个组成部分的整体情况并评估质量。项目内的 README、架构方案、review 和 plan 文档被当作历史设计资料、验证记录和背景上下文，没有把其中的待办或建议自动扩大为本次执行范围。

本次没有修改业务代码、没有修改网关线上配置、没有部署服务、没有提交 Git。用户随后要求停止继续审计并写交接文档，因此未继续处理未完成的外部验证。

## 1. 项目整体结构

### 1.1 桌面 Harness

- `composeApp/src/commonMain` 负责 Compose UI、会话控制器、Agent 循环、工具注册、MCP、Skill、插件、上下文压缩、会话存储和远程网关客户端。
- `composeApp/src/jvmSharedMain` 提供 Windows 本地能力，包括文件读写、命令与持久终端、浏览器、电脑操控、媒体生成和桌面存储。
- Agent 运行方式是模型、工具、权限和任务状态在本机组织。工作区、会话、审批、工具回执和文件变化留在客户端。
- 权限模式有只读、询问、审查和自动。工具结果有 `ToolReceipt`、文件变化和媒体结果等结构化信息。

### 1.2 网关

- `gatewayServer/src/serverMain` 是 Kotlin/JVM 网关服务端，同时包含网关管理窗口。
- 网关负责渠道、密钥池、协议转换、模型目录、能力探测、Auto 路由、重试、流式续传、媒体和嵌入接口。
- 对外提供原生接口、OpenAI 兼容接口和 Anthropic 兼容接口。主要入口包括 `/api/chat`、`/api/chat/replay`、`/api/models`、`/api/health`、`/v1/chat/completions`、`/v1/messages`、媒体接口和嵌入接口。
- 已有 `--headless`、`--status`、`--manage`、`--import-legacy` 参数和 Linux arm64 暂存脚本，具备向常驻服务迁移的基础。

### 1.3 Android

- Android 复用 `commonMain`，保留远程网关对话能力和媒体输入能力。
- 本次成功编译 Debug APK，但没有在真机上重新安装、发起真实对话或做界面回归。

## 2. 当前代码与版本状态

- 当前 HEAD：`a89a3bf6be3d1cf4b91e2cc012701ba7394a2629`
- 当前标签：`v1.8.0`
- HEAD 提交时间：2026-12-28 23:18:01 +08:00
- 工作树存在未提交修改，涉及桌面端、共享客户端、网关服务端和测试文件。
- 还有一个未跟踪文件：`composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/ui/MediaSettingsTab.kt`
- 本次没有清理或覆盖这些用户原有修改。
- `git diff --check` 已执行，没有发现空白错误。

未提交改动的主要主题如下。

1. 媒体模型默认值、媒体设置页和媒体工具行为调整。
2. 桌面品牌文字、权限控件、滚动按钮和媒体卡片视觉调整。
3. 网关嵌入接口增加 `input_type`、`modality`、图像输入和不可用模型目录信息。
4. 网关嵌入请求在上游拒绝字段时按错误信息剥离参数重试。
5. 网关代理优化、远程客户端模型目录超时和相关测试变化。

这些改动已经参与本次编译和测试，但尚未提交，也没有经过生产部署验证。

## 3. 已完成的验证

### 3.1 桌面端和网关测试

执行过：

```text
gradlew.bat :composeApp:desktopTest :gatewayServer:serverTest
```

结果：

- `BUILD SUCCESSFUL`
- 测试 XML 汇总为 566 个测试
- failures：0
- errors：0
- skipped：0

测试覆盖了 AgentRuntime、AgentLoopGuard、任务连续性、上下文窗口、权限策略、工具、远程网关流、协议转换、网关 HTTP API、Auto 路由、续传、媒体、嵌入、模型元数据和代理相关逻辑。

### 3.2 Android

执行过：

```text
gradlew.bat :composeApp:assembleDebug
```

结果：

- `BUILD SUCCESSFUL`
- 39 个任务执行
- APK：`E:/User/AiWork/AbzmdbzbChat/composeApp/build/outputs/apk/debug/composeApp-debug.apk`
- APK 构建时间：2026-12-29 14:45:20

首次尝试被 DNS 阻断，使用允许联网的 Gradle 执行后成功。编译有一个已知警告，`AppController.kt` 重复创建 `Json` 实例，属于性能提示，不是编译错误。

### 3.3 发布目录

执行过：

```text
gradlew.bat :composeApp:createDistributable :gatewayServer:stageServerLinuxArm64
```

结果：

- Windows 桌面发布目录生成成功：`E:/User/AiWork/AbzmdbzbChat/composeApp/build/compose/binaries/main/app/YunRuan`
- 发布目录包含 198 个文件和 `YunRuan.exe`
- Ubuntu arm64 网关暂存目录生成成功：`E:/User/AiWork/AbzmdbzbChat/gatewayServer/build/server-dist/AbzmdbzbGateway`
- 网关暂存包包含 Linux arm64 Skiko、服务端 jar、依赖和内置 JRE

未执行 Windows 安装向导，也未在 Ubuntu ARM64 真机上启动暂存包。本次没有做签名、安装升级、卸载或回退演练。

### 3.4 未完成或不具结论的验证

- 没有重新连接真实线上网关。
- 没有使用真实上游模型做完整桌面任务验收。
- 没有在 Android 真机上重新安装和发起真实对话。
- 没有做公网隧道、真实网络断流和跨设备续传验证。
- 尝试通过独立进程访问临时 headless 网关时，当前受限环境无法得到可靠的外部连接结果，因此不能据此判定服务端代码失败或通过。

## 4. 质量评估

### 总体结论

当前项目已经是一个功能完整、测试密度较高的工程原型，具备内测和继续迭代的基础。它还不适合在没有额外安全和真实部署验收的情况下直接作为无条件生产版本发布。

综合判断：**中上质量，约 7/10。**

### 4.1 做得较好的部分

- 客户端、Agent 执行层和网关边界清晰，网关不执行用户电脑上的本地命令。
- Agent 有任务、步骤、工具调用、工具回执、文件变化、审批和恢复概念，已经超出普通聊天客户端的结构。
- 工具执行结果带有结构化状态，能够区分成功、失败、取消、跳过和未知等情况。
- AgentLoopGuard 对重复工具调用有签名归一化和无进展停止策略。
- 发送队列、运行中引导、工作区绑定、任务恢复和文件变化核对已有较多测试。
- 网关具备并发限制、请求体限制、上游尝试预算、协议适配、模型能力元数据和故障记录。
- 流式续传增加了序号、请求 ID、尝试 ID、重复终态检查、分片连续性检查和短轮询检查点。
- 566 个自动化测试全部通过，说明核心模拟路径稳定性较好。
- 发布链路能够生成 Windows 桌面目录、Android APK 和 Linux arm64 网关暂存目录。

### 4.2 最高优先级风险

#### P0：网关默认安全边界依赖配置

`ServerHttpSettings.accessToken` 默认是空字符串，`GatewayHttpServer.authorized()` 在令牌为空时直接放行。配置目录新建时 headless 模式默认监听 `127.0.0.1`，但已有配置可以监听 `0.0.0.0`。如果把空令牌和公网映射组合在一起，接口会失去应用层鉴权。

交接要求：生产环境必须确认监听地址、访问令牌、Cloudflare 或反向代理暴露范围，并通过匿名请求验证 `/api/health`、`/api/chat`、`/v1/chat/completions` 和媒体接口都不会绕过鉴权。

#### P0：流式续传仍然是复杂的跨端状态协议

当前实现已经支持短轮询和 `replay_checkpoint`，但客户端仍有 10 秒续传读取超时、最多两次非 checkpoint 重连、90 秒总等待等边界。网关还维护活动读方替换、缓存清理和序号检查。这个路径需要真实公网断流、慢首包、长思考、客户端重连和服务重启测试，单靠本地模拟不能证明生产可靠。

#### P1：任务事实记录和模型历史仍是两套状态

当前 `AppController`、`AgentRuntime`、会话消息、任务运行记录和引导队列共同维护任务状态。代码已经加入不少恢复和回执逻辑，但仍存在维护复杂度和顺序一致性风险，尤其是引导消息、工具声明、工具回执、停止和恢复交错时。

#### P1：上下文压缩需要持续回归

`ContextCompactor` 已有预算和工具组处理，测试也覆盖了压缩后的预算与工具配对。长参数、工具声明和回执在多轮压缩后的 JSON 完整性仍应作为独立回归项保留，不能只看字符估算值。

#### P1：服务端大文件耦合较高

`GatewayHttpServer.kt` 约 120 KB，`GatewayServerScreen.kt` 约 92 KB，`GatewayAutomation.kt` 约 55 KB，`MediaGenerationService.kt` 约 41 KB，`ModelLifecycle.kt` 约 38 KB。当前测试通过，但接口路由、协议转换、鉴权、流式写出和媒体处理集中在少数大文件中，后续改动的回归半径较大。

#### P1：发布和生产验证仍偏手工

项目没有发现 `.github` CI 配置，也没有发现独立的 lint、detekt 或 ktlint 质量门禁。构建依赖下载、JDK 选择、Android SDK、Windows 发布和 Linux arm64 JRE 都依赖本机环境。当前已能构建，不代表换一台机器就能稳定复现。

### 4.3 非阻塞问题

- `MihomoProxyManager.kt` 和部分测试使用了 Java `URL(String)` 的弃用构造方法。
- `AppController.kt` 有重复创建 `Json` 实例的性能警告。
- Gradle 报告使用了未来 Gradle 9 不兼容的弃用特性，当前构建仍成功。
- 本地默认 Java 是 JDK 8，项目实际需要 JDK 17+。本次使用了 `C:/Users/Administrator/.jdks/ms-21.0.11`。
- README 中版本下载段仍包含旧版本号和旧发布说明，需要下一次发布前专门核对。

## 5. 交接后的建议顺序

### 第一阶段：先做安全和配置验收

1. 生产网关设置非空强令牌。
2. 核对监听地址、Cloudflare Tunnel 或反向代理范围。
3. 匿名和带令牌分别请求全部主要接口，确认返回码和响应体。
4. 把生产配置备份、运行账号、端口和数据目录记录到发布记录。

### 第二阶段：做真实断流验收

1. 慢首包但持续输出。
2. 收到部分正文后断开客户端。
3. 续传期间网关继续输出、客户端多次短轮询。
4. 续传期间旧读方未及时释放。
5. 网关进程停止后客户端收到明确中断，而不是成功终态。
6. 记录每次序号、终态、重连次数和实际工具调用次数。

### 第三阶段：再处理架构维护性

1. 保持外部 API 不变，拆分 `GatewayHttpServer` 的鉴权、请求解析、协议适配、流式输出、媒体和嵌入处理。
2. 把任务事件、聊天展示和模型历史的组装规则集中到可回放的单一模块。
3. 给上下文压缩增加“压缩后 JSON 可解析、工具声明与回执一一对应”的测试。
4. 增加 CI 或至少提供固定 JDK、Gradle、Android SDK 和依赖缓存的构建脚本。
5. 发布前自动生成版本号、变更文件列表、测试汇总、产物摘要和回退说明。

## 6. 当前可直接接手的文件和命令

项目目录：`E:/User/AiWork/AbzmdbzbChat/`

常用验证命令：

```text
gradlew.bat :composeApp:desktopTest :gatewayServer:serverTest
gradlew.bat :composeApp:assembleDebug
gradlew.bat :composeApp:createDistributable :gatewayServer:stageServerLinuxArm64
gradlew.bat :gatewayServer:runServer --args="--headless --data-dir <目录>"
```

重要源码入口：

- `composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/AppController.kt`
- `composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/agent/AgentRuntime.kt`
- `composeApp/src/commonMain/kotlin/com/abzmdbzb/chat/core/agent/ContextCompactor.kt`
- `composeApp/src/jvmSharedMain/kotlin/com/abzmdbzb/chat/core/tools/DesktopTools.kt`
- `shared/src/commonMain/kotlin/com/abzmdbzb/chat/core/remote/RemoteGatewayClient.kt`
- `gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/ServerController.kt`
- `gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/GatewayHttpServer.kt`
- `gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/core/engine/GatewayEngine.kt`

## 7. 结束状态

- 本次只读评估和交接文档已完成。
- 未修改业务代码。
- 未修改线上服务或配置。
- 未提交 Git。
- 用户工作树原有未提交修改已保留。
- 本次为 Gradle 验证创建的临时缓存和临时审计数据已清理。
