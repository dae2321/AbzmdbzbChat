# 网关模型参数同步与请求校验实施计划

**目标** 让内置模型目录、Auto 选择和实际请求使用同一份有效能力。修复已复现的非法档位重试，保留历史模型选择和用户配置。

**范围** Kotlin 网关与现有测试。沿用网关 1.2.0、现有第三方直连、访问设置、Auto 顺序、首段超时和跨模型兜底策略。只用模拟对话测试。线上只读取状态和目录，空闲时备份切换，失败回退。版本号不变。

主源码目录为 `gatewayServer/src/serverMain/kotlin/com/abzmdbzb/chat/server/`，测试目录为 `gatewayServer/src/serverTest/kotlin/com/abzmdbzb/chat/server/`。

## 1. 校正渠道参数

- [x] 在 `ModelMetaReasoningTest.kt` 和 `GatewayFeaturesTest.kt` 复现旧库 Kimi 高档误发 medium、两款 Nemotron 多余档位、无效思考开关以及未公布档位自动猜值。
- [x] 通过 `LegacyBridge.kt` 识别已配置的渠道地址，在 `ModelLifecycle.kt` 和 `GatewayAutomation.kt` 按官方渠道及模型 ID 补全已核实的参数，并在首次服务和刷新后应用。其他渠道的同名模型不套用。Kimi 仅允许 low、high、max，Super VL 仅允许 none、low、high，Ultra 仅允许 none、medium、high。
- [x] 在 `ServerController.kt` 校验送到上游的档位、开关和预算。验证手选高、自动工具任务及关闭思考。对明确不支持的图片和工具请求，在发送前拦截或从 Auto 排除候选。

## 2. 刷新与输出限制

- [x] 先在上述测试中覆盖旧值变小、布尔值变为 false、档位变化、上游仅返回 ID、重启、人工配置及有效期内的能力拒绝记录。
- [x] 修改 `ModelLifecycle.kt` 的解析器和 `GatewayAutomation.kt` 的合并逻辑。手动配置优先，当前渠道的明确声明优先于旧库，文档补缺。缺字段不等于否定。明确无效的思考参数不得下发。
- [x] 修改 `ServerController.kt`、`GatewayHttpServer.kt`。将旧库独有的输出数值保留为参考，不当硬上限。显式请求和用户配置优先，按已知上限和上下文余量约束。原生及兼容目录不将未知值报告为零。

## 3. 模型别名

- [x] 在 `GatewayFeaturesTest.kt` 复现别名重复、历史选择、同名真实模型及多渠道冲突。
- [x] 调整 `GatewayAutomation.kt`、`ServerController.kt`、`AutoRouter.kt`。同一渠道只有唯一规范目标且旧 ID 不再独立列出时才折叠。保留旧名请求、默认模型和 Auto 顺序，不改用户保存的路由和提供商列表。

## 4. 验收和发布

- [x] 先运行定向失败用例，再运行全套服务端测试和 ARM64 打包。构建在独立目录完成，不改已有交付包。

```powershell
.\gradlew.bat --offline :gatewayServer:serverTest --tests '*ModelMetaReasoningTest*' --tests '*GatewayFeaturesTest*'
.\gradlew.bat --offline :gatewayServer:serverTest :gatewayServer:stageServerLinuxArm64
```

- [x] 隔离实例回放三渠道脱敏目录，比较重启前后及重复刷新结果。按默认、工具、高、关闭四种模式检查请求体，再覆盖所有思考档位。模拟上游拒绝非法值时，三路 Auto 只发三次请求，Kimi 不走参数降级重试。
- [x] 核对运行版本与包摘要、备份二进制与原目录，空闲后切换。检查服务、就绪、两类模型目录及再次同步，确认访问设置、路由、渠道不变。不做真实生成、主动模型探针或客户端安装。

## 5. 追加范围与验收

覆盖网关全部对话链路，不调整客户端和独立媒体、向量接口。保留现有总尝试预算、强模型优先级和指定模型不跨模型的设置。有效内容发出后，只允许从原流接回，不重放模型请求。

- [x] `SurgeScheduler.kt` 与 `SurgeSchedulerTest.kt` 逐项检查现有 16 项调度算法。通过模拟时间核对 RPM、软忙、阈值、冷却、隔离、故障统计、健康度、权重、延迟、预热、排序、公平分配、并发释放和分级恢复。硬性冷却期间不能提前发请求，到期后应能恢复。
- [x] `GatewayEngine.kt` 与 `GatewayStreamTest.kt` 检查候选间参数隔离、退避、失败记账和重试次数。明确的请求错误不能耗尽密钥，校验首段后的中断不会接入第二个模型。
- [x] `GatewayHttpServer.kt`、`ServerController.kt` 和协议转换逻辑检查 Auto 下每个候选的实际请求体，验证流式、非流式、工具回执、思考开关与输出上限。复测取消、超时、断线接回及无效结果。
- [x] 全量复测并用最终产物替代候选包完成验收。第一轮只切换一次正式服务，保留原有版本号和访问设置。

### 参数资料及采用范围

档位和独立输出上限参照对应渠道的接口说明。NVIDIA 的 [Kimi](https://build.nvidia.com/moonshotai/kimi-k3_1-pro/apireference)、[Super VL](https://build.nvidia.com/nvidia/nemotron-3.5-super-vl-120b-a12b/apireference)、[Ultra](https://build.nvidia.com/nvidia/nemotron-3-ultra-550b-a55b/apireference) 使用不同的档位。[Step 5](https://build.nvidia.com/stepfun-ai/step-5-preview/apireference) 保留常开，[NVIDIA Qwen4](https://build.nvidia.com/qwen/qwen4-35b-a3b/apireference) 使用开关。[Inkling Mini](https://build.nvidia.com/thinkingmachines/inkling-2-mini/modelcard) 和 [Small](https://build.nvidia.com/thinkingmachines/inkling-2-small/modelcard) 的 1M 在未收到精确值时按 1,000,000 保守处理。

[AMD 模型说明](https://amd-aim.github.io/radeon-cloud-docs/models/overview/) 明确 MiniCPM5-2B 不适用思考档位，ROCm-Handbook-27B 忽略该档位。AMD Qwen4 实际渠道返回 524288、纯文本，采用渠道值。[Agnes 3.0 Flash](https://www.agnes-ai.com/en/docs/agnes-30-flash) 的最大输出为 65536。仅公开默认值的模型不据此推断硬上限。

## 6. 最终实现及本地验收

本轮按项目现有的 16 项调度算法逐项复核。正常情况保留强模型的等待窗口，首段前允许换密钥及有明确依据的参数纠错。所有候选和参数纠错共用本次请求的总尝试次数，单模型无有效输出的限时仍为 30 秒。指定模型的跨模型兜底保持关闭。已经发出的内容只从原请求续传。

| 链路 | 实现和验证 |
| --- | --- |
| 入站与目录 | 解析 OpenAI 兼容、Claude、Gemini 的输入、输出限制。输入上限和上下文分别判断，计入系统提示和工具定义。Auto 先过滤能力和可容纳的输入，再安排候选。显式输出按模型上限和剩余空间收紧。 |
| 思考与工具 | 每个候选分别转换开关、档位及预算。Claude 的自适应模式与固定预算分开，保留原生图片能力与可选档位。按调用 ID 匹配并行回执，校验名称和参数。未通过校验的工具不交给客户端。 |
| 协议兼容 | OpenAI 兼容、Claude、Gemini、Ollama 都跑两轮模拟工具调用，检查回执只出现一次。处理完整 JSON、多行 JSON、分片、流中错误、异常结束、用量和缺少结束标记。 |
| 签名回传 | 对网关收到的 Claude 签名思考块、隐藏块和 Gemini 函数调用签名使用随机调用编号。仅在同一渠道、地址、协议、模型和工具匹配时还原。原始签名不写入客户端和网关诊断日志。进程内最多保存 64 条签名映射，10 分钟过期，单条上限 512000 字符。重启或淘汰后无法还原，仍受上游协议限制。 |
| 调度 1 至 5 | 实发次数进入 60 秒窗口，包含纠错和竞速取消。校准软忙回落、动态阈值和负载预判。遵守 Retry-After 的秒数与 HTTP 日期，冷却、隔离和自愈分别判断。 |
| 调度 6 至 10 | 区分认证、额度、请求、连接与服务异常。按渠道和密钥隔离状态，恢复时重新评估健康度。校验服务端错误退避、首段 P90 和请求 P95。 |
| 调度 11 至 16 | 按可用权重设门槛，保留硬熔断，校验排序、预热、公平分配、并发占用和释放。恢复后不会因同一次旧错误再次隔离。调度与后台任务并发写日志时共用同步保护。 |
| 纠错与恢复 | 针对明确被拒的参数做最小调整，转换输出字段时保留数值。只有明确的字段级拒绝且纠错后成功才短时记忆，按渠道、地址、协议和模型隔离。单一取值被拒不会禁用其他合法档位。 |
| 续传 | 按请求编号、续传凭据和连续序号读取缓存。拦截缓存中的重复请求，拒绝无效游标。活跃流单独保留，完成后最多保留 12 条，完成缓存有效期 60 秒，每条最多 200 个事件或 512000 字符。缓存缺口返回 410。成功接回数据才增加续传计数。 |

### 验收记录

- 独立工作目录 `build/v120params` 同步项目源码后强制重跑服务端测试和 ARM64 暂存任务。11 个测试类，154 项通过，0 失败，0 跳过。相对本轮起点的 5 个测试文件新增 59 项。Windows 与 Android 调试版 Kotlin 均编译通过，未安装、未发客户端包。
- 三个渠道脱敏目录连续刷新两轮，离线重启后目录一致。33 个规范模型和 1 个旧别名，9 种请求共 306 组。三路严格参数模拟中发出 3 个请求，未追加参数重试。
- 本机 HTTP 模拟使用 4 把假密钥，16 路同时占满时第 17 路返回 429，未到达上游。四把密钥各承担 4 路。20 次竞速都在保留的等待窗口内选中强候选。全部限流后立即重试的新增上游请求为 0。
- 并发试验中 15 条流保持活跃时接回第 16 条的尾部。全部完成后最近 12 条的尾部与原事件逐条相同，另 4 条返回 410。上游调用次数未增加。模拟结果只反映本地行为，无法据此推断公网模型首段延迟。
- 测试先复现了无效档位重试、Auto 错误排除候选、分行 JSON 被判损坏、参数值误学、并发日志越界、续传计数为零等问题。首次增加 Claude 测试时编译报 `Unresolved reference 'JsonObject'`，限定类型全名后重跑通过。构建仍有旧测试使用 Java URL 构造器、Gradle 9 兼容性和客户端重复创建 Json 实例的警告。

### 文件范围

- 网关 `server/` 中修改 `LegacyBridge.kt`、`ModelLifecycle.kt`、`GatewayAutomation.kt`、`ServerController.kt`、`AutoRouter.kt`、`GatewayHttpServer.kt`、`GatewayServerScreen.kt`。管理窗口只调整密钥状态查询与手动恢复的渠道范围。
- 网关 `core/` 中修改 `engine/GatewayEngine.kt`、`protocol/ProtocolAdapter.kt`、`scheduler/SurgeScheduler.kt`、`stream/StreamResume.kt`。
- 共享源码修改 `core/model/ModelMetaFormat.kt`、`core/remote/RemoteProtocol.kt`、`core/net/HttpTransport.desktop.kt`。增加可选能力字段，网关按需启用整包接收与并发设置。客户端默认传输入口保持原行为。
- 服务端测试修改 `GatewayFeaturesTest.kt`、`ModelMetaReasoningTest.kt`、`GatewayStreamTest.kt`、`StreamResumeTest.kt`、`SurgeSchedulerTest.kt`。另有本计划。未修改用户保存的渠道、偏好或客户端历史。

### 协议依据

- 上下文与输出参考 [Claude 模型列表](https://platform.claude.com/docs/en/api/models/list) 和 [Gemini 模型列表](https://ai.google.dev/api/models)。OpenAI 兼容字段参考 [Chat Completions](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)。
- 思考与工具回传参考 [Claude 思考模式](https://platform.claude.com/docs/en/build-with-claude/thinking)、[Claude 固定思考预算](https://platform.claude.com/docs/en/build-with-claude/extended-thinking)、[Claude 输出档位](https://platform.claude.com/docs/en/build-with-claude/effort)、[Gemini 生成参数](https://ai.google.dev/api/generate-content)、[Gemini 内容字段](https://ai.google.dev/api/caching) 和 [Ollama 工具调用](https://docs.ollama.com/capabilities/tool-calling)。
- 限流与并发参考 [RFC 9110 Retry-After](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.2.3) 和 [OkHttp 4.12 调度器](https://raw.githubusercontent.com/square/okhttp/parent-4.12.0/okhttp/src/main/kotlin/okhttp3/Dispatcher.kt)。

## 7. 上线验收与模型参数表

2026-12-26，网关版本保留 1.2.0。Ubuntu ARM64 隔离实例使用本机回环地址、空密钥和关闭的发现及探针，通过启动与双目录比对后主动终止，退出码 143。第一次切换遇到例行自动发现，空闲检查返回 `defer busy, not stopped`，未停止服务。刷新后重新核对，空闲时备份并完成切换。从停旧进程到新服务就绪约 1.65 秒。用户级服务已启用，重启策略为 `on-failure`，复核时异常重启次数为 0。

- 发布包位于 `build/release/auto-recovery/AbzmdbzbGateway-1.2.0-linux-arm64.tar.gz`，共 90063249 字节，SHA-256 为 `a6c3196cfb3e667e20fe4ff70be6d472872b8e7e922005d84f3591034358288a`。231 个目录和文件条目中有 165 个文件，逐文件校验通过，启动器和 Java 的执行权限保持 0755。
- 本地、Ubuntu 暂存与在用 JAR 的 SHA-256 一致，为 `db801fa07f5812e53873ffc7b1a83c365b80f50b9c2f0f77b2011c08a8413493`。与上一次发布相比，包中只有 `lib/gatewayServer-server.jar` 变化。
- Ubuntu 用户目录 `~/.local/state/abzmdbzb-gateway/20261226-auto-recovery-db801fa0/before/` 保存旧 JAR、服务单元、服务设置、网关配置、旧模型参数、原模型注册表和 Auto 路由。备份目录权限 0700，七个文件均为 0600。旧 JAR 摘要为 `24cae84b0b5d43b9422573aa63d7636f9d9a6c5c4d2d4e2cbb60aaa7ea2aea7a`。模型注册表按例行发现刷新。其余五项配置与备份逐项相同，服务依赖摘要未变。
- 线上自动发现 3/3 成功。公网 HTTPS 的 `/api/health`、`/api/models`、`/v1/models` 均返回 200，两类目录核对通过。未做真实生成，复核时 `ready=true`、`modelStatus=unknown`、真实请求样本 0。只验证了网关就绪和目录一致性，未测线上模型时延。
- 线上最大并发对话 4，Auto 每批最多 3 个候选，整个请求总尝试上限 6。指定模型跨模型兜底关闭。限流和竞速压测均在本机独立实例执行，未改线上额度。

### 线上有效参数

以下为本次刷新后网关实际发布的数值，单位为 token。上下文来源为“目录”的 16 个模型与本次上游返回值逐项相同。“补充”的 16 个值来自渠道资料或已有配置，不能视作上游本次直接声明。[Agnes 2.5 Pro Theta 接口说明](https://agnes-ai.com/zh-Hans/docs/agnes-25-pro-theta) 只说明参数及示例，未提供明确的上下文硬上限。输出上限未知的模型不使用历史默认值冒充上限。图片、工具和思考列表示网关当前判定，未用收费请求逐项验证。Auto 另计，旧 ID `amd/Hy4-flash` 指向 `amd/Hy4.1-flash`。

| 渠道 | 模型 | 上下文 | 来源 | 最大输出 | 图片 | 工具 | 思考控制 |
| --- | --- | ---: | --- | ---: | --- | --- | --- |
| NVIDIA | `minimaxai/minimax-m3.1-flash` | 1000000 | 补充 | 未知 | 是 | 是 | low / medium / high / xhigh / max |
| NVIDIA | `moonshotai/kimi-k3.1-pro` | 1048576 | 目录 | 未知 | 是 | 是 | low / high / max |
| NVIDIA | `nvidia/nemotron-3-nano-omni-30b-a3b-reasoning` | 262144 | 补充 | 未知 | 是 | 是 | 开关，预算 ≤ 32768 |
| NVIDIA | `nvidia/nemotron-3.5-bolt-e4b` | 65536 | 补充 | 65536 | 否 | 是 | 开关 |
| NVIDIA | `nvidia/nemotron-3.5-lightning-30b-a3b` | 1048576 | 补充 | 32768 | 否 | 是 | 开关，预算 ≤ 32768 |
| NVIDIA | `nvidia/nemotron-3.5-super-vl-120b-a12b` | 1000000 | 补充 | 131072 | 是 | 是 | none / low / high |
| NVIDIA | `poolside/laguna-xs-2.1` | 262144 | 补充 | 16384 | 否 | 是 | 开关 |
| NVIDIA | `stepfun-ai/step-5-preview` | 1048576 | 补充 | 1048576 | 是 | 是 | 常开 |
| NVIDIA | `thinkingmachines/inkling-2-mini` | 1000000 | 补充 | 未知 | 是 | 是 | none / minimal / low / medium / high / xhigh / max |
| NVIDIA | `thinkingmachines/inkling-2-small` | 1000000 | 补充 | 131072 | 是 | 是 | none / minimal / low / medium / high / xhigh / max |
| NVIDIA | `z-ai/glm-5.3-flash` | 1048576 | 补充 | 未知 | 是 | 是 | low / high / max |
| NVIDIA | `qwen/qwen4-35b-a3b` | 1048576 | 目录 | 1048576 | 是 | 是 | 开关 |
| NVIDIA | `nvidia/nemotron-3-ultra-550b-a55b` | 1048576 | 补充 | 32768 | 否 | 是 | none / medium / high |
| Agnes | `agnes-2.5-flash` | 524288 | 补充 | 未知 | 是 | 是 | 开关 |
| Agnes | `agnes-2.5-pro` | 1000000 | 补充 | 未知 | 是 | 是 | low / medium / high |
| Agnes | `agnes-2.5-pro-beta` | 1000000 | 补充 | 未知 | 是 | 是 | 开关 |
| Agnes | `agnes-2.5-pro-theta` | 未知 | 未公布 | 未知 | 是 | 是 | 开关 |
| Agnes | `agnes-3.0-flash` | 524288 | 补充 | 65536 | 是 | 是 | 开关 |
| Agnes | `agnes-3.0-pro` | 1000000 | 补充 | 未知 | 是 | 是 | low / medium / xhigh |
| AMD | `amd/DeepSeek-V4-Flash` | 1048576 | 目录 | 未知 | 否 | 是 | none / minimal / low / medium / high / xhigh / max |
| AMD | `amd/DeepSeek-V4.1-Flash` | 1048576 | 目录 | 未知 | 是 | 是 | none / minimal / low / medium / high / xhigh / max |
| AMD | `amd/GLM-5.3-Flash` | 262144 | 目录 | 未知 | 是 | 是 | low / medium / high |
| AMD | `amd/Gemma-4-31B-IT` | 262144 | 目录 | 未知 | 是 | 是 | 开关 |
| AMD | `amd/MiMo-V2.6-Flash` | 1048576 | 目录 | 未知 | 是 | 是 | 常开 |
| AMD | `amd/MiniCPM-V-4.7-1B` | 200000 | 目录 | 未知 | 是 | 是 | 开关 |
| AMD | `amd/MiniCPM-V-4.7-35B-A3B` | 262144 | 目录 | 未知 | 是 | 是 | 开关 |
| AMD | `amd/MiniCPM5-2B` | 131072 | 目录 | 未知 | 否 | 是 | 不发思考参数 |
| AMD | `amd/Qwen3.8-27B` | 262144 | 目录 | 未知 | 是 | 是 | low / medium / xhigh |
| AMD | `amd/Qwen3.8-Flash-Next` | 262144 | 目录 | 未知 | 否 | 是 | none / minimal / low / medium / high / xhigh / max |
| AMD | `amd/Qwen4-35B-A3B` | 524288 | 目录 | 未知 | 否 | 是 | none / minimal / low / medium / high / xhigh / max |
| AMD | `amd/Hy4.1-flash` | 1048320 | 目录 | 未知 | 是 | 是 | none / medium / high / xhigh / max |
| AMD | `amd/Muse-Glimmer-1.5-30B` | 1048576 | 目录 | 未知 | 是 | 是 | low / medium / high / xhigh |
| AMD | `amd/ROCm-Handbook-27B` | 262144 | 目录 | 未知 | 是 | 是 | 不发思考参数 |

## 8. 用户追加的第三方参数兼容要求

第一轮上线后，用同一 JAR 在本机模拟复测。两个兼容入口都出现请求返回 200、强制工具和结构化约束却未生效的问题。用户已确认继续实现以下内容并在验证后再次空闲切换。

- [x] 在现有协议和网关测试里先验证 `tool_choice`、`parallel_tool_calls`、`response_format`、`top_p` 和停止词的实际出站参数。覆盖 OpenAI 和 Claude 两个入口、流式和整包及四种上游协议。
- [x] 识别目录明确声明的限制，将这些约束纳入 Auto 候选筛选。缺工具定义、非法值、没有兼容候选时返回明确的参数错误。保留指定模型的边界和现有尝试预算。
- [x] 强制工具及结构化输出在通过检查后再交付。验证上游违约、并行调用超限、分片停止词和无效 JSON 不会作为成功结果交付。
- [x] 重跑全套回归、双端编译、模拟上游和打包校验。再次核对第一轮线上摘要，保留两轮备份，空闲时切换并确认公网目录与配置。

## 9. 第二轮参数兼容与验收

**请求约束** 两个兼容入口将请求解析成同一组字段。Auto 先按能力、输入空间和候选协议筛选，再在原有预算内决策。模型目录中的明确否定优先于参数名单，名单缺项保留未知。手选模型仍限于指定模型。第三方直连不经此网关，保持原样。

| 调用方要求 | OpenAI 兼容上游 | Claude 上游 | Gemini 上游 | Ollama 上游 |
| --- | --- | --- | --- | --- |
| `top_p` | `top_p` | `top_p` | `generationConfig.topP` | `options.top_p` |
| 停止词 | `stop` | `stop_sequences` | `generationConfig.stopSequences` | `options.stop` |
| 必须调用、指定函数 | `required` 或指定函数对象 | `tool_choice.type` 为 `any` 或 `tool` | `ANY`，指定函数时限制 `allowedFunctionNames` | 排除候选，单独指定时报告不兼容 |
| 禁止调用 | 不向上游提供可选工具，返回时拦截工具调用 | 同左 | 同左 | 同左 |
| 禁止并行 | `parallel_tool_calls=false` | `tool_choice.disable_parallel_tool_use=true` | 网关校验调用数 | 网关校验调用数 |
| JSON Schema | `response_format.json_schema` | `output_config.format`，保留 `effort` | `responseMimeType` 和 `responseJsonSchema` | `format` 传入 Schema |
| 仅指定 JSON 对象 | `json_object` | 需要明确 Schema，缺少时排除 | `application/json` 和对象校验 | `format=json` 和对象校验 |

字段映射参考 [OpenAI 对话协议](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)、[Claude 工具选择](https://platform.claude.com/docs/en/agents-and-tools/tool-use/define-tools)、[Claude 并行开关](https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use)、[Claude 结构化输出](https://platform.claude.com/docs/en/build-with-claude/structured-outputs)、[Gemini 生成协议](https://ai.google.dev/api/generate-content)、[Gemini 工具配置](https://ai.google.dev/api/caching)、[Ollama 对话](https://docs.ollama.com/api/chat) 和 [Ollama 选项](https://docs.ollama.com/modelfile)。具体模型仍以渠道声明和实际返回为准。

- 请求本身无效、指定模型明确不兼容或没有符合参数的候选时返回 HTTP 400。上游接受请求后返回错误工具、违反串行限制或返回不符合格式的内容时，丢弃该候选。没有合格结果时返回 HTTP 502，不将错误内容当作成功结果交付。强制工具调用与 Claude 手动思考预算冲突时先剔除该协议候选。
- 对指定或禁止工具、禁止并行、要求结构化输出的请求，网关等整段校验通过再交付。因此这些流式请求首段可能更晚。普通回复保持逐段发送。工具回合只有工具调用且没有最终文本时，先校验工具名和参数，最终文本回合按指定格式验收。
- JSON 校验覆盖对象、数组、必填与额外字段、基本类型和联合类型、枚举、常量、数值边界、长度、`anyOf`、`oneOf`、`allOf` 和本地 `$defs` 或 `definitions` 的直接引用。拒绝重复键和非法字面量。数值按 [JSON Schema 数值规则](https://json-schema.org/understanding-json-schema/reference/numeric) 和 [取值相等规则](https://json-schema.org/draft/2020-12/json-schema-core) 比较。没有实现完整的 JSON Schema 规范。网关无法校验的关键字和外部引用会在发送前明确报错。
- 只有在上游未输出有效内容时，才允许根据明确参数拒绝进行纠错。停止词和禁止并行仍由网关检查，纠错可省掉上游拒绝的对应字段。不会省掉强制工具、结构化格式或采样概率来获取普通回复。参数路径按层级识别，Schema 内部的同名业务字段不会误删采样温度。跨分片匹配以先完成的停止词为准，同时完成时选择较长者。
- 第二轮涉及 `ModelLifecycle.kt`、`GatewayAutomation.kt`、`GatewayHttpServer.kt`、`ServerController.kt`、`AutoRouter.kt`、`GatewayEngine.kt`、`ProtocolAdapter.kt`、共享的 `ChatBackend.kt` 和 `GatewayFeaturesTest.kt`、`GatewayStreamTest.kt`、`ModelMetaReasoningTest.kt`。共享返回对象仅增加可选的命中停止词。两轮合计 20 个 Kotlin 文件和本计划。

### 第二轮本机验收

- 先用旧程序复现四个请求均返回成功、五类字段被忽略，再补回归。次轮测试还复现过工具选择拒绝误学、同名字段错误纠正、整数 `1.0` 误判及重叠停止词随分片改变的问题。修复后使用离线 Gradle 强制重跑，11 个类共 166 项通过，0 项失败，0 项跳过。相对第一轮新增 12 项。Windows 与 Android 调试版 Kotlin 编译通过，旧 URL 构造器、Gradle 9 兼容性和 AppController.kt 第 225 行重复创建 Json 的警告仍在。
- 发布目录内的 JAR 用三个脱敏目录连刷两轮，离线重启前后的结果一致。33 个模型和 1 个旧别名的 306 组原有请求通过。双入口的 416 组中，408 组成功，8 组故意构造的不合规输出均在发送前拦截，HTTP 502。四个原始复现请求各只发一次，采样和停止词正常返回，其余三条故意违约的上游回复被拒绝。
- 本机独立并发试验在 16 路同时活跃时，第 17 路返回 HTTP 429。4 把模拟密钥各承担 4 路。15 路仍活跃时可接回第 16 路已完成的尾部。全部结束后 12 条续传逐项相等，超出缓存的 4 条返回 HTTP 410，未追加上游请求。20 次竞速都选中强候选。4 把模拟密钥全部进入限流后，立即重试新增调度为 0。
- 发布包 `build/release/protocol-controls/AbzmdbzbGateway-1.2.0-linux-arm64.tar.gz` 共 90109250 字节，SHA-256 为 `ae23241a5dfb926046ed41c7a1a060975846841812a5f7c33fcaca1cfd59344c`。231 个目录和文件条目中有 165 个文件。与第一轮相比，仅 `lib/gatewayServer-server.jar` 变化。文件内容和权限逐项通过校验，启动器与 Java 保持 0755。

### 第二轮线上验收

2026-12-26，线上网关仍为 1.2.0，用户级后台服务已启用。先用 ARM64 自带的 Java 运行隔离实例，两次核对模型目录，再在独立回环实例使用模拟密钥和合成内容执行 20 次验证。12 次正常返回，8 次违约均被拦截，总计发出 20 次本机模拟请求。两个临时进程验证后主动终止，退出码均为 143。

- 空闲检查连续通过后，备份七项原文件并更换单个 JAR。停旧进程到新服务就绪约 1.51 秒，活动对话数 0。用户级服务正常运行，自启已开启，异常重启策略为 `on-failure`，复核时异常重启次数为 0。
- 线上在用 JAR、暂存 JAR 和本地发布 JAR 的 SHA-256 均为 `cc68ac5b7f279c2901e6c178d856e7415487cf4e737796a8936757bd83c3c7dc`。第二轮回退目录为 `~/.local/state/abzmdbzb-gateway/20261226-protocol-controls-cc68ac5b/before/`，包含第一轮的 JAR，SHA-256 为 `db801fa07f5812e53873ffc7b1a83c365b80f50b9c2f0f77b2011c08a8413493`。第 7 节记录的第一轮原始备份仍在。两套备份各有七个文件，服务设置、渠道配置、原模型参数文件、Auto 路由和用户服务单元逐字节一致。动态模型注册表由例行发现刷新。未改令牌、域名或网络规则。
- 切换后的首次公网检查中，三条 HTTPS 路径均返回 HTTP 200，但能力检查失败，当时只读到 2 个结构化输出声明。该次检查与首次发现任务重叠。自动发现完成后 3/3 渠道成功，服务器本机及 Windows 公网复查均通过。原生 `/api/models` 和兼容 `/v1/models` 都列出 33 个规范模型和 Auto。上表中的 33 行上下文、输出上限、工具、图片和思考档位等原有参数逐项保持一致。
- 模型注册表写盘后，按 33 个模型和 6 个新增字段比对兼容目录。198 项相等，0 项不一致。源码复核中，两轮修改的 20 个 Kotlin 文件与构建副本一致，发布压缩包内的 JAR 与线上在用摘要相同。
- 兼容目录的新增字段统计如下。未知表示当前目录没有给出足够证据，不据此禁用模型，也不对外承诺支持。AMD 的 14 个模型同时声明支持选择工具和不支持并行工具。NVIDIA 另有两个模型明确支持结构化输出。

| 兼容目录字段 | 支持 | 不支持 | 未知 |
| --- | ---: | ---: | ---: |
| `structured_outputs` | 16 | 0 | 17 |
| `json_output` | 14 | 0 | 19 |
| `supports_tool_choice` | 14 | 0 | 19 |
| `parallel_tool_calls` | 0 | 14 | 19 |
| `supports_top_p` | 14 | 0 | 19 |
| `supports_stop` | 0 | 0 | 33 |

复核时 `/api/health` 为 `ready=true`、`modelStatus=unknown`，实际模型请求样本 0，未触发模型探针。全程没有使用真实模型做对话压测，没有读取或上传用户对话正文。合成用例证明请求和响应在网关内按约束处理。真实模型的响应速度、实际参数接受情况及截图中的 `INTERNAL_ERROR` 是否完全消失仍待真实流量验证。

## 10. 连续故障避让与自动恢复

用户确认保留强模型的正常优先级，连续故障后短暂避开，确认恢复后回归原顺序。可用少量简短合成请求检验核心候选，禁止发送历史、文件及用户自定义提示。保持 1.2.0，验证后空闲上线。

- [x] 用模拟上游复现同一模型更换密钥反复失败、候选耗尽总预算、无效探针被误判为成功。确认错误类型、取消和用户参数错误的边界。
- [x] 在 Auto 的正常选模前筛除没有可用密钥的候选。连续上游故障按模型和渠道暂时避让，保留原始优先级，恢复时限制同时试用的请求数量。手选模型仍只用原模型。
- [x] 在既有总预算内保护后续候选的恢复机会。竞速失败及首段无有效输出有界，已交付后不重放，取消和竞速落败不触发故障处罚。
- [x] 通过自动化回归、并发模拟、三渠道能力目录和 ARM64 实例验证。用短合成请求检查核心候选，空闲时备份切换，复核目录、配置、运行包和真实响应。

### 10.1 路由与恢复规则

- 正常时保留 Auto 原有偏好、强模型等待窗口、工具续轮优先级和 AMD 并发槽位。实际派发前核对模型能力、渠道和密钥状态。没有可用密钥或暂时避开的候选不占本批位置。全部不可用时给出明确原因。
- 故障按渠道、基址、协议和模型分别统计。上游超时、连接失败、HTTP 408 / 429 / 5xx、响应损坏、只有思考或空白且无合法工具结果等情况计入。一次候选请求内换多把密钥仍只记一次，同一渠道最终成功则清除故障。其他渠道仍可提供同名模型。
- 5 分钟内连续两次上游故障，Auto 暂避 60 秒。到期后只允许一个并发请求试用该渠道的该模型。试用失败后依次暂避 120、240、300 秒，之后上限 300 秒。完整有效的对话或成功探针可提前恢复原顺序。状态在进程内维护，冷却结束后再静置 5 分钟可清理，重启不保留。没有新增长期轮询或模型调用。
- 用户取消、客户端写入断开、正常竞速落败、鉴权失败、请求不合规、输出上限截断、过滤拒答、工具参数不符合声明、强制输出格式未满足都不按全模型故障计数。鉴权与限流仍由原密钥调度处理。无效工具不会交给执行方。探针按实际协议解析，HTML 错页、只有思考、空输出和错误载荷无法恢复候选。
- 保留每请求最多 6 次实际尝试。给当前候选保留首轮机会，有富余时至少给后续批次留一次。还有候选可接替时，竞速中的首段等待也受 30 秒限制，遇到上游服务故障尽早转交后续批次。无后继的多模型竞速保留原总超时。已发内容、思考或工具结果后不重新请求，断线只续传已有事件。线上指定模型不跨模型。

### 10.2 本地验收

- 本轮修改 `GatewayEngine.kt`、`AutoRouter.kt`、`SurgeScheduler.kt`、`ServerController.kt`，在 `GatewayFeaturesTest.kt`、`GatewayStreamTest.kt` 增加 15 项测试。初始用例复现错误探针恢复、候选耗尽预算、超时未计数、正常输出截断被误判、客户端写入中断误罚、没有最终回答仍记作成功。修复后完整构建与再次独立执行的两轮测试均为 11 组 181 项全部通过，均无跳过。构建仍有 4 条测试代码 URL 构造器弃用提示及 Gradle 9.0 兼容性警告。
- 最终 JAR 回环验证中连续两次模拟 503 后，冷却期间 10 条请求全部使用备用。到期 60.3 秒时同时发 8 条，1 条试用原首选、7 条走备用，试用完成后下一条恢复原首选。另用虚拟时钟验证 32 路竞争和退避上限。
- 同一 JAR 的模拟上游验证覆盖 306 组出站参数、416 组兼容请求（408 组成功，8 组按要求拒绝）、16 路并发及续传、20 次竞速。并发满时额外请求返回 429，过期或无效游标返回 410，续传没有增加上游调用。20 次受控竞速都保留强模型。这里的并发数只用于隔离测试，线上限制未调高。
- 将模拟渠道扩展为 36 把密钥，三候选分别连续两轮限流（HTTP 429）。每轮第 6 次尝试保留给可用的备用模型。随后两次 Auto 都只用了 1 次请求。手选被限流的模型仍然只请求同一模型，最多 6 次。
- Ubuntu ARM64 隔离实例的原生与兼容目录均为 33 个实际模型加 Auto。20 组回环用例中 12 组正常、8 组预期拦截。验证实例用 SIGTERM 退出（143），期间正式服务保持就绪。
- 模拟三候选持续发送心跳但没有正文、思考或有效工具片段，前两轮在 30.078 和 30.047 秒时由备用模型完成，第三轮只请求一次备用模型。

### 10.3 真实短测与限制

使用同一个待上线 JAR 在 Ubuntu ARM64 服务器的本地回环地址开独立实例。测试关闭自动发现、自动探针及额外重试。测试渠道配置仅在服务器的私有临时内存目录使用，退出时清理。只发送要求回答 OK 的合成短句，低思考档，输出上限 256。首段耗时包含首个非空正文或思考片段，不等同于用户看到首个答案字的时间。单独指定模型时每条最多 1 次。

| 请求 | 尝试次数 | 首段 | 总耗时 | 结果 |
| --- | ---: | ---: | ---: | --- |
| Kimi K3.1 Pro | 1 | 未收到 | 30.179 秒 | 首段超时 |
| DeepSeek V4.1 Flash | 1 | 23.768 秒 | 23.816 秒 | 完整回答 OK |
| GLM 5.3 Flash | 1 | 未收到 | 30.024 秒 | 首段超时 |
| Auto（仅前三候选） | 3 | 28.347 秒 | 29.766 秒 | DeepSeek 完整回答 OK |

Auto 验证保留前三候选顺序与原有强模型等待参数，单独限制为本批 3 次尝试，不加入其他候选。验证脚本前置提示沿用了单模型的“budget 1”，实际测试配置与末尾回执均为 3，已纠正该提示。线上预算仍为 6。4 条合成请求累计 6 次实际尝试。竞速中其他候选没有胜出，不能据此推算各模型的成功率。

独立的无凭据网络诊断中，两个域名首次解析分别约 6.15 秒和 5.23 秒，随后目录请求分别返回 HTTP 200 和 HTTP 401（后者未携带凭据）。重复解析同一地址的耗时在约 0.1 到 5.2 秒之间变化。该测量是单独的系统解析与目录连接耗时，无法拆出每条 Java 对话的上游生成用时，不能把首段等待都归因于 DNS。本轮没有变更 DNS、代理、域名或系统网络配置。

本次只验证了短文本真实返回及超时处理。首段等待仍长，Kimi 和 GLM 的独立测试未成功。未做付费压测、未上传聊天记录或文件，也未借助本次短测调整长期模型排序。没有在生产对话中注入合成样本。

### 10.4 线上交付

- 保持 1.2.0。Ubuntu 用户级后台服务空闲时先备份 7 项，再以原子替换切换网关 JAR。切换后约 1.16 秒就绪。服务为 `active`、`enabled`，异常重启策略 `on-failure`，自动重启次数 0。
- 生产目录发现结果 3/3，内外网健康检查与两套目录复核通过。目录含 33 个实际模型和 Auto。原始 Auto 顺序、地址、令牌、服务单元、JRE 及依赖均未改动。33 个模型各 6 项控制参数的目录与持久化记录共 198 项一致。公网检查只请求健康状态与两套模型目录，未在正式会话上付费压测。
- Linux ARM64 完整包为 `build/release/model-stability/AbzmdbzbGateway-1.2.0-linux-arm64.tar.gz`，共 90133180 字节，231 个条目，165 个文件。与上一包相比只有网关程序内容变化，启动程序及 JRE 权限均为 0755。
- 完整包 SHA-256 为 `9114e1d3135dc6051b8f241ec247fed080a77e3c67cbe18d563a8bcbd6ffdd57`。
- 线上运行 JAR 与本地测试包内 JAR 的 SHA-256 均为 `92ee502000c4bfb74d0b5050ffe4501a5fcf6bcac35a7a8600b1aa587492983a`。
- 上一版 JAR 的 SHA-256 为 `cc68ac5b7f279c2901e6c178d856e7415487cf4e737796a8936757bd83c3c7dc`。本轮服务器回退备份位于 `~/.local/state/abzmdbzb-gateway/20261226-model-stability-92ee5020/before/`。历次保留的三套备份已核对。Windows 和 Android 未重新安装。

### 10.5 公网异常与复核

首次从客户端侧检查公网接口，`/api/health` 为 200，`/api/models` 遇到一次 HTTP 502。同时有一次独立的 SSH 复核失败，提示 `Connection closed by UNKNOWN port 65535`。随后重连成功，服务仍为同一进程，没有自动回退或异常重启。再次完整校验原生、兼容目录，33 行模型参数与已发布基线一致。含该次校验及第 10.6 节的定时刷新复核在内，连续 5 轮各 3 个公网请求均返回 200。

- Ubuntu 回环健康检查与两种模型目录连续 3 轮均正常，9 次耗时 8.1 到 16.4 毫秒。公网后续 5 轮的 HTTP 响应头等待时间为 0.891 到 3.734 秒。两种测试计时位置不同，只用来排查可用性。
- 隧道最近 1 小时的 44 条日志中，23 条含超时标记，10 条涉及域名查找，13 条提示连接长时间未活动。这些分类可能重叠。切换前 87 秒已有一次解析超时。网关启动后 36.6 和 37.4 秒又有隧道连接超时，49.6 秒出现 QUIC 重新注册。时间与本轮公网失败接近。日志没有关联请求编号，不能断定 502 的唯一原因。
- `GET /api/models` 在网关内读取本地目录。正常分支返回 200，处理异常的未提交响应返回 500。期间未改动 Cloudflare、SSH、系统 DNS、代理或防火墙。此次网关改动不保证消除公网中断。
- 初次复核时生产服务的 `modelStatus=unknown`、`recentRequests=0`。真实验证在隔离实例执行，未写入生产服务的成功计数。就绪及目录接口通过不能替代长时间真实流量验证。

### 10.6 定时刷新后的复核

等待网关自动执行下一轮目录发现，未手动触发任务。两次发现完成时间相隔约 310.8 秒。复核时服务已运行 350 秒，同一进程，自动重启 0 次。3 个渠道均同步成功，自动化任务无错误，未触发探针。33 个实际模型加 Auto 都在，198 个能力字段再次逐项比对无差异。公网健康检查、原生目录和兼容目录分别在 0.968、2.860、3.219 秒收到 HTTP 200 响应头。最终运行包和回退备份摘要、配置及强模型的偏好顺序均与预期一致。

## 11. Auto 首段超时和密钥余额不足

### 11.1 现场证据和处理规则

截图中，主路由等待首段超过 30 秒，兜底有一把密钥返回了 HTTP 403 和余额不足。同期的网关诊断记录中有一条请求排队 2 毫秒，尝试 6 次，耗时 85.091 秒，始终没有首段。日志未保存上游请求编号，只能按时间和症状关联。旧流程允许在主路由等待 30 秒之后，末批再等 55 秒。

- `AutoRouter.kt` 先按已有偏好筛选模型、能力和可用渠道。按本次线上设置，当首批候选重复使用同一渠道、其他独立渠道可用且还有尝试预算时，优先启动排名靠前的模型，预留一个并发位置。3 秒内没有有效输出时启动独立渠道。候选提前失败就提前补位。工具续轮优先请求上一轮模型，保留强模型等待机会和 AMD 并发限制。
- `AutoRouter.kt`、`GatewayEngine.kt` 让符合上述竞速条件的主路由和备用候选共用 55 秒的首段等待窗口。单次尝试至多等 30 秒获得有效输出。每个对话请求合计最多 6 次、同时最多 3 路。选定来源并开始向客户端输出后不重放。指定模型的跨模型兜底保持关闭。完整的回复生成及网络传输时间可能超过首段等待窗口。
- `ProtocolAdapter.kt`、`GatewayEngine.kt`、`SurgeScheduler.kt` 识别 HTTP 402、403、429 和流式错误里的明确额度不足信号。对话调度默认在同一渠道中跨模型避开这把密钥 300 秒。上游给出可解析的 `Retry-After` 时，冷却限制在 10 至 3600 秒，重复错误不会提前解除。冷却状态保存在当前进程内，到期自动恢复调度。其他密钥和其他渠道不受该冷却影响，普通限流与鉴权沿用原有处理。
- 遇到超时与余额不足并存时，保留两项原因。额度提示不再附上游请求编号和余额。没有改动实际账户余额、服务端密钥配置、客户端程序或原任务。

### 11.2 本地及服务器验证

新增用例在 `GatewayFeaturesTest.kt`、`GatewayStreamTest.kt` 和 `SurgeSchedulerTest.kt`。修复前，额度测试 4 项全部失败，第一组调度测试 4 项中有 3 项失败。扩展到 7 项调度测试后又复现混合故障提示丢失、工具续轮备用渠道重复两项问题。修复后离线执行 `:gatewayServer:serverTest --rerun :gatewayServer:stageServerLinuxArm64`。11 个套件共 193 项通过，含 12 项新增测试，失败、错误和跳过均为 0。

| 验证场景 | 实测结果 |
| --- | --- |
| 本机启动网关，强模型快速回答 | 2 次尝试，0.109 秒完成，未发起额外的备用请求 |
| 前两路只返回心跳 | 第 3.046 秒启动独立渠道，3 次尝试，4.078 秒完成 |
| 独立渠道返回 403 余额不足 | 第 3.078 秒有新候选补位，4 次尝试，4.094 秒成功 |
| 心跳与余额不足并存，所有候选均失败 | 6 次尝试，55.047 秒结束，同时报告超时和额度不足，另一模型未再使用已耗尽的密钥 |
| 4 个合成对话并发，模拟上游连续返回 503 | 仅此场景把启动延时缩至 0.35 秒。每个对话第 6 次成功，单个峰值 3 路，总峰值 12 路，结束后活动数回到 0 |
| Ubuntu ARM64 回环仿真 | 快速完成用时 0.298 秒，备用密钥额度不足后其他候选接替用时 4.255 秒 |
| 上线前隔离实例真实合成短测 | 仅要求回复 OK，隔离实例临时限制最多 4 次尝试。实际 3 次，`agnes-2.5-pro` 在 9.616 秒内返回预期答案 |
| 上线后生产实例真实合成短测 | 仅提供合成工具 `echo_check`。实际 3 次，`agnes-2.5-pro` 在 5.413 秒内返回一次名称及参数正确的工具调用，未执行工具 |

两次真实短测没有发送聊天记录、项目文件或原任务。模拟和线上耗时来自不同请求，无法据此推算实际成功率或提速比例。

### 11.3 原版本发布和回退

- 继续使用网关 1.2.0。独立构建目录未带 ARM64 JRE，最终包复用已校验的上一版运行环境。归档包含 231 个条目、165 个文件，只有 `lib/gatewayServer-server.jar` 改变，启动脚本和 Java 的执行权限一致。Gradle 仍提示现有弃用功能与 9.0 不兼容。
- 首次服务器仿真因暂存目录参数未正确填入，在启动前出现 `FileNotFoundError`。修正后通过，期间生产版本未变。
- 旧 JAR、渠道配置、服务配置、模型元数据、模型登记表、Auto 路由和用户服务单元共 7 项已经备份并逐项校验。服务器回退目录为 `~/.local/state/abzmdbzb-gateway/20261226-auto-quota-c43e2891/before/`。如果需要回退程序，空闲时仅切回备份的 JAR，并在重启后复核就绪、两个模型目录和路由顺序。
- 连续 8 次检查空闲，期间请求日志未变化。替换 JAR 后重启用户服务，约 1.765 秒恢复就绪。切换前后两个模型目录各 34 项，均包含 Auto。33 个对话模型的 198 个能力字段、默认值及路由配置一致。首次自动发现同步 3 个上游，51 条模型登记记录的状态及能力与切换前一致。
- 公网 curl 对健康和两个模型目录的请求都收到 HTTP 200。Python urllib 直接访问三个接口时曾收到 HTTP 403，健康请求复查返回 Cloudflare 1010。Windows 端共用的 `RemoteGatewayClient` 和 `OkHttpTransport` 从公网读取健康、目录均成功。访问层返回的 403 与上游返回余额不足是两类问题。没有修改令牌、域名、隧道、网络规则或现有安装。

| 发布物 | SHA-256 |
| --- | --- |
| `build/release/auto-quota/AbzmdbzbGateway-1.2.0-linux-arm64.tar.gz` | `2e1bba480419968f5468fd0294e47a100e90d7f67a345b43f01f01961221a3e2` |
| 线上网关 JAR | `c43e2891d7f3c03f588fbaca5972a739cad070761133bc232370117c50f5b891` |
| 回退备份 JAR | `92ee502000c4bfb74d0b5050ffe4501a5fcf6bcac35a7a8600b1aa587492983a` |

### 11.4 2026 年 12 月 27 日复核

- 服务器 UTC 08:07 检查时，用户服务仍为启用、运行、就绪。进程与切换时一致，已运行 77,963 秒，自动重启 0 次。运行 JAR 和回退 JAR 的摘要正确。渠道配置、服务配置、静态模型元数据、Auto 路由和服务单元均与备份一致。
- UTC 08:04 启动的自动发现已完成，3 个上游均成功。51 条登记记录中所核对的状态及能力中仅 `amd/Qwen4-35B-A3B` 的能力与发布时不同。只读查询 AMD 的 `/models` 收到 HTTP 200，当前申报 1,048,576 上下文，支持文本和图片。前文的 524,288 和纯文本是上一时点的快照。网关和 Windows 共用客户端读取结果与新目录一致，网关目录中的独立最大输出仍为空。该模型不在现有 10 个 Auto 候选中，没有手动改写参数。未发送图片或超长输入验证上游硬上限。
- Windows 共用联网代码再次从公网读取健康和模型列表，分别用时 1.621 秒、1.844 秒，目录含 Auto 共 34 项。没有启动桌面用户会话。健康统计最近 5 分钟没有对话，`modelStatus=unknown`。从切换到复核时，网关请求日志中仅有上线时的 1 条合成工具请求，没有其他对话可用于估算真实成功率。
