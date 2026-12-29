# Codly 项目现状与设计规划

更新于 2026-12-29。代码基线为 Codly `master` 的 `f115286`，对照 DeepSeek Harness（DSH）的 `a27af8b272`。以下现状来自源码、配置和测试用例的静态核对，未重新运行两个项目或实测模型耗时与费用。

[README](../README.md) 说明当前用法，[TODO](TODO.md) 跟踪各版本的完成项、待办和验收。本文记录设计依据与取舍。版本号表示建议的开发顺序，不代表已经发布。

## 下一阶段要解决什么

优先让用户能在中断后判断**改了什么、哪些操作的结果还不确定、继续后会做什么**。例如，CLI 已改完两个文件，启动测试后进程退出。用户从桌面打开同一会话，应能看到两个文件的差异、测试任务的最后记录和需要重新检查的事项。确认继续前，系统不得重放写入或把旧测试结果显示为通过。

| 阶段 | 交付目标 | 进入下一阶段前要验证的行为 |
| --- | --- | --- |
| V1.1 收尾 | 变更审查、验证和恢复 | 文件恢复与对话恢复范围明确，归档冲突可保留两份记录 |
| V1.2.0 | 执行日志、追加消息和中断恢复 | 杀进程后可核实未完成调用，发送前失败不丢追加要求 |
| V1.2.1 | 大结果和项目规则按需加载 | 可找回省略内容，进入新目录时能看到适用规则 |
| V1.2.2 | 文件版本保护、后台任务和轨迹 | 识别从读取到写入之间的外部编辑，可单独查看和停止任务 |
| V1.2.3 | 目标、步骤与有上限的自动继续 | 关联真实执行结果，遇到阻塞或耗尽预算时停下 |
| V1.3–V1.5 | 只读审查与工作流、并行会话与子 Agent、定时自动化 | 依次验证审查权限、工作区隔离和无人值守行为 |

## 当前架构

Java 17 单模块 Maven 项目。交互 CLI 使用 Picocli 和 JLine，桌面端使用 Swing 和 FlatLaf，非交互入口提供文本、JSON 和 JSONL。模型工厂支持 Qwen 和 DeepSeek。`web/` 用于网站和安装包分发。当前有 132 个生产 Java 文件和 33 个测试 Java 文件，测试框架为 JUnit 4。

```text
CliController / BatchRunner / DesktopWindow
                   │
              ChatSession ── SessionManager / MemoryManager
                   │
         ConversationContext ── TaskProgress / ChangeJournal / TaskManager
                   │
        LlmProvider → AgentLoop ── RequestContext / StreamParser / ExecutionBudget
                         │
                    ToolExecutor → FunctionManager → 内置工具 / HTTP MCP

CliHistory / DesktopWindow → ConversationStore → 本地会话归档
```

- [ChatSession](../src/main/java/com/jiyingda/codly/core/ChatSession.java) 负责一轮输入、文件附件和项目规则、上下文压缩、取消和恢复。当前每个客户端一次操作一个活动会话。
- [AgentLoop](../src/main/java/com/jiyingda/codly/llm/AgentLoop.java) 组织多次模型请求，校验流式响应后执行工具。相邻、免审批的本地读取和文件名搜索最多并行 4 个，结果按调用顺序回传。已有模型请求数、工具次数、耗时、Token 和重复调用预算。
- [FunctionManager](../src/main/java/com/jiyingda/codly/function/FunctionManager.java) 在规划阶段只允许 `read_file`、`search_file` 和 `update_plan`。继续保留执行层检查，完全授权也不能绕过只读规划。
- [ChangeJournal](../src/main/java/com/jiyingda/codly/core/ChangeJournal.java) 记录内置文件写入的前后内容和检查结果。撤销要求快照可用、版本连续且当前内容匹配。Bash、MCP 和外部修改不在自动撤销范围内。恢复归档后历史验证一律过期。
- [ConversationStore](../src/main/java/com/jiyingda/codly/memory/ConversationStore.java) 保存消息、轨迹、进度、检查点和验证明细。文件锁和版本检查保护归档保存，项目文件仍可被其他进程修改。

## V1.2.0 · 从正常退出恢复扩展到意外中断恢复

### 区分操作事实和界面状态

现有 [CLI](../src/main/java/com/jiyingda/codly/cli/CliController.java) 和 [桌面端](../src/main/java/com/jiyingda/codly/desktop/DesktopWindow.java) 主要在一轮结束后保存完整归档。写入已生效、归档尚未完成时退出，恢复后可能缺少该次写入和撤销依据。[ToolExecutor](../src/main/java/com/jiyingda/codly/llm/ToolExecutor.java) 还会在工具返回后检查取消信号，存在将已完成写入标成取消的时间窗口。

保留现有 JSON 归档，为每个会话增加只追加的执行日志。由共享核心记录事件，桌面、CLI 和非交互输出读取同一份状态。区分用户发起的轮次、轮次内的模型请求和工具调用，另设计划步骤 ID，避免把一次模型请求计作完成一项计划。

1. 首轮请求前建立可发现的会话记录。每条事件携带序号、轮次、请求或调用 ID，后台命令再关联任务 ID。流式界面刷新不逐字落盘。
2. 请求前保存已接纳的输入及上下文引用。工具通过权限检查后、产生副作用前，保存调用意图和必要的恢复依据。写入失败时阻止尚未开始的操作。
3. 工具返回后记录实际结果，单独记录用户取消和超时。若结果无法保存，暂停后续操作并提示核对现场。文件快照继续遵守容量、权限和保留期限制。
4. 完整归档保存已合并的日志序号。恢复时只读取后续事件，按调用 ID 去重。旧归档没有日志时沿用现有恢复方式。日志尾部不完整时保留可确认的记录，遇到中间损坏或版本冲突时保留原件并提示。

| 恢复时的证据 | 界面展示 | 继续执行策略 |
| --- | --- | --- |
| 模型提出了调用，完整日志可确认未进入执行 | 未开始 | 按最新要求和当前权限重新评估 |
| 已记录执行意图，缺少可信结果 | 结果待核实 | 检查文件内容、任务和日志。无法确认的外部操作留给用户决定 |
| 已有工具返回结果 | 已完成、失败、拒绝或取消 | 保留真实结果，跳过已确认完成的写入 |
| 只记录了后台任务启动 | 已启动，状态待核实 | 核对任务归属和进程状态，不能仅凭旧记录显示运行中或通过 |

文件检查点用于恢复内容，执行日志用于判断操作进度。日志无法使本地文件、Shell 和远端 MCP 调用处于同一事务中，因此不承诺所有外部操作只执行一次。

### 追加要求的生效时机

[TaskProgress.take()](../src/main/java/com/jiyingda/codly/core/TaskProgress.java) 会清空待处理文字。[AgentLoop](../src/main/java/com/jiyingda/codly/llm/AgentLoop.java#L52) 在构建请求前就取走文字并提示「已生效」。随后上下文超限或取消时，模型可能没有收到要求。

建议按消息 ID 排队，区分「追加到当前任务」与「下一轮发送」。领取后暂时保留原文，构建失败或发送前取消时按原顺序退回。请求已经发出但结果未知时显示「发送结果待确认」。界面只展示能由请求记录证实的状态。新约束依旧拦截尚未启动的旧调用，正在运行的命令由用户单独停止。

## V1.2.1 · 控制上下文占用

| 当前行为 | 设计选择 | 验证方式 |
| --- | --- | --- |
| [RequestContext](../src/main/java/com/jiyingda/codly/llm/RequestContext.java) 接近上限时将长工具结果裁为首 512、尾 2048 字符，模型缺少统一回读入口 | 超限结果按会话和调用 ID 保存，返回首尾、遗漏量和读取 ID。支持分页或搜索，复用已有 Bash 日志。保存失败时明确说明可用范围 | 将唯一报错放在长输出中间，验证无需重跑原命令即可定位，跨会话读取被拒绝 |
| [ProjectContext](../src/main/java/com/jiyingda/codly/context/ProjectContext.java#L89) 枚举工作区中的子目录规则，汇总超限会阻断请求 | 初始加载全局和当前目录祖先规则，访问文件时补充适用目录规则。首次写入发现新规则时先交给模型重新评估，恢复时核对增删改 | 分别操作前后端目录，检查模型请求中的规则范围、顺序和超限提示 |
| 系统提示词每轮包含精确到秒的时间，统计主要记录输入、输出和总量 | 保持稳定内容和工具顺序，将时间等动态信息按需追加。仅在提供方返回数据时统计缓存命中和未命中量 | 固定模型、任务和工作区，对比输入量、缓存命中率、首 Token 延迟和费用，缺失数据记为未知 |

## V1.2.2 · 写入保护与后台任务

[WorkspaceFile](../src/main/java/com/jiyingda/codly/function/WorkspaceFile.java) 已复核审批预览到实际写入之间的变化。还需要覆盖模型读到旧内容、用户在 IDE 修改、模型才发起覆盖的场景。记录每个会话最近读取的文件版本。覆盖或局部编辑前要求版本匹配，缺少依据或版本变化时重新读取。新建文件坚持仅在目标不存在时创建。恢复后重新获取版本依据。

[TaskManager](../src/main/java/com/jiyingda/codly/task/TaskManager.java) 已有任务状态、分页日志和停止能力。桌面在 [ProgressView](../src/main/java/com/jiyingda/codly/desktop/ProgressView.java) 旁增加独立后台任务列表，展开时读取增量日志，收起时停止读取。区分停止回复、停止指定进程、结束计划。轨迹按轮次、请求和调用分组，长历史分页展示。CLI 复用 `/tasks` 和同一套任务标识。

## V1.2.3 · 让计划进度有执行依据

当前 `TaskProgress` 保存目标、步骤文本、已完成数量、阶段、待处理要求和最近 16 条摘要，每条最多 400 字符。模型可以更新步骤计数。验证通过还要核对具体命令、退出码和文件版本。

- **目标**记录完成条件、暂停或阻塞原因。默认由用户继续，自动继续需要显式开启。重启后保留目标，重新确认自动执行授权。
- **计划步骤**使用稳定 ID，关联工具、变更、后台任务与检查记录。编辑计划保留历史关联，重新评估步骤不回滚文件。
- **自动继续**仅在会话空闲、权限有效、无待处理输入、无待确认事项且仍有总预算时启动。相关命令仍在执行时等待结果。达到轮数或成本限制、重复受阻或用户暂停时停止并展示原因。

## 后续演进与工程约束

- **V1.3** 先实现只读审查，采纳意见才进入修改流程。把提交前检查保存为参数化工作流，默认不提交或推送。
- **V1.4** 先隔离会话的工作区、权限、取消信号和预算。子 Agent 支持空白上下文启动（Spawn）和继承已完成历史（Fork），先开放只读任务。并行写入使用独立 Worktree。
- **V1.5** 工作流与 Skill、MCP 引用一起导入导出。定时执行复用非交互入口，遇到未授权操作时停止，导出包不携带凭证和原始会话。
- **实现范围** 继续使用 Java 17、Swing、JLine 和现有模型接口。先在共享核心实现上述行为，暂缓引入全量插件框架、数据库迁移和客户端重写。
- **数据与发布** 工作目录和审批无法限制 Bash 的全部系统访问。执行日志、轨迹、快照和结果文件可能包含敏感内容，需要限制访问、支持清理并在分享前脱敏。发布前统一 Maven、CLI、桌面和下载页版本信息，核对 macOS 签名、公证和首次安装。

## DSH 对照与回归依据

下列路径相对于 `deepseek-harness` 仓库的 `a27af8b272`。借鉴的是具体行为，Codly 的命令、界面和数据格式按上述方案独立设计。

| 对照项 | DSH 源码或用例 |
| --- | --- |
| 持久化时机与中断结果 | `packages/session/session-checkpoint-policy/src/index.ts`、`packages/core/session/src/repair.ts` |
| 消息领取与退回 | `packages/core/agent-loop/src/inbox.ts`、`packages/core/agent-loop/tests/inbox-settlement.spec.ts`。DSH 在步骤开始时确认领取，Codly 计划额外处理请求构建失败 |
| 大结果与目录规则 | `packages/spill/spill-policy/src/index.ts`、`packages/context/agent-instructions/src/state.ts` |
| 读取版本保护 | `packages/fs/fs-observation-policy/src/index.ts`，该策略在 `packages/bundle/base/cordis.patch.yml` 默认关闭 |
| 任务面板与自动继续 | `packages/client/ui-jobs/src/client/JobActivityViews.tsx`、`packages/goal/goal-round-driver/src/index.ts` |
| 进程中断与离线回放 | `packages/session/session-checkpoint-policy/tests/crash-recovery.e2e.ts`、`snapshots/session/` |

从 V1.2.0 起复用 [AgentLoopTest](../src/test/java/com/jiyingda/codly/llm/AgentLoopTest.java) 的本地模拟服务。脱敏回放验证模型请求、工具顺序和最终文件，独立子进程测试验证异常退出后的磁盘状态。真实模型费用、首 Token 耗时和桌面操作体验单独验收。
