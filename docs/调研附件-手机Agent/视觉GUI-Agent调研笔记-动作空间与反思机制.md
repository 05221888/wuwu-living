# 视觉 GUI Agent 调研笔记：动作空间 · 元素定位 · 反思与探索机制

> 调研对象：AppAgent、UI-TARS（含 UI-TARS-desktop）、AgentCPM-GUI（附 GUI-Owl / Mobile-Agent-v3 同源补充）
> 调研日期：2026-12-06
> 写给谁看：一个跑在 Android App 内置的手机 Agent —— 原生侧可 dump 无障碍控件树（节点带序号 i、text/desc、cls、box 坐标框、tap/input/scroll 标志）、按序号点击、按文字找控件、写文字、坐标点击、滑动、系统键、可选截图（base64 JPEG 宽 620，API30+）；网页侧是纯 JSON function calling 的单步串行 ReAct，15 个工具，每步可选截图。当前缺：长按、双击、拖拽、多步手势、滚动到元素、等待元素、页面变化判据、截图叠号标注、反思、经验沉淀、任务中断续跑。
>
> **口径与可信度约定**
> - 「模型输出动作格式」= 提示词 / schema 要求模型生成的函数名与参数；「运行时执行函数」= 原生/宿主侧真正落到设备上的执行接口。两者在下文严格分开。
> - 动作名、参数名均以仓库源码 / README / schema.json 为准；查不到的写「未验证」或「未查到」，不用别的项目顶替。
> - 星标、最近推送时间、许可证：来自一次 GitHub REST API 返回或仓库 LICENSE 文件；API 限流期间未能二次复核的，明确标注「未验证」。

---

## 1. AppAgent

### (a) 概览

| 项 | 内容 |
| --- | --- |
| 仓库 URL | 原名 `mnotgod96/AppAgent`，已重定向到 <https://github.com/TencentQQGYLab/AppAgent>（旧链接 <https://github.com/mnotgod96/AppAgent> 301 跳转） |
| 一句话定位 | 基于多模态大模型（GPT-4V / Qwen-VL-Max）、模拟人手触屏操作 Android App 的多模态智能体框架；CHI 2025 论文，arXiv:2312.13771 |
| 许可证 | MIT（README 徽章 + `assets/license.txt`） |
| 活跃度 | GitHub API 一次返回：6,930 stars，最近推送 2025-03-19，`archived=false`；README changelog 止于 2025-03-05（发布后继项目 AppAgentX）。2025-03 之后是否仍有提交未验证 |
| 参考来源 | 项目主页 <https://appagent-official.github.io/> ；论文 <https://arxiv.org/abs/2312.13771> |

### (b) 动作空间表

#### B-1 模型侧：提示词要求模型输出的动作（源码 `scripts/prompts.py`）

普通标注模式（`task_template` / `self_explore_task_template`）：

| 动作名 | 参数 | 语义 | 返回 / 后续观测 |
| --- | --- | --- | --- |
| `tap(element: int)` | `element`：界面上元素的数字标签号（从 1 起编） | 单击标签对应的 UI 元素；示例 `tap(5)` | 执行后重新截图 + dump XML，进入下一轮观察 |
| `text(text_input: str)` | `text_input`：要插入的字符串，必须双引号包裹；示例 `text("Hello, world!")` | 向当前输入框插入文本；提示词约定「屏幕下半部弹出键盘时才可调用」 | 重新截图观察输入结果 |
| `long_press(element: int)` | `element`：数字标签号 | 长按标签元素；示例 `long_press(5)` | 重新截图观察弹出的菜单 / 状态 |
| `swipe(element: int, direction: str, dist: str)` | `element`：标签号；`direction` ∈ `up / down / left / right`（双引号）；`dist` ∈ `short / medium / long` | 在标签元素上按指定方向与距离滑动（常用于滚动条 / 滑块）；示例 `swipe(21, "up", "medium")` | 重新截图观察滚动 / 滑块变化 |
| `grid()` | 无参 | 目标元素没有数字标签、且其他带标签元素帮不上忙时调用；弹出网格覆盖层，把屏幕切分成小区域再定位 | 进入网格模式，下一轮改用网格动作 |
| `FINISH` | 无参（终止信号，不是函数） | 模型认为任务完成或无事可做时，Action 字段只能输出 `FINISH` | 部署循环置 `task_complete=True` 并退出 |

网格模式（`task_template_grid`，`grid()` 之后启用）：

| 动作名 | 参数 | 语义 | 返回 / 后续观测 |
| --- | --- | --- | --- |
| `tap(area: int, subarea: str)` | `area`：方格编号；`subarea` ∈ `center / top-left / top / top-right / left / right / bottom-left / bottom / bottom-right`（九方位） | 点击方格内指定子方位；示例 `tap(5, "center")` | 重新截图观察 |
| `long_press(area: int, subarea: str)` | 同上 | 长按方格内指定子方位；示例 `long_press(7, "top-left")` | 重新截图观察 |
| `swipe(start_area: int, start_subarea: str, end_area: int, end_subarea: str)` | 起点方格+子方位，终点方格+子方位 | 两点间滑动；示例 `swipe(21, "center", 25, "right")` | 重新截图观察 |

> 输出格式（提示词固定四段）：`Observation: …` / `Thought: …` / `Action: …` / `Summary: …`；每轮只出一个动作。
> 来源：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/prompts.py>

#### B-2 运行时：宿主侧真正落到设备的执行函数（源码 `scripts/and_controller.py`）

模型动作名经解析后映射到下面的 ADB 执行接口；返回码非 0 时执行接口返回字符串 `"ERROR"`。

| 动作名（运行时函数） | 参数 | 语义 | 返回 / 后续观测 |
| --- | --- | --- | --- |
| `back()` | 无参 | `adb shell input keyevent KEYCODE_BACK`；**仅反思判定 `BACK` 时由运行时触发，不是模型可直接选的主动作** | ADB 命令 stdout；失败 `"ERROR"` |
| `tap(x, y)` | `x, y`：绝对像素坐标（由标签对应 bbox 中心换算） | `adb shell input tap x y` | 同上 |
| `text(input_str)` | `input_str`：字符串（空格转 `%s`、去除单引号） | `adb shell input text …` | 同上 |
| `long_press(x, y, duration=1000)` | `x, y`：像素坐标；`duration`：毫秒，默认 1000 | 用同点 `input swipe x y x y duration` 实现长按 | 同上 |
| `swipe(x, y, direction, dist="medium", quick=False)` | 起点像素；`direction` ∈ 四方向；`dist` ∈ `short/medium/long`；`quick` 布尔 | 单位距离 = 屏宽 / 10；`long` ×3、`medium` ×2；普通时长 400ms，`quick` 100ms；`input swipe` | 同上 |
| `swipe_precise(start, end, duration=400)` | `start=(x,y)`、`end=(x,y)` 像素点 | 网格模式两点滑动；`input swipe 起点 终点 duration` | 同上 |

> 注意：运行时存在 `back()`，但模型提示词的主动作清单里**没有**「返回」动作；返回只在探索期反思判 `BACK` 时由系统自动执行。
> 来源：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/and_controller.py>

### (c) 元素定位方式

**做法：无障碍树 dump + 截图叠数字标签号；模型选标签号，运行时反查 bbox 中心像素。**

1. 每轮 `adb shell uiautomator dump` 拉取控件 XML；`traverse_tree` 遍历 `clickable=true` / `focusable=true` 节点，解析 `bounds=[x1,y1][x2,y2]`，取中心点。
2. 节点间中心距离 ≤ `MIN_DIST=30` 像素视为重叠，后者丢弃（配置 `config.yaml`）。
3. `draw_bbox_multi` 在截图上把数字标签画在元素中心；标签从 1 开始编号。
4. 模型输出标签号 → 运行时按 `elem_list[area-1].bbox` 取中心像素 → 调 `tap/long_press/swipe`。
5. **兜底路线（网格）**：元素没被标注时模型调 `grid()`，`draw_grid` 把屏幕切成方格编号；再用方格号 + 九方位子区域定位（`area_to_xy` 把方格号+子方位换算成像素）。

**坐标归一化**：模型**不直接出坐标**，出标签号 / 方格号；运行时使用设备绝对像素。无文本锚点动作；定位信息来自 XML 树的 bounds 与可点击/可聚焦属性。

**真实示例**（`task_executor.py` 部署循环内）：
- 模型返回 `tap(5)` → 运行时 `tl, br = elem_list[4].bbox`，`x, y = 中心点` → `controller.tap(x, y)`。
- 网格模式返回 `tap_grid(5, "center")` → `area_to_xy(5, "center")` 得像素点 → `controller.tap(x, y)`。

> 来源：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/task_executor.py> ；配置 <https://github.com/TencentQQGYLab/AppAgent/blob/main/config.yaml>

### (d) 循环与反思：explore vs deploy、经验沉淀

#### 两个阶段（README Step 3 / Step 4，源码 `learn.py`、`run.py`）

- **探索阶段 explore（`learn.py`）**，二选一：
  - **自主探索**：模型自己尝试给定任务；每步动作后做一次反思（见下），把交互过的元素写成文档存盘。
  - **人工演示**：用户手动操作，截图元素同样叠标签；用户按提示判断下一步动作与目标，输入 `stop` 结束；从演示路径生成文档。
- **部署阶段 deploy（`run.py` / `task_executor.py`）**：先检测该 App 是否已有文档库（`auto_docs/` 自主探索产物 / `demo_docs/` 演示产物）；无文档时可选择「不带文档跑」（README 明确提示成功率不保证）。部署循环**不再做动作后反思**，只把匹配到的元素功能描述注入提示词辅助决策。

#### 反思机制（仅自主探索；`self_explorer.py` + `self_explore_reflect_template`）

每步动作前后各截一张图（before / after），把两张图 + 动作描述 + 任务描述交给模型反思，输出四选一决策：

| 决策 | 判据 | 运行时动作 | 是否写文档 |
| --- | --- | --- | --- |
| `BACK` | 动作把页面带到了无法继续任务的死路 | 自动 `controller.back()` 返回上一页；元素加入 `useless_list` 黑名单 | 写（元素功能描述） |
| `INEFFECTIVE` | 前后截图完全相同（光标位置变化不算相同） | 元素加入 `useless_list`，本轮不再点它 | 不写 |
| `CONTINUE` | 页面变了，但与动作描述不符、也没推进任务 | 元素加入 `useless_list`，继续交互其他元素 | 写 |
| `SUCCESS` | 动作成功推进了任务（即使尚未完成） | 继续下一步 | 写 |

#### 经验文档（document）沉淀

- 每个元素按 `resource-id`（无 id 则用 `class_宽_高`，拼接 content-desc）存一个 `<uid>.txt`，内容是 dict：`{"tap": "", "text": "", "v_swipe": "", "h_swipe": "", "long_press": ""}`，按动作类型记功能描述。
- 部署时按当前界面元素匹配文档文件，把 `tap / text / long_press / v_swipe / h_swipe` 描述拼进提示词，并提示模型「优先交互已记录文档的元素」。
- `DOC_REFINE=false`（默认）：同一 resource-id 已有文档就不重写；置 `true` 则基于旧文档精炼（`refine_doc_suffix`）。文档可人工修订。
- 探索期 `useless_list` 只在当次探索进程内有效，不跨任务沉淀。

#### 成功 / 失败判据

- 成功：模型输出 `FINISH`。
- 失败 / 中断：ADB 命令返回 `ERROR`、模型响应解析为 `ERROR`、截图或 XML 抓取 `ERROR`，任一发生即 `break` 退出。
- 硬上限：`MAX_ROUNDS=20`（`config.yaml`）；达到上限以「max rounds」结束。
- 轮间隔：`REQUEST_INTERVAL=10` 秒，两次模型请求之间固定休眠。

> 来源：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/self_explorer.py> ；<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/prompts.py>（反思模板段）

### (e) 稳定性

| 维度 | 现状（源码核实） |
| --- | --- |
| 失败重试 | **无自动重试**。ADB 执行返回 `"ERROR"` 直接 `break`；模型调用失败 / 动作解析 `ERROR` 直接 `break`；截图 / XML 抓取 `ERROR` 直接 `break`。 |
| 错误页 / 异常处理 | 无专门错误页识别；死路由反思 `BACK` 决策触发返回，仅探索期有效。 |
| 人工接管 | 无运行时 `call_user` / 接管动作。仅启动时交互式选择设备、选择文档库、确认是否无文档继续。 |
| 等待策略 | 只有固定 `REQUEST_INTERVAL=10s` 轮间隔；无 `wait()` 动作、无等待元素出现 / 页面稳定的判据。 |
| 重复动作防护 | 探索期 `useless_list` 拉黑无效元素；部署期无此机制。 |

### (f) 可借鉴点（给我方 Android 内置 Agent）

1. **标签号路线与我方控件树天然契合**：我方节点已有序号 i，完全可以让模型「选序号」而不是出坐标；截图叠号是可选增强，先把树序号 + text/desc 喂给模型即可起步。
2. **无效元素黑名单成本极低、收益直接**：在单任务会话内维护一个「前后截图无变化 / 点了没反应」的节点 id 黑名单，本轮不再点，避免在死控件上空转。
3. **双帧反思判据可直接补「页面变化判据」缺口**：动作前后各取一帧，让模型判 `SUCCESS / INEFFECTIVE / CONTINUE / BACK`；`INEFFECTIVE` 拉黑、`BACK` 自动系统返回、`SUCCESS` 才推进认知。
4. **经验文档按节点身份沉淀、按需注入**：先做「单任务内笔记」，再考虑跨任务文档；每条记录挂在节点 id / 文本上，部署时按当前树匹配注入，描述只写通用功能、不写具体人名 / 地名。
5. **死路自动回退**：反思判 `BACK` 时执行系统返回键，比让模型自己选「返回」动作更稳（AppAgent 也是运行时触发，不开放给模型当主动作）。

---

## 2. UI-TARS（bytedance/UI-TARS · UI-TARS-desktop）

### (a) 概览

| 项 | 内容 |
| --- | --- |
| 仓库 URL | 模型 / 论文仓：<https://github.com/bytedance/UI-TARS> ；开源代码 / SDK：<https://github.com/bytedance/UI-TARS-desktop> |
| 一句话定位 | 字节跳动原生 GUI 智能体模型：基于 VLM 读截图，直接预测桌面 / 手机 / 浏览器的下一步操作；desktop 仓提供可扩展 Operator 的 TypeScript SDK（NutJS 桌面操作、ADB 安卓操作、浏览器操作等） |
| 许可证 | Apache-2.0（SDK 文件头 `SPDX-License-Identifier: Apache-2.0`，仓库 LICENSE） |
| 活跃度 | GitHub API 一次返回：`UI-TARS` 11,704 stars、推送 2026-01-27；`UI-TARS-desktop` 39,604 stars、推送 2026-10-09；两仓 API 均返回 `archived=True`（该标记与 desktop 近期推送存在矛盾，未二次核实）。模型卡：<https://seed-tars.com/1/> 、<https://seed-tars.com/1.5/> |
| 补充 | 另有 SDK 内 `@multimodal/seed-gui-agent` 等封装；动作空间以 SDK `constants.ts` 与各 Operator 源码为准 |

### (b) 动作空间表

#### B-1 模型侧：提示词输出的动作（SDK `packages/ui-tars/sdk/src/constants.ts` `SYSTEM_PROMPT` / `DEFAULT_ACTION_SPACES`；V1.5 提示词见 `apps/ui-tars/src/main/agent/prompts.ts`）

| 动作名 | 参数 | 语义 | 返回 / 后续观测 |
| --- | --- | --- | --- |
| `click(start_box='[x1, y1, x2, y2]')` | `start_box`：坐标框，可单点 `(x,y)` 或两点框 `(x1,y1,x2,y2)`；V1.5 写法 `<\|box_start\|>(x1,y1)<\|box_end\|>` | 左键单击指定位置（运行时取框中心） | 执行后下一轮重新截图观察 |
| `left_double(start_box=…)` | 同上 | 左键双击 | 重新截图观察 |
| `right_single(start_box=…)` | 同上 | 右键单击 | 重新截图观察 |
| `drag(start_box=…, end_box='[x3, y3, x4, y4]')` | 起点框 + 终点框 | 从起点拖拽到终点 | 重新截图观察 |
| `hotkey(key='ctrl c')` | `key`：组合键，空格分隔、小写；提示词约定单次不超过 3 键 | 触发键盘快捷键（如 `ctrl c`） | 重新截图观察 |
| `type(content='xxx')` | `content`：输入文本；需转义 `\'` `\"` `\n`；结尾 `\n` 表示提交回车 | 向当前焦点输入框输入文本 | 重新截图观察 |
| `scroll(start_box=…, direction='down\|up\|right\|left')` | `start_box`：起始位置框；`direction`：四方向 | 向指定方向滚动一页 / 一段 | 重新截图观察 |
| `wait()` | 无参 | 睡眠 5 秒（ADB Operator 为 2 秒）后重新截图检查变化 | 等待后的新截图作为下一轮观察 |
| `finished()` | 无参（部分变体 `finished(content='xxx')` 带完成报告） | 任务完成并提交 | 循环置 `StatusEnum.END` 退出 |
| `call_user()` | 无参 | 任务无解 / 需要用户帮助时提交并呼叫用户 | 循环置 `StatusEnum.CALL_USER` 退出，等待用户回应 |

> **输出格式**（提示词固定两段）：
> ```
> Thought: ...
> Action: ...
> ```
> 解析器兼容历史格式：`Reflection: … Action_Summary: … Action: …`；o1 模式兼容 `<Thought>…</Thought>` 标签。一步可输出多个动作，动作串按空行 `\n\n` 拆分。
> 来源：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/constants.ts> ；<https://github.com/bytedance/UI-TARS-desktop/blob/main/apps/ui-tars/src/main/agent/prompts.ts> ；解析器 <https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/action-parser/src/actionParser.ts>

#### B-2 运行时：Operator 执行函数（`packages/ui-tars/operators/...`）

**NutJS 桌面 Operator**（`operators/nut-js/src/index.ts`）：模型动作名经别名归一后落到 nut-js 鼠标 / 键盘接口。

| 动作名（运行时分支 / 别名） | 参数 | 语义 | 返回 / 后续观测 |
| --- | --- | --- | --- |
| `click` / `left_click` / `left_single` | `start_box` 解析出的中心像素 | 移到点 → 睡 100ms → 左键单击 | `ExecuteOutput.status`，回到截图循环 |
| `left_double` / `double_click` | 同上 | 左键双击 | 同上 |
| `right_click` / `right_single` | 同上 | 右键单击 | 同上 |
| `middle_click` | 同上 | 中键单击（SDK 支持，提示词默认清单未列） | 同上 |
| `hover` / `mouse_move` | `start_box` | 仅移动鼠标到点 | 同上 |
| `drag` / `left_click_drag` / `select` | `start_box` + `end_box` | 起点按下拖拽到终点 | 同上 |
| `type` | `content` | 逐字输入；Windows 走剪贴板 `ctrl v` 粘贴；结尾 `\n` 追加回车 | 同上 |
| `hotkey` | `key` 字符串 | 拆键 → keyMap 映射 → 组合键按下 | 同上 |
| `scroll` | `start_box` + `direction` | 按方向滚动 | 同上 |
| `wait` | 无 | `sleep(5000)` | 重新截图 |
| `finished` / `call_user` | — | 内部终止动作，由 SDK 循环截获置状态 | 退出循环 |

**ADB 安卓 Operator**（`operators/adb/src/index.ts`）动作空间（其 `MANUAL.ACTION_SPACES`）：`click`、`type`、`swipe`（`start_box`+`end_box`）、`scroll`（必须带 `start_box`）、`hotkey`（可用键：`enter, back, home, backspace, delete, menu, power, volume_up, volume_down, mute, lock`）、`wait`（2s）、`press_home()`、`finished()`、`call_user()`。
- `click` → `input tap 像素坐标`；`swipe/drag` → `input swipe 起点 终点 300ms`；`scroll` → 起点按方向偏移 100px 的 300ms 滑动；`press_home` → `KEYCODE_HOME`。
- 中文输入：检测默认输入法；非 AdbIME 时尝试切 `com.android.adbkeyboard/.AdbIME`，切不过来返回 `StatusEnum.ERROR`。

> 来源：<https://github.com/bytedance/UI-TARS-desktop/tree/main/packages/ui-tars/operators/nut-js/src/index.ts> ；<https://github.com/bytedance/UI-TARS-desktop/tree/main/packages/ui-tars/operators/adb/src/index.ts>

### (c) 元素定位方式

**做法：纯视觉坐标，不叠标签号、不用文本锚点。**

- 模型直接在 `start_box / end_box` 里给坐标；坐标为 **0–1000 归一化值**（`DEFAULT_FACTORS=[1000,1000]`），原点左上；框可为单点 `(x,y)` 或框 `(x1,y1,x2,y2)`，运行时取框中心。
- 归一化 → 像素换算（`sdk/src/utils.ts` `parseBoxToScreenCoords`）：
  - `x = round(((x1+x2)/2) * screenWidth * widthFactor) / widthFactor`，y 同理；
  - V1.5 模型按「缩放后图像尺寸」计算 `smartResizeFactors`（`IMAGE_FACTOR=28`，有最小 / 最大像素与长宽比约束），再除因子反算像素。
- 截图侧：NutJS 截图先按 `pixelDensity` 去掉缩放因子得到逻辑分辨率；ADB 截图 `scaleFactor=1`。
- **无元素编号、无文字匹配动作**；定位完全靠模型对截图的视觉 grounding。

**真实示例**（提示词示例）：
- `Action: click(start_box='<|box_start|>(279,81)<|box_end|>')`
- `Action: drag(start_box='<|box_start|>(100,200)<|box_end|>', end_box='<|box_start|>(300,200)<|box_end|>')`
- `Action: hotkey(key='ctrl c')` ；`Action: scroll(start_box='<|box_start|>(500,400)<|box_end|>', direction='down')`

> 来源：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/utils.ts> ；<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/shared/src/constants/vlm.ts>

### (d) 循环与反思：多步循环、终止条件、历史压缩

#### 循环结构（`sdk/src/GUIAgent.ts` `GUIAgent.run`）

- `while(true)` 串行循环，每轮：截图 → 组历史消息 → 调模型 → 解析出一个或多个动作 → 逐个交 Operator 执行 → 回到截图。
- **轮次硬上限**：`maxLoopCount` 默认 `MAX_LOOP_COUNT=100`；超限置 `ErrorStatusEnum.REACH_MAXLOOP_ERROR` 退出。
- **截图错误上限**：`snapshotErrCnt >= MAX_SNAPSHOT_ERR_CNT=10` 置 `SCREENSHOT_RETRY_ERROR` 退出；无效截图 `sleep(1000)` 后继续计数。
- **三层重试**（均走 `async-retry`，默认 `retries=0`，`minTimeout=5000ms`，可在 config 配 `retry.screenshot / retry.model / retry.execute`）：截图、模型调用、动作执行各自独立重试；执行重试耗尽置 `EXECUTE_RETRY_ERROR`。
- **终止 / 内部动作**：
  - `finished` → `StatusEnum.END`；`call_user` → `StatusEnum.CALL_USER`；
  - `error_env` → `StatusEnum.ERROR`（环境错误）；`max_loop` → 达上限错误；
  - 外部 `signal.aborted` / `isStopped` → `StatusEnum.USER_STOPPED`。
- **历史压缩**：图片滑窗 `MAX_IMAGE_LENGTH=5`（超出从最老的开始丢）；文本历史只保留最近 30 条消息；可选 `loopIntervalInMs` 轮间隔休眠。

#### 反思机制

- 模型在 `Thought` 里写「小计划 + 下一步目标（含目标元素）」；解析器把 `Reflection` / `Action_Summary` 保留到结构化结果的 `reflection / thought` 字段。
- SDK 循环内**没有独立的反思 Agent**；反思发生在模型自身的 Thought 文本里。V1.5 提示词要求 Thought 先形成明确策略再行动；旧版格式里 `Reflection` 用于复盘上一步、`Action_Summary` 提炼本步结论。
- 观察变化主要靠 `wait()` 动作（睡固定时长后重截图）与每轮新截图对比；SDK 本身不做前后帧 diff。

> 来源：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/GUIAgent.ts> ；<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/shared/src/constants/vlm.ts>

### (e) 稳定性

| 维度 | 现状（源码核实） |
| --- | --- |
| 失败重试 | 截图 / 模型 / 执行三层均可配重试（`async-retry`），默认不重试；执行失败捕获后置错误状态，不会无限重试。 |
| 错误页 / 异常处理 | 环境错误由模型输出内部动作 `error_env` 触发；截图损坏有计数上限；Operator 执行异常进入 `EXECUTE_RETRY_ERROR` 分支。 |
| 人工接管 | `call_user()`：无解或需帮助时提交任务并呼叫用户，用户回应进入 `user_resp`；状态 `CALL_USER` 挂起等待。 |
| 等待策略 | `wait()` 固定等待（桌面 5s / ADB 2s）后重截图；无「等待某元素出现」的条件等待。 |
| 上下文稳定 | 图片 5 张滑窗、文本 30 条截断，防止长轨迹撑爆上下文；动作解析支持流式截断保护（解析器按完整坐标再落动作）。 |

### (f) 可借鉴点（给我方 Android 内置 Agent）

1. **动作清单与输出格式先固定下来**：一套显式枚举的函数名 + 参数，Thought 与 Action 分离；我方纯 JSON function calling 下，Thought 放文本字段、Action 走 tool_call，不要把思考混进参数里。
2. **坐标归一化 0–1000 与分辨率解耦**：模型出 0–1000 相对坐标，运行时再乘屏幕宽高；框支持单点 / 两点，执行时取中心。我方已有树节点 box，可在「按序号」与「按坐标」两套定位间互通换算。
3. **显式终止 / 求助 / 等待三个收尾动作**：`finished`（完成）、`call_user`（求助 / 接管）、`wait`（固定等待后重截图）。这三个我方目前都缺，优先级最高的是 `finished` 与 `call_user`。
4. **硬上限 + 错误计数 + 可配重试**：最大轮次（如 100）、截图连续失败上限、动作执行重试次数，三者兜底防止死循环；重试默认关闭、按需开启。
5. **历史压缩策略**：截图只留最近 N 张、文本历史截断最近 K 条；长任务靠「摘要结论」进历史，而不是堆叠全部帧。

---

## 3. AgentCPM-GUI（附 GUI-Owl / Mobile-Agent-v3 补充）

### (a) 概览

| 项 | 内容 |
| --- | --- |
| 仓库 URL | <https://github.com/OpenBMB/AgentCPM-GUI>（默认分支 `master`） |
| 一句话定位 | 基于 MiniCPM-V（8B）、面向中文 Android App 的端侧 GUI Agent 模型；THUNLP / 中国人民大学 / 面壁智能联合开发；紧凑 JSON 动作格式，平均动作长度 9.7 tokens |
| 许可证 | Apache-2.0（仓库 `LICENSE` 文件头 Apache License 2.0） |
| 活跃度 | README 更新于 2025-05-13；论文 arXiv:2506.01391（2025-06）。星标数 / 最近推送时间因 GitHub API 限流**未验证** |
| 参考来源 | 模型页 <https://openbmb.cn/model/agentcpm-gui> ；论文 <https://arxiv.org/pdf/2506.01391> |

### (b) 动作空间表

> 输出形态：**单个紧凑 JSON 对象**（无多余空白），关键字段大小写敏感；一步只含一个原始动作 + 可选修饰符（`duration`、`thought`）和 / 或任务级 `STATUS`。Schema 来源：`eval/utils/schema/schema.json`。

| 动作名 | 参数 | 语义 | 返回 / 后续观测 |
| --- | --- | --- | --- |
| Click | 必填 `POINT:[x,y]`；可选 `duration`、`thought`、`STATUS` | 在 0–1000 归一坐标处单击（原点左上） | 重新截图观察；`{"POINT":[480,320]}` |
| Long Press | 必填 `POINT:[x,y]`、`duration:1000`；可选 `thought`、`STATUS` | 长按坐标点（提示词建议 >200ms；`duration` 单位毫秒，schema 默认 200） | 重新截图观察；`{"POINT":[480,320],"duration":1000}` |
| Swipe | 必填 `POINT:[x,y]` + `to:"up\|down\|left\|right"` 或 `to:[x,y]`；可选 `duration`、`thought`、`STATUS` | 从起点向指定方向 / 另一坐标滑动 | 重新截图观察；`{"POINT":[500,200],"to":"down"}` |
| Press key | 必填 `PRESS:"HOME\|BACK\|ENTER"`；可选 `duration`、`thought`、`STATUS` | 触发系统 / 导航键 | 重新截图观察；`{"PRESS":"HOME"}` |
| Type text | 必填 `TYPE:"<text>"`；可选 `duration`、`thought`、`STATUS` | 向当前输入焦点插入文本 | 重新截图观察；`{"TYPE":"Hello, world!"}` |
| Wait | 必填 `duration`（毫秒，schema 默认 200）；可选 `thought`、`STATUS` | 空闲等待指定时长，无其他动作 | 等待后重新截图；`{"duration":500}` |
| Task-level status | 必填 `STATUS:"continue\|finish\|satisfied\|impossible\|interrupt\|need_feedback"`；可选 `duration`、`thought` | 报告任务进度 / 终态；可单独出现，也可随原始动作一起出现 | 按 STATUS 分支：`finish` 完成、`need_feedback` 需用户反馈等；`{"STATUS":"finish"}` |

> **schema 与 README 的一处差异**：README 表格把 `STATUS` 取值列为 `start / continue / finish / satisfied / impossible / interrupt / need_feedback`；`schema.json` 枚举实际为 `continue / finish / satisfied / impossible / interrupt / need_feedback`（**无 `start`**），默认 `continue`。以 schema.json 为准。
>
> `STATUS` 语义（schema 描述）：`satisfied` 无需操作（任务已满足）；`impossible` 任务无法完成；`interrupt` 任务中断；`need_feedback` 需要用户反馈。
> 来源：<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/eval/utils/schema/schema.json> ；<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/README.md>

### (c) 元素定位方式

**做法：纯坐标 grounding，无标签号、无文本锚点动作。**

- 坐标为相对屏幕左上角原点、按宽高比例缩放到 **0–1000** 的整数坐标（`POINT` 数组 `[x,y]`，item 约束 `0 ≤ int ≤ 1000`）。
- 换算公式（README）：
  - 归一化：`rel_x = int(abs_x / width * 1000)`，`rel_y = int(abs_y / height * 1000)`
  - 反算：`abs_x = int(rel_x / 1000 * width)`，`abs_y = int(rel_y / 1000 * height)`
- 输入图像推理前按最长边 1120 缩放（`__resize__`）。
- **真实示例**：`{"thought":"任务目标是点击屏幕上的‘会员’按钮。当前界面显示了应用的推荐页面，顶部有一个导航栏。点击‘会员’按钮可以访问应用的会员相关内容。","POINT":[729,69]}`

> 来源：<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/README.md> ；<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/eval/utils/schema/schema.json>

### (d) 循环与反思：仓库内提供了什么

- **仓库形态**：模型权重加载脚本 + 离线评测 harness（`eval/`）；未包含在真实设备上长期运行的在线 Agent 循环。
- **动作校验**：`convert_output.py` `parse_action` 先用 `jsonschema.validate` 按 schema 校验 JSON；校验失败打印「JSON is NOT valid according to the schema」并返回 `(None, None, None)`，不进入执行转换。
- **反思 / 推理**：模型可在可选 `thought` 字段内输出思维过程；RFT 训练阶段要求动作前先「思考」（论文 / 模型页描述）。仓库内**未见**独立反思 Agent、经验文档沉淀或跨任务记忆机制。
- **成功 / 失败 / 求助判据**：全部编码在 `STATUS` 枚举里 —— `finish` 完成、`satisfied` 已满足无需操作、`impossible` 不可完成、`interrupt` 中断、`need_feedback` 需要用户反馈、`continue` 继续推进。
- **经验沉淀**：未查到仓库内有持久化经验库 / 任务手册机制。

> 来源：<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/eval/utils/convert_output.py>

### (e) 稳定性

| 维度 | 现状 |
| --- | --- |
| 失败重试 | 评测脚本内未见在线动作重试；JSON 校验失败即丢弃该步动作（返回 None）。在线部署的重试策略**未查到**。 |
| 错误页 / 异常处理 | 依赖 `STATUS: impossible / interrupt` 由模型显式上报；无内置错误页识别。 |
| 人工接管 | `STATUS: need_feedback` 表示需要用户反馈；仓库未提供接管 / 回应闭环代码。 |
| 等待策略 | `Wait` 动作 + `duration`（毫秒，默认 200）；无条件等待元素。 |
| 输入边界 | `TYPE` 只向当前焦点输入；不负责先点击聚焦。中文输入依赖设备输入法（评测 harness 未含 IME 切换逻辑）。 |

### (f) 可借鉴点（给我方 Android 内置 Agent）

1. **一个 JSON 对象、一个原始动作 + 可选 thought/STATUS**：schema 紧凑、字段大小写敏感，很契合纯 JSON function calling；把「思考」做成可选字符串字段，动作字段互斥。
2. **用 STATUS 枚举把任务终态显式编码**：`continue / finish / satisfied / impossible / interrupt / need_feedback` 覆盖「完成 / 已满足 / 做不到 / 中断 / 要反馈 / 继续」六种分支，运行时据此决定退出、回退或挂起，比只靠模型自觉说「做完了」稳。
3. **`duration` 统一承载长按时长与等待毫秒**，带默认值兜底（schema 默认 200ms）；长按与等待共用一个字段，减少动作数量。
4. **schema 校验前置**：动作 JSON 先过校验再执行，非法动作直接走错误分支，不落到设备上。
5. **动作集保持精简**：7 类原始动作覆盖触屏 / 键 / 输入 / 等待 / 状态，端侧与小上下文友好；我方 15 个工具可按此原则合并相近动作。

### 附：GUI-Owl（Mobile-Agent-v3 同源，阿里通义实验室）

> 说明：任务允许在 AgentCPM-GUI 与 GUI-Owl 二选一。AgentCPM-GUI 已从源码 / schema 核实；GUI-Owl 部分仅核到**论文 Table 9**，仓库源码（<https://github.com/X-PLUG/MobileAgent>）本次未能成功读取，动作参数细节以论文为准，JSON / function-calling 的具体 schema **未验证**，不作源码级结论。

- **定位**：基于 Qwen2.5-VL 后训练的原生端到端 GUI 基础模型，支持 Mobile / PC / Web；Mobile-Agent-v3 框架的执行模型。论文 arXiv:2508.15144（2025-08）。
- **仓库 / 许可证**：代码在 <https://github.com/X-PLUG/MobileAgent>；第三方资料（FollowAgents）称 MIT，**未在源码核实**；星标 / 活跃度**未验证**。

**动作空间（论文 Table 9：Action Space of GUI-Owl on Mobile）**

| 动作名 | 参数 | 语义 | 返回 / 后续观测 |
| --- | --- | --- | --- |
| `key` | `keyevent`（adb keyevent 语法） | 通过 adb keyevent 触发按键事件 | 论文未注明；回到下一步观察 |
| `click` | `(x, y)` | 点击屏幕指定坐标 | 同上 |
| `long_press` | `(x, y)`、`seconds` | 在坐标点长按指定秒数 | 同上 |
| `swipe` | `(x, y)`、`(x2, y2)` | 从起点滑动到终点 | 同上 |
| `type` | 文本 | 向已激活输入框输入指定文本 | 同上 |
| `answer` | 答案文本 | 输出指定答案（问答类任务） | 同上 |
| `system_button` | `Back / Home / Menu / Enter` | 按指定系统按钮 | 同上 |
| `open` | 应用名文本 | 按文本打开设备上的应用 | 同上 |
| `wait` | `seconds` | 等待指定秒数观察变化 | 同上 |
| `terminate` | `success / failure` | 终止当前任务并报告成败 | 终态退出 |

- **输出格式**：默认采用 Qwen function calling 格式；响应含 reasoning（推理）、action summary（动作摘要）、最终动作输出。为控制上下文，多轮历史只存每步的 conclusion（摘要），不存完整长思考。
- **坐标归一化**：论文 Table 9 未注明 0–1000 或像素；**未验证**。
- **框架层反思与记忆（Mobile-Agent-v3 四 Agent 分工）**：
  - Manager：战略规划，拆解 / 动态重排子目标；
  - Worker：执行当前子目标，产出「推理 + 动作 + 意图」元组；
  - Reflector：比对 Worker 意图与实际状态转移（S_t→S_{t+1}），判 `SUCCESS / FAILURE` 并生成因果反馈给 Manager；
  - Notetaker：仅在 `SUCCESS` 时提取关键屏幕元素（验证码、凭据等）存入持久记忆，供后续步骤 / 任务复用。
- 来源：论文 HTML <https://arxiv.org/html/2508.15144v2>（Table 9、§2.1、§4）；OpenReview <https://openreview.net/forum?id=vtBJhzM629>

---

## 4. 横向对比与对我方 Agent 的落地优先级

### 4.1 动作空间横向对比

| 能力 | AppAgent | UI-TARS | AgentCPM-GUI | GUI-Owl（论文） |
| --- | --- | --- | --- | --- |
| 单击 | `tap(标签号)` | `click(start_box)` | `POINT` | `click(x,y)` |
| 长按 | `long_press(标签号)` | 桌面端无独立长按（拖拽 / 双击替代）；ADB 清单无 | `POINT`+`duration` | `long_press(x,y,seconds)` |
| 双击 | 无 | `left_double` | 无 | 无 |
| 右键 | 无 | `right_single` | 无 | 无 |
| 拖拽 / 两点滑动 | `swipe` 标签号+方向+距离；网格 `swipe` 两点 | `drag(start_box,end_box)` | `POINT`+`to:[x,y]` | `swipe(x,y,x2,y2)` |
| 方向滑动 | `swipe(dir,dist)` | `scroll(direction)` | `to:方向` | 含在 `swipe` |
| 文本输入 | `text("…")` | `type(content)` | `TYPE:"…"` | `type` |
| 系统键 | 运行时 `back()`（反思触发，不开放模型） | `hotkey(key)`；ADB `hotkey`/`press_home` | `PRESS:HOME/BACK/ENTER` | `key(keyevent)` / `system_button` |
| 打开应用 | 无 | 无 | 无 | `open(应用名)` |
| 等待 | 无主动作（固定轮间隔） | `wait()`（5s / 2s） | `Wait`+`duration` | `wait(seconds)` |
| 完成 / 终止 | `FINISH` | `finished()` | `STATUS: finish` | `terminate(success/failure)` |
| 求助 / 接管 | 无 | `call_user()` | `STATUS: need_feedback` | 无显式（框架层 Reflector 反馈） |
| 其他终态 | 无 | 内部 `error_env / max_loop` | `satisfied / impossible / interrupt` | `terminate(failure)` |
| 定位方式 | 树节点叠标签号 + 网格兜底 | 纯视觉 0–1000 坐标 | 纯视觉 0–1000 坐标 | 坐标（归一化未验证） |
| 输出格式 | Observation/Thought/Action/Summary 文本段 | Thought / Action 两段；一步可多动作 | 单 JSON 对象 + 可选 thought/STATUS | Qwen function calling + reasoning/summary |

### 4.2 给我方 15 工具 JSON ReAct Agent 的建议（按优先级）

**P0（补齐收尾与兜底，改动小、收益大）**
1. 显式终态动作 / 字段：`finished`（成功）、`failed/impossible`（做不到）、`need_feedback`（呼叫用户接管）；参照 AgentCPM-GUI 的 STATUS 枚举，运行时据此退出 / 挂起 / 回退。
2. 最大轮次硬上限 + 截图 / 动作连续失败计数上限；动作执行可配重试（默认 0 次），杜绝死循环。
3. 动作 JSON 先过 schema / 枚举校验再落到设备；非法动作不执行，走错误分支。

**P1（利用我方已有无障碍树，补定位与变化判据）**
4. 定位以「树节点序号」为主：模型选序号，运行时反查 box；截图叠号作为可选增强。文本锚点复用我方「先精确后模糊」的按文字找控件能力。
5. 双帧反思：动作前后各一帧，判 `SUCCESS / INEFFECTIVE / CONTINUE / BACK`；无效节点进会话内黑名单，`BACK` 自动系统返回。先在部署循环里加这一步，不必先做跨任务经验库。
6. 补 `wait` 动作（固定毫秒 / 秒）与「页面是否变化」的粗判据（前后帧 / 树 diff），替代当前无等待、无变化感知的状态。

**P2（动作集扩充与上下文治理）**
7. 按需扩充长按（`duration` 毫秒）、拖拽（起点 + 终点坐标）；双击 / 右键在手机端优先级低，可后置。
8. 历史压缩：截图只留最近 N 张，文本历史截断最近 K 条；长任务每步只存摘要结论进上下文。
9. 经验沉淀分两步走：先做单任务内笔记（节点 id / 文本 → 功能描述），再考虑跨任务文档库；文档描述写通用功能，不写具体实体。

### 4.3 未验证 / 未查到事项清单

- AppAgent：2025-03 之后的提交活跃度未二次核实；无在线重试机制（源码所见即无）。
- UI-TARS：两仓 `archived` 标记来自一次 API 返回，与 desktop 近期推送存在矛盾，未核实；主仓 `bytedance/UI-TARS` 页面经 Web 抓取返回 404（仓库可能迁移 / 登录墙），模型动作空间以 desktop SDK 源码与 seed-tars 模型卡为准。
- AgentCPM-GUI：星标数 / 最近推送时间 API 限流未验证；在线部署的重试与接管闭环代码未查到（仓库为模型 + 离线评测）。
- GUI-Owl：仓库源码未成功读取；动作名 / 参数 / 定义来自论文 Table 9；坐标归一化方式、function-calling JSON schema 未验证；许可证 MIT 为第三方资料，未在源码核实。

---

## 附：主要来源 URL

**AppAgent**
- 仓库（重定向后）：<https://github.com/TencentQQGYLab/AppAgent>
- README：<https://github.com/TencentQQGYLab/AppAgent/blob/main/README.md>
- 提示词 / 动作模板 / 反思模板：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/prompts.py>
- 设备执行控制器：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/and_controller.py>
- 部署执行循环：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/task_executor.py>
- 自主探索 + 反思循环：<https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/self_explorer.py>
- 配置项：<https://github.com/TencentQQGYLab/AppAgent/blob/main/config.yaml>
- 项目主页：<https://appagent-official.github.io/> ；论文：<https://arxiv.org/abs/2312.13771>

**UI-TARS**
- 模型仓：<https://github.com/bytedance/UI-TARS>
- 代码 / SDK 仓：<https://github.com/bytedance/UI-TARS-desktop>
- SDK 动作空间常量：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/constants.ts>
- 轮次 / 图片窗 / 因子常量：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/shared/src/constants/vlm.ts>
- 系统提示词（V1.0 / V1.5 / Doubao 变体）：<https://github.com/bytedance/UI-TARS-desktop/blob/main/apps/ui-tars/src/main/agent/prompts.ts>
- 坐标换算工具：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/utils.ts>
- Agent 主循环：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/GUIAgent.ts>
- 动作解析器：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/action-parser/src/actionParser.ts>
- NutJS Operator：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/operators/nut-js/src/index.ts>
- ADB Operator：<https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/operators/adb/src/index.ts>
- 模型卡：<https://seed-tars.com/1/> ；<https://seed-tars.com/1.5/>

**AgentCPM-GUI / GUI-Owl**
- AgentCPM-GUI 仓库：<https://github.com/OpenBMB/AgentCPM-GUI>
- README（动作空间表 + 坐标换算）：<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/README.md>
- 动作 schema：<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/eval/utils/schema/schema.json>
- 输出转换 / 校验：<https://github.com/OpenBMB/AgentCPM-GUI/blob/master/eval/utils/convert_output.py>
- 模型页：<https://openbmb.cn/model/agentcpm-gui> ；论文：<https://arxiv.org/pdf/2506.01391>
- GUI-Owl / Mobile-Agent-v3 仓库：<https://github.com/X-PLUG/MobileAgent>
- 论文（Table 9 动作空间、§2.1 交互流程、§4 多 Agent 反思分工）：<https://arxiv.org/html/2508.15144v2> ；<https://arxiv.org/abs/2508.15144>
