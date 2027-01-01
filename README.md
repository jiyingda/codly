# Codly

Codly 是一款支持桌面和命令行的 AI 编程助手。macOS 用户只需[安装一次](#macos-安装与首次使用)，即可使用 Codly.app 和 `codly` 命令。

输入 `/` 在输入框下方显示紧凑的单列命令列表，最多显示 6 项，随输入筛选。↑↓ 移动选择，Tab 或 Enter 补全，再按 Enter 执行；输入完整命令可直接执行。删除 `/`、输入空格或按 Esc 立即关闭列表，继续正常编辑。普通对话中 ↑↓ 仍用于浏览历史记录。

🌐 官网：[http://codly.jiyingda.com](http://codly.jiyingda.com)

## 终端示例

```text
Codly  v1.1.0    /help 帮助    /resume 历史
> 看一下项目的启动入口
✓ 读取文件 ×3 · 搜索内容 · /trace
命令行入口是 CodlyMain，桌面端入口是 DesktopMain。
>
```

## 快速开始

### 1. 环境要求

- macOS 统一安装包已内置 Java，无需单独安装 Java 或 Maven。
- 运行独立 JAR 需要 Java 17+，从源码构建另需 Maven 3.6+。

### 2. 配置 API Key

创建配置文件 `~/.codly/settings.json`：

```bash
mkdir -p ~/.codly
cat > ~/.codly/settings.json << 'EOF'
{
  "provider": "qwen",
  "apiKey": "your-api-key-here",
  "apiUrl": "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
  "enableThinking": true,
  "defaultModel": "qwen3.5-plus",
  "availableModels": ["qwen3.5-plus", "qwen3-coder-plus"],
  "deepseek": {
    "apiKey": "sk-your-deepseek-key",
    "model": "deepseek-flash",
    "reasoningEffort": "high"
  }
}
EOF
```

配置说明：

| 字段 | 必填 | 说明 |
|------|------|------|
| `provider` | 否 | 当前使用的 provider：`qwen`（默认）、`deepseek` 或 `openai-compatible` |
| `apiKey` | provider=qwen 时必填 | 通义千问 API Key |
| `apiUrl` | 否 | 千问 API 端点地址 |
| `defaultModel` | provider=qwen 时必填 | 千问默认模型 |
| `availableModels` | 否 | 千问可选模型列表，供 `/model` 切换 |
| `enableThinking` | 否 | 是否启用深度思考（默认 false），兼容网关按模型适配 |
| `deepseek.apiKey` | provider=deepseek 时必填 | DeepSeek API Key |
| `deepseek.apiUrl` | 否 | 默认 `https://api.deepseek.com/chat/completions` |
| `deepseek.model` | 否 | 默认 `deepseek-flash` |
| `deepseek.availableModels` | 否 | 默认 `["deepseek-flash", "deepseek-v4-pro"]` |
| `deepseek.reasoningEffort` | 否 | 思考强度：`none` / `low` / `high` / `max`，启用思考时生效（默认 `high`） |

### 切换到 DeepSeek

把 `provider` 改为 `deepseek`，并填好 `deepseek.apiKey`，重启即可。`/model` 只在当前 provider 的模型列表内切换。
启用思考时（`enableThinking: true`）显示正在思考状态，正文与完整过程分别在对话和轨迹中展示。

### 使用 OpenAI 兼容网关

将下列字段合并到 `~/.codly/settings.json`，保留其他服务的配置。网关有独立的密钥和地址。示例地址和密钥需要替换。

```json
{
  "provider": "openai-compatible",
  "openai-compatible": {
    "name": "Model 助手",
    "baseURL": "https://gateway.example.com/v1",
    "apiKey": "your-gateway-key",
    "model": "deepseek-v4-flash",
    "availableModels": ["deepseek-v4-flash", "deepseek-v4-pro"],
    "reasoningEffort": "high",
    "setCacheKey": true
  }
}
```

- 使用 Bearer 鉴权。聊天地址为 Base URL 后接 `/chat/completions`，也接受已有该后缀的完整地址。模型列表来自同一地址前缀下的 `/models`。如果网关未开放列表接口，可手填模型 ID。
- 桌面端打开「设置 → 模型」，选择「OpenAI 兼容网关」，填入名称、地址、密钥和默认模型。「获取模型列表」会替换表单里的候选项，默认模型始终可选。「测试模型连接」通过后点击「保存并应用」。
- CLI 用 `/provider` 查看服务商，`/provider openai-compatible` 切换到已配置的网关。`/model` 从当前列表选择，`/model --refresh` 向网关请求最新列表。CLI 的切换和刷新只对本次运行生效。切换服务商会保留对话，继续发送时新服务商可收到历史上下文。
- DeepSeek 模型使用 `thinking` 和 `reasoning_effort`，Qwen 使用 `enable_thinking` 和 `thinking_budget`。其他模型沿用网关默认行为。自动命名等辅助请求不携带工具。
- `setCacheKey` 默认关闭。开启后主对话发送随机生成的 `prompt_cache_key`，同一活动会话复用，重新打开会话时更新。实际缓存行为由服务端决定。服务端返回命中数据时可在 CLI 的 `/context`、桌面用量提示和轨迹中查看。非交互输出的 `stats.cachedTokens` 和 `stats.uncachedTokens` 仅在统计可用时返回。

### 3. 构建
```bash
mvn clean package
```

### 4. 运行
```bash
java -jar target/codly-1.0-SNAPSHOT.jar
```

## Swing 桌面版

### macOS 安装与首次使用

1. 双击与本机架构匹配的 `Codly-macOS-<架构>.pkg`，或打开同名 DMG 后双击其中的 PKG。按系统提示完成安装，写入系统目录需要管理员授权。本地构建版未经 Developer ID 签名和公证，macOS 可能拦截首次打开。
2. 打开 Codly.app 后直接进入默认工作区 `~/.codly/workspace`，目录不存在时自动创建。点击左侧「工作区 → 切换」可在其他项目开始新对话。没有配置文件时会自动打开「欢迎使用 Codly」。
3. 选择模型服务，填写 API Key 和模型名称。点击「测试模型连接」会用当前表单向所填接口发送一次固定的 `Reply OK` 请求，可能产生少量费用。测试不附带项目内容或历史记录，也不会保存配置。
4. 点击「保存并应用」，确认或编辑输入区的示例任务后点击「发送」。

5. 打开终端，进入项目目录运行 `codly`。可用 `codly --version` 检查安装，或用 `codly --desktop` 从当前目录打开桌面端。

安装器将 App 放在 `/Applications/Codly.app`，同时创建 `/usr/local/bin/codly` 链接。两端共用 App 内的 Java 和 JAR，读取当前用户的 `~/.codly/settings.json` 和会话归档。更新时再次安装 PKG 即可。请保持 App 的名称和位置不变。

升级会备份并替换当前登录用户的旧版官方 `~/.codly/codly` 脚本，保留自定义启动器、个人数据和旧版独立 JAR。若命令仍运行旧版，请用 `type -a codly` 检查 PATH 优先级。若系统位置已有其他同名命令，安装会停止，避免覆盖。如果只删除 App，指向它的 CLI 链接也会失效。

### 构建和本地更新

- 在 macOS 使用 Maven 和带有 `jpackage` 的 JDK 17 运行 `./package-desktop.sh`，生成 `target/` 下的 PKG 和 DMG。已有最新 JAR 时可加 `--skip-build`。可用 `CODLY_RUNTIME` 指定运行时目录，默认优先使用 `~/.codly/runtime`，缺失时从构建 JDK 生成含 `bin/java` 的运行时。
- 运行 `./packaging/macos/test-package.sh` 解包检查 CLI、App 签名、旧启动器迁移和冲突保护。该检查不安装到系统目录。
- macOS 开发机可用 `./package-local.sh` 同时更新已安装的 App 和 CLI。默认备份原 App 到 `~/.codly/backups/`。其他平台继续更新独立 CLI。

### 从 JAR 启动

沿用 Java 17，界面使用 FlatLaf 3.8（macOS 默认 Mac Light，其他系统默认 Light），
FlatLaf 控件主题配置位于 `src/main/resources/com/jiyingda/codly/desktop/FlatLaf.properties`。
macOS 桌面版建议使用 Java 17.0.21
或更新的修订版：本机 Java 17.0.18 在中英文混排时会漏画字符，同一份 JAR 在
17.0.21 上已验证显示正常。独立 CLI 启动脚本按 `CODLY_JAVA_HOME`、`~/.codly/runtime`、
`JAVA_HOME`、PATH 的顺序选择 Java；独立运行时无需修改系统 Java。
本机 17.0.18 还出现过 JVM 原生线程被 macOS 以 `GUARD / SIGKILL` 终止的情况。
构建后运行：

```bash
java -jar target/codly-1.0-SNAPSHOT.jar --desktop
# 可选：指定项目目录
java -jar target/codly-1.0-SNAPSHOT.jar --desktop /path/to/project
```

也可以在 IDE 中直接运行 `com.jiyingda.codly.desktop.DesktopMain`。
不加 `--desktop` 时仍启动 CLI。

- 直接打开 App 或无参数运行 `DesktopMain` 时使用 `~/.codly/workspace`。从终端执行 `codly --desktop` 或 `java -jar … --desktop` 时使用命令运行目录。显式指定目录时直接打开该项目。文件工具、Bash 与项目信息均使用当前对话的目录。
- 支持多行输入、实时执行状态、模型切换，以及写文件和 Bash 操作确认。
- 点击侧栏“设置”，管理模型、Skills、MCP 和验证命令；缺少配置时也能直接进入设置。
- 输入区右侧可切换模型和思考深度：不思考、浅度思考、深度思考、极深思考。选择作用于当前窗口，切换模型或新对话时保留；执行期间锁定，保存设置后重新读取配置默认值。
- `Enter` 发送，`Shift+Enter` 换行；同时保留 `⌘/Ctrl+Enter` 发送。中文输入法组合输入期间不会触发发送。
- “停止”取消当前模型请求或 Bash 进程；已完成的文件修改不会回滚。
- 关闭窗口时保存会话并执行原有长期记忆提取；配置继续使用 `~/.codly/settings.json`。

左侧为项目和历史对话，中间为对话与输入区，右侧可打开「任务」或「轨迹」。窗口较窄时右栏覆盖部分消息，输入区和停止按钮保持可用。点击「对话」收起面板，点击「变更」在主区域审查差异。对话页仅展示用户消息与最终回复，执行期间显示“正在思考”“正在调用 Bash”等临时状态，中间说明、思考正文和命令结果统一放入轨迹。助手回答支持基础 Markdown
（标题、列表、粗体、行内代码、围栏代码块）和正文复制。向上阅读时保留位置，可点击“回到最新消息”。
对话区仅纵向滚动；长链接、路径和代码自动软换行，复制仍保留原文本。短消息气泡按内容收窄，正文在宽屏下限制行宽并居中，缩小窗口时自动适配。
正文使用 16 号字、代码 14 号字，标题分级展示；消息与输入区共用最大 860 像素的内容列。侧栏区分工作区、当前对话和历史记录，辅助信息采用较小字号。

### 添加文件与查看上下文

- 点击输入区「＋ 文件」，按文件名或路径搜索，列表最多显示前 500 条匹配结果。也可把工作区文件拖到输入框，逐个预览并确认。
- 行范围留空时附加全文，填写 `12` 或 `12-30` 可选取指定行。超过 64 KiB 的文件需选取范围，每次最多 2000 行。忽略文件、符号链接、二进制和工作区外文件不可附加。
- 点击「添加到输入框」会插入可编辑引用，例如 `@"src/Main.java"#12-30`。删除引用即可移除附件，发送时重新读取当前文件内容。
- 切换至「上下文与规则」查看已启用技能、当前上下文估算和项目规则。估算值不含尚未发送的草稿。

### 查看桌面变更和验证结果

- 对话完成后，点击回复下方的文件名直接查看差异（最多显示三个文件），或点击变更摘要进入「变更」页。选择指定轮次或「当前会话」，点击左侧文件查看红绿逐行差异。连续编辑合并显示，检测到中间有外部修改时分开显示。
- 「设置 → 验证」中每行填写一条检查命令，例如 `mvn test`，保存到 `execution.checkCommands`。保存不会执行或批准命令。助手通过 Bash 实际运行完全匹配的命令后，才记录验证结果。
- 在「变更」页选择「Git 工作区」，按已暂存、未暂存、未跟踪查看当前项目下的文件。点击文件按需加载差异，点击「刷新」更新列表。该范围只读，不能在这里撤销。Git 输出超过 1 MiB、未跟踪文件超过 256 KiB 或无法安全读取时会提示。
- 新会话首次发送前，桌面记录当时已有变更的路径。详情中的「已有改动」和「有工具写入」是路径级标记，两者可以同时出现。恢复旧会话时不补推初始状态，无法归属的标为「来源待确认」。非 Git 项目仍可使用单轮和会话差异。
- 选中已结束的验证条目，点击「重新验证」可在当前工作区再次执行。沿用当前审批策略，不请求模型或新增对话轮次。已从设置移除、仍在执行中的命令不会重复启动。结果记入当前轮次，汇总取每条命令最近一次结果。
- 点击验证条目查看退出码、耗时、文件工具版本号、日志路径和末尾 16000 个字符。后台命令可点击「刷新」查看新状态。通过表示命令退出码为 0。后续文件工具写入后，先前的结果标记为已过期。
- 桌面端只追踪 `write_file`、`edit_file` 成功写入。Bash、MCP、手动修改不在跟踪范围内，也不会触发验证过期。验证记录随会话保存。重新打开历史时，旧结果标记为过期，需重新执行检查。
- 选用「请求批准」时，文件审批弹窗会展示预览。审批期间原文变化会重新计算并请求确认，若无法匹配或持续变化则停止写入。自动批准的操作不会弹窗。
- 「变更」页选择具体轮次后可「撤销本轮」，也可选中文件后「撤销此文件」。确认后恢复该轮写入前的内容，删除该轮新建且内容未变的文件，保留对话和 Git 暂存区。撤销按文件执行，冲突文件保留并列出原因，其他文件仍可恢复。后续轮次修改过同一文件时需从后往前撤销。
- 文件检查点随会话保存在本地 `~/.codly/conversations/`，包含写入前后的原文，可能含敏感内容。重新打开原工作区的历史会话后可查看并撤销已记录的变更。旧会话不补建快照。
- 在历史答复下点击「恢复到此处」，可将文件恢复到该轮结束时。确认前列出后续写入的文件，保留完整对话和暂存区。任一中间版本不连续、快照缺失或磁盘内容有变化时，跳过整个文件并列出原因。
- 「设置 → 检查点」支持配置 `execution.checkpointDays`（0–3650 天）。默认 0 表示不按时间清理。桌面打开、保存会话或应用设置时，按每次写入的时间清除过期快照正文，保留文件路径和轮次。未打开的归档不会被后台扫描清理，旧版无时间戳的快照按会话最近保存时间计算。清理不会删除工作区文件、对话或轨迹。
- 快照总量限制为 4194304 个 Java 字符，超过时从最早的快照开始释放。原文件大于 256 KiB、非 UTF-8、快照已释放或差异计算规模过大时仅显示文件记录，未统计的行数单独标注。

### 思考深度与执行轨迹

思考深度写入实际请求参数，按所选模型支持情况生效：

| 深度 | Qwen 思考预算上限 | DeepSeek 思考强度 |
|------|------------------|------------------|
| 不思考 | `enable_thinking=false`，不发送预算 | `thinking.type=disabled`，不发送强度 |
| 浅度思考 | 1024 tokens | `low` |
| 深度思考 | 4000 tokens | `high` |
| 极深思考 | 16384 tokens | `max` |

Qwen 开启思考时使用 `thinking_budget`，DeepSeek 使用 `reasoning_effort`。自动命名和长期记忆提取等辅助请求保持关闭思考；轨迹可查看当前深度及实际请求体。协议参考：[Qwen](https://www.alibabacloud.com/help/en/model-studio/deep-thinking)、[DeepSeek](https://api-docs.deepseek.com/guides/thinking_mode/)。

轨迹按实际发生时间排列，展示时间、状态和耗时；各节点可展开查看完整内容：

- 蓝色：模型请求，包含可阅读的系统提示词、历史消息、工具定义和完整 JSON 请求体。
- 紫色：实时思考过程。
- 橙色：工具调用，包含命令/参数及返回结果；批准节点展示自动授权、人工批准或拒绝。
- 绿色：模型响应和已批准状态；红色：失败或拒绝，停止操作单独标记。

自动命名和后台记忆提取的模型请求也会记录。轨迹不包含鉴权请求头，随对话保存在本地历史中；新对话显示独立轨迹，旧对话迟到的后台事件不会混入新对话。

- 点击“新对话”或按 `⌘/Ctrl+N` 保存当前对话并开始新任务。
- 发送首条消息后，后台使用当前模型为对话自动命名；只调用一次，生成后更新侧栏、顶部和窗口标题。等待或失败时使用首条消息的简短名称，不影响正文回复；新对话会重新生成。
- 点击“新对话”右侧的 `▾` 选择其他目录并新建对话；取消选择会保留当前对话。切换后同步更新工作区、提示词和工具执行目录，清空上一段对话的临时授权。
- `⌘/Ctrl+,` 打开设置；生成期间按 `Esc` 停止。
- 侧栏可收起；底部“设置”为统一配置入口，模型、Skills、MCP、验证命令在设置窗口内分类管理。

输入框下方可选择执行批准策略，作用于当前窗口（包括新对话）。桌面版默认“帮我批准”，CLI 默认“请求批准”；生成期间不可切换：

| 策略 | 行为 |
|------|------|
| 请求批准 | 只读工具和可识别的只读命令自动执行；文件修改、构建测试及敏感操作请求确认 |
| 帮我批准（桌面默认） | 自动批准项目修改、项目脚本、文件复制移动、构建测试、依赖安装、Git 暂存/拉取和临时文件操作；删除、全局安装、发布推送、系统修改及未识别命令仍需确认 |
| 完全授权 | 自动批准所有原本需确认的操作，包括系统命令；现有文件访问限制和停止功能仍生效 |

执行权限分为三级：只读查询、项目操作、敏感或未识别操作。确认框展示当前操作的级别。
可识别的只读命令包括 `pwd`、`ls`、`cat`、`head`、`tail`、`wc`、`grep`、`rg`、无执行或写入选项的 `find`、`sed -n '1,80p'` 和 Git 查询；
项目操作包括 Maven（含 `-pl/-am/-D/-f` 等常用参数）、Gradle、`npm/pnpm/yarn` 的构建测试及项目依赖安装、Python 测试、项目内 Python/Bash/Node 文件脚本、`mkdir/touch/tee`、普通 `cp/mv` 及 Git `add/fetch/pull/switch`（强制操作除外）。
支持可识别命令之间的 `&&`、分号、换行和管道；允许项目内或临时目录的输入输出重定向、追加日志、`2>&1` 和 `/dev/null`。命令替换、内联脚本或其他未知 shell 语法仍请求确认。
临时文件指显式绝对路径下的 `/tmp` 或系统临时目录；普通文件工具仍遵循工作区限制。构建、测试、依赖安装和项目脚本会执行代码，“帮我批准”表示允许这些代码执行。
分级使用本地规则，不额外调用模型。CLI 默认使用“请求批准”策略。

桌面批准弹窗可勾选 **“本会话类似操作不再申请”**，再点击“允许执行”。弹窗展示实际记忆范围：

- 文件修改：同一目录的写入和编辑，不含子目录。
- 已识别的常规构建：同类工具的项目操作，依赖安装与前端构建分开记忆。
- Python / Bash / Node 文件脚本：同一解释器与脚本路径，允许参数变化。
- 敏感命令、复杂 shell 及其他操作：完整命令或完整操作参数匹配。

默认不勾选；拒绝、关闭或停止不会产生授权。授权仅存于内存，点击“新对话”或关闭窗口后失效，不写入全局设置。

目前为单窗口、单个活动会话。斜杠命令仍由 CLI 执行。通过左侧「工作区 → 切换」选择其他项目。

### 历史对话

- 侧栏按今天、近 7 天、更早分组列出历史对话；新建、切换目录和重启均保留已有记录，未发送消息的空白会话不单独保存。
- 点击历史记录可恢复名称、工作目录、消息上下文、最终回复和执行轨迹，并继续原来的对话；当前模型服务支持时恢复原模型与思考深度，否则沿用当前设置并提示。
- 切换历史时同步恢复侧栏工作区、提示词和工具执行目录。原历史目录不可访问，或旧版记录未保存目录时，选择一次该对话的工作区后记住；取消选择保留当前对话。临时执行授权不会恢复。
- 每轮结束、切换及退出时保存，模型生成的名称和后台轨迹变化会自动补存。文件位于 `~/.codly/conversations/`，使用原子替换，支持的平台上权限为 `600`。
- 自动兼容 `~/.codly/memory/session/` 中旧版 JSON Lines 消息。原记录保留；继续旧记录时只追加新消息，不重复写入已有消息。
- 缺少模型配置时也能浏览历史，补齐设置后可继续聊天。

### 桌面设置

- **模型**：编辑 Qwen、DeepSeek 和 OpenAI 兼容网关的密钥、地址、默认模型、可选模型与思考参数，
  以及联网搜索的 `iqsApiKey`。API Key 默认隐藏显示。保存后切换当前会话的模型客户端，保留聊天记录。
- **Skills**：始终扫描 `~/.codly/skills/`，可添加额外绝对路径（支持 `~/`）、刷新扫描、
  预览内容并勾选默认激活项。同名 Skill 优先使用默认目录中的定义。
  默认激活设置在当前桌面会话立即应用，CLI 和桌面下次启动也会读取。
- **MCP**：支持 HTTP / Streamable HTTP 的初始化、工具发现和调用，自定义 `headers`（含 Bearer 鉴权），兼容 JSON 与 SSE 响应、分页和会话头。MCP 页直接粘贴服务器名称映射（不需要外层 `mcpServers`），点击“测试连接”查看连接结果及工具数量，再保存应用。
  对话首次请求时按需连接，工具使用独立命名空间，保留完整参数 Schema。只读标注的工具自动执行，其他工具沿用当前批准策略；“完全授权”自动批准调用。调用参数与结果进入轨迹，鉴权请求头不进入模型上下文和轨迹。
  连接失败只影响对应服务器；修改设置后可重新连接。支持取消与超时，失败不会自动重放工具操作。当前只支持文本/结构化结果，图片和音频二进制会省略；stdio 和旧版 HTTP+SSE 传输配置可保留，但不会启动或连接。

新增配置示例（与原有模型字段一起放在 `~/.codly/settings.json` 中）：

```json
{
  "skills": {
    "directories": ["~/my-skills"],
    "enabled": ["my-skill"]
  },
  "mcpServers": {
    "local-example": {
      "command": "my-mcp-server",
      "args": [],
      "env": {},
      "disabled": true
    },
    "ares-mcp": {
      "url": "https://xxx/api/mcp",
      "type": "http",
      "headers": {"Authorization": "Bearer YOUR_TOKEN"}
    }
  }
}
```

设置保存保留未识别字段，采用临时文件替换；若文件在打开设置后被外部修改，会拒绝覆盖并提示重新打开。


入口与核心的分层：

```text
CodlyMain（JLine + 斜杠命令） ──┐
                               ├── ChatSession → SessionManager / LlmProvider / 工具
DesktopMain（Swing） ──────────┘
```

`core/ConversationContext` 不持有终端；通过确认回调和每轮 `CancellationToken`
承接入口差异。`CommandContext` 仅为 CLI 增加 JLine 适配。

## 使用方式

启动后直接输入自然语言即可：
```text
> 帮我搜索当前目录下所有 .java 文件
> 读取 Example.java
> 把 README 追加一行“测试内容”
```

底部一行显示当前目录名、模型和批准策略。执行时显示当前阶段，有计划时显示步骤进度。成功的工具调用按轮汇总为一行，审批、失败、后台任务和文件变更单独显示。

- `/context` 查看工作区完整路径、会话 ID、模型、思考深度、上一轮耗时和用量。
- `/plan` 查看步骤和执行预算。用 `/trace` 查看轨迹，`/trace <序号>` 查看完整详情。

CLI 与桌面共用 `~/.codly/conversations/` 中的对话归档。每轮结束、新建、切换和正常退出时保存；历史恢复会同步切换工作目录、模型、思考深度及上下文。批准策略沿用当前 CLI 设置，临时授权不随历史恢复。

```bash
codly resume            # 搜索、选择历史对话（支持序号、ID 和关键词）
codly resume <ID>       # 恢复指定对话，可使用唯一 ID 前缀
codly --continue        # 继续当前工作区最近的历史
```

历史列表每页最多 8 条，输入 `[` 或 `]` 后回车翻页。序号按当前搜索结果连续排列，关键词搜索覆盖全部历史。

旧记录没有保存工作区，或原目录不可访问时，需要输入该对话的目录进行绑定；目录可包含空格。回车取消会保留当前对话，绑定后再次恢复无需重复选择。

## CLI 命令

```text
/help                   查看常用命令
/help all               查看完整命令列表
/clear                  清空对话历史
/compact                压缩对话历史，保留总结
/resume [ID]            选择或恢复历史对话
/permissions            交互选择批准策略
/permissions ask        请求批准（CLI 默认）
/permissions assisted   帮我批准
/permissions full       完全授权
/plan <目标>            生成只读计划
/plan                   查看步骤、预算和实际工具结果
/continue [步骤序号]    确认计划或从指定步骤继续
/plan --end             结束计划并清除排队要求，保留对话和文件
/trace                  按时间列出当前对话轨迹
/trace <序号>           查看某条轨迹的完整提示词、命令及结果
/trace all              查看全部轨迹详情
/diff                   查看会话文件差异和验证摘要
/diff --turn 2 "a b.js" 查看第 2 轮指定文件的差异
/undo                   撤销最后一轮的文件变更
/undo --turn 2 src/a.js 撤销第 2 轮对指定文件的修改
/rewind 2 [文件]        将文件恢复到第 2 轮结束时，保留对话
/context                查看上下文估算、剩余预算和 AGENTS.md 作用域
/mcp [status|reconnect] 查看 MCP 状态、工具数量，或从最新配置重新连接
/tasks                  列出本进程任务及可读取的历史任务
/tasks status <ID>      查看任务状态
/tasks output <ID> [offset]  分页读取日志（offset 为字节位置）
/tasks stop <ID>        停止本进程管理的任务
/editor                 用外部编辑器编辑长提示词，返回后确认发送
/draft                  恢复当前项目最近草稿
/provider [服务商]       查看或临时切换 qwen、deepseek、openai-compatible
/model [--refresh]      列出并切换模型，可从兼容网关刷新列表
/memory                 查看长期记忆
/memory clear           清空所有长期记忆
/memory delete <key>    删除指定长期记忆条目
/gen-skill              根据最近的对话自动生成一个 skill
/skill                  交互式选择并激活 skill（↑↓ 选择，Enter 确认）
/skill-<name>           直接激活指定 skill
/sysinfo                显示当前系统与项目环境信息
/sysinfo refresh        强制重新采集系统信息
/quit                   退出程序
/exit                   退出程序
```

### CLI 文件审查与恢复

`/diff` 和 `/undo` 的 `--turn` 与文件参数均可省略。轮次从 1 开始。路径相对于会话工作区，包含空格时加引号。文件筛选只影响差异，检查结果仍按轮次或整个会话列出。历史验证记录重新打开后标记为过期。

文件审批时可预览补丁。CLI 与桌面共用文件检查点，覆盖成功的 `write_file` 和 `edit_file` 写入。Bash、MCP 和外部编辑不纳入撤销范围。恢复历史时仅在原工作区加载检查点。

`/undo` 和 `/rewind` 先列出待恢复或删除的文件，即使完全授权也需输入 `y` 或 `yes`。直接回车取消。后续轮次改过同一文件时，先撤销后续修改或使用 `/rewind`。快照缺失、写入不连续或文件与记录不符时跳过该文件。恢复不改写对话和 Git 暂存区。

终端快捷键：
- 运行中 `Ctrl+C` 取消当前请求或工具，保留会话并返回输入区。
- 输入时 `Ctrl+C` 清空草稿；空输入时按两次 `Ctrl+C`（2 秒内）退出。`Ctrl+D` 或 `/quit` 也可退出。
- `Enter` 发送；`Ctrl+J` 或 `Alt+Enter` 换行。支持的终端中 `Shift+Enter` 也可换行；终端若把它编码为普通 Enter，请使用 `Ctrl+J`。
- 多行粘贴使用 bracketed paste，代码保持在同一输入中，按 Enter 后发送。
- `↑↓` 浏览当前项目输入历史，`Ctrl+R` 反向搜索历史。
- `Ctrl+X Ctrl+E` 调用 `$VISUAL` / `$EDITOR`（默认 `vi`），`Ctrl+X Ctrl+R` 恢复草稿；编辑返回后按 Enter 发送。
- `Ctrl+U` 清空当前输入行。

需要批准时，终端会显示「等待批准」、操作详情和可记忆范围。看到 `批准？[y/a/N] >` 后，输入 `y` 仅允许本次操作，输入 `a` 允许本会话内同类操作，输入 `n` 或直接回车拒绝。按 `Ctrl+C` 取消当前轮次。新对话会清空临时授权。

## 规划与续跑

桌面端在输入框填写目标，点击输入区「生成计划」，自动展开「任务」。CLI 例如输入 `/plan 修复登录失败并补回归测试`。规划阶段只允许 `read_file`、`search_file` 和 `update_plan`，完全授权也不能在规划阶段写入。普通消息可继续调整。桌面点击「确认执行」或「继续执行」或 CLI 输入 `/continue` 后，按当前权限策略执行。

- 「任务」展示目标、模型通过 `update_plan` 维护的步骤、最近一次验证和最近 16 条执行摘要。可从面板查看验证日志或重新验证，完整调用内容见「轨迹」。步骤数不代表验证通过。
- 「重试步骤」和 `/continue 2` 让模型从第 2 步重新评估后继续，不会回滚文件。「结束计划」和 `/plan --end` 清除计划和待处理要求，保留对话、文件和后台进程。
- 执行中可直接在输入区填写文字后点击「追加要求」。在交互终端中，输入 `+只修改测试文件` 并按回车即可追加要求。CLI 在工具请求时检查已提交的行，把其他非空内容保留到下次输入，不用作批准答复。追加要求在下一次模型请求中生效。已经启动的命令不会被追溯取消。若本轮已经结束，使用「继续执行」处理待办要求。
- 停止或正常退出后，重新打开相同工作区的历史会话可以继续。CLI 用 `/resume <ID>` 恢复后输入 `/continue`。命令行参数 `--continue` 只选择当前目录最近的会话。恢复不会自动重放工具。
- 归档按文件锁和读取版本提交。另一窗口已更新同一会话时，旧版本保存会被拒绝。该保护只作用于会话归档，不锁定项目文件。
- 模型流需要正常的 `[DONE]` 结束标记。断流、错误帧、长度截断、重复调用 ID、参数 JSON 不完整会终止当前响应。此前已完成的写入保留，可从变更页或 `/diff` 查看。
- 同一批相邻的本地文件读取和文件名搜索最多并行 4 个，工具回复按原顺序返回。读缓存只在本轮使用，比较文件标识、大小和修改时间，遇到其他工具就清空。文件编辑和审批仍直接读取磁盘。
- `read_file` 可以通过 `startLine` 和 `endLine` 分段读取 16MB 以内的 UTF-8 文件，每次最多 1000 行、64KB。按行读取不会放宽编辑大小限制。
- 普通模型日志记录请求标识、用途、模型、耗时和可用的 Token 统计。完整请求、工具输出和文件快照仍可能保存在本机归档及任务日志中，分享前请检查敏感信息。

## 文件、项目规则与上下文

输入 `@` 加路径前缀后按 Tab 搜索补全；文件名包含空格时会自动转义，也可以手动使用引号：

```text
解释 @src/Main.java#20-80
比较 @"src/file name.java"#L2-L30 和 @README.md
```

发送时会列出已附加的文件。只允许当前工作区内的 UTF-8 普通文件，不跟随符号链接。
Git 项目遵循 Git 忽略规则（包括全局排除和 `.git/info/exclude`）；其他目录读取各层 `.gitignore`、`.codlyignore`。
单文件最多 64KB，附加内容总量最多 256KB；大文件在交互模式下先选择行范围，非交互模式需要直接指定范围，单次最多 2000 行。

共享核心会加载 `~/.codly/AGENTS.md` 全局规则、仓库根到当前工作区的祖先规则，以及工作区内各子目录的 `AGENTS.md`。
每条规则标明适用目录，子目录规则只作用于对应目录，更具体的规则在该目录优先。`/context` 查看加载路径和作用域；规则正文仍在文件中，实际请求可通过 `/trace` 查看。

`/context` 显示上下文估算值、容量、输入剩余及预留输出。估算包括系统提示词、文件、历史和工具定义，采用字符估算，不作为模型的实际 usage。
未配置容量时使用 32768 tokens；建议按服务实际限制配置模型容量：

```json
{
  "context": {
    "windowTokens": 32768,
    "models": {"your-model": 131072},
    "reserveTokens": 4096,
    "autoCompact": true,
    "keepRecentMessages": 4
  },
  "execution": {
    "timeoutSeconds": 120,
    "backgroundTimeoutSeconds": 86400,
    "maxRequests": 50,
    "maxToolCalls": 150,
    "maxTurnSeconds": 1800,
    "maxRepeatedBatches": 5,
    "maxTokens": 0,
    "outputLimit": 30000
  }
}
```

桌面端可在「设置 → 执行预算」修改上述单轮上限。请求次数与工具调用数分开统计。连续 3 次相同工具和参数失败会暂停，连续相同的工具批次超过 `maxRepeatedBatches` 也会暂停。`maxTokens` 默认为 0，表示不设上限。非零时按主任务返回的累计用量，在下一批工具执行前检查，缺少用量时暂停。单次请求仍可能超出设定值，辅助请求不计入这个上限。

接近容量时自动总结较早对话，保留近期消息和任务目标、决策与下一步；工具回合过长时保留结果摘要。
总结失败且仍在输入预算内会继续；超出预算会明确停止，避免发出过大的请求。
原始对话日志、轨迹和任务输出保留，压缩只改变提交给模型的上下文。

输入历史位于 `~/.codly/input-history/<工作区哈希>.history`，草稿位于 `~/.codly/drafts/<工作区哈希>.txt`，与完整对话归档分开。
切换历史对话时同步切换项目输入历史；Ctrl+C 清空的草稿可跨重启恢复。批准、目录绑定及行范围选择等辅助输入不写入提示词历史。

## 命令执行与后台任务

模型调用 Bash 可指定 `timeoutSeconds`（1..604800 秒）、`background: true`，或 `yieldSeconds` 等待一段时间后返回仍在运行的任务 ID。
前台持续输出通过当前状态和轨迹更新；结果返回尾部摘要，截断时明确给出完整日志路径。

```text
/tasks
/tasks status <ID>
/tasks output <ID> 0
/tasks output <ID> <上次返回的 nextOffset>
/tasks stop <ID>
```

日志按字节分页，返回 `nextOffset`、`hasMore` 和状态。完整输出与任务元数据位于 `~/.codly/tasks/`，支持的平台上文件权限为 `600`。
前台取消会终止进程及子进程；已转后台的任务可继续跨轮次运行。
所有托管任务（构建、服务等）均属于当前 Codly 进程：正常退出停止仍在运行的任务并保留日志，不作为独立守护服务。
重启可查看历史日志，不接管其他活跃进程的任务；异常退出遗留的运行记录标为 `INTERRUPTED`。不要让命令自行 daemonize 或脱离进程管理。

`/mcp` 展示连接状态、工具数量和失败原因；修改 `settings.json` 的 `mcpServers` 后执行 `/mcp reconnect`，读取最新配置并替换旧连接和工具。鉴权头值经过脱敏，不进入状态和轨迹。

## 非交互与自动化

```bash
codly "检查当前项目"                     # 交互模式先执行该提示词
codly -p '解释 @src/Main.java#1-60'       # 单次执行后退出
cat build.log | codly -p '分析构建失败原因'
printf '检查当前项目' | codly --output-format json
codly -p '运行测试' --cwd '/path/with spaces' --model your-model \
  --thinking high --permissions assisted --output-format jsonl
codly --continue -p '继续未完成的任务'
codly resume <ID> -p '继续任务'
```

`--thinking` 接受 `off/low/high/max`，`--permissions`（别名 `--approval`）接受 `ask/assisted/full`。
显式参数覆盖恢复记录中的模型及思考深度。不接入终端时自动使用非交互模式，可通过位置提示词、`-p/--prompt` 或 stdin 提供内容；stdin 与 `-p` 同时存在时作为补充输入。

`--output-format` 支持 `text`（只输出最终回答）、`json`（单个结果对象）、`jsonl`（事件流，别名 `stream-json`）。
JSON 结果包含 `ok`、`exitCode`、`response`、会话与工作区、usage 和耗时；JSONL 包含 `init/message/thinking/tool_use/tool_output/tool_result/error/result` 等事件，最后的 `result` 是最终结果。思考事件仅包含状态。

已执行的本轮任务在 JSON 和 JSONL 最终结果中提供以下字段。

- `task` 包含任务阶段、步骤和完成数。`tools` 分别统计已返回、未成功、已转后台的调用。
- `verification` 区分 `NOT_RUN`、`INCOMPLETE`、`RUNNING`、`STALE`、`FAILED`、`PASSED`。`unrunChecks` 列出已配置但本轮没有执行记录的命令。
- `changes` 列出文件路径、增删行数和 `counted`。为 false 时行数未知。最终结果不附带补丁正文。
- `checks` 按执行顺序列出匹配 `execution.checkCommands` 的检查，包含命令、状态、文件版本、过期标记、退出码、耗时和日志路径。空数组表示本轮没有记录到检查。
- `ok` 和顶层 `exitCode` 表示 CLI 执行结果。判断某项检查是否通过，需要找到该命令最后一次记录，确认 `state=COMPLETED`、`exitCode=0` 且 `stale=false`。
stdout 只写所选格式，诊断写 stderr；非交互模式不弹批准提示，未获当前策略批准的操作返回拒绝状态。正常退出停止后台任务，JSON 结果中提供停止数量。

| 退出码 | 含义 |
| --- | --- |
| 0 | 完成 |
| 1 | 配置、网络或执行失败 |
| 2 | 参数、输入或文件引用无效 |
| 3 | 操作未获批准 |
| 4 | 达到上下文或本轮工具调用限制 |
| 130 | 用户取消 |

斜杠命令支持引号和反斜杠转义，例如 `/memory delete "key with spaces"`；不完整引号和多余参数会给出错误，不执行 shell 展开。

## 内置工具能力

| 工具 | 说明 |
|------|------|
| `read_file` | 读取文件内容（限工作目录，最大 64KB） |
| `write_file` | 写入文件内容（支持覆盖和追加，最大 256KB） |
| `edit_file` | 对文件进行局部替换，避免覆盖整个文件 |
| `search_file` | 按 glob 模式在工作目录内搜索文件 |
| `Grep` | 在文件中搜索文本/正则内容 |
| `list_directory` | 列出目录内容 |
| `Bash` | 按权限策略执行命令；前台默认 120 秒，可配置超时、后台执行与等待后转后台；完整输出写日志 |
| `task_status` / `task_output` / `task_stop` | 查询当前工作区任务、分页读取输出、停止任务 |
| `system_info` | 读取系统和运行环境信息 |
| `web_search` | 通过通义搜索 API 搜索互联网内容 |

## 安全边界与注意事项

- 文件读写/搜索限制在程序启动目录内。
- `exec_bash` 会执行系统命令，请谨慎使用。
- API Key 存储在 `~/.codly/settings.json` 中，请勿提交到代码仓库。
- 建议将 `~/.codly/settings.json` 添加到 `.gitignore`。

## 许可证

Copyright 2026 chapaof.com. All rights reserved.
