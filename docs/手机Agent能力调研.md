# 五五客厅 · 手机 Agent 能力调研与实施方案（Agent-1）

> 口径：本文只做「调研 + 方案」，**未改动** `android/java/**`、`android/assets/agent/**` 任何一行；所有「现状」均指 `android` 目录当前 HEAD（`versionName 4.11`、`versionCode 231`、`minSdk 24`、`target 35`、`javac --release 8`、无 Gradle）。
> 调研对象：7 个开源手机 / GUI Agent 项目 + 1 个公认基准——Mobile-Agent v1/v2/v3（X-PLUG）、Open-AutoGLM（智谱）、droidrun、mobile-use（minitap）、AppAgent（腾讯）、UI-TARS（字节）、AgentCPM-GUI / GUI-Owl（面壁 / 阿里）、AndroidWorld（Google DeepMind 基准）。结论尽量溯源到源码文件或论文，查不到的一律标「未验证」，不臆造参数。
> 对照基线：本项目手机 Agent —— 原生 `PhoneAgent.java` 23 个方法（Agent 可用 16 个）、`DfzAccessibility.java` 无障碍服务；网页侧 `assets/agent/index.html` 为纯 ReAct + OpenAI 兼容 function calling，15 个工具，单线程串行，默认 14 步。
> 姊妹笔记（过程材料，逐个源码文件级别的来源与「未验证」清单）：见 `docs/调研附件-手机Agent/` 下三份——`手机GUI-Agent调研-MobileAgent-OpenAutoGLM.md`、`Android-Agent框架调研笔记-droidrun与mobile-use.md`、`视觉GUI-Agent调研笔记-动作空间与反思机制.md`。

## 0. 结论速览（按收益排序）

| 排序 | 事项 | 依据 | 预期收益 | 改动位置 |
|---|---|---|---|---|
| 1 | **动作后本地校验（`expect` 契约）**：每个动作带「期望看到什么」，原生判定 PASS / NOTHING / WRONG / STALE / BLOCKED，本地补丁解决，不惊动模型 | 七家里 4 家有「前后帧判定」（Mobile-Agent Reflector 的 A/B/C、AppAgent 的四分类），全部在模型之外做，而不是让模型自省 | 省掉每次「点了没反应」的整轮模型往返（2–4s）；空点通常占步数 20–30% | `index.html` 主循环 + `PhoneAgent` 新增 `snapshot` / `wait_for` |
| 2 | **观测合并 + 条件等待**：`dump` + `status` + `shot` 合成一次 `observe`；新增 `wait_for`（等文字出现/消失/界面稳定）替代盲等 `wait(ms)` | 七家**全部缺条件等待**（droidrun 只有内部 0.3s 稳定判定），这一格谁先做谁快 | 单步省 100–400ms；「慢设备抢跑」类失败基本消失 | `DfzAccessibility.dumpOnce` + `PhoneAgent` |
| 3 | **定位从「序号」升级为「稳定键 + 五级回退」**：`k = sha1(cls\|rid\|text\|desc\|量化box)`，点之前校验还在不在，不在就回 `stale` | droidrun 索引优先、mobile-use 三要素回退、AppAgent 叠号，本质都是「别让模型猜坐标」 | 误点率明显下降；模型不必每步重读整棵树 | `DfzAccessibility`（`Snap` 快照对象） |
| 4 | **上下文治理**：树压到 50 条紧凑格式、截图只留最近 1 张（旧图替换成占位文本）、历史只留最近 3 步明细 | Open-AutoGLM「每步移除旧图」、UI-TARS「图片窗 5 张 / 文本 30 条」、mobile-use「25 条裁剪」——三家都在省，只有我们在堆 | 14 步总输入从 10 万 token 级降到 2 万级；第 8 步之后不再「变傻」；首 token 延迟降 1–2s | `index.html` 的 `messages` 组装 |
| 5 | **安全阀**：`take_over`（登录/验证码/支付交还人工）、`ask_user`（多选项确认）、`finish(ok, reason)` 三态收尾 | AutoGLM 的 `Take_over`、UI-TARS 的 `call_user`、AgentCPM 的 `need_feedback` —— 三家设计里都有，我们一个都没有 | 从「乱点一气」变成「知道自己不该点」；这是敢让它碰真实 App 的前提 | `PhoneAgent` 新增 + 通知栏 |
| 6 | **长按 / 双击 / 拖拽 / 滚动到元素 / 回车** 五个手势补齐 | 手势力占 AndroidWorld 标准动作集一半；七家里 4 家有长按、2 家有双击，`scroll_to` 全员皆无（差异化） | 「列表里翻不到目标」不再靠模型反复 swipe 试 | `DfzAccessibility`（`GestureDescription` 多 stroke，无需新权限） |
| 7 | **断点续跑**：每步写 checkpoint，App 重启后提示「上次没做完，继续？」 | 七家全无（droidrun、mobile-use 源码均未找到续跑接口） | 来电/切后台/被杀之后不用从头再来 | `SharedPreferences("dfz_agent")` + `RoomWebActivity.onResume` |

一句话：**我们的 Agent 不是「动作太少」，而是「没人管它对不对」。** 七家竞品的差距不在动作数量（最少的 Mobile-Agent v3 只有 6 个原子动作），而在动作之后发生了什么：有没有判、判错了怎么补、补不回来怎么交还给人。这份报告的主线，就是把这三件事补上。

---

## 1. 七个开源手机 Agent 的动作空间对比

### 1.1 手势与输入

| 能力 | Mobile-Agent v3 | Open-AutoGLM | droidrun | mobile-use | AppAgent | UI-TARS | 我们（现状） |
|---|---|---|---|---|---|---|---|
| 单击 | `click(coordinate)` | `Tap(element)` | `click(index)` / `click_at(x,y)` | `tap(Target)` | `tap(标签号)` | `click(start_box)` | `tap(x,y)` / `click(i\|text)` |
| 按元素定位 | ✗ 纯坐标 | ✗ 纯坐标 | ✅ 无障碍树索引 | ✅ `resource-id` / `text` / `bounds` 三选一回退 | ✅ 截图叠数字标签号 | ✗ 纯坐标框 | ⚠️ dump 序号（一次 dump 就失效） |
| 长按 | `long_press(coordinate)`（提示词有、运行未接线） | `Long Press(element)` | `long_press(index)`、`long_press_at(x,y)` | `long_press_on(target, duration_ms=1000)` | `long_press(标签号)` | ADB 动作清单中无 | ✗ |
| 双击 | ✗ | `Double Tap(element)` | ✗ | ✗ | ✗ | `left_double(box)` | ✗ |
| 拖拽 | ✗（用 swipe 代） | ✗ | ✗ | ✗ | 网格模式两点 `swipe` | `drag(start_box, end_box)` | ✗ |
| 多指手势 | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| 方向滚动 | `swipe(coordinate, coordinate2)` | `Swipe(start, end)` | `swipe(coordinate, coordinate2, duration=1.0)` | `swipe_percentages(0–100)` | `swipe(element, direction, dist)` | `scroll(start_box, direction)` | `swipe(x1,y1,x2,y2,ms)` |
| **滚动到元素** | ✗ | ✗（只有「先 Swipe 查找」的提示词规则） | ✗ | ✗ | ✗ | ✗ | ✗ |
| 输入文本 | `type(text)` | `Type(text)`（自动切 ADB 键盘 + 清空 + 恢复输入法） | `type(text, index?, clear=False)` | `focus_and_input_text`（**输入后回读校验**） | `text("…")` | `type(content)` | `input(i\|target, text)`，无清空、无回读 |
| 清空输入框 | ✗ | ✅（内含） | ✅ `clear=True` | ✅ 独立工具 `focus_and_clear_text` | ✗ | ✗ | ✗ |
| 系统键 | `system_button(Back\|Home)` | `Back` / `Home` | `system_button(back\|home\|enter)` | `press_key(Enter\|Home\|Back)` | 仅运行时 `back()`，不对模型开放 | `hotkey` / `press_home` | `key(back\|home\|recents\|notifications\|settings)` |
| 回车提交 | ✗ | ✗ | ✅ `enter` | ✅ `Enter` | ✗ | ✅ `hotkey(enter)` | ✗ |
| 打开应用 | ✗（真实场景无此动作） | `Launch(app)`（需在包名映射表内） | `open_app(text)` | `launch_app(app_name)` + **3 次重试 / 15s 轮询前台包** | ✗ | ✗ | `open(name)`，启动即返回、不确认 |
| 固定等待 | ✗ | `Wait(duration)` | `wait(duration=1.0)` | `wait_for_delay(time_in_ms)` | ✗（固定 10s 轮间隔） | `wait()`（桌面 5s / ADB 2s） | `wait(ms)` |
| **条件等待 / 等界面稳定** | ✗ | ✗ | ⚠️ 内部 `wait_for_stable_ui`（0.3s） | ⚠️ 仅启动后轮询包名 | ✗ | ✗ | ✗ |
| **页面变化判定** | ✅ 前后帧交 Reflector 判 A/B/C | ✗（靠提示词规则） | ⚠️ 内部状态 hash | ⚠️ 靠 Cortex 读反馈 | ✅ 前后帧反思四分类 | ✗ | ✗ |

### 1.2 循环、上下文与安全阀

| 机制 | Mobile-Agent v3 | Open-AutoGLM | droidrun | mobile-use | AppAgent | UI-TARS | 我们（现状） |
|---|---|---|---|---|---|---|---|
| 每步观测 | 仅截图 | 仅截图（PNG 原始分辨率）+ `{"current_app":…}` | 树（过滤+索引）+ 可选截图（长边 2048 + 10×10 网格） | 树 JSON + 截图（JPEG q50） | 截图叠号 + uiautomator XML | 仅截图 | 树（90 条）+ 可选截图（620 宽） |
| 工具定义形态 | 段内 JSON（`### Action ###`），`json.loads`→`ast.literal_eval` 兜底 | 类 Python 文本 `do(action="Tap", element=[x,y])`，`ast.parse` 解析 | 原生 function calling 或 XML `<function_calls>` | LangGraph `bind_tools` | 自由文本 `Action: tap(5)` | `Thought:` / `Action:` 两段 | OpenAI function calling |
| 坐标 | 0–1000 归一化 | 0–1000 归一化 | 像素 / 截图像素 / 0–1000 三模式 | 像素 + 百分比 | 标签号 / 网格号 | 0–1000 归一化 | 绝对像素（无换算） |
| 步数上限 | 25 | 100 | 15 | 400（`RECURSION_LIMIT`） | 20 | 100 | 14 |
| 多角色 | Manager / Executor / Reflector / Notetaker | 单循环 | Manager + Executor（可选） | Planner / Orchestrator / Contextor / Cortex / Executor + Summarizer | 单 + 反思 | 单循环 | 单循环 |
| 反思触发 | 每步由 Reflector 判 A/B/C，连续 2 次 B/C 升级给 Manager 重规划 | ✗（18 条提示词恢复规则兜底） | 连续 2 次失败回 Manager | Cortex 提示词要求「识别重复失败换策略」 | 探索期每步反思写文档 | ✗ | ✗ |
| 笔记 / 记忆 | Notetaker（仅成功时记关键图文） | `Note`（占位）、`Call_API`（占位） | `<add_memory>` 旁路 | `save_note` / `read_note` / `list_notes` | 元素经验文档 `auto_docs/<uid>.txt` | ✗ | `remember` / `recall`（只记偏好） |
| **人工接管** | ✗ | ✅ `Take_over(message)` + 敏感操作确认回调 | ✗ | ✗ | ✗ | ✅ `call_user()` | ✗ |
| 终态 | `answer(text)` / 触顶标记 | `finish(message)` | `complete(success, message)` | 未明确 | `FINISH` | `finished()` / `call_user` / `error_env` | 模型自然停 + 步数上限 |
| 上下文省钱 | 近 5 步动作历史带成败 | **每步把旧消息里的图移除，只留文字** | 树过滤 + 索引压缩 | 历史 >25 条从旧裁剪 | 轮间隔 10s（省调用不省钱） | 图片滑窗 5 张、文本 30 条 | ✗（截图永久留在历史里） |
| 动作校验 | JSON 解析失败记 `invalid` 并跳过 | 解析失败直接 `finish`，不重试 | malformed 连续 3 次终止 | 参数/选择器逐级校验、失败回灌全部尝试明细 | 无 | 动作解析器兼容多种历史格式 | ✗（`JSON.parse` 失败直接当 `{}`，等于拿空参数调 `tap`） |

> 说明：`✗` 表示源码中未见该能力；`⚠️` 表示有相关机制但不是独立动作。所有取值的出处见第 1.4 节的分项目来源。

### 1.3 为什么「全员都没有」的两件事，恰好是最值得做的

对比完七家，有两格是齐刷刷的空白，而这两格恰好决定「快不快、顺不顺」：

1. **条件等待 + 滚动到元素**：七家全部缺失。所有人都在用「固定 sleep + 反复 swipe」硬扛，所以大家都会遇到「列表滑到底了还在滑」「页面没加载完就去点」。
2. **任务中断续跑**：七家全部没有（droidrun、mobile-use 的源码里都找不到续跑接口）。

为什么他们可以不做：他们跑在 PC 上通过 ADB 控制一台「专门用来跑任务」的手机，失败了重头再来成本很低。**我们不一样**——我们的 Agent 跑在用户自己天天用的手机上，任务被打断（来电、切应用、杀后台）是常态，而且用户不会「重头再来」，他会觉得「这玩意儿不好使」。所以这两格对我们不是加分项，是必需项。

### 1.4 分项目一句话结论

| 项目 | 一句话结论 | 关键来源 |
|---|---|---|
| **Mobile-Agent v3**（X-PLUG，MIT，9.4k★） | 四角色（Manager/Executor/Reflector/Notetaker）的纯视觉框架，真正值得抄的是「**前后两帧判 A/B/C**」和「**连续 2 次失败升级重规划**」；动作只有 6 个原子动作（`answer/click/long_press/type/system_button/swipe`），`long_press` 提示词有、运行未接线 | https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/utils/mobile_agent_e.py ；https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v3/mobile_v3/run_mobileagentv3.py ；https://arxiv.org/abs/2508.15144 |
| **Mobile-Agent v2** | 多角色里最有用的是 Reflection 的三分类：**A 符合预期 / B 错页自动 back / C 无变化**；这是「页面变化判定」的最省实现 | https://github.com/X-PLUG/MobileAgent/blob/main/Mobile-Agent-v2/run.py |
| **Open-AutoGLM**（Apache-2.0，26.7k★） | 十个动作里最该学的是 `Take_over`；源码 handler 实际有 14 个入口（另含 `Type_Name/Note/Call_API/Interact`，后三个是占位）；系统提示里内建 18 条恢复规则（Wait 最多三次、滑动失败换方向、搜索回退最多 3 次）；**每步把历史里的图移除**是省钱关键 | https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/actions/handler.py ；https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/config/prompts_zh.py ；https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/agent.py |
| **droidrun**（现 `droidrun/mobilerun`，MIT，10.2k★） | 12 个工具、**索引优先坐标兜底**、状态读取 7 次退避 + 一次服务重启恢复、`wait_for_stable_ui(0.3s)`——工程细节最扎实的一个 | https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/ui/provider.py ；https://github.com/droidrun/mobilerun/blob/main/mobilerun/tools/formatters/indexed_formatter.py |
| **mobile-use**（Apache-2.0，3.4k★） | 定位器 `Target`（resource-id + 同 id 序号 / text + 同 text 序号 / bounds）三要素回退、**输入后回读校验**、便签三件套、不可预测动作一轮只发一个 | https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/tools/types.py ；https://github.com/minitap-ai/mobile-use/blob/main/minitap/mobile_use/tools/index.py |
| **AppAgent**（MIT，6.9k★） | **截图叠数字标签号 + 模型选号**的开创者；`INEFFECTIVE` 判据（前后截图完全相同）+ 无效元素黑名单；探索期写元素经验文档、部署期按界面匹配注入 | https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/prompts.py ；https://github.com/TencentQQGYLab/AppAgent/blob/main/scripts/self_explorer.py |
| **UI-TARS**（Apache-2.0，desktop 39.6k★） | 统一动作空间 + `Thought`/`Action` 两段 + **0–1000 归一化坐标**；三个收尾动作 `finished()` / `call_user()` / `wait()`；图片滑窗 5 张、最大 100 轮 | https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/constants.ts ；https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/shared/src/constants/vlm.ts |
| **AgentCPM-GUI**（Apache-2.0） | 最紧凑的一种：**单个 JSON 对象 + 可选 `thought` + `STATUS` 六态**（`continue/finish/satisfied/impossible/interrupt/need_feedback`），动作 JSON 先过 schema 再执行 | https://github.com/OpenBMB/AgentCPM-GUI/blob/master/eval/utils/schema/schema.json |
| **基准参照：AndroidWorld** | 手机动作空间的「公认最小集」：`click / double_tap / scroll / swipe / input_text / navigate_home / navigate_back / keyboard_enter / open_app / status / wait / long_press / answer`；论文还指出「SeeAct 类纯文本方案在手机上失效，是因为它不利用界面元素」——这正是我们必须用无障碍树的原因 | https://arxiv.org/html/2405.14573v3/ |

### 1.5 三条路线，我们该走哪条

| 路线 | 代表 | 前提 | 对我们 |
|---|---|---|---|
| A. 纯视觉端到端 | Open-AutoGLM、UI-TARS、GUI-Owl | 必须有对 GUI 专门微调过的 VLM（AutoGLM-Phone-9B、UI-TARS-7B） | ❌ 我们的用户可能填 DeepSeek/GLM/Qwen 的通用对话模型，这些模型「看图点坐标」的能力很差；AndroidWorld 论文里纯文本 SeeAct 在手机上失败的原因就是「不利用界面元素」（https://arxiv.org/html/2405.14573v3/ ） |
| B. 树 / 索引优先 | droidrun、mobile-use | 无障碍树可用；模型只要能读文本 | ✅ 与我们现状最贴合，成本最低 |
| C. 混合：树为主 + 视觉兜底 | AppAgent（树叠号）、我们的目标形态 | 两者都有 | ✅✅ **推荐**：树能定位就用树（快、准、省 token），树读不出来（WebView 空树、Flutter/Compose、图标按钮）才截图叠号 |

一句话：**走 C，把 A 当成「以后接 GUI 专用模型时的加速档」，现在就别赌通用模型的坐标感。**

## 2. 我们现在有什么、缺什么

### 2.1 现有能力盘点（`PhoneAgent.java` 23 个 case，Agent 真正用得上的是 16 个）

| 现有方法 | 参数 | 竞品对应 | 缺口 |
|---|---|---|---|
| `dump` | `cap` | droidrun `get_state`、mobile-use 层级 dump、AndroidWorld a11y tree | 只有「一次性快照」：节点序号每次 dump 重排、点之前不校验序号是否还有效；无 `resource-id`、无可见性、无 drawingOrder、无遮挡判断 |
| `tap` | `x,y` | AndroidWorld `click`、droidrun `click_at` | 只有绝对像素，没有归一化坐标；越界不校验，`dispatchGesture` 失败也可能返回 true |
| `click` | `i` 或 `text` | droidrun `click(index)`、mobile-use `tap(Target)` | 只能「先 dump 再按序号/文字」，无 id 定位、无多命中消歧、无「点不中就换父容器/换坐标」的重试链 |
| `input` | `i`/`target`,`text` | droidrun `type`、mobile-use `focus_and_input_text` | 无 `clear`、无输入后回读校验、无「先聚焦再把光标移到末尾」、无提交 |
| `swipe` | `x1,y1,x2,y2,ms` | droidrun `swipe`、mobile-use `swipe_coordinates/percentages` | 只有裸坐标；没有方向语义（上/下/左/右）、没有「滚动到某元素出现」、没有百分比滑动 |
| `key` | `back/home/recents/notifications/settings` | droidrun `system_button`、mobile-use `press_key(Enter/Home/Back)` | 缺 `enter`、`delete`；`enter` 只能用 `ACTION_IME_ENTER`（API 30+）或点键盘按钮，需要单独实现 |
| `shot` | `w` | droidrun vision 截图（叠 10×10 网格）、AppAgent（叠元素编号） | 只有裸截图；没有元素标注（set-of-marks）、没有区域裁剪、没有和控件树对齐的 legend |
| `status` | — | droidrun `Current Phone State`（app/包名/键盘/焦点） | 缺 `activity`、键盘是否弹出、焦点元素、屏幕旋转、锁屏、电量/网络 |
| `apps` / `open` | `q` / `name` | droidrun `open_app`、mobile-use `launch_app` | `open` 成功即返回，不等前台包真的切过去（mobile-use 会轮询 15s 确认） |
| `url` | `url` | mobile-use `open_link` | 无 `pkg` 指定、无失败兜底 |
| `clipset` / `clipget` | `text` | 无（我方独有） | 可保留，作为输入法打不进中文时的兜底通道 |
| `notifs` / `notif_open` | `kw,max` | 无（我方独有） | 可保留，验证码场景很实用 |
| `a11y_open` / `petperm` / `toast` | — | — | 保留 |
| `pet` / `petsize` / `petstate` / `petforce` / `appwin` | — | — | 与本任务无关，保留 |

对照 7 个竞品，**我们缺的不是「某个炫技能力」，而是三层基础设施**：

1. **定位层**：竞品全部是「索引/选择器优先，坐标兜底」；我们只有「dump 序号」+「文字匹配」，序号一次 dump 就失效，等于每次都要重新观察，慢且脆。
2. **同步层**：没有一个「等界面稳定 / 等某个文字出现 / 判断点了有没有反应」的能力。现在只能靠模型自己调 `wait(800ms)` 盲等，这是「点了没反应→再点→点错→跑飞」的根因。
3. **任务层**：没有计划、没有便签、没有人工接管、没有断点续跑。竞品里 AutoGLM 的 `Take_over`、mobile-use 的 `save_note/read_note/list_notes`、droidrun 的 Manager/Executor 双层，解决的正是「跑偏了没人管」。

### 2.2 怎么补：可直接落地的 Java 接口

约定：全部挂在 `PhoneAgent.exec()` 的 `switch` 上（与现有风格一致），参数走 `JSONObject a`，返回 `JSONObject o`；`minSdk 24 / target 35 / javac --release 8`，涉及 API 30+ 的分支必须包 `Build.VERSION.SDK_INT` 判断；重活放 `DfzAccessibility`（无障碍服务里拿 `AccessibilityNodeInfo`/`dispatchGesture`），`PhoneAgent` 只做参数校验与线程调度。

#### P0（先做这四个，直接决定「能不能用」）

**① `observe` —— 一次拿全「这一屏」**

```java
case "observe":
// 入参: {cap:90, shot:false, marks:false, w:620, region:[l,t,r,b]?}
// 返回: {ok, pkg, activity, win, rot:0..3, kb:true|false,
//        focus:{i,text}|null, size:[w,h], hash:"a1b2c3",
//        nodes:[{i,k,text,desc,cls,rid,box:[l,t,r,b],tap,long,input,scroll,checked,sel,vis}],
//        shot:"data:image/jpeg;base64,...", legend:[{n:"1",label:"搜索",box:[...]}], t:1733...}
```

要点：
- 把现在 `dump` + `status` + `shot` 三次 IPC 合成一次，省 100～400ms/步；
- 每个节点补 `rid`（`node.getViewIdResourceName()`，API≥18 可用）与 `k`（稳定键，见 2.3）；
- `vis`：`node.isVisibleToUser()`；`cls` 保持短名；
- `kb`：`getRootInActiveWindow().findAccessibilityNodeInfosByViewId("android:id/input_method")` 不可靠，改用 `WindowManager` 的 `getCurrentWindowMetrics()` 与 `Configuration` 粗判，或直接看焦点节点是否 `isEditable()`——实践中「有焦点输入框」≈「键盘开着」；
- `hash`：对「pkg + 所有节点 (cls|text|desc|box) 排序后」做 `sha1` 前 8 位，用于「点了有没有反应」的零成本判断。

**② `wait_for` —— 条件等待，替代盲等**

```java
case "wait_for":
// 入参: {any_of:["加载完成","首页"], none_of:["加载中"], pkg:"com.taobao.taobao",
//        stable:true, timeout:8000, interval:250}
// 返回: {ok, hit:"加载完成"|null, waited:1240, hash:"...", stable:true}
```

要点：
- 循环 `dumpOnce` 只取文字（不复用 `dump()` 的 3 次 WebView 重试，太重），间隔 `interval` 轮询，`timeout` 到点返回 `ok:false`；
- `stable:true` 时要求**连续两次 hash 相同**才算稳（droidrun 的 `wait_for_stable_ui`，默认 0.3s）；
- 一个方法覆盖竞品的三种能力：等元素出现、等页面加载、等动画结束。有了它，`wait(ms)` 从「主要手段」降级为「极少数场景」。

**③ `click_key` —— 按稳定键点，点之前先校验**

```java
case "click_key":
// 入参: {k:"c7f1a2", i:12?, text:"搜索"?}   // 三选一，优先级 k > i > text
// 返回: {ok, stale:false, used:"key"|"index"|"text"|"parent"|"coord", hit:{...}, ms:180}
```

要点（这是全篇最值钱的一条）：
- `k` 的算法：`sha1(cls + "|" + rid + "|" + text + "|" + desc + "|" + 量化box)` 取前 6 位；量化 = 坐标按屏幕宽高各分 100 档，抗轻微位移；
- 点击时**内部重新 dump 一次**找这个 `k`：找到就点它，找不到返回 `stale:true` 并附当前界面摘要 —— 模型立刻知道「界面变了，我该重新看」，而不是把手指戳到旧坐标上；
- 回退链：`k` → 同 `text` 且 `tap=1` → 同 `text` 的最近可点祖先（现有 `clickIndex` 的祖先逻辑）→ `box` 中心内缩 25% 的随机点（避开边缘圆角）；
- 每次点击后固定 `Thread.sleep(120)` 再交给下一步校验，别让手势和 UI 线程抢。

**④ `snapshot` —— 便宜的重观测（给校验用）**

```java
case "snapshot":
// 入参: {cap:60}
// 返回: {ok, hash:"...", n:42, pkg:"...", t:...}
```

只回 hash 和节点数，不传节点明细，单次 <15ms，用于每步动作后的「变没变」判定。

#### P1（体验分水岭）

| 方法 | 入参 | 返回 | 实现要点 |
|---|---|---|---|
| `long_click` | `{k?,i?,text?,x?,y?,ms:600}` | `{ok,used}` | `AccessibilityNodeInfo.ACTION_LONG_CLICK`（优先，会触发上下文菜单）→ 失败用同点 `swipe(x,y,x,y,ms)`（droidrun 的做法） |
| `double_tap` | `{x,y}` 或 `{k?,i?}` | `{ok}` | 两次 60ms 点按，间隔 80ms；`GestureDescription` 也可用 `willContinue` 串联 |
| `drag` | `{x1,y1,x2,y2,ms:800}` 或 `{from:"文字",to:"文字"}` | `{ok}` | 按文字版：先各自定位中心，再拖；`ms` 要 ≥500，太快会被识别成 fling |
| `pinch` | `{cx,cy,from:400,to:900,ms:400}` | `{ok}` | 双 stroke 各自 `moveTo(cx±from,cy)` → `lineTo(cx±to,cy)`，同时下发（`GestureDescription.Builder` 支持多 stroke），`from>to` 即捏合 |
| `scroll` | `{dir:"up\|down\|left\|right", dist:0.7, container?:"文字"}` | `{ok,scrolled}` | 优先 `container.performAction(ACTION_SCROLL_FORWARD/BACKWARD)`（不会误触卡片），容器找不到再用 `swipe`；`dist` 按屏高比例算，避免「一滑到底」跳过内容 |
| `scroll_to` | `{text:"搜索", dir:"down", max:8}` | `{ok,found,scrolls,k}` | 循环 `scroll` + `snapshot` + 找文字，命中即停；`max` 用尽返回 `found:false` —— 这是「列表里找不到目标」的标准解法 |
| `input`（改造） | `{text, k?/i?/target?, clear:false, submit:false, verify:true}` | `{ok,before,after,match,tried:[...]}` | ① 有 `k/i` 先聚焦（点一次并 `ACTION_FOCUS`）；② `clear` 时 `ACTION_SET_TEXT` 传空串再写；③ 写完**重新 dump 回读该框文本**与预期比对（mobile-use 的做法）；④ `submit` 走 `ACTION_IME_ENTER`（`Build.VERSION.SDK_INT>=30`），否则找「搜索/完成/发送」按钮点；⑤ 全失败时兜底：`clipset` 写剪贴板 → 长按输入框 → 点「粘贴」 |
| `clear_input` | `{k?/i?}` | `{ok,after}` | `ACTION_SET_TEXT` 空串；失败退化为聚焦后连发 `KEYCODE_DEL`（需 API 30+ 的 `ACTION_IME_ENTER` 同族能力，否则走 UI 上的清空按钮） |
| `key`（扩展） | `name: back/home/recents/notifications/settings/enter/delete/volume_up/volume_down` | `{ok}` | `enter/delete` 用 `ACTION_IME_ENTER` / `ACTION_DELETE_TEXT`（API 30+ `AccessibilityNodeInfo.AccessibilityAction.ACTION_DELETE_TEXT`）；老系统返回 `ok:false,hint:"系统版本不支持，改用点按钮"` |
| `shot`（扩展） | `{w:620, marks:true, region?:[l,t,r,b]}` | `{ok,image,legend:[{n,label,box}]}` | **元素标注**：在 `Bitmap` 上用 `Canvas` 画 60×60 的圆角标签（白底红字），编号与 `observe.nodes[].i` 对齐，同时返回 `legend`。这是 AppAgent 的核心手艺：视觉模型「选编号」比「读坐标」准得多，尤其对图标按钮 |
| `open`（改造） | `{name?,pkg?,activity?,wait:true,timeout:8000}` | `{ok,pkg,activity,ms}` | 启动后轮询 `getRootInActiveWindow().getPackageName()` 直到等于目标包名，最多 `timeout`（mobile-use 轮询 15s）；不切过去就返回 `ok:false,hint:"应用没起来，可能被拦截"` |
| `stop_app` | `{pkg?}` | `{ok}` | `ActivityManager.killBackgroundProcesses(pkg)`；无权限时退化为「按 home」 |
| `current_app` | `{label:true}` | `{pkg,activity,label}` | `getRootInActiveWindow().getPackageName()` + `AccessibilityEvent` 缓存；`label` 由 `PackageManager` 反查 |
| `wake` | `{unlock:false}` | `{ok,screenOn,locked}` | `PowerManager.isInteractive()`；解锁只能在无障碍里做（`GLOBAL_ACTION_LOCK_SCREEN` 只有锁屏，没有解锁）→ 只做「亮屏 + 上滑」并提示需要用户自己解锁 |

#### P2（让 Agent 像「助手」而不是「脚本」）

| 方法 | 入参 | 返回 | 实现要点 |
|---|---|---|---|
| `take_over` | `{reason:"要登录/验证码", hint:"请手动完成登录后点继续"}` | 阻塞直到用户点继续：`{ok,resumed:true,waitedMs}` | ① 通知栏推一条「Agent 等你接管」的高优通知（复用 `DfzNotifications` 的渠道）；② agent 页顶部出现「我已经弄好了，继续」按钮；③ 底层用 `CountDownLatch` 等待，超时（默认 120s）返回 `ok:false`。**这是 AutoGLM 十个动作里最关键的那个**：遇到登录、验证码、支付，不猜、不乱点，把手交回给人 |
| `ask` | `{q:"要投屏到哪个设备？", options:["客厅电视","卧室盒子"]}` | `{ok,pick:"客厅电视"\|null,custom?:""}` | 同页弹选择卡，返回用户点击项；比让模型瞎猜安全得多 |
| `note` | `{key:"plan", content:"1.打开淘宝 2.搜机械键盘 3.按销量排序"}` | `{ok}` | 存 `SharedPreferences("dfz_agent")`，键 `note:<taskId>:<key>`；`read_note{key}` / `list_notes` 配套。计划、已收集信息（如「商品价格 299」）、跨步状态都放这里，别塞进 message 历史 |
| `checkpoint` | 内部调用，不暴露给模型 | — | 每步结束写 `{taskId, task, step, plan, scratch, last5:[动作+结果], updatedAt}`；App 重启后 agent 页顶部出现「上次的任务没做完，要继续吗？」→ 恢复时把 `plan/scratch/last5` 注回上下文。这条解决「手机后台被杀，任务全丢」 |
| `cancel` | — | `{ok}` | 置 `abort` 标志 + 打断 `wait_for` 的轮询 + 撤销挂起的 `take_over` |

### 2.3 索引稳定性：把「一次性 dump」改成「快照 + 稳定键」

现状的三个具体坑（都在 `DfzAccessibility`）：

```java
private final List<AccessibilityNodeInfo> nodes = new ArrayList<>();   // 全局唯一一份
public synchronized boolean clickIndex(int idx) { ... nodes.get(idx) ... }
```

1. `dump()` 会 `nodes.clear()` 重建，**序号每次全变**。模型第 3 步记得「#12 是搜索框」，第 4 步 dump 后 #12 可能变成了别的东西；
2. 屏幕上出现一个弹窗，整个树的序号集体后移，模型按旧序号点 = 点到错误控件；
3. `AccessibilityNodeInfo` 在界面变化后会 stale，`performAction` 静默失败（返回 false）但不报错，模型以为点成功了。

建议改法（改动量小、收益大）：

```java
// 快照对象：一次 observe 产出一个，带 epoch
static final class Snap {
    final int epoch;                       // 自增
    final long at;
    final String hash;
    final List<AccessibilityNodeInfo> list;
    final Map<String,Integer> byKey;        // k -> index
    final String pkg;
}
private volatile Snap last;                 // 只留最近一份，别攒着（原实现从不 recycle，长任务会涨内存）
```

- `dumpOnce` 里给每个节点算 `k`，同时填 `byKey`；
- `click_key`：`if (last == null || now - last.at > 1500) last = dumpOnce(cap);` 再 `byKey.get(k)`；找不到就 `stale:true`；
- 每次动作后 `last = null`（强制下一步重观测），而不是让模型拿着旧序号乱点；
- `AccessibilityNodeInfo.recycle()` 在 API 33 起已废弃且无害，但 `minSdk 24` 上仍建议在替换 `last` 时对旧 list 逐个 `recycle()`（try/catch 包住，某些 ROM 会抛）。

### 2.4 网页侧工具定义怎么跟着改（`assets/agent/index.html`）

现在 15 个工具、每个都要求模型「先 ui_dump」。建议收敛成 **12 个语义工具**，把「定位」从模型的活儿变成原生的事：

| 新工具名 | 对应原生 | 语义 | 相比现在的改动 |
|---|---|---|---|
| `look` | `observe` | 看这一屏（树 + 可选截图 / 标注重叠图） | 替代 `ui_dump` + `screenshot`，一次调用 |
| `tap_text` | `click_key` | 点「屏幕上写着 X 的东西」 | 替代 `click_text`，内部带重定位与回退 |
| `tap_xy` | `tap` | 点坐标（支持 `[0,1]` 百分比） | 保留 |
| `type_text` | `input` | 往某处写字（可选清空/提交/回读校验） | 替代 `input_text`，返回值带 `match` |
| `press` | `key` | 系统键/回车/删除 | 扩 `enter` |
| `swipe_dir` | `scroll` | 上/下/左/右滑一屏 | 替代裸 `swipe`（裸的留作 `swipe_xy` 备用） |
| `find_text` | `scroll_to` | 在当前列表里找到并点到 X（自动滚动） | 新增，解决「列表里翻不到」 |
| `wait_until` | `wait_for` | 等到 X 出现 / Y 消失 / 界面稳定 | 替代 `wait` |
| `open_app` | `open` | 打开应用并确认真的切过去了 | 改造 |
| `ask_user` | `ask` / `take_over` | 问用户 / 请用户接管 | 新增（安全阀） |
| `note` / `read_note` | `note` | 便签（计划、中间结果） | 新增（替代把状态塞进对话） |
| `remember` / `recall` | 网页侧 `MEM` | 长期偏好 | 保留 |

一句话总结这层改动：**模型只说「点什么」，怎么点中、点不中怎么办，全部下沉到 Java**。这样每步能少一次往返（省 1～3s），也少一大截「模型自己编坐标」的错。

## 3. 手机端 Agent 循环（观察-决策-执行-校验）该怎么改

### 3.1 现在的循环有六个结构性问题（都指到具体代码）

`assets/agent/index.html` 的 `runTask()`（L566–647）现在是这样：

```js
while (n < cfg.steps) {
  msg = await askModel([sys, ...messages]);        // ① 每次都把全部历史发出去
  for (call of msg.tool_calls) {                   // ② 一轮里所有工具串行执行
    out = await execTool(call.name, call.args);    // ③ 只看工具成没成
    messages.push({role:'tool', ...});
    if (out.image) messages.push({role:'user', content:[text, image]});  // ④ 截图永久留在历史里
  }
}
```

| # | 问题 | 后果 | 位置 |
|---|---|---|---|
| ① | 模型**可以**不观察就动手（提示词只是「建议」先 `ui_dump`） | 凭记忆点空、点错 | L367 工具描述 + L401 SYS 规则 1 |
| ② | 一轮内多个工具全执行，且第一个改变界面后第二个照旧执行 | 连环错点，越修越乱 | L610–635 |
| ③ | `stepDone(out.ok)` 只判断「工具调用成功」，不判断「界面有没有按预期变化」 | 点了没反应也当成功，然后基于错状态继续 | L623 |
| ④ | 每张截图（base64 JPEG）永久塞进 `messages` | 5 步后上下文里堆几十万字符，token 与延迟雪崩，第 8 步起模型开始「忘事」 | L626–631 |
| ⑤ | 无计划、无便签、无失败分类、无人工接管 | 跑偏了只能等 14 步耗尽 | 全局 |
| ⑥ | 单步工具超时 20s（L318），最坏 14 步 × 工具 + 模型时间 | 用户体感「卡住不动」，还无法中断（`abort` 只在工具之间生效） | L318 / L591 |

第 ④ 条最要命：`cfg.shot` 开着时，每步都有一张 ~30–60KB 的 base64 图，先不说 token，单是 WebView 里那个 `messages` 数组和每轮 `JSON.stringify` 就能让老机型卡到掉帧。

### 3.2 目标循环：五段式，且「校验」下沉到本地

核心思想一句话：**模型只负责「想做什么」，原生负责「做到没有」**。校验不进模型，省掉的正是每步 1–3 秒和一次幻觉。

```
                 ┌──────────────────────────────────────────────┐
   任务开始  ──▶ │ 0. 规划（1 次模型调用，可选）                 │
                 │    产出 3–6 条子目标 → note("plan")           │
                 └──────────────────────────────────────────────┘
                                    │
        ┌───────────────────────────▼───────────────────────────┐
        │ 1. OBSERVE   observe()                                │
        │    pkg/activity/rot/kb/focus/hash/nodes(≤50)/可选截图  │
        │    与上一步 hash 比较 → moved / same                   │
        ├───────────────────────────────────────────────────────┤
        │ 2. DECIDE    模型（有界上下文）                        │
        │    输出 {thought, action, expect, done?}               │
        │    guard: 单动作、白名单、危险词拦截                    │
        ├───────────────────────────────────────────────────────┤
        │ 3. ACT       原生执行（超时 + 可中断 + 结果结构化）     │
        ├───────────────────────────────────────────────────────┤
        │ 4. VERIFY    本地零成本判定 expect（不调模型）          │
        │    PASS / NOTHING / WRONG / STALE / BLOCKED            │
        ├───────────────────────────────────────────────────────┤
        │ 5. REPAIR    本地补丁（不调模型）                       │
        │    NOTHING → 等 600ms 再判一次 → 仍无变化则重试一次     │
        │    STALE   → 重定位（key→text→scroll_to→SoM）           │
        │    BLOCKED → 关弹窗（权限/更新/评价/广告）后重试        │
        │    WRONG   → 记黑名单，下一轮换打法                     │
        └───────────────────────────────────────────────────────┘
                                    │
              连续 2 次失败 / 每 4 步 ──▶ 复盘（1 次模型调用，更新 plan + 写入反思）
```

### 3.3 新增的核心契约：每个动作必须带 `expect`

这是整篇最便宜、收益最大的一条改动。让模型在调用工具时多给一个字段：

```json
{ "name": "tap_text",
  "arguments": { "text": "搜索", "expect": { "text_appear": ["搜索结果"], "screen_change": true } } }
```

只允许四种谓词，全部可以在原生侧零成本判定：

| 谓词 | 含义 | 判定方式 |
|---|---|---|
| `text_appear: ["…"]` | 这些文字应出现 | `wait_for(any_of, timeout:2500)` |
| `text_gone: ["…"]` | 这些文字应消失（如「加载中」） | `wait_for(none_of, timeout:2500)` |
| `pkg_change: "com.x"` | 前台应切到某应用 | `status.pkg` |
| `screen_change: true` | 画面应有变化（最宽松，兜底用） | `snapshot.hash != prev.hash` |

判定结果分五类，直接决定下一步走补丁还是走模型：

| 结果 | 判据 | 谁处理 |
|---|---|---|
| `PASS` | 谓词命中 | 本地：推进 plan，下一步 |
| `NOTHING` | 2.5s 内 hash 未变 | 本地：等 600ms 再判 → 仍不变，重试一次动作（换坐标点法） |
| `WRONG` | 变了但谓词不命中 | 本地记黑名单；下一步模型带「刚才没达到预期」提示 |
| `STALE` | 目标元素已不在树上 | 本地重定位链，成功则不惊动模型 |
| `BLOCKED` | 树里出现权限/更新/评价类弹窗 | 本地点「以后再说/取消/关闭」，然后重试原动作 |

上线收益：现在「点了没反应」要花掉一整步模型往返（2–4s）才发现；改完是 600ms 本地判定 + 自动重试。按一次任务 10 步、其中 3 步是空点算，能省 3 次模型往返 ≈ 8–12 秒，还少 3 次「模型被错误状态带偏」的机会。

### 3.4 上下文治理：把每步从「几千 token」压到「一千出头」

| 项 | 现状 | 目标 | 做法 |
|---|---|---|---|
| 控件树 | 每步 90 条、每条带 `i/cls/box/text/desc/flags` | 每步 ≤50 条、紧凑一行 | 只留「有文字 / 可点 / 可输入 / 可滚动」；去掉 `box`（改用 `k` 引用，需要时再查）；同类节点合并（如 10 个一样的价格标签只留 3 个 + 「…共 10 个」） |
| 截图 | 每步一张，永久保留 | 只在「树看不懂 / 有图标无文字 / 用户要求看画面」时截，且只保留最近 1 张 | 旧图在 push 前替换成 `"[已看过一张截图]"` 文本占位（`messages` 里做替换，不新增消息） |
| 历史 | 全部 tool 结果原样保留 | 最近 3 步保留明细，更早压成一行日志 | `#3 tap_text「搜索」→ PASS`；细节回查用 `note` |
| 系统提示 | 8 条规则 | 保留，但把「工具用法」从提示词挪进每个工具的 `description` | 提示词只讲策略，不讲 API |

粗算：单步输入从 ~3.5K（树）+ 8–15K（图）token 降到 ~1.2K（树）+ 0，14 步总输入从 10 万级降到 2 万级。**这也直接解决「第 8 步开始变傻」**。

### 3.5 加一层「轻量 Manager」，不要上多智能体

droidrun 的 Manager/Executor 双层、mobile-use 的 Planner/Orchestrator/Cortex/Executor/Summarizer 五角色，本质都在解决同一件事：**执行者容易在局部最优里迷路**。我们不需要五个角色，只需要两处「抬头的机会」：

1. **开局规划**（1 次调用）：把任务拆成 3–6 条子目标，写进 `note("plan")`。提示词里要求「只能规划你现在就知道该怎么做的步骤，别编」。
2. **周期性复盘**（每 4 步，或连续 2 次 `WRONG`）：把 `plan` + 最近 5 条动作日志 + 当前界面摘要给它，让它回答三件事：① 现在到第几步了 ② 上一步为什么失败 ③ 接下来改做什么。把结果写回 `plan` 和 `note("reflect")`。

成本：一次任务多 2–4 次小调用（每次输入 ~1K token），换掉的是「一错到底 14 步」。当任务简单（1–2 步能做完）时，规划那一步可以按「动作数预估」跳过——这也是 `mobile-use` 论文里「任务分解贡献 +26.1 分」的另一面：分解有用，但对短任务要能省。

### 3.6 终止与收尾：三态 + 危险动作两段确认

| 终态 | 触发 | 动作 |
|---|---|---|
| `finish(ok=true)` | 模型调用 `finish`，或 plan 全部完成 | 一句话汇报；写一条 `app_hint`（这个 app 的这个操作路径）；回桌面或回本 App（可配） |
| `finish(ok=false, reason)` | 步数/时间预算耗尽、连续 3 次 `WRONG`、遇到 `impossible`（如目标 App 没装） | 明确说清「卡在哪一步、为什么、需要你做什么」 |
| `need_feedback(question)` | 登录、验证码、支付、权限、需要用户选的二选一 | `take_over` 挂起 + 通知栏提示；用户点「继续」后从原步续跑 |

危险动作（支付、发送消息、删除、修改系统设置、授权）一律走「两段确认」：模型先调 `ask_user("确认要发送这条消息吗？")`，用户点确认才执行。这条不是体验问题，是底线问题——AutoGLM 十个动作里专门留了 `Take_over`，UI-TARS 留了 `call_user`，我们一个都没有。

### 3.7 速度账：每步耗时拆开看

| 阶段 | 现状 | 改造后 | 依据 |
|---|---|---|---|
| 观测 | `dump` 150–400ms（WebView 壳节点还会重试 3×220ms） | `observe` 一次 ~180ms（含 hash） | 合并 3 次 IPC；去掉无谓的壳节点重试（改成「连续两次都只有壳才重试」） |
| 截图 | 每步 300–700ms + 编码 | 只在需要时，平均 0.3 次/步 | 按需 |
| 模型 | 2.0–4.5s（上下文越大越慢） | 1.2–2.2s（上下文小一档、每轮只 1 动作） | 见 3.4 |
| 动作 | 150–400ms | 120–250ms（去掉固定 120ms 无意义等待，改由 expect 同步） | — |
| 盲等 | 模型自己 `wait(800ms)`，约 0.6 次/步 | 0（条件等待替代） | `wait_for` |
| 空点返工 | 约 0.3 次/步（一次完整往返） | ~0（本地补丁消化） | 3.3 |
| **单步合计** | **≈ 3.5–5.5s** | **≈ 1.5–2.6s** | — |
| **一次任务** | 10–14 步 ≈ 40–60s | 7–10 步 ≈ 15–25s | 步数也降，因为不再返工 |

这套改造不涉及换模型。真要再快，才轮到「换 GUI 专用小模型」（见第 5 节路线），那是另一个量级的事。

## 4. 稳定性：从「碰运气」到「有兜底」

竞品在这件事上的共识只有一句：**不要指望模型每一步都对，要设计「错一步也能自己纠回来」的机制**。下面 8 组技巧，按「改起来最便宜、收益最大」排序，并且全部对着我们的代码给出落点。

### 4.1 定位回退链：一次点不中不算失败

现状：`click_text` 只做「精确匹配 → 包含匹配」两档，两档都失败就直接报「没点到」。

目标：**5 级回退，前 4 级在原生内部完成，只有全失败才惊动模型**。

| 级 | 方式 | 触发条件 | 实现 |
|---|---|---|---|
| 1 | 稳定键 `k` 命中 | 有 `k` | `byKey.get(k)` → 命中即点（`ACTION_CLICK`，失败则 `tap(box中心)`） |
| 2 | 文字精确 + 可点性 | 有 `text` | `findText` 精确档，且 `tap=1` 或祖先可点 |
| 3 | 文字包含 + 排除干扰 | 精确失败 | 包含档；命中多个时优先「面积最小 / 最靠上 / 带 `tap` 标志」的那个（现在命中多个时取第一个，经常点到导航栏同名文字） |
| 4 | 滚动后再找 | 前 3 级失败，且存在可滚动容器 | `scroll(dir)` 最多 3 次，每次 `snapshot` 查 hash 是否变化（不变说明到底了，立刻停） |
| 5 | 截图叠号（SoM）选点 | 全失败且模型开了视觉 | `observe{marks:true}` 返回带编号的图 + `legend`，模型回 `tap_mark: n` |

命中一个要点：`AppAgent` 的 `MIN_DIST=30` 去重叠、droidrun 的「点被遮挡时找未覆盖点」，都在解决同一件事——**按文字找到的元素，中心点可能被一个悬浮按钮盖住**。我们的版本不用做得那么复杂，只需在 `tap` 前检查一次：该 `box` 中心点是否落在另一个 `drawingOrder` 更高、且同样可点（或明显是悬浮层）的节点内；是则改成点「未被遮挡的左上 1/4 区域」的中心。

### 4.2 等待：把 `wait(ms)` 从主角降成配角

| 场景 | 别这么做 | 该这么做 |
|---|---|---|
| 点完等页面 | `wait(800)` 盲等 | `expect.text_appear` 或 `screen_change`，命中即走（通常 200–400ms 就够） |
| 等加载完 | `wait(3000)` 赌它加载完 | `wait_for(text_gone:["加载中","正在加载"])` |
| 等列表滚出新内容 | `swipe` + `wait(600)` | `scroll` 后 `wait_for(screen_change, timeout:800)`，800ms 没动就是到底了 |
| 等应用启动 | `open` 后立刻 `dump` | `open(wait:true)` 内部轮询前台包，最多 8s（mobile-use 是 15s） |
| 等动画 | 固定 300ms | `wait_for(stable:true)`（连续两次 hash 相同）+ 最短 150ms |

一句话：**手机上 90% 的「随机卡住」都是固定 sleep 猜错了时间**。改成条件等待后，既更快（命中即走）又更稳（不会在慢设备上抢跑）。

### 4.3 重试矩阵：什么该重试，什么绝不能重试

| 错误类型 | 例子 | 能否重试 | 策略 |
|---|---|---|---|
| 定位失败 | 找不到「搜索」 | ✅ | 走 4.1 的五级链；同一次动作内最多 2 轮 |
| 无反应 | 点了但 hash 没变 | ✅ | 等 600ms → 重试 1 次（换坐标点法）→ 还不行换打法 |
| 界面被挡 | 权限弹窗、更新提示、评分弹窗 | ✅ | 先关弹窗（按文字找「取消/以后再说/关闭/×」）再重试原动作 |
| 转场中 | 点完 `pkg` 变了、树还没长出来 | ✅ | `wait_for(stable)` 最多 3s，不计入失败次数 |
| 元素失效 | `stale:true` | ✅ | 重定位，不重试原坐标 |
| 无障碍服务断开 | `dump` 返回「无障碍服务没开」 | ✅（有限） | 提示用户去开；`a11y_open` 一键跳转；服务重连后自动续跑（`DfzAccessibility.I` 变非空即视为恢复） |
| 输入法打不进 | `input` 后回读为空 | ✅ | 剪贴板兜底：`clipset` → 长按输入框 → 点「粘贴」 |
| 网络/接口超时 | 模型 4xx/5xx | ✅（有限） | 1 次指数退避重试（1s），仍失败则告知用户「接口连不上」 |
| 登录/验证码 | 出现「请输入密码」「验证码」 | ❌ | 立即 `take_over`，绝不猜 |
| 支付/发送/删除 | 「确认支付」「发送」 | ❌ | 必须 `ask_user` 确认 |
| 权限授予（相机/定位/通讯录） | 系统权限弹窗 | ❌ | 不自动同意；告知用户需要点哪个 |

### 4.4 跑飞防护：三个预算 + 一个黑名单

| 机制 | 阈值（建议） | 行为 |
|---|---|---|
| 步数预算 | 简单任务 8 / 一般 16 / 复杂 30（按规划子目标数动态估） | 到顶收尾，汇报「做到第几步、卡在哪」 |
| 时间预算 | 单任务 120s（用户可调） | 到点收尾，剩下的交给用户 |
| token 预算 | 单任务累计输入 ≤ 60K | 到顶强制「压缩历史 + 复盘」而不是继续堆 |
| 重复动作检测 | 同一动作（名+参数）连续 2 次、或 10 步内出现 3 次 | 判定「原地打转」：强制反思一次，并把该动作拉黑 |
| 无效元素黑名单 | 某 `k` 上出现 2 次 `NOTHING` | 本任务内不再点它（`AppAgent` 的 `useless_list`） |
| 工具连续失败 | 连续 3 次任意失败 | 中止并汇报，不再硬撑 |

### 4.5 四类「会把 Agent 卡死」的特殊页面

| 页面 | 特征 | 处理 |
|---|---|---|
| 权限/更新/评价/广告弹窗 | 顶层突然多出小窗口，出现「允许」「以后再说」「立即更新」「给个好评」 | **原生每步自动扫一遍**这些关键词；命中就先关（字典：取消 / 以后再说 / 暂不 / 关闭 / × / 跳过 / 我知道了），关掉后原动作重试。这一步放在 `observe` 里做，模型根本不用知道 |
| 登录墙 | 「登录后查看」「手机号」「密码」「获取验证码」 | 立刻 `take_over`，说明「需要你登录」；登录完用户点继续，`observe` 重来 |
| WebView 空树 | 只有 `WebView` 节点、无文字（我们的 `onlyShell` 已经在处理） | 现有逻辑是重试 3 次 × 220ms；建议改成「3 次仍空 → 自动切换到截图 + SoM 模式」，并给模型一句「这页是网页，用 marks 选」 |
| Flutter / Compose 缺文本 | 有节点但 text/desc 全空，只有 class | 直接走 `observe{marks:true}`：把可点区域全部编号标在图上，模型按号点。**这是视觉路线唯一不可替代的场景**，也是为什么要留 SoM |

### 4.6 中断恢复：手机 Agent 必须能「接着上次干」

手机上的任务经常被打断：来电话、切应用、系统杀后台、用户自己按了 home。竞品里这块普遍是空白（droidrun、mobile-use 的源码里都没找到续跑接口），但对我们这种「随手让它干个活」的场景，恰恰最需要。

做法（成本很低）：

1. 每步结束写一份 checkpoint 到 `SharedPreferences("dfz_agent")`：
   `{taskId, task, plan, scratch, step, last5:[{action, result}], updatedAt}`
2. `RoomWebActivity.onResume` 时检查：有未完成 checkpoint 且 `updatedAt` 在 30 分钟内 → agent 页顶部浮一条「上次的任务没做完（第 4 步：搜索机械键盘），继续 / 放弃」。
3. 点继续 → 把 `plan/scratch/last5` 注回上下文，先 `observe` 一次确认「现在在哪」，然后让模型基于现状接着做（而不是照抄旧步骤）。
4. 任务正常结束就删 checkpoint。

### 4.7 输入稳定性：中文打不进去是高频坑

| 坑 | 现象 | 兜底 |
|---|---|---|
| WebView/ROM 输入法不弹 | 点了输入框没键盘 | 已有 `DFZ.showKeyboard()` 的三段延时兜底（`WebBridge` L133–161），保留 |
| 中文输入被拦 | `ACTION_SET_TEXT` 无效，或输入法只给候选条 | ① 优先 `ACTION_SET_TEXT`（绝大多数 App 有效）；② 失败 → `clipset` + 长按 + 「粘贴」；③ 再失败 → 逐字 `input` 模拟 |
| 旧文字残留 | 搜索框里原来有字，新词拼成「旧词新词」 | `input{clear:true}`：`ACTION_SET_TEXT` 空串再写；写后**回读比对** |
| 光标不在末尾 | 追加到了中间 | 聚焦后 `ACTION_SET_SELECTION`（把 selection 设到文本末尾）再写 |
| 提交没生效 | 打完字界面不动 | `key:enter`（`ACTION_IME_ENTER`，API 30+）→ 失败找「搜索/发送/完成」按钮 → 再失败按回车区域坐标点 |

### 4.8 观测与设备层面的稳定性（这几条是我们现在的真实隐患）

| 隐患 | 现在会发生什么 | 修法 |
|---|---|---|
| `sw/sh` 只在 `onServiceConnected` 取一次 | 横竖屏切换后 `width()/height()` 还是竖屏值，`status` 报错尺寸，坐标比例算错 | 每次 `observe` 重新取 `getResources().getDisplayMetrics()`；同时返回 `rot`（`getConfiguration().orientation`） |
| 全局唯一 `nodes` 列表 + 序号 | 并发/交错调用时，「按第 12 号点」点到别的控件 | 改成 `Snap` 快照对象（见 2.3），动作前校验 `epoch` |
| `AccessibilityNodeInfo` 不回收 | 长任务（几十步）内存缓慢上涨，低端机可能被 LMK 杀掉 | 替换 `last` 时对旧 list 逐个 `recycle()`（try/catch 包住） |
| `dispatchGesture` 返回值被当成「点成功了」 | 手势被系统吞掉（如正在转场、锁屏）也返回 true，模型以为点到了 | 返回 `ok` 之外再加「动作已下发」标志，真正的成功交给 `expect` 判定 |
| 多窗口/分屏/悬浮窗 | `getRootInActiveWindow()` 拿到的可能不是目标 App | `observe` 返回 `pkg/activity`；与预期不符时先 `wait_for(pkg)` 或 `key:back` |
| 锁屏/息屏 | 所有动作静默失败 | `status` 加 `screenOn/locked`；锁屏时直接 `take_over` 并提示「请先解锁」 |
| 无障碍服务被系统回收 | 一段时间后 `I == null`，全部工具报「无障碍服务没开」 | `PhoneAgent` 检测到 `I==null` 时，自动 `startActivity(ACTION_ACCESSIBILITY_SETTINGS)` 并返回结构化错误码 `A11Y_DOWN`，而不是一句人话 |

### 4.9 模型侧的容错（便宜但常被忽略）

1. **动作先校验再执行**：工具名必须在白名单、参数类型正确、坐标在屏内、`text` 非空、单轮只允许 1 个「改变界面」的动作（`AgentCPM-GUI` 的做法是 schema 校验前置，非法动作直接走错误分支）。不合法就回一句「参数不对，应为 …」，让模型重发，而不是硬执行。
2. **JSON 解析容错**：`JSON.parse` 失败时不要当空对象 `{}`（现在 `fargs = {}`，等于拿空参数去调 `tap`，会把手指戳到 (0,0)）。正确做法：解析失败 → 回一条 `tool` 消息「参数不是合法 JSON，请重发」，并计入 `malformed` 计数（连续 3 次终止）。
3. **模型输出被截断**：`finish_reason == "length"` 时直接判定该步无效，重发（别把半截 JSON 当动作）。
4. **接口不可用时的降级**：先重试 1 次；仍失败则提示「接口连不上（状态码 X）」，并保留 checkpoint，等用户恢复网络后继续。
5. **限流/额度**：把 429 与 401 分开提示（一个是「太快了」，一个是「Key 不对」），别都报「调用失败」。

### 4.10 一张图总结「一步之内发生了什么」

```
observe  ─┬─ 自动关弹窗（关键词字典）
          ├─ 空树? → 切 SoM 模式
          └─ 返回 hash / pkg / nodes / focus
             │
decide   ── 模型输出 {thought, action, expect}
             │
act      ── 白名单校验 → 定位回退链 → 执行 → 记「已下发」
             │
verify   ── expect 判定：PASS / NOTHING / WRONG / STALE / BLOCKED
             │
repair   ── 本地补丁（重试/重定位/关弹窗/滚动）
             │           └─ 连续 2 次失败 → 反思（1 次模型调用）
             ▼
        下一步（或 finish / take_over）
```

这套东西没有任何一行需要新模型、新依赖、新权限。全是「同一条链路上把该做的事做对」。

## 5. 落地路线与验收

### 5.1 三期路线（按「先能活、再顺滑、最后像助手」）

**P0 · 生存期（改动最小，收益最大，建议先做这一批）**

| 项 | 文件 | 工作量 | 完成标志 |
|---|---|---|---|
| `observe` / `snapshot` / `wait_for` 三个原生方法 | `PhoneAgent.java` + `DfzAccessibility.java` | 半天 | agent 页能一次拿到「树 + 包名 + 键盘 + hash」 |
| `Snap` 快照对象 + 稳定键 `k` + `click_key` 五级回退 | `DfzAccessibility.java` | 半天 | 连续 5 步点同一个元素，每步都命中 |
| 主循环改成「观察→决策→执行→本地校验→补丁」 | `assets/agent/index.html` | 半天 | 「点了没反应」不再消耗一次模型往返 |
| 上下文治理（树紧凑化、旧图移除、历史压缩） | `index.html` | 2 小时 | 单步输入 token 降一半以上 |
| 动作白名单 + JSON 解析失败不再当 `{}` | `index.html` | 1 小时 | 模型给出坏 JSON 时不会把手指戳到 (0,0) |

**P1 · 顺滑期**

- 手势力：`long_click` / `double_tap` / `drag` / `pinch` / `scroll` / `scroll_to` / `key:enter`
- 输入强化：`clear` / 提交 / 回读校验 / 剪贴板兜底
- 特殊页面自动处置：权限、更新、评价、广告弹窗的关键词字典 + 自动关闭
- 空树自动切「截图叠号（SoM）」模式
- 参数化：`step`/`timeout`/`shot` 三档预设（快 / 标准 / 谨慎），别让用户在设置里调 8 个数字

**P2 · 助手期**

- `take_over` + 通知栏「Agent 等你接管」+ `ask_user` 选择卡
- `note` / `read_note` / `list_notes` 便签（计划、中间结果）
- checkpoint + 续跑
- `app_hint`：任务成功后自动记一条「这个 app 的这个流程怎么走」，下次注入（AppAgent 的 `auto_docs` 本地版）
- 轻量 Manager：开局规划 + 每 4 步复盘

### 5.2 怎么算「改好了」：验收口径

不要用「感觉顺了」。挑 10 个固定任务，每次改动都跑一遍，记 5 个数：

| 指标 | 怎么测 | 目标 |
|---|---|---|
| 任务成功率 | 10 个任务（打开设置改亮度 / 淘宝搜商品并按销量排 / 微信发一条消息 / 抖音搜索并关注 / 外卖下单到「提交订单」前 / 相册找一张图并发出去 / 浏览器查天气 / 读验证码通知 / 调低音量 / 打开我自己的 App 进视频房）跑 3 轮 | ≥ 8/10 |
| 单步耗时 p50 / p95 | 每步 `observe → 动作 → 校验` 打点，落到 `console.log`（`WebBridge` 已把 console 转到 logcat） | p50 ≤ 2.5s，p95 ≤ 5s |
| 空点率 | `NOTHING` 次数 / 总动作数 | ≤ 10% |
| 平均步数 | 完成同一任务所需步数 | 比现在少 20% 以上 |
| 单任务 token | 累计 `usage.prompt_tokens`（接口有返回就记） | ≤ 25K |

### 5.3 风险与注意

1. **无障碍树不等于界面**：WebView、Flutter、Compose、游戏类界面经常「有节点没文字」。别指望只用树，SoM 兜底必须做。
2. **`ACTION_IME_ENTER` 只有 API 30+**，我们的 `minSdk` 是 24。低版本要么点键盘上的「搜索」按钮，要么接受「打完字不提交」。别在这上面卡住。
3. **`dispatchGesture` 的返回值会骗人**：系统吞掉手势也返回 true。所有「成没成」都必须靠 `expect` 判定，不能信 `ok`。
4. **`getRootInActiveWindow()` 在分屏/悬浮窗下可能拿到别的窗口**：每步核对 `pkg`，不符先 `wait_for(pkg)` 或 `back`。
5. **别在 Agent 里开新的前台服务**：`take_over` 用通知栏（复用 `DfzNotifications` 渠道）+ 页内按钮，不要为了「等人」再起一个 Service——`target 35` 的后台限制很容易踩。
6. **`--release 8` 意味着不能用 `var` / `List.of` / `record`**：写的所有新代码都得是 Java 8 语法，`build.sh` 用 javac 直编，别引入新依赖。

### 5.4 可选加速档：接 GUI 专用模型

我们现在是「任意 OpenAI 兼容接口 + function calling」，这条路的模型可以是 DeepSeek、GLM、Qwen——它们文字推理强、坐标感弱。如果以后想再快一档，可以加一个「GUI 专用模型」预设：

- **AutoGLM-Phone-9B**（9B，MIT 权重 + Apache-2.0 框架，可 vLLM/SGLang 自建，也走 OpenAI 兼容端点）；
- 但它的输出**不是 function calling**，而是 `do(action="Tap", element=[x,y])` 这种类 Python 文本（https://github.com/zai-org/Open-AutoGLM/blob/main/phone_agent/actions/handler.py ），要额外写一层解析器；
- 同理 UI-TARS 是 `Thought: … / Action: …` 两段文本（https://github.com/bytedance/UI-TARS-desktop/blob/main/packages/ui-tars/sdk/src/constants.ts ）。

所以这件事的正确顺序是：**先把 P0/P1 的「树 + 校验 + 等待」做扎实，再考虑换模型**。因为换模型只能提升「想得对不对」，提升不了「点了有没有生效」——而后者才是现在卡住的真正原因。
