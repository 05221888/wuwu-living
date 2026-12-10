# 大肥猪 Android APK 体检报告

审计对象：`com.wuwu.dafeizhu`，MIX 2S（Android 10），当前安装 `5.13 / versionCode 341 / targetSdk 28`。

电脑工程：`/Users/wuwu/D盘/项目/五五客厅`。手机安装 APK 已只读提取至 `/tmp/dafeizhu-audit/installed-base.apk`。

SHA-256：
- 手机安装版、`android/dist/大肥猪.apk`：`0b8c2b690946cb3049d0316fd7219d9c66f8f9b5eb632a64967bfdbea58280f5`（完全一致）
- `public/dafeizhu.apk`：`406648e3b0686deb1dd411928bab3737bec3fbb69b4533320a26ef6001abd96b`，实际元数据 `2.2 / versionCode 4 / targetSdk 35`，与当前工程分发主 APK 不同，属于独立旧产物/另一代客户端，下载路由需确认意图。

本轮保持只读，未改应用代码、未覆盖安装、未修改手机数据。工程在开始时已存在多处未提交修改，均原样保留。

## 执行摘要

已确认 **4 项高优先缺陷、4 项中优先缺陷、2 项中优先体验/兼容问题**。最优先处理：导出 Activity 的 Intent→JavaScript 注入、WebView 可信来源与原生桥边界、APK 分发物版本错位、媒体/存储权限入口。实际手机上 `READ_EXTERNAL_STORAGE`、`WRITE_EXTERNAL_STORAGE` 未授予；应用仍可安装启动，前台视频房运行。

## 高优先级

### H1 · 导出的 `RoomWebActivity` 将外部 Intent 字符串拼成可执行 JavaScript

**证据：** `android/AndroidManifest.xml:43–53` 中 RoomWebActivity 为 `exported=true`；`RoomWebActivity.java:266–275` 读取 `cfg`/`cfgb64` 并直接组合进 `evaluateJavascript`。同一 WebView 注册 `DFZ` 与 `HG` 原生桥（174–206 行）。源码与已安装 APK 反编译结果一致。

**影响路径：**其它本机应用可显式启动该 exported Activity 并传入 cfg；输入被当作脚本表达式运行，且该页面上下文持有原生桥对象。

**真机动态确认（本轮已复现）：**
```bash
B64=$(printf '%s' '(()=>{console.log("CFG_PROBE_HIT");return {}})()' | base64 | tr -d '\n')
adb shell am start -n com.wuwu.dafeizhu/.RoomWebActivity --es room home --es cfgb64 "$B64"
adb logcat -d -s dafeizhu:* | grep CFG_PROBE_HIT
# 实测输出：12-10 13:24:03 I dafeizhu: console CFG_PROBE_HIT @1
```

**修改方案：**发行版彻底移除 cfg/cfgb64 调试注入；开发调试功能改用单独 debug 构建开关。若必须传配置，限制固定长度与字段集合，用 `JSONObject` 解析并序列化为 JSON 数据后再赋值，禁止把 Intent 原文作为 JS 表达式。配置读取一次后立即清空 extra。

**验证：**debug 测试仅允许合法 JSON 配置字段；表达式载荷应作为无效 JSON 拒绝，页面标题、DOM 与 `DFZ/HG` 状态保持不变。release APK 中检索不到 cfg→evaluateJavascript 注入路径。

### H2 · WebView 注册能力广的原生接口，却未限制顶层导航来源

**证据：**`RoomWebActivity.java:173–206` 开启调试、JavaScript、`MIXED_CONTENT_ALWAYS_ALLOW` 并注册 `DFZ/HG`。`WebViewClient`（225–288 行）覆写页面完成及资源拦截，没有 `shouldOverrideUrlLoading` 白名单。`WebBridge` 含 DSH 启停、设置写入和任意 URL HTTP 方法。

**影响路径：**若 WebView 导航到外部页面，外部文档可能处在仍持有桥对象的 WebView 上下文。

**真机动态确认（本轮已复现）：**通过 CDP 把页面导航到 `https://example.org`，外部来源页面上 `typeof DFZ`/`typeof HG` 均为 `object`，且 `DFZ.networkType()` 仍返回 `wifi`，`DFZ.pref("overlay_asked")` 可读。即外部页面完整持有原生桥。

**修改方案：**补 `shouldOverrideUrlLoading`：只允许 `https://app.local` 与按需明确列出的本机 DSH 回环地址；其余链接转系统浏览器。生产包关闭 WebView debugging 与混合内容。将桥按房间拆分为最小接口，网络请求桥仅接受固定域名/路径清单，特权动作不暴露为任意网页可调用方法。

**验证：**本地首页、内部房间、DSH 必需回环页面正常；`https://example.org` 在系统浏览器打开；外部页面访问时不得存在 `DFZ/HG`；HTTP 任意域和重定向跨域用例应拒绝。

### H3 · 分发 APK 与手机安装/工程主产物不一致

**证据：**手机安装版与 `android/dist/大肥猪.apk` SHA 一致，版本 5.13/build 341；而 `public/dafeizhu.apk` SHA 为 `406648e3…abd96b`，apktool 元数据为 versionName 2.2、versionCode 4、targetSdk 35。`hub.mjs:2956–2962` 的 `/dafeizhu.apk` 路由从 `public/dafeizhu.apk` 读取。

**影响路径：**用户从客厅 APK 下载链接取得的文件不是当前已安装主版本；版本、平台目标与功能集会产生明显错位。

**修改方案：**将分发路由改为读取唯一发布产物，或在发布流程里将构建签名后的主 APK 原子复制到 `public/dafeizhu.apk`；同步生成 SHA/version 清单。避免手工长期保存另一代 APK 在同一下载路径。

**验证：**下载 `/dafeizhu.apk` 后 `shasum -a 256` 与 `android/dist/大肥猪.apk` 相同；`apkanalyzer manifest application-id/version-name/version-code`（或 apktool badging）输出 package `com.wuwu.dafeizhu`、5.13、341。自动化发布检查拒绝版本/哈希不匹配。

### H4 · 存储/媒体权限未授予，TXT 目录扫描依赖旧式公共目录访问

**证据：**手机当前 `READ_EXTERNAL_STORAGE` 与 `WRITE_EXTERNAL_STORAGE` 均未授予；工程 `WebBridge.txtListAsync()`（206–244 行）直接枚举公共 `Download` 文件夹。Manifest 中 `WRITE_EXTERNAL_STORAGE` 只声明到 API 29，READ 到 API 32，targetSdk 28；当前运行设备 Android 10。当前实现异常时捕获后仍回传 `[]`，页面显示「没找到 TXT」，把权限错误表现成空目录。

**影响路径：**权限撤销或首次安装未授予时，本地 TXT 导入被误报为没有文件；用户无法区分空目录、拒绝权限与扫描失败。手机数据目录未发现数据库/JSON 设置文件，不能据此推断用户资料没有落在其它存储位置。

**修改方案：**短期：扫描前检查 `READ_EXTERNAL_STORAGE`，按需发运行时权限请求；区分 `permission_denied`、`empty`、`scan_error` 并在 UI 展示可操作状态。长期：采用系统文件选择器 `ACTION_OPEN_DOCUMENT`/SAF，让用户选择 TXT，不依赖整目录权限。书籍读取用 URI 与持久授权；写入反馈必须回传成功/失败状态。

**验证：**覆盖 Android 10 与 Android 13+，权限允许、拒绝、永久拒绝、空目录、含中文文件名、大文件、URI 失效；各状态文案与实际结果一致。对含用户资料的安装保留现状，不清除数据测试。

## 中优先级

### M1 · 原生 HTTP 桥可请求任意 HTTP(S) URL，带任意头/正文

**证据：**`WebBridge.httpSync/httpSyncEx` 仅检查 `http://` 或 `https://` 前缀，后续可由 JS 传入 URL、headers、POST body；异步 HTTP 接口同样接受页面传入参数。其风险与 H2 的外部导航桥暴露组合后显著增加。

**修改方案：**把 URL 用 `URI` 解析，固定 scheme/host/port/路径白名单；每次重定向重新验目标并禁止跳至回环、link-local、私网等地址；限制请求头白名单、禁用任意 Cookie/Authorization 头透传；逐功能提供窄 API，不给网页通用 HTTP 客户端。

**验证：**对白名单正常服务、非白名单公网、localhost、IPv4/IPv6 回环、私网、重定向至私网、userinfo/非标准端口、DNS 解析变化进行用例测试。

### M2 · HTTP 响应体完整缓冲且无尺寸上限

**证据：**`WebBridge.java:873–880` 的 `readAll()` 和 1038–1045 的 `readBytes()` 将响应累积到内存；RoomWebActivity 代理响应也先缓冲；WebBridge 使用 6 个并行线程。单响应或并发大响应会提升峰值内存，手机运行时已有 WebView/GPU 内存占用。

**修改方案：**JSON/文本响应设置明确字节上限（例如 8 MiB，按真实业务再调）；超限返回独立错误码并停止读取。媒体响应改为流式转发；限制并发、排队长度、连接/读取总时限。

**验证：**本地夹具分别回 0 B、上限内、上限+1 B、慢速流、断流与并发请求；超限应快速给出可辨识错误，内存使用保持有界，播放器仍能 Range 流式播放。

### M3 · 本机 `PhoneServer` 请求体按 Content-Length 直接分配内存

**证据：**原生审计确认 PhoneServer 解析 `Content-Length` 后直接 `new byte[len]`；线程池固定 4 个工作线程，Socket 读超时 120 秒，绑定 loopback。代码与 APK 字节码路径都存在；本次未连接动态端口做压力复现。

**修改方案：**设请求体最大长度并在读入过程中计数；不要按未经校验的声明值一次分配；拒绝负数、溢出、超限与短读；缩短空闲超时并使用有界线程队列，满载时返回明确 4xx/503。

**验证：**覆盖缺失/负值/超大/溢出 Content-Length、请求体短读、慢速不完整请求、并发超过队列上限；服务应保持响应且内存/线程数有硬上界。

### M4 · 日志记录完整 URL，查询参数可能带签名或临时凭据

**证据：**WebBridge 多处将完整 URL 写入 logcat；RoomWebActivity 代理目标与图片错误路径也有 URL 日志。具体是否包含秘密取决于上游 URL，本轮没有记录真实 token。

**修改方案：**发行版不打印完整 URL；统一日志格式只保留 host、路径类别、状态码、耗时与 requestId。对 query、Cookie、Authorization、签名字段统一脱敏。

**验证：**夹具请求参数包含 `token=CANARY_SECRET`、签名和 Cookie，检查 `adb logcat` 与文件日志都找不到 canary 明文；保留可关联的 requestId 与错误类别。

### M5 · 兼容性：Android 10 上 WebView 83 与部分 CSS 新特性不匹配

**证据：**设备 WebView 版本为 83.0.4103.101；Android 资产使用 `color-mix()`（如 `assets/dfz-m.css:47–52`、101–105）与 `aspect-ratio`（music 页面约 398–401、486–498）。WebView 83 不支持这些属性，前序声明可能被后续声明覆盖，显示降级或布局比例失真。该视觉影响尚未逐页截图确认。

**修改方案：**保留显式纯色/普通渐变兜底；`aspect-ratio` 提供宽高比容器或明确尺寸 fallback；构建时扫描目标最低 WebView 不支持的 CSS。

**验证：**在 WebView 83 与当前 Chromium 上分别打开首页、音乐、视频、书房，核对 computed style、关键布局尺寸、横竖屏、输入法弹出后的布局截图。

### M6 · 无障碍：部分输入/按钮移除了键盘焦点轮廓

**证据：**home 页面与 music 页面存在 `outline:none`；WebView 83 对 `:focus-visible` 支持不足。代码可确认，外接键盘/屏幕阅读器尚未实际逐页验收。

**修改方案：**为 `:focus` 设计稳定的高对比焦点样式；点击态与键盘焦点态分开；按钮有可访问名称与足够触控面积。

**验证：**连接键盘逐项 Tab/Shift+Tab/Enter/Esc；TalkBack 检查页面标题、按钮名称、播放状态、错误状态与触控目标。

## 回归检查结果

- **番茄书源回归：11 PASS / 1 FAIL。**唯一失败为目录断言“87 章”，本次实时返回 93 章；搜索、详情、正文解码、第二本书正文均通过。这是硬编码预期过期，不足以证明书源功能损坏；应改为对照当前官方目录元数据，或验证章节 ID 唯一、首尾章节连续、抽样正文可解码。
- **HTTP 契约：21 PASS / 0 FAIL。**覆盖 Range、HEAD、请求体解析与 UTF-8 边界。
- **JSON 存储回归：PASS。**覆盖损坏 JSON 备份、原子写与并发写完整性。
- **数据健壮性静态/隔离审计：**输出 `runtime/data-robustness.json`。其中 direct-write 的并发丢写实验是无锁对照组，报告明确标注为理论对照，不应直接当作线上已复现缺陷。
- `final-check.mjs` 运行时发起的网络检查报 `fetch failed`，因此该项无有效线上结果，不计作通过或应用缺陷。

## 复现命令

只读核对手机安装包哈希：

```bash
adb pull /data/app/com.wuwu.dafeizhu-eHhVzUvYOgzfkusQVukgSw==/base.apk /tmp/dafeizhu-audit/installed-base.apk
shasum -a 256 /tmp/dafeizhu-audit/installed-base.apk android/dist/大肥猪.apk public/dafeizhu.apk
```

cfg 注入复现（debug 测试设备）：

```bash
adb shell am start -n com.wuwu.dafeizhu/.RoomWebActivity \
  --es room home \
  --es cfg '(()=>{document.title="CFG_PROBE";return {}})()'
adb logcat -d -s dafeizhu
```

验证分发包元数据：

```bash
apktool d -f -s -q public/dafeizhu.apk -o /tmp/dafeizhu-public-decoded
sed -n '1,20p' /tmp/dafeizhu-public-decoded/apktool.yml
```

## Not checked

- 没有运行 Gradle/Android 全量构建；没有覆盖安装或清空 App 数据。
- 已动态执行 Intent 注入与外部网页桥接两项探针并复现（见 H1/H2）；仍未对私网请求、大响应 OOM、PhoneServer 超大请求做压测复现。
- 补丁已在 `/tmp` 临时副本上应用并用真实 SDK 编译通过（179 个 class，exit 0），但未安装到手机验证运行时行为。
- 未逐项审计全部 3015 条书源与所有房间页面状态；书源历史体检记录另有证据：约 680 条（22.6%）搜索 URL 占位符与手机引擎不匹配，端到端可用率曾测得 32%，应视为历史实测基线，需本次重新抽样复验。
- 未核实 Android 备份规则与真实备份内容；未确认用户资料具体落点。

## 先修清单

1. 移除 release 的 cfg/cfgb64 Intent 脚本注入，并加安全解析回归。
2. WebView 导航白名单、release 关闭调试/混合内容、缩小 DFZ/HG 桥。
3. 统一分发 APK 产物与版本元数据，加入 SHA/版本发布门禁。
4. 给 TXT/媒体目录功能补清晰权限状态，优先迁移到系统文件选择器。
5. 为 HTTP 与 PhoneServer 加请求/响应体硬上限、重定向目标约束及脱敏日志。
6. 用动态目录基准修正番茄回归的 87 章断言；随后按 WebView 83 做页面级 CSS 与真机回归。
