# Android 手机 Agent 框架调研笔记：droidrun / mobile-use

> 调研日期：2026-12-06。源码取各自仓库默认分支 `main` 的浅克隆；仓库元数据（star、许可证、最近 push、issue 数）来自 GitHub REST API。
> 口径：表格里的工具名、参数名、默认值均来自**源码定义**；「文档/论文宣传能力」单独标注，不与源码混同。源码中查不到的项写「未验证」，不臆造参数。
> 对照对象：我方是 App 内置 Android Agent，网页侧 15 个纯 JSON function calling 工具、单步串行 ReAct；原生侧已有 dump（带序号树）、tap、click、input、swipe、key、shot、apps/open/url、clipboard、notifs、toast；缺长按/双击/拖拽/多步手势、滚动到元素、等待元素、页面变化检测、索引稳定性、任务中断续跑、多角色。

---

## 1. droidrun（`droidrun/droidrun` → `droidrun/mobilerun`）

### (a) 仓库信息

| 项 | 内容 |
| --- | --- |
| 仓库 URL | 原始链接 https://github.com/droidrun/droidrun 现 301 跳转到 https://github.com/droidrun/mobilerun |
| 一句话定位 | LLM-agnostic 的自然语言控制 Android / iOS 设备的开源移动 Agent 框架（README：「Automate your mobile devices with natural language commands - an LLM agnostic mobile Agent」） |
| 许可证 | MIT（GitHub API `license.spdx_id`；仓库根 `LICENSE`） |
| 活跃度 | 10,195 stars；创建于 2025-04-12；最近 push 2026-12-04；open issues 36；未归档（GitHub API，2026-12-06） |
| LLM provider | README 宣传：OpenAI、Anthropic、Gemini、xAI、Ollama、DeepSeek、OpenRouter 及 OpenAI 兼容模型（https://github.com/droidrun/mobilerun/blob/main/README.md ）；代码 provider 注册表（`agent/providers/registry.py`）可见 GoogleGenAI / OpenAIResponses / XAI / Anthropic / ZAI / MiniMax 等族，另支持 OAuth 与自定义 OpenAI 兼容端点 |
| 宣传指标（文档，未在本次源码复核） | 官方博客 2025-06-26：AndroidWorld 116 任务 63.0%，基线模型 Gemini 2.5 Pro（https://www.droidrun.ai/blog/how-we-achieved-state-of-the-art-android-world-benchmark-results/ ）；官网另称 91.4%（https://droidrun.ai/ ，本次未验证） |

源码入口：工具注册表 `mobilerun/agent/utils/signatures.py`；动作实现 `mobilerun/agent/utils/actions.py`。

### (b) 工具清单（源码注册表）

> 注册表构建函数 `build_tool_registry(...)`，来源：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/utils/signatures.py
> 返回统一归一为 `ActionResult(success: bool, summary: str)`；下表「返回内容」列的文案来自 `actions.py` 实现。

| 工具名 | 参数（类型 / 默认值） | 语义 | 返回内容 |
| --- | --- | --- | --- |
| `click` | `index`: number，必填 | 按无障碍树索引点击元素；先按索引取坐标再 `driver.tap` | 成功：`Clicked on Text: '<text>' \| Class: <cls> \| Type: <type> [\| Contains text: ...] \| Coordinates: (x, y)`；失败：`Failed to click element at index {index}: {e}` |
| `long_press` | `index`: number，必填 | 长按索引元素；内部用同一点位 `swipe(x,y,x,y,1000ms)` 实现 | 成功：`Long pressed element at index {index} at (x, y)`；失败：`Failed to long press element at index {index}: {e}` |
| `click_at` | `x`: number，必填；`y`: number，必填 | 按坐标点击；坐标空间随模式切换（设备状态 bounds / 截图像素 / 归一化 0–1000） | 成功：`Tapped at (x, y)`；失败：`Failed to tap at ({x}, {y}): {错误描述}` |
| `click_area` | `x1`, `y1`, `x2`, `y2`: number，必填 | 点矩形区域中心（`cx=(x1+x2)//2, cy=(y1+y2)//2`） | 成功：`Tapped center of area at (cx, cy)`；失败：`Failed to tap area center: ...` |
| `long_press_at` | `x`: number，必填；`y`: number，必填 | 坐标长按（1000ms，同点 swipe） | 成功：`Long pressed at (x, y)`；失败：`Failed to long press at ({x}, {y}): ...` |
| `type` | `text`: string，必填；`index`: number，可选，默认 `None`；`clear`: boolean，可选，默认 `False` | 必要时先点按索引元素聚焦，再输入；默认**追加**到已有内容，`clear=True` 先清空；无索引时直接向当前聚焦框输入 | 成功：`Text typed successfully (clear={clear})`；失败：`Failed to type text: ...` |
| `type_text` | `text`: string，必填；`clear`: boolean，可选，默认 `False` | 向**当前已聚焦**输入框直接输入，不做点按聚焦 | 成功：`Text typed successfully (clear={clear})`；失败：`Failed to type text: input failed` / `Failed to type text: ...` |
| `system_button` | `button`: string，必填 | 系统按键；签名注释里的默认按键集合为 `{back, home, enter}`；实际集合由驱动 `driver.supported_buttons` 给出（驱动在外部包 `mobilerun_core_local`，完整按键集合**未验证**） | 成功：`Pressed {BUTTON} button`；失败：`Failed to press {button} button: ...` |
| `swipe` | `coordinate`: list（必填，`[x, y]`）；`coordinate2`: list（必填，`[x, y]`）；`duration`: number，可选，默认 `1.0`（秒） | 从起点滑到终点；内部 `duration_ms = duration * 1000`；参数校验：两个坐标都必须是长度 2 的 list | 成功：`Swiped from (...) to (...)`；失败：`Failed: coordinate must be a list of 2 integers, got: ...` / `Failed to swipe: ...` |
| `wait` | `duration`: number，可选，默认 `1.0`（秒） | 等待指定时长，用于动画/页面加载 | 成功：`Waited for {duration} seconds` |
| `open_app` | Android：`text`: string，必填（按名称/描述，内部 `AppStarter` 工作流 + LLM 解析）；iOS：`bundle_id`: string；exact 启动模式：`app_id`: string（包名 / bundle 精确启动） | 启动应用；按名启动失败提示「也许应用标识不对，可用滑动和搜索找」 | 成功：启动结果字符串；失败：`Failed to open app '{id}': ...` / `Failed: app_opener_llm not configured.` |
| `complete` | `success`: boolean，必填；`message`: string，必填 | 标记任务完成；内部函数同时兼容旧参数名 `reason` | 返回 `shared_state.answer`；完成态由 `shared_state.complete(success, reason, message)` 落库 |
| `type_secret`（条件注册） | `secret_id`: string，必填；`index`: number，必填 | 从凭据库注入密文到输入框；模型只见 `secret_id`，不见明文；仅在配置了 credential_manager 且存在密钥时注册 | 成功：`Successfully typed secret '{secret_id}' into element {index}`；失败：`Failed to type secret '{secret_id}': not found. Available: [...]` |

**源码中不存在的模型可调用工具（与任务猜测清单的差异，已核实）：**

- 没有 `drag`（拖拽）、双击、`list_packages`、`take_screenshot`、`get_state`、`remember` 这类注册工具。
- `get_state` 是内部 `StateProvider` 方法（拉取界面快照），不对模型暴露。
- 记忆不是 function-calling 工具：XML 协议里用 `<add_memory>` 元素旁路写入 `shared_state`（`fast_agent.py` 的 `extract_add_memory`）。
- 自定义工具 / MCP 工具可由用户后续注册进同一注册表（`droid_agent.py` 的 `register_from_dict`）。

### (c) 界面观测形态

- **采集通道**：Android 走 `driver.get_ui_tree()` 取无障碍树；后端支持 ADB 或设备内 Portal APK（README 平台表；恢复逻辑见 `provider.py`）。节点字段含 `boundsInScreen / text / contentDescription / resourceId / className / isCheckable / isChecked / children / drawingOrder / windowId / isVisibleToUser / isClickable / isLongClickable`。
- **树过滤**：`ConciseFilter` 剔除越出屏幕的节点、小于 `min_element_size`（默认 5px）的节点。
- **索引化**：`IndexedFormatter` 递归扁平化并从 1 起分配 `index`；文本回退链 `text → contentDescription → resourceId → className`。对外 schema：
  `index. className: resourceId; checkedState, text - bounds(x1,y1,x2,y2)`
  来源：https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/formatters/indexed_formatter.py
- **坐标空间**：三种模式——设备像素 bounds；截图像素；归一化 0–1000（`use_normalized_coordinates`）。模型看到的截图尺寸与声明坐标空间有「坐标契约」对齐，避免不同模型把截图缩放进不同空间。
- **截图**：vision 模式随消息附带；默认最长边 `MODEL_SCREENSHOT_MAX_SIDE = 2048`；可叠加 10×10 标注网格（`model_screenshot_grid`，默认开）。
- **观测文本头部**：`Current Phone State`（当前 App / 包名、键盘可见性、聚焦元素）+ `Current Clickable UI elements` 列表。
- **落点避障**：`UIState.get_element_coords` 先取 bounds 中心；若被同窗口、更高 `drawingOrder` 的可点击兄弟遮挡（记录在 `tapBlockers`），`find_uncovered_point` 找未覆盖点；找不到报 `No clear tap point for element ...`。
  来源：https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/ui/state.py

**观测示例（按源码 schema 构造，非真实设备快照；仓库测试与文档中未附现成抓取样本）：**

```
**Current Phone State:**
• **App:** Gmail (com.google.android.gm)
• **Keyboard:** Hidden
• **Focused Element:** ''

Current Clickable UI elements (normalized [0-1000]):
'index. className: resourceId; checkedState, text - bounds(x1,y1,x2,y2)':
1. TextView: "com.google.android.gm:id/subject", "Inbox" - (120,80,960,140)
2. ImageButton: "com.google.android.gm:id/refresh" - (900,80,980,160)
```

### (d) 循环 / 架构

源码：`mobilerun/agent/droid/droid_agent.py`、`agent/fast_agent/fast_agent.py`、`agent/manager/manager_agent.py`、`agent/executor/executor_agent.py`。

两种运行模式（`droid_agent.py` 模块注释）：

1. **direct 模式（`reasoning=False`，默认）—— FastAgent 单循环 ReAct**
   - 每步：一次 LLM 调用 → 解析工具调用（原生 function calling，或 `<function_calls>` XML 文本协议；`tool_calling=auto`）→ 顺序执行工具 → 结果回灌消息历史。
   - 支持一轮解析出多个工具调用，按顺序执行；首个失败后跳过后续调用并标注「未执行」。
2. **reasoning 模式（`reasoning=True`）—— Manager + Executor 两层**
   - **ManagerAgent**：分析当前状态与动作历史，生成带子目标的计划，跟踪进度，决定完成或重规划；另有无状态变体 `StatelessManagerAgent`。
   - **ExecutorAgent**：单轮执行器——拿到 Manager 给的子目标，读当前 UI 状态 + 计划 + 最近 5 条动作历史，一次 LLM 调用选一个动作，经注册表执行；对 Executor 隐藏流控工具 `complete`（`_EXCLUDE_TOOLS = {"complete"}`）。

**模型调用次数**：direct 模式 1 次/步；reasoning 模式一轮 ≈ Manager 1 次 + Executor 1 次（Executor 单工具）。

**步数上限**：`config.agent.max_steps`，默认 **15**（`config_manager.py` 的 `AgentConfig`）。
来源：https://github.com/droidrun/mobilerun/blob/main/mobilerun/config_manager/config_manager.py

**终止条件**：模型调用 `complete(success, message)`；达到 `max_steps`（reason=`max_steps_reached`）；连续 malformed 工具调用达上限。另有流控：外部用户消息未消费完时 Manager 不能收尾，回环 Manager。

### (e) 稳定性

- **索引优先、坐标兜底**：`click`/`long_press` 走索引；坐标工具作为兜底。坐标入参在动作层有多重校验：截图边界、归一化 0–1000 范围、模型空间尺寸、坐标契约是否激活；越界直接抛 `ValueError` 回灌模型重试（`actions.py` 的 `_validate_*` 系列）。
- **界面读取重试**：`fetch_state_with_retry`，最多 **7 次**；退避延迟 `[1, 2, 3, 5, 8, 10]` 秒（累计约 29s）；第 5 次失败后触发**一次** recovery：重启 Portal 无障碍服务 / TCP 服务 / 键盘并刷新鉴权 token；超时类错误最多 2 次尝试；`DeviceDisconnectedError` 立即上抛不重试。
  来源：https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/ui/provider.py
- **LLM 调用重试**：`acall_with_retries`，`retries=3`，单次 `timeout=500s`，线性退避 `delay * attempt`（基础 delay 1.0s）；永久型 HTTP 4xx（不在可重试码 408/409/425/429）直接抛出；空响应 / 安全拦截 / 输出截断分别归类。
  来源：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/utils/inference.py
- **工具协议容错**：malformed 工具调用标记连续 **3 次**（`_MALFORMED_TOOL_CALL_LIMIT = 3`）后终止，防止无限重试循环；每次纠正提示不回显模型的错误输出。
- **动作后同步**：`after_sleep_action` 默认 1.0s；`wait_for_stable_ui` 默认 0.3s。
- **失败恢复**：reasoning 模式下，连续 `err_to_manager_thresh = 2` 次动作失败置 `error_flag_plan=True`，回 Manager 重规划；成功后标志复位。direct 模式失败结果作为 ToolResult 回灌，由模型自行决策。
- **异常页面（弹窗 / 登录 / 权限）**：源码未见专门的弹窗识别、自动授权节点；依赖模型在树与截图中自行处理。**人工接管 / 中断后续跑**：源码中未验证到对应接口。
- **未知工具 / 参数错误**：注册表 `execute` 对未知工具返回 `Unknown tool: {name}. Available: [...]`；`TypeError`（参数不对）与通用异常分别归一为 `ActionResult(success=False)`。

### (f) 可借鉴点（给 15 工具、纯 JSON function calling、单步串行 ReAct 的内置 Agent）

1. **索引优先 + 坐标兜底双轨**：树节点带稳定序号，点击默认走索引；坐标工具仅在树缺元素时启用，并在原生侧做边界 / 归一化校验，把越界错误结构化回灌，而不是直接崩。
2. **动作结果结构化回灌**：每个工具返回 `success + 人可读 summary`（点了什么文本 / 类名 / 坐标）；失败时带上已尝试路径与原因，方便下一轮纠正。
3. **失败即断链**：一轮多个工具调用时，首个失败后跳过后续调用并标注「未执行」，不假设前一步成功。
4. **状态读取层自带退避 + 一次恢复**：界面 dump 失败按固定间隔重试，N 次后重启一次无障碍服务再试；连接断开与超时区别对待。
5. **协议容错上限 + 步数硬顶**：malformed 输出连续 N 次就终止报错；`max_steps` 兜底，避免跑飞。
6. **记忆走旁路而不是占工具位**：droidrun 用 XML `<add_memory>` 旁路存记忆；我们纯 JSON function calling 场景可落地一个轻量 `save_memory` 工具或 scratchpad 键值表（可参考下面 mobile-use 的 note 三件套）。

---

## 2. mobile-use（`minitap-ai/mobile-use`）

### (a) 仓库信息

| 项 | 内容 |
| --- | --- |
| 仓库 URL | https://github.com/minitap-ai/mobile-use |
| 一句话定位 | 基于 LangGraph 的多智能体系统，用自然语言操控真实 Android / iOS 应用，并可从应用抽取结构化数据（README：「AI agents can now use real Android and iOS apps, just like a human.」） |
| 许可证 | Apache-2.0（GitHub API；仓库根 `LICENSE`） |
| 活跃度 | 3,441 stars；创建于 2025-08-16；最近 push 2026-11-15；open issues 10；未归档（GitHub API，2026-12-06） |
| LLM provider | 代码 `services/llm.py` 注册：anthropic、openai、google（Gemini）、vertexai、openrouter、xai（Grok）、azure、minimax、minitap 托管；README 宣传 OpenAI、Google、xAI、OpenRouter、MiniMax 等，并可用 `OPENAI_BASE_URL` 接本地 / 任意 OpenAI 兼容端点。每个 agent 可配主模型 + fallback 模型 |
| 宣传指标（文档 / 论文） | README：首个在 AndroidWorld 完成 100% 的 agent 框架；论文 arXiv:2602.07787（NeurIPS 2026 Agents in the Wild）：held-out 三种子任务 pass@3 100.0%（95% CI 96.8–100.0）、pass^3 94.0%、均值 98.0%；消融：去掉任务分解 -26.1 分，机制合计 +11.7 分，仅决策 agent 需要前沿模型。https://arxiv.org/abs/2602.07787 |

源码入口：工具注册表 `minitap/mobile_use/tools/index.py`；定位器类型 `tools/types.py`。

### (b) 工具清单（源码注册表）

> 每个工具签名都带 `agent_thought: str`（模型本轮思考，LangGraph 注入约定，不计入业务参数）与注入的 `tool_call_id / state`。
> **定位器类型 `Target`**（`tools/types.py`）：`resource_id: str | None`；`resource_id_index: int | None`（同 resource-id 序号，缺省 0）；`text: str | None`；`text_index: int | None`（缺省 0）；`bounds: ElementBounds | None`，其中 `ElementBounds { x: int, y: int, width: int, height: int }`，`get_center()` 取矩形中心。
> 来源：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/tools/types.py

| 工具名 | 参数（类型 / 默认值） | 语义 | 返回内容 |
| --- | --- | --- | --- |
| `back` | 无业务参数 | 返回上一屏（仅 Android，源码注释） | 成功：`Navigated to the previous screen.`；失败：`Failed to navigate to the previous screen.` |
| `open_link` | `url`: string，必填 | 打开 deep link / URL | 成功：`Link {url} opened successfully.`；失败：`Failed to open link.` |
| `tap` | `target`: Target，必填 | 点击元素；选择器回退顺序 **bounds（坐标）→ resource_id → text**；逐级尝试并记录全部失败 | 成功：`Tap on element with {selector} was successful.`；失败：`Failed to tap on element. Attempts: {每级选择器: 错误}`；`ToolMessage.status` 为 success/error，失败附加 `attempts` 明细 |
| `long_press_on` | `target`: Target，必填；`duration_ms`: int，默认 `1000` | 长按元素；选择器回退同 `tap`；时长建议：500–800ms 快速长按 / 1000ms 标准 / 1500–2000ms 扩展 / 2500ms+ 超长 | 成功：`Long press on element with {selector} was successful.`；失败：`Failed to long press on element. Last attempt was with {selector}.` |
| `swipe_coordinates` | `start_x`, `start_y`, `end_x`, `end_y`: int（像素）；`duration`: int（ms，默认 `400`，范围 1–10000） | 像素坐标滑动 | 成功：`Swipe is successful.`；失败：`Failed to swipe.`，附加 `error` |
| `swipe_percentages` | `start_x_percent`, `start_y_percent`, `end_x_percent`, `end_y_percent`: int（0–100）；`duration`: int（ms，默认 `400`，1–10000） | 百分比坐标滑动 | 同上 |
| `focus_and_input_text` | `text`: string，必填；`target`: Target，必填 | 先聚焦目标输入框（必要时点按；有 bounds 时点末尾把光标移到末尾），再输入文本；**输入后重新拉层级回读该输入框当前文本**作为校验 | 成功（resource-id 聚焦）：`Typed '{text}'\nHere is the whole content of input with id '{id}': '{回读文本}'`；失败：`Failed to input text '{text}'. Reason: {error}`；聚焦失败：`Failed to focus the text input element before typing.` |
| `erase_one_char` | 无业务参数 | 退格删除一个字符（等同单次 backspace） | 成功：`Erased one character successfully.`；失败：`Failed to erase one character.` |
| `focus_and_clear_text` | `target`: Target，必填 | 清空输入框；内部最多 `MAX_CLEAR_TRIES = 5` 轮，默认擦除 50 字符；刷新层级比对当前文本与 hint 判空 | 成功：`Text erased successfully. {n} characters were erased. New text in the input is '{final_text}'.`（本就为空时：`No text clearing was needed (the input was already empty).`）；失败：`Failed to erase text. {error}`；内部 `ClearTextResult` 含 `success / error_message / chars_erased / final_text` |
| `launch_app` | `app_name`: string，必填 | 按自然语言名找包：列全部包 → Hopper 工具 LLM 从包名列表里选包 → 启动；找不到包报 `Package not found.` | 成功：`App '{app_name}' launched successfully.`；失败：`Failed to launch app '{app_name}': {error}` |
| `stop_app` | `package_name`: string \| None，默认 `None` | 停止当前应用，或指定包名应用 | 成功：`App {package_name or 'current'} stopped successfully.`；失败：`Failed to stop app {package_name or 'current'}.` |
| `press_key` | `key`: Enum(`Enter` / `Home` / `Back`)，大小写不敏感归一化 | 按系统键：Home / Back / Enter | 成功：`Key {KEY} pressed successfully.`；失败：`Failed to press key {KEY}.` |
| `wait_for_delay` | `time_in_ms`: int，必填 | 等待毫秒；负值归 1000，上限 `MAX_DELAY_MS = 60000`（60s） | 成功：`Successfully waited for {delay} milliseconds.`；失败：`Failed to wait for delay.` |
| `save_note` | `key`: string，必填；`content`: string，必填 | 持久记忆便签，同 key 覆盖；写入 `state.scratchpad` 合并字典 | 成功：`Successfully saved note '{key}'.`；失败：`Failed to save note '{key}'.` |
| `read_note` | `key`: string，必填 | 读便签；不存在则 `status=error` | 成功：`Successfully read note '{key}'. '{key}' note full content: {content}`；失败：`Note '{key}' not found in scratchpad.` |
| `list_notes` | 无业务参数 | 列出全部便签 key | 成功：`Here are all the note keys: {keys}`（空时：`No notes saved yet.`）；失败：`Failed to list notes.` |
| `start_video_recording`（可选） | 无业务参数 | 后台开始录屏，直到 `stop_video_recording`；Android 上限 3 分钟 / iOS 15 分钟，不录音频（具体秒数 `DEFAULT_MAX_DURATION_SECONDS`，`utils/video.py`） | 成功 / 失败消息随 `VideoRecordingResult.message` |
| `stop_video_recording`（可选） | 无业务参数 | 停止后台录屏 | 同上 |

> 工具接线：`EXECUTOR_WRAPPERS_TOOLS` 共 15 个包装器（12 个移动端动作 + 3 个便签）；其中 `swipe` 是复合包装器，对外展开为 `swipe_coordinates`、`swipe_percentages` 两个绑定工具，因此实际绑定的 `BaseTool` 为 16 个。`VIDEO_RECORDING_WRAPPERS` 仅在 `ctx.video_recording_enabled` 时追加。来源：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/tools/index.py
> 底层另有一个 composite `swipe(swipe_request: SwipeRequest)` 联合类型工具；对外绑定的是上面两个展开后的 `swipe_coordinates / swipe_percentages`，用来规避 Union 类型问题。
> **未见**独立的 drag 拖拽、双击、滚动到元素、等待元素出现等工具；滚动一律靠 `swipe`。

### (c) 界面观测形态

- **采集通道**：Android 用 **uiautomator2（u2）经 ADB 直连**；iOS 模拟器 fb-idb，真机 WebDriverAgent；另有云设备控制器、BrowserStack、WebSocket ADB 隧道（`controllers/controller_factory.py`、`clients/adb_tunnel.py`、`clients/` 目录）。Android 路径上**未见** droidrun 那种设备内 Portal APK。
- **一次取两样**（`clients/ui_automator_client.py` 的 `get_screen_data`）：
  - `device.screenshot()` → PNG base64；
  - `device.dump_hierarchy(compressed=True)` → XML 层级；XML 解析成扁平元素 dict。
  元素字段：`resource-id`、`text`、`content-desc`（别名 `accessibilityText`）、`bounds`（`[x1,y1][x2,y2]` 字符串）、`class`、`package`、`checkable / checked / clickable / enabled / focusable / focused / scrollable / long-clickable / password / selected`；附带截图宽高。
  来源：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/clients/ui_automator_client.py
- **送模型前压缩**：截图经 `get_compressed_b64_screenshot` 转 JPEG `quality=50`（`optimize=True`）；源码中**未见**显式尺寸缩放，只做质量压缩。层级序列化为 `json.dumps(..., indent=2)` 附给 Cortex。
- **定位方式**：无全局元素序号；`Target` 用 resource-id（+同 id 序号）/ text（+同文本序号）/ bounds 三类信息，工具内按 bounds → resource_id → text 逐级回退。
- **设备旁证**：Contextor 另取当前前台包名（`dumpsys window | grep mCurrentFocus`）与设备日期，并入状态。

**观测示例（按源码字段构造，非真实设备快照；仓库未附现成抓取样本）：**

```json
[
  {
    "resource-id": "com.app:id/button",
    "text": "Submit",
    "content-desc": "Submit form",
    "bounds": "[100,200][300,260]",
    "class": "android.widget.Button",
    "package": "com.app",
    "clickable": "true",
    "checkable": "false"
  }
]
```

### (d) 循环 / 架构（LangGraph 状态图）

源码：`minitap/mobile_use/graph/graph.py`、`graph/state.py` 及 `agents/` 各节点。

**节点角色**：

| 节点 | 角色 | 模型调用 |
| --- | --- | --- |
| Planner | 把初始目标拆成有序 subgoal（结构化 `PlannerOutput`）；失败重规划时带旧计划与思考历史 replan | 初始 / 重规划时 1 次 |
| Orchestrator | 跟踪子目标状态；评审 Cortex 标记完成的子目标，决定继续下一子目标 / 判失败当前子目标触发 replan；无新子目标时结束 | 评审时 1 次 |
| Contextor | 状态采集节点（确定性为主）：拉层级 + 截图 + 前台包 + 日期；仅在 app-lock 校验违例时调一次 LLM 判断允许偏离 / 重启锁定应用 | 通常 0 次 |
| Cortex | **决策大脑**：同时收到层级 JSON + 压缩截图 + 设备信息 + 思考历史 + 最近执行反馈，`with_structured_output(CortexOutput)` 输出 `decisions / decisions_reason / goals_completion_reason / complete_subgoals_by_ids` | 每轮 1 次 |
| Executor | 把 Cortex 的结构化决策转成工具调用；`bind_tools`（非 Gemini 模型开 `parallel_tool_calls`）；主模型失败或返回 None → 切 fallback 模型 | 有决策时 1 次 |
| ExecutorToolNode | 工具调用**串行**执行，首个失败即中止剩余调用（覆写上游默认并行的 LangGraph `ToolNode`） | — |
| Summarizer | 历史消息超过 `MAX_MESSAGES_IN_HISTORY = 25` 时，从最旧开始摘除 Human / Tool 消息 | — |
| Hopper / VideoAnalyzer | 工具型 LLM：Hopper 从包名列表找应用包名；VideoAnalyzer 用 Gemini 分析录屏；**不在主图循环内** | 按需 |

**图边**（`graph.py`）：`START → planner → orchestrator → convergence`；convergence 门控：`continue → contextor → cortex`；cortex 后条件边：`review_subgoals → orchestrator` / `execute_decisions → executor`；executor 后：`invoke_tools → executor_tools → summarizer → convergence`，`skip → summarizer`；`replan → planner`；`end → END`。

**是否存在独立的「先看截图再选元素」两段式 grounding**：源码中**没有**单独的视觉 grounding 模型或「截图 → 输出坐标框 → 再点」的两段流水线。Cortex 在同一轮同时消费层级 JSON + 压缩截图，直接输出结构化决策（含 Target 选择器）；Executor 只负责把决策翻译成工具调用。视觉与树信息是在决策节点内互补使用，而非经过两个先后串联的模型。

**每轮模型调用次数**：Contextor 通常 0 次；Cortex 1 次；有决策时 Executor 1 次；Orchestrator 评审时 1 次；Planner 初始 / 重规划 1 次。

**步数上限**：`RECURSION_LIMIT = 400`（LangGraph recursion limit，`constants.py`；`TaskRequest.max_steps` 默认同此值）。注意：`sdk/types/task.py` 的文档字符串写「default: 20」，与代码常量 400 **不一致**，以代码为准。
来源：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/constants.py

### (e) 稳定性

- **定位冗余**：同一目标给全 resource-id / text / bounds 三类信息；工具内逐级回退，失败详情汇总所有选择器尝试（`tap` 的 `attempts` 明细）。
- **文本回读校验**：`focus_and_clear_text` 擦除后重新拉层级比对当前文本 / hint 判空；论文称机制包含「从设备回读已输入文本、基于设备证据验证目标完成、检测重复失败」。
- **重复失败处理**：Cortex 提示词要求先审思考历史、识别重复失败、换策略而非盲目重试；Orchestrator 可把当前子目标判失败交 Planner 重规划；提示词规则：`back / launch_app / stop_app / open_link / 导航点击` 这类不可预测动作，一轮只能出这一个动作，等看到新屏幕再决策。
- **启动同步**：`launch_app_with_retries` 最多 **3 次**；启动后轮询前台包最多 **15s**、间隔 1s；`mCurrentFocus=null` 视为加载中继续等；前台出现别的包即判失败。
  来源：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/utils/app_launch_utils.py
- **LLM 容错**：每个 agent 配主模型 + fallback 模型；`with_fallback` 在抛异常或返回 None 时切 fallback。`invoke_llm_with_timeout_message` 的 10s 仅打「等待 LLM 响应」日志，**不真正中断调用**；未验证到硬超时配置。
- **异常页面（弹窗 / 登录 / 权限）**：源码未见专门弹窗处理节点；靠层级 + 截图由 Cortex 决策。**人工接管 / 中断续跑**：源码中未验证到对应接口。

### (f) 可借鉴点（给 15 工具、纯 JSON function calling、单步串行 ReAct 的内置 Agent）

1. **双 sense 观测**：无障碍树给可定位元素，截图补视觉上下文（图标 / 颜色 / 角标 / 遮挡）；提示词里明确两者互补短板——树看不到视觉，截图读不准精确坐标。比纯文本树或纯截图稳健。
2. **决策与执行分层的思路**：Cortex 只出结构化决策（目标清单 + 理由），Executor 才绑定工具。单循环 ReAct 也可借鉴：思考阶段先把 `Target` 三要素（id / text / bounds）定下来，再发工具调用，而不是让模型直接猜坐标。
3. **选择器回退 + 全尝试错误回灌**：工具内部多级定位；失败时把每一级的错误都写回 ToolMessage，模型下一轮可以换选择器，而不是只看到一个笼统失败。
4. **输入框专项工具拆分**：聚焦 + 移光标末尾 + 输入、清空（回读判空、限次重试）拆成独立工具，比通用 `input` 更不容易残留旧文本；`erase_one_char` 单字符退格便于精细修正。
5. **轻量持久记忆 + 历史窗口裁剪**：scratchpad 键值便签（save / read / list）跨步骤保留关键信息；历史超长时按固定窗口（25 条）从旧到新裁剪 Human / Tool 消息，避免上下文膨胀。
6. **不可预测动作隔离**：返回、启停应用、打开链接、导航点击这类改变屏幕不可预测的动作，一轮只发一个，等新界面观测后再决策——可作为我方 ReAct 提示词规则。

---

## 附：来源清单

**droidrun / mobilerun**

- 仓库（301 自 `droidrun/droidrun`）：https://github.com/droidrun/mobilerun
- 工具注册表：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/utils/signatures.py
- 动作实现：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/utils/actions.py
- 索引化格式化器：https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/formatters/indexed_formatter.py
- UIState（索引解析 / 坐标转换 / 避障）：https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/ui/state.py
- 状态采集与重试 / Portal 恢复：https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/ui/provider.py
- 配置默认值（max_steps 等）：https://github.com/droidrun/mobilerun/blob/main/mobilerun/config_manager/config_manager.py
- LLM 调用重试：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/utils/inference.py
- FastAgent 循环：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/fast_agent/fast_agent.py
- Executor：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/executor/executor_agent.py
- Manager：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/manager/manager_agent.py
- 编排入口：https://github.com/droidrun/mobilerun/blob/main/mobilerun/agent/droid/droid_agent.py
- README（provider 列表 / 平台支持）：https://github.com/droidrun/mobilerun/blob/main/README.md
- AndroidWorld 博客（宣传指标）：https://www.droidrun.ai/blog/how-we-achieved-state-of-the-art-android-world-benchmark-results/

**mobile-use**

- 仓库：https://github.com/minitap-ai/mobile-use
- 工具注册表：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/tools/index.py
- 定位器 Target：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/tools/types.py
- 工具实现目录：https://github.com/minitap-ai/mobile-use/tree/main/minitap/mobile_use/tools/mobile
- 层级 / 截图采集客户端：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/clients/ui_automator_client.py
- 统一控制器：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/controllers/unified_controller.py
- LangGraph 图编排：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/graph/graph.py
- 图状态定义：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/graph/state.py
- Cortex 决策节点：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/agents/cortex/cortex.py
- Executor 节点：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/agents/executor/executor.py
- Planner / Orchestrator / Contextor / Summarizer：`minitap/mobile_use/agents/{planner,orchestrator,contextor,summarizer}/`
- LLM 服务（provider / fallback）：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/services/llm.py
- 应用启动重试：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/utils/app_launch_utils.py
- 常量（RECURSION_LIMIT / 历史窗口）：https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/constants.py
- 论文：https://arxiv.org/abs/2602.07787
