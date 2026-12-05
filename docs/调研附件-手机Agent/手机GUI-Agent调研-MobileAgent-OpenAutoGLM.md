# 手机 GUI Agent 开源项目调研笔记：Mobile-Agent 系列 × Open-AutoGLM

> 调研日期：2026-12-06。仅核对指定两个项目，未扩散到其他 Agent 框架。
> 口径说明：下表严格区分两类概念——**模型输出的 action**（VLM/LLM 在回复里写出的动作名与参数）与**运行时工具函数**（原生/控制器侧真正执行 ADB 命令的函数）。参数名均来自源码或 README；查不到出处的条目一律标注「未验证」。
> 阅读对象：我方 Android App（大肥猪）内置手机 Agent——原生侧 20 个方法暴露给 WebView，网页侧纯 ReAct + OpenAI 兼容 function calling，15 个 JSON 工具，单线程循环。

---

## 一、Mobile-Agent 系列（X-PLUG / 通义实验室）

### (a) 仓库概况

| 版本 | 仓库 / 路径 | 一句话定位 | 论文 | 许可证 | 活跃度（2026-12-06 经 GitHub API 核对） |
|---|---|---|---|---|---|
| 总仓库 | https://github.com/X-PLUG/MobileAgent | GUI Agent 家族集合，含 v1 / v2 / v3 / v3.5 / Mobile-Agent-E / PC-Agent / UI-S1 等 | — | **MIT**（仓库级） | 9428 stars；创建 2024-01-26；最近推送 2026-11-03 |
| v1 | `Mobile-Agent-v1/` | 单智能体、纯视觉感知（截图 + OCR + 图标检测 + CLIP 消歧），不依赖 XML/控件树 | arXiv:2401.16158（ICLR 2024 Workshop） | 同仓库 MIT | 代码仍在主分支 |
| v2 | `Mobile-Agent-v2/` | 多智能体协作：决策 / 反思 / 记忆单元 / 规划，GPT-4o + Qwen-VL 图标描述 | arXiv:2406.01014（NeurIPS 2024） | 同仓库 MIT | 代码仍在主分支 |
| v3 | `Mobile-Agent-v3/` | 基于 GUI-Owl 基座模型的跨平台多智能体框架（Manager / Executor / Reflector / Notetaker） | arXiv:2508.15144 | 同仓库 MIT | 代码仍在主分支；GUI-Owl-7B/32B 权重在 HuggingFace `mPLUG/GUI-Owl-7B` |
| 附：Mobile-Agent-E | `Mobile-Agent-E/` | 自演化（self-evolving）多智能体，含快捷动作序列（shortcut） | arXiv:2501.11733 | 同仓库 MIT | 代码仍在主分支 |

来源：
- 仓库元数据：https://github.com/X-PLUG/MobileAgent
- v1 中文 README（「纯视觉方案，不依赖 XML 和其他系统底层文件」）：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/README_zh.md
- v2 中文 README（多智能体、reflection/memory 开关说明）：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/README_zh.md
- v3 README（GUI-Owl 基座、坐标类型 `--coor_type`、`--notetaker`）：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/README.md

> 注：任务线索中提到的 `Take_over / Call_API / Interact` 等动作名，**在 Mobile-Agent 仓库源码中未检索到**（未验证属于 v3 模型侧动作空间）；这些动作名实际出现在 Open-AutoGLM 一侧（见第二节）。`Wait` 在 Mobile-Agent-E 与 v3 的评测环境动作枚举中存在。

### (b) 动作空间表

#### b1. v1：模型输出动作（自由文本，regex 解析）

提示词来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/MobileAgent/prompt.py ；执行分发：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/run.py

| 动作名 | 参数 | 语义 | 返回/后续观测 |
|---|---|---|---|
| `open App` | `parameter`：App 名称（文本） | 仅桌面可用；OCR 在截图上定位该 App 图标中心点后点击 | 下一步重新截图 + 感知；找不到 App 时写入错误提示 `No App named {parameter}.` 回灌历史 |
| `click text` | `parameter`：要点击的文本 | 优先用文本点击；OCR 定位：0 个匹配报错；>4 个匹配报错；1 个直接点；多个候选则裁剪编号小图，二次调用 VLM 输出编号选择 | 同上；候选消歧走第二轮多图 VLM 问答 |
| `click icon` | `parameter1`：图标描述，模板 `[颜色][形状]`（如 `red circle`）；`parameter2`：方位，五选一 `top/bottom/left/right/center` | GroundingDINO 检测图标，CLIP 按描述 + 方位过滤 | 同上 |
| `page down` / `page up` | 无参数 | 上下翻页（运行时 `slide`：down 从半屏滑到 1/4 屏，up 滑到 3/4 屏，500ms） | 新截图 |
| `type` | `parameter`：要输入的文本 | 逐字符 ADB 输入；空格 → `input text %s`；换行 → `keyevent 66`；非常见字符走 `ADB_INPUT_TEXT` 广播 | 新截图 |
| `back` | 无参数 | 返回上一页（`keyevent 4`） | 新截图 |
| `exit` | 无参数 | 回桌面（`am start MAIN/HOME` intent） | 新截图 |
| `stop` | 无参数 | 判定任务完成，终止整个流程 | 循环结束 |

运行时控制器函数（v1 `controller.py`，与模型动作的对应关系由 `run.py` 分发）：`get_size()`、`get_screenshot()`、`tap(adb_path, x, y, px, py)`（归一化坐标 × 屏宽高）、`type(adb_path, text)`、`slide(adb_path, action, x, y)`、`back(adb_path)`、`back_to_desktop(adb_path)`。
来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/MobileAgent/controller.py

#### b2. v2：模型输出动作（自由文本，分节标签解析）

提示词来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/MobileAgent/prompt.py ；执行分发：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/run.py

| 动作名 | 参数 | 语义 | 返回/后续观测 |
|---|---|---|---|
| `Open app` | `app name` | 在桌面按名称启动 App；OCR 精确匹配包名/标题后点击（y 坐标上移图标高度） | 新截图 + 感知信息 |
| `Tap` | `(x, y)`：像素坐标 | 点击当前页指定点；控制器 `tap(x, y)` 绝对坐标 `input tap` | 反思智能体对比前后两帧截图 |
| `Swipe` | `(x1, y1), (x2, y2)`：起止像素坐标 | 滑动手势；`slide(x1,y1,x2,y2)` → `input swipe ... 500` | 反思观测 |
| `Type` | `text` | 在已激活输入框输入；**仅当提示词检测到键盘激活时允许 Type**，否则提示先点输入框 | 反思观测 |
| `Home` | 无参数 | 回桌面（`am start MAIN/HOME`） | 反思观测 |
| `Stop` | 无参数 | 任务完成，终止 | 循环结束 |
| `Back`（代码已分发，提示词六动作列表中未列出） | 无参数 | `keyevent 4` 返回 | 反思观测 |

运行时控制器函数（v2 `controller.py`）：`get_screenshot()`、`tap(x,y)`、`type(text)`、`slide(x1,y1,x2,y2)`、`back()`、`home()`。
来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/MobileAgent/controller.py

#### b3. v3 真实手机场景：模型输出动作（JSON，置于 `### Action ###` 段内）

动作签名表来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/mobile_agent_e.py （`ATOMIC_ACTION_SIGNITURES_noxml`）；执行分发：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/run_mobileagentv3.py

| 动作名 | 参数 | 语义 | 返回/后续观测 |
|---|---|---|---|
| `answer` | `text`：答复内容 | 任务需要作答时作为最后一步；输出答案并终止 | 写 `task_result.json`，循环结束 |
| `click` | `coordinate: [x, y]` | 点击屏幕指定点；`controller.tap(x, y)` | 截前后两帧交 Reflector 判定 A/B/C |
| `long_press` | `coordinate: [x, y]` | 长按（**提示词签名已定义，但本运行脚本未分发该动作**；`AndroidController` 也没有 `long_press` 方法，属未接线状态） | — |
| `type` | `text` | 向已激活输入框输入；`controller.type(text)` 逐字符 ADB 输入 | Reflector 观测 |
| `system_button` | `button`：`Back` / `Home`（提示词描述含 enter） | 系统键：`Back` → `back()`；`Home` → `home()` | Reflector 观测 |
| `swipe` | `coordinate: [x1, y1]`，`coordinate2: [x2, y2]` | 起止点滑动；`controller.slide(...)`，500ms | Reflector 观测；滑后内容不变判为 C（可能已到底） |

坐标约定：模型可输出 0–1000 相对坐标，脚本按屏宽高换算为绝对像素（`coor_type="qwen-vl"`）；GUI-Owl / Qwen-VL-2.5 输出绝对坐标时 `--coor_type abs` 不映射。来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/README.md ；https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/run_mobileagentv3.py

> 评测环境侧（AndroidWorld / OSWorld）另有一套更宽的动作枚举（`new_json_action.py`）：`answer / click / double_tap / input_text / keyboard_enter / long_press / navigate_back / navigate_home / open_app / scroll / status / swipe / unknown / wait / type / system_button / terminate`。这是环境动作 schema，**不等同于**真实手机场景 Executor 提示词里暴露给模型的 6 个原子动作。
> 来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/new_json_action.py

#### b4. 附：Mobile-Agent-E 原子动作 + 快捷序列

来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-E/MobileAgentE/agents.py

| 动作名 | 参数 | 语义 |
|---|---|---|
| `Open_App` | `app_name` | 桌面/应用页按名启动 |
| `Tap` | `x, y` | 点击 |
| `Swipe` | `x1, y1, x2, y2` | 滑动（提示词按屏宽高给出推荐偏移示例） |
| `Type` | `text` | 输入 |
| `Enter` | 无 | 回车（`KEYCODE_ENTER`） |
| `Switch_App` | 无 | 打开多任务切换器（`KEYCODE_APP_SWITCH`） |
| `Back` | 无 | 返回 |
| `Home` | 无 | 回桌面 |
| `Wait` | 无 | 等待 10 秒让页面加载 |
| 快捷动作 `Tap_Type_and_Enter` | `x, y, text` | 预定义序列：Tap 输入框 → Type 文本 → Enter；带前置条件（输入框无既有内容） |

运行时控制器：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-E/MobileAgentE/controller.py （`tap / type / enter / swipe / back / home / switch_app`）

### (c) 工具定义形态

**v1：自由文本分节，正则解析（非 function calling，非 XML）。**
模型一次回复三段：`Observation:` / `Thought:` / `Action:`，动作用括号带参数；`run.py` 用 `re.search` 抽取，格式不符则内层循环重新调模型。
真实示例（摘自 `prompt.py`，参数模板）：

```text
Observation: You need to briefly describe the current screenshot.
Thought: Based on Observation, You need to think about what you need to do next.
Action: click text (parameter)
```
来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/MobileAgent/prompt.py

**v2：自由文本 + Markdown 分节标签。**
决策智能体输出 `### Thought ###` / `### Action ###` / `### Operation ###` 三段；反思智能体输出 `### Thought ###` / `### Answer ###`（A/B/C）；记忆单元输出 `### Important content ###`；规划智能体输出 `### Completed contents ###`。全部按字符串 `split("### ...")` 解析。
来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/MobileAgent/prompt.py ；https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/run.py

**v3：段内 JSON（仍是自由文本外壳，不是 OpenAI function calling）。**
Executor 输出三段，动作部分是一段 JSON 对象；解析先 `json.loads`，失败回退 `ast.literal_eval`（容忍 Python 单引号 dict 写法）；再失败记为 `invalid`。
真实示例（提示词内置用法示例，摘自 `mobile_agent_e.py`）：

```text
### Thought ###
Provide a detailed explanation of your rationale for the chosen action.

### Action ###
{"action": "type", "text": "the text you want to type"}

### Description ###
A brief description of the chosen action. Do not describe expected outcome.
```
来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/mobile_agent_e.py

### (d) 循环设计

#### v1 单线程 ReAct 式循环
- **每步输入**：当前截图（JPEG，宽高缩到 0.5 倍）+ 系统/任务提示 + 累积的操作历史；无控件树。
- **感知管线**（代码内本地模型，非模型自带）：OCR 文本检测/识别 + GroundingDINO 图标检测 + CLIP 图标消歧；多候选时裁剪编号小图二次问 VLM 选序号。
- **决策**：单模型同时产出 Observation / Thought / Action；regex 抽不出格式就在内层 while 重调。
- **校验**：无独立反思角色；执行失败把 `error_prompt`（未找到文本 / 候选过多 / 格式不符）作为下一轮 user 消息回灌，模型回复「I will try again with another action or parameter.」后继续。
- **步数上限**：`run.py` 为 `while True`，**代码中未见最大步数上限**（未验证是否有外层脚本兜底）。
- **记忆**：`observation_list / thought_list / action_list` 列表 + 结构化历史消息累积。

来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/run.py

#### v2 多角色循环（Decision → Memory → 执行 → Reflection → Planning）
- **每步输入**：截图 + 感知信息列表（每条 `[x, y]; 文本或图标描述`，图标经 Qwen-VL 描述形状颜色）+ 键盘状态（靠 OCR 文本里是否出现 `ADB Keyboard`、位于屏高 0.9 以下判定）+ 历史操作 + 已完成进度 + 记忆 + 上一步错误提示。
- **角色**：
  1. **Decision Agent**：按当前状态选一个动作；
  2. **Memory Unit**（`memory_switch` 可关）：抽取与任务相关的重要信息追加到 `memory`，`None` 或重复则不记；
  3. 执行动作，`time.sleep(5)`；
  4. **Reflection Agent**（`reflection_switch` 可关）：喂前后两张截图 + 两份感知信息 + 上一步动作，判定 **A** 符合预期 / **B** 进错页面（自动 `back()` 并置 `error_flag`）/ **C** 页面无变化（置 `error_flag`）；
  5. **Planning Agent**：仅 A 时更新 `Completed contents`（进度摘要）；反思关闭时直接走规划。
- **步数上限**：`run.py` 为 `while True`，**代码中未见最大步数上限**。
- **校验/自纠错**：B 自动返回上一页；C/B 置错误标记，下一轮 Decision 提示「上次操作不符合预期，需反思修正」。

来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/run.py ；https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/MobileAgent/prompt.py

#### v3 多角色循环（Manager → Executor → Reflector → Notetaker）
- **步数上限**：`max_step=25`（`run_instruction` 默认参数）；触顶写 `task_result.json` 标记 `hit_step_limit: 1.0`。
- **每步输入**：仅当前截图（无 OCR 列表、无控件树；GUI-Owl 直接从图像 grounding）；Manager/Executor/Reflector/Notetaker 各自带历史与状态文本。
- **角色与顺序**：
  1. **Manager（规划）**：出高层计划/子目标；输出 `### Thought / ### Plan`；计划为 `Finished` 且短于 15 字符则终止；最近 2 次结果均为 B/C 时置 `error_flag_plan`，把失败动作 + 反馈日志回灌给 Manager 重审计划；上一动作 `invalid` 时本轮跳过 Manager 直接执行；
  2. **Executor（执行）**：拿到总体计划、当前子目标（取前 4 条）、进度状态、指南、最近 5 步动作历史（含成败与失败原因），输出 JSON 动作；
  3. 执行；截图失败重试最多 5 次、每次间隔 5 秒；首步 sleep 8 秒（防弹窗），其后 sleep 2 秒；
  4. **ActionReflector**：前后两帧截图 + 上一动作，判 **A** 成功 / **B** 错页需回退 / **C** 无变化；附错误描述；滑动后内容完全相同即判 C（可能已到底）；
  5. **Notetaker**（`--notetaker True` 才启用）：仅 A 后记录重要图文信息到 `important_notes`。
- **格式校验**：动作 thought 或对象为空 → 记 `invalid`、结果 C、错误描述 `invalid action format, do nothing`，`continue` 下一步；动作执行抛异常同样记 invalid/C。
- **状态池**：`InfoPool` 共享 instruction / plan / completed_plan / progress_status / action_history / summary_history / action_outcomes / error_descriptions / important_notes。

来源：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/run_mobileagentv3.py ；https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/mobile_agent_e.py

### (e) 稳定性技巧

1. **元素定位（多路线冗余）**：v1 文本走 OCR、图标走 GroundingDINO + CLIP（颜色形状描述 + 五方位先验）；多候选裁剪编号图二次 VLM 选择；v2 图标逐张调 Qwen-VL 生成形状颜色描述；v3 纯视觉 grounding，坐标 0–1000 归一化后换算。
2. **失败重试与回灌**：v1 解析失败内层重调；动作失败把原因写进下一轮历史；v2 反思 B 自动 `back()`；v3 连续 2 次失败升级到 Manager 重审计划，动作历史近 5 步带成败标签回灌，提示「不要重复之前失败的动作，换另一个动作」。
3. **等待条件**：v3 截图重试 5 次；v2 固定 sleep 5s；E 变体有 `Wait`（10 秒）动作；提示词层面提醒先确认键盘激活再 Type。
4. **人工接管**：v1/v2/v3 公开代码中**未见**显式人工接管动作（未验证模型服务侧是否有）；v3 遇阻时靠反思 + 计划重审自纠错。
5. **异常页面处理**：v2 反思 B 判定进错页自动返回；v3 Reflector C 识别「滑动到底/页面无变化」；键盘状态单独检测；输入前确认 `ADB Keyboard` 激活。

### (f) 可借鉴点（写给我方 15 工具、纯 JSON function calling、单线程 ReAct 的 Android App 内置 Agent）

1. **最近 N 步动作历史带成败与失败原因回灌**（v3 Executor：近 5 步 `Action / Description / Outcome / Feedback`），并在提示词里硬写「不要重复已失败的动作，换方式」。我方 ReAct 历史目前可补：每步记录工具名、参数、结果成败、失败原因。
2. **轻量反思不必上多角色**：v2/v3 的反思本质是「前后两帧截图 + 上一动作 → 三分类（成功/错页/无变化）」。单线程可降级为每步执行后一次小调用自检；错页自动 `key(back)`，无变化标记失败并把原因带给下一步。
3. **间歇式规划重审**：Manager 角色不必常驻——可在连续 2 次失败（v3 阈值 `err_to_manager_thresh=2`）或每 N 步时，重算一次子目标与进度摘要；日常仍走单线程执行。
4. **记忆单元只记关键信息**：Notetaker 明确「不记低级动作、只记与任务相关的重要图文，不编造不确定内容」。对应我方 `remember/recall`，可在提示词里约束记什么、不记什么。
5. **坐标与输入约定写进工具 schema/提示**：0–1000（或 0–1）归一化坐标 + 输入前检查输入框聚焦/键盘状态；`type` 前先点输入框，避免盲打。
6. **截图与首步等待**：截图失败重试 5 次间隔 5s；首步多留等待时间防启动弹窗；动作后固定短延迟再截新图。

---

## 二、Open-AutoGLM（智谱 Z.ai，手机端 Phone Agent 框架）

### (a) 仓库概况

| 项 | 内容 |
|---|---|
| 实际仓库 | https://github.com/zai-org/Open-AutoGLM （注：任务线索给的 `zai-org/AutoGLM` 在 GitHub 返回 404，实际开源仓库名为 **Open-AutoGLM**） |
| 一句话定位 | 开源 Phone Agent 框架：ADB（Android）/ HDC（鸿蒙）/ WebDriverAgent（iOS）控制设备，OpenAI 兼容 VLM 服务理解屏幕并生成动作；内置敏感操作确认与登录/验证码人工接管回调 |
| 许可证 | **Apache-2.0**（仓库级；模型卡单独标注 MIT） |
| 活跃度（2026-12-06 经 GitHub API 核对） | 26721 stars；创建 2025-12-08；最近推送 2026-03-06 |
| 模型 | `AutoGLM-Phone-9B`（中文优化）与 `AutoGLM-Phone-9B-Multilingual`；HF：https://huggingface.co/zai-org/AutoGLM-Phone-9B ；ModelScope：https://modelscope.cn/models/ZhipuAI/AutoGLM-Phone-9B ；模型结构同 `GLM-4.1V-9B-Thinking` |
| 论文 | AutoGLM: arXiv:2411.00820；MobileRL: arXiv:2509.18119 |

来源：https://github.com/zai-org/Open-AutoGLM/blob/main/README.md ；https://huggingface.co/zai-org/AutoGLM-Phone-9B

### (b) 动作空间表

动作分发来源：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/actions/handler.py （`ActionHandler._get_handler`）；系统提示词定义：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/config/prompts_zh.py

> 模型输出形态：`do(action="<动作名>", <参数>=<值>)`；终止形态：`finish(message="...")`。下表参数名全部来自 `handler.py` 取值键与提示词示例。

| 动作名 | 参数 | 语义 | 返回/后续观测 |
|---|---|---|---|
| `Launch` | `app`：应用名（须在 `APP_PACKAGES` 映射表内） | 按映射包名 `monkey -p ... LAUNCHER 1` 启动；不在表内返回 `App not found: {app_name}` | 下一步自动收到新截图 |
| `Tap` | `element: [x, y]`；可选 `message`：敏感操作理由 | 相对坐标 0–1000 转绝对像素后 `input tap`；带 `message` 时先走敏感操作确认回调，用户取消则 `should_finish=True`，消息 `User cancelled sensitive operation` | 新截图 |
| `Type` | `text` | 切到 ADB 键盘 → `clear_text` 清空 → `type_text` 输入 → 恢复原输入法；各环节 1s 延迟 | 新截图；提示词说明输入前须先点输入框聚焦 |
| `Type_Name` | `text` | 人名输入专用别名，处理器与 `Type` 相同 | 新截图 |
| `Swipe` | `start: [x1, y1]`，`end: [x2, y2]` | 相对坐标转绝对；滑动时长按距离平方计算，clamp 在 1000–2000ms | 新截图 |
| `Back` | 无 | `input keyevent 4` 返回 | 新截图 |
| `Home` | 无 | `input keyevent KEYCODE_HOME` 回桌面 | 新截图 |
| `Double Tap` | `element: [x, y]` | 两次 `input tap`，间隔 0.1s | 新截图 |
| `Long Press` | `element: [x, y]` | 长按实现：`swipe(x, y, x, y, 3000ms)` | 新截图 |
| `Wait` | `duration`：字符串，如 `"3 seconds"` | 解析秒数 `sleep`；解析失败默认 1.0s | 新截图 |
| `Take_over` | `message`：接管说明 | 调 `takeover_callback`（默认控制台等待回车）；用于登录、验证码等场景 | 人工完成后继续循环 |
| `Note` | `message`（提示词示例 `message="True"`） | 占位动作：记录当前页面内容供后续总结；**handler 内未实现持久化**，直接返回 success | 新截图 |
| `Call_API` | `instruction`：指令 | 占位动作：总结/评论当前页面或已记录内容；**handler 内未实现**，直接返回 success | 新截图 |
| `Interact` | 无参数 | 多个满足条件的选项时询问用户如何选择；返回 message `User interaction required` | 新截图 |
| `finish`（非 `do`） | `message`：终止信息 | 任务完成终止；解析为 `_metadata="finish"` | 循环结束 |

运行时设备函数（`adb/device.py`）：`tap / double_tap / long_press / swipe / back / home / launch_app / get_current_app`；输入侧 `type_text / clear_text / detect_and_set_adb_keyboard / restore_keyboard`。
来源：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/adb/device.py ；https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/device_factory.py

> README「可用操作」表只列了 10 个（Launch / Tap / Type / Swipe / Back / Home / Long Press / Double Tap / Wait / Take_over）；代码 handler 另含 `Type_Name / Note / Call_API / Interact` 四个入口。来源：https://github.com/zai-org/Open-AutoGLM/blob/main/README.md

### (c) 工具定义形态

**不是 JSON schema function calling，也不是 XML 标记模型；是「类 Python 函数调用」自由文本 + AST 解析。**
- 模型回复固定两段：`<think>{推理}</think>` 与 `<answer>{action}</answer>`；`action` 写成 `do(action="Tap", element=[500,100])` 或 `finish(message="...")`。
- 解析器 `parse_action`：`Type/Type_Name` 走特判取 `text`；其余 `do(...)` 用 `ast.parse(mode="eval")` 取关键字参数，值用 `ast.literal_eval` 兜底（安全，不用 eval）；`finish(...)` 单独解析。
- 客户端流式按标记 `do(action=`、`finish(message=` 切分思考段与动作段；残留 `<answer>` XML 标签为旧版回退解析。

真实示例（摘自 README 部署验收样例）：

```text
<think>用户想要比较这个洗发水在京东和淘宝上的价格，然后选择最便宜的平台下单。
当前在小红书app上……首先，我需要从当前的小红书界面退出，然后启动京东app。</think>
<answer>do(action="Launch", app="京东")</answer>
```

来源：https://github.com/zai-org/Open-AutoGLM/blob/main/README.md ；解析代码：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/actions/handler.py ；客户端切分：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/model/client.py

### (d) 循环设计

- **循环结构**：`PhoneAgent.run()` 单线程；首步带任务，其后每步 `_execute_step`；`AgentConfig.max_steps=100`（环境变量 `PHONE_AGENT_MAX_STEPS` 可配），触顶返回 `"Max steps reached"`。
- **每步模型看到什么**：
  - 截图：`screencap -p /sdcard/tmp.png` 拉到本地，**PNG 原始分辨率** base64（`data:image/png;base64,...`），不缩放；
  - 文本感知信息：`build_screen_info(current_app)` 生成 JSON `{"current_app": <应用名>}`；当前 App 由 `dumpsys window` 的 `mCurrentFocus/mFocusedApp` 行匹配 `APP_PACKAGES` 得到，匹配不到返回 `"System Home"`；
  - **无无障碍控件树、无 OCR 文本列表**；
  - 历史：对话消息列表累积；每步把上一条用户消息里的**图片移除**只留文字，节省上下文（`remove_images_from_message`）。
- **决策**：OpenAI 兼容 `chat.completions.create`，流式；`max_tokens=3000`，`temperature=0.0`，`top_p=0.85`，`frequency_penalty=0.2`（`ModelConfig` 默认值；README 示例写 0.1）。
- **校验与自纠错**：
  - `parse_action` 抛 `ValueError` → **不重试**，直接 `finish(message=原始回复)` 结束；
  - 动作执行抛异常 → 兜底执行 `finish(message=str(e))`；
  - **无独立反思角色、无记忆角色、无规划角色**；自纠错完全依赖系统提示词里的规则（见 e）和模型自身历史上下文。
- **截图兜底**：识别到 `Status: -1` / `Failed` 或文件缺失时生成 1080×2400 黑色兜底图，置 `is_sensitive=True`。注意：该标志在 `agent.py` 主循环与 `device_factory.py` 中**未见消费接线**；README 称「截图黑屏（支付/密码/银行页）会自动检测并请求人工接管」，代码层面该自动分支**未验证到**（未接线或在其他分支）。

来源：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/agent.py ；https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/model/client.py ；https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/adb/screenshot.py

### (e) 稳定性技巧

1. **元素定位：纯视觉 + 0–1000 归一化坐标**。提示词明确坐标系左上 `(0,0)` 到右下 `(999,999)`；`element/start/end` 均为相对坐标，运行时 `/1000 × 屏宽高` 换算绝对像素；文本定位靠模型看图，代码侧不做 OCR 匹配。
2. **系统提示内建 18 条恢复规则**（`prompts_zh.py`），要点：
   - 动作前先核对当前 App 是否目标 App，不是先 `Launch`；
   - 进无关页先 `Back`；Back 无效则点左上角返回键或右上角 X；
   - 页面未加载**最多连续 Wait 三次**，否则 Back 重进；
   - 找不到目标项先 Swipe 查找；搜索可放宽关键词（去后缀、换 AI 搜索）；回上一级重搜最多 3 次仍失败则 `finish(message="原因")`；
   - 点击未生效：先等待 → 调整坐标重试 → 仍不生效跳过该步并在 finish message 说明；滑动不生效：调起点、增大距离 → 反方向滑到顶/底 → 跳过并说明；
   - 多栏目逐个查找，禁止同一栏目反复死循环；结束前自检错选/漏选/多选并回退纠正。
3. **敏感操作与人工接管**：`Tap` 带 `message` 走确认回调（默认控制台 Y/N）；`Take_over` 走接管回调（默认回车继续）；回调可由业务方注入实现。
4. **输入法状态管理**：Type 前后自动切换/恢复 ADB 键盘，输入前清空既有文本；四个阶段延迟各 1s（环境变量可配）。
5. **定时参数集中配置**：点击/双击/长按/滑动/返回/桌面/启动默认各 1s；双击间隔 0.1s；滑动时长按距离自适应 1000–2000ms。来源：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/config/timing.py
6. **异常页面**：登录/验证码走 `Take_over`；黑色兜底图标识敏感截图页；网络问题提示点重新加载。
7. **占位动作预留扩展槽**：`Note / Call_API / Interact` 先定接口与提示词描述，实现后置。

### (f) 可借鉴点（写给我方 15 工具、纯 JSON function calling、单线程 ReAct 的 Android App 内置 Agent）

1. **确认/接管入口值得补**：我方工具集目前没有「敏感操作确认」和「人工接管」入口。可仿照 `Tap(..., message=理由)` + 回调注入，以及独立 `takeover(message)` 工具，把登录/验证码/支付场景显式交给用户。
2. **上下文省钱技巧**：每步把上一条用户消息的截图从历史里摘掉、只留文字历史，是长任务防爆上下文的简单有效做法（我方 base64 截图 620 宽，同样可在回合落定后移除旧图）。
3. **提示词规则库兜底死循环**：把「Wait 上限 3 次」「滑动失败换方向/增大距离」「搜索回退层级上限 3 次」「结束前自检错漏多选」写成硬规则，比单靠模型自觉更稳；可按我方业务（购物车、外卖等）补专属规则。
4. **占位工具先定契约**：`note`（记页面内容）、`ask_user`（多选项询问）这类工具可以先留 JSON schema 与语义说明，实现后置；不影响主循环。
5. **坐标归一化 + 自适应手势时长**：模型输出 0–1000 坐标、运行时换算；滑动时长按距离自适应并 clamp，比固定 500ms 更自然；双击/长按已有 ADB 实现范式（长按 = 同点 swipe 长时长）。
6. **输入动作封装输入法切换/清空/恢复**：把「切 ADB 键盘 → 清空 → 输入 → 恢复」打包进 `input_text` 工具内部，模型不用关心输入法状态；延迟参数集中可配。

---

## 三、附：核对边界与「未验证」清单

| 条目 | 状态 |
|---|---|
| `zai-org/AutoGLM` 仓库 | GitHub 404；实际为 `zai-org/Open-AutoGLM`（已核对） |
| Mobile-Agent 代码中的 `Take_over / Call_API / Interact` | 未在 v1/v2/v3 真实场景源码中检索到；这三个动作名属于 Open-AutoGLM 侧 |
| v3 `long_press` | 提示词签名已列，但 `run_mobileagentv3.py` 未分发、`AndroidController` 无对应方法（未接线，已核对） |
| v1 / v2 最大步数上限 | 源码 `while True`，未见步数计数器；是否有外层兜底限制 **未验证** |
| Open-AutoGLM 英文提示词 `prompts_en.py` 动作枚举细节 | 抓取失败未逐行核对；文件路径：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/config/prompts_en.py ，动作名以中文 `prompts_zh.py` 与 `handler.py` 为准 |
| 黑屏截图自动触发接管的代码分支 | `is_sensitive` 标志已置位，但主循环未见消费；README 描述与代码接线差异 **未验证** |
| GUI-Owl 模型侧训练动作空间（论文/模型卡级别的完整枚举） | 本次仅核对仓库可执行代码；模型卡：https://huggingface.co/mPLUG/GUI-Owl-7B ，技术报告 https://arxiv.org/abs/2508.15144 |

### 主要来源 URL 汇总

Mobile-Agent：
- 仓库：https://github.com/X-PLUG/MobileAgent
- v1 prompt：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/MobileAgent/prompt.py
- v1 run：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/run.py
- v1 controller：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v1/MobileAgent/controller.py
- v2 prompt：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/MobileAgent/prompt.py
- v2 run：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/run.py
- v2 controller：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/MobileAgent/controller.py
- v3 run：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/run_mobileagentv3.py
- v3 动作签名/角色：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/mobile_agent_e.py
- v3 环境动作枚举：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/new_json_action.py
- v3 Android 控制器：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/android_controller.py
- E 变体动作：https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-E/MobileAgentE/agents.py

Open-AutoGLM：
- 仓库：https://github.com/zai-org/Open-AutoGLM
- 动作 handler：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/actions/handler.py
- 主循环：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/agent.py
- 模型客户端：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/model/client.py
- 中文系统提示词：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/config/prompts_zh.py
- 设备控制：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/adb/device.py
- 截图：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/adb/screenshot.py
- 时序配置：https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/config/timing.py
- README：https://github.com/zai-org/Open-AutoGLM/blob/main/README.md
- 模型卡：https://huggingface.co/zai-org/AutoGLM-Phone-9B
