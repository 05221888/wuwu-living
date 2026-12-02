# 大肥猪

十个项目合成**一套服务**：搜磁力、看书、听音乐、看视频，加上下载中心、媒体库、笔记库、追更日历、相册、投屏、视频解析、清理、提醒。

对外只有一个地址、一个端口，十四间屋子同源：

```
http://127.0.0.1:8890
  /magnet/     搜磁力
  /book/       书房
  /music/      听音乐
  /vod/        看视频
  /download/   下载中心
  /library/    媒体库
  /notes/      笔记库
  /calendar/   追更日历
  /photos/     相册
  /cast/       投屏
  /jiexi/      视频解析
  /cleanup/    清理
  /remind/     提醒
```

前四间是原来就有的（三个 Web 项目由客厅统一转发、页面里的本地绝对路径会被改写到各自前缀下；书房由客厅直接出页面）。后六间是新装的，直接跑在客厅这一个 Node 进程里：一套 `lib/<房间>.mjs` 模块 + 一份 `runtime/<房间>.json`，不开新进程、不加新端口。

## 现在有什么

| 房间 | 现在是什么 | 对外路径 | 内部端口 | 主色 |
|---|---|---|---|---|
| 搜磁力 | magnet-search，20 源聚合，边下边播 | `/magnet/` | 7788（播放器 8801） | `#7EA6E0` |
| 看书 | 客厅自带书房阅读器：本地多源搜索**边搜边出**、全屏沉浸阅读、书架；Reader 永不由客厅拉起 | `/book/` | 本地引擎（不占） | `#D6A05E` |
| 听音乐 | 聆听音乐网页版，网易云 + 酷我，完整曲播放 | `/music/` | 8811 | `#DD7768` |
| 看视频 | 请看，9 个采集站；开屏是**推荐首页**（精选 + 电影/电视剧/短剧/综艺四区），点卡进详情 | `/vod/` | 8900 | `#A996DD` |
| 下载中心 | 磁力 + 直链队列，进度/速度/剩余时间，暂停、继续、删除；下完可直接播、可跳媒体库 | `/download/` | 不占 | `#5FADA8` |
| 媒体库 | 扫本地影片、豆瓣刮削（海报/年份/评分/简介）、剧集聚合、继续观看 | `/library/` | 不占 | `#9CAC69` |
| 笔记库 | 划线、随手记、标签、全文检索、导出 Markdown | `/notes/` | 不占 | `#C0B79C` |
| 追更日历 | RSS/Atom 订阅 + 手动追更 + B 站番剧表，倒计时与周视图 | `/calendar/` | 不占 | `#C489A9` |
| 相册 | 本地相片索引、缩略图（视频抽首帧）、时间轴、大图、DLNA 投屏 | `/photos/` | 不占 | `#7FB4C4` |
| 投屏 | 手机画面投到 Mac（scrcpy 5.0.1），六种预设、一键启停、录屏 | `/cast/` | 不占 | `#E0A46E` |
| 视频解析 | 解万转发：粘贴一条公开分享链接，在线看、切清晰度、下载 | `/jiexi/` | 不占 | `#6FBFB4` |
| 清理 | 内存谁在占、硬盘哪里厚；进程可结束，缓存/废纸篓/大文件可清 | `/cleanup/` | 不占 | `#8C9EA8` |
| 提醒 | 到点弹系统通知；一次性 / 每天 / 工作日 / 每周，页面关着也照弹 | `/remind/` | 不占 | `#C9A227` |

内部端口只给客厅用，不再是对外入口。8890 是唯一门牌。**后来的房间都不占任何端口**。

## 它到底怎么合

- **同一条通道**：浏览器只连 8890。`/magnet`、`/music`、`/vod` 由客厅转发给各自进程；`/book` 由客厅自己出页面；后六间由客厅自己的房间模块直接处理。
- **同源路径改写**：三个 Web 项目原本都把自己的接口写成 `/api/...`、`/lib/...`、`/proxy?...` 这种根路径。客厅在返回 HTML / JS / JSON / m3u8 时，把引号或反引号紧跟的本地绝对路径改写到前缀下。
- **房间注册表**：`lib/rooms.mjs` 声明十间屋子（id、名字、主色、页面文件），把 `/<id>/` 的页面请求、`/api/<id>/...` 的接口请求分给对应的 `lib/<id>.mjs`；某间模块没落盘时只有那间房报「还没装好」，客厅照常运行。
- **统一外壳**（不改别人的项目代码）：客厅在转发三个旧前端时，给它们套同一套顶栏（`← 回客厅` + 主色圆点 + 房名）、页脚和同一套颜色/圆角/滚动条/字体；页面内部 DOM 与脚本一行不动。样式在 `public/assets/legacy-shell.css`，注入逻辑在 `lib/legacy_shell.mjs`。
- **两个注入**（不改别人的项目代码）：客厅在转发磁力页时补一个「⬇ 加入下载」按钮，在转发视频页时补一个「✎ 记一笔」按钮，两者分别打 `/api/download/add` 与 `/api/notes/create`。
- **不复制业务**：搜索、播放、下载、书源解析仍由各自项目处理；客厅负责同源、改写、状态、启停、以及这六间新房的全部逻辑。

## 用起来

- 点门 = 进屋。前四间没开的话会自动启动，等它起来再推门；后六间点门直接跳过去。
- 进了前四间的屋，顶栏可以「新窗口 / 刷新 / 停止」；后六间页面自己带一条「客厅」返回。
- 切到别的门，音乐不会停：四个 iframe 都活着。
- 首页一屏概览：杭州天气（open-meteo）、今日待办（可勾选/新增）、下载进度、最近在读、下次追更。点「下载 / 最近在读 / 下次追更」三格直接进对应房间。
- 门上的数字和状态每 8 秒刷新一次：亮着点是就绪，灰的是没开，闪的是启动中。
- 顶部「全部启动」一把叫醒三个网页服务。
- 快捷键：`1` 磁力 / `2` 书 / `3` 音乐 / `4` 影视 / `5` 下载 / `6` 媒体库 / `7` 笔记 / `8` 追更 / `9` 相册 / `0` 投屏，`Esc` 回客厅。

### 看书（书房）

1. 多源搜索改成**边搜边出**：某个书源一有命中就立刻把书追加到列表，顶部显示「已搜 N / T 个源 · 命中 M 条 · 仍在搜索中…」，搜完变成「搜索完成，共 M 条（N 个源有结果）」。
2. 追加是纯追加：不清空已有结果、不跳滚动位置、不闪屏（内部只 append，不整块重渲染）；换新关键词才允许清空。
3. **全屏阅读模式**：工具条「⛶ 全屏」或 `Esc` 切换；进入后隐藏顶栏、书架/书源面板、目录与工具条，正文居中、行宽约 38 字/行随窗口自适应；字号、纸色、夜间设置全程保留；退出后回到进入前的位置。
4. 选中正文点右下角「✎ 收笔记」会把书名、章节和原句收进笔记库。
5. 进书房**绝不会**拉起 Reader：客厅里没有任何按钮、接口或后台兜底会启动 Reader.app，连「启动引擎」按钮也已经删掉。书房顶栏只显示「本地引擎」状态。搜索/目录/正文全部走本地多源引擎（`reader-searchd` 在线时优先用它，离线就回落到 `lib/book_source_search.mjs`），边搜边出，只是慢一些；不会再拿 Reader 当解析兜底。

### 下载中心

1. 顶栏「加入下载」支持两种：直链 URL（http/https）和 `magnet:?xt=urn:btih:...`。
2. 直链用 Node 自带 fetch 流式落盘：先写 `.part`，完成后原子改名；支持 `Range` 断点续传（服务器不认 Range 时自动从头下）。
3. 磁力走 npm 装的 `webtorrent`，**惰性加载**——第一次真的加磁力任务时才 import，装不上或加载失败只影响磁力，直链照常。
4. 每个任务显示进度百分比、速度（最近 5 秒滑动平均）、剩余时间、总大小、磁力还会显示节点数。
5. 暂停保留 `.part` 断点；继续重新排队（直链续传、磁力重连）；删除默认只删记录，勾选后才连文件一起删。
6. 落盘目录默认 `~/Downloads/五五下载/`（`config/download.json` 可改），重名自动加 `(1)`，绝不覆盖已有文件。
7. 已完成的任务卡片上有 **「▶ 播放」**（当前页弹层直接播，走 `/api/download/file`，支持 Range）和 **「在媒体库打开」**（跳 `/library/?focus=<路径>`，没索引过的会先解析刮削再打开详情）。
8. 重启后：进行中的任务转成「已暂停」，已完成记录保留；磁力搜索页每条结果后面的「⬇ 加入下载」也走同一个接口。

### 媒体库

1. 扫 `~/Movies`、`~/Downloads/五五下载`、`~/Downloads`（`config/library.json` 可改），识别 mp4/mkv/mov/avi/m4v/ts/webm/flv/rmvb 等。
2. 文件名解析出「片名 + 年份 + 季/集」，去豆瓣猜条目（`subject_suggest` + `subject_abstract`），拿到标题、年份、评分、类型、地区、片长、简介。
3. 海报带 `Referer` 从豆瓣图床取回，缓存在 `runtime/library/posters/<豆瓣id>.jpg`，页面走本地缓存，不热链。
4. 刮不到就如实显示「未匹配到豆瓣条目」，只展示本地大小、时长、分辨率，**不编造评分和简介**。
5. 剧集按「名称 + 季 + 集」聚合（`S01E03` / `第4集` / `EP12` 三种写法都认），详情里列出每集与已看进度。
6. 点一集用 `<video>` 内嵌播放（走 `/api/library/media`，支持 Range），每 5 秒上报一次进度；下次打开从上次位置续播，「继续观看」横条在页面顶部。
7. 路径全部校验在配置目录内，越权读写一律 403。

### 笔记库

1. 六种来源：看书（划线）、看片（随手记）、下载（随想）、听歌、相册、随手记。
2. 书房里选中正文点右下角「✎ 收笔记」→ 带书名+章节+引用存进来；视频页右上角「✎ 记一笔」→ 带片名+集数+「看到几分几秒」存进来。
3. 检索：中文按二元组切、英文按词切，标题/标签/来源/正文加权打分，命中高亮；支持按相关度/时间排序，来源与标签可叠加筛选。
4. 标签云带数量，点标签即筛；支持标签改名/合并（`/api/notes/tag/rename`）。
5. 导出 Markdown：单条、当前筛选结果、或整库；结构是「标题 → 来源+链接+时间 → 引用块 → 正文 → #标签」。

### 追更日历

1. 订阅源：默认少数派、机核、36 氪（`config/calendar.json` 可改），可增删；页面打开时距上次抓取超过 10 分钟就在后台刷新。
2. 抓取失败如实标记「抓取失败 + 原因 + 上次成功时间」（36 氪被 WAF 拦时就是这么显示的），不假装成功。
3. 番剧追更接 B 站番剧时间表 `api.bilibili.com/pgc/web/timeline`，本周哪部番几点更新一目了然，封面缓存在 `runtime/calendar/covers/`。
4. 手动追更条目支持番剧/剧集/连载书，写「每周几 + 时间」或「每 N 天」，自动算下一次更新与倒计时。
5. 周视图七列（周一到周日），未读提醒按「上次查看时间」算。

### 相册

1. 索引 `~/Downloads`、`~/Desktop`、`~/Pictures`（`config/photos.json` 可改），识别 jpg/jpeg/png/heic/webp/gif/mov/mp4/m4v。
2. 时间优先 EXIF/元数据（`ffprobe creation_time` → `sips -g creation` → 文件 mtime），并过滤 1970 纪元零值；按年月归类。
3. 缩略图用 `sips -Z 480 -s format jpeg`（失败用 ffmpeg 兜底）生成到 `runtime/photos/thumbs/`，并发上限 4，已存在则跳过；首次索引在后台跑，页面显示进度。
4. `~/Pictures/Photos Library.photoslibrary` 受系统保护读不了，会如实记进「跳过原因」，页面明说「系统相册库受保护，未索引」。
5. 大图走 `/api/photos/full`（支持 Range），←/→ 切换、Esc 关闭，底栏显示文件名/时间/尺寸/目录。
6. 视频条目的缩略图用 `ffmpeg` 抽首帧（0.5/1/3/6/20 秒逐点试，明显黑帧继续往后挑）；真抽不到就显示「▶ + 文件名 + 时长」的卡片，不会出现一块纯黑。
7. 大图预览可以点 `×`、按 `Esc`、点遮罩三种方式关闭，关闭时停掉视频、清掉 `src`，并回到原来的滚动位置。
8. 投屏走 SSDP 发现 MediaRenderer + SOAP `SetAVTransportURI`；**没设备就说没设备**，并给可复制的直链/下载原图作为降级。客厅默认只监听 127.0.0.1，电视访问不到——只有 `node hub.mjs --lan` 启动时投屏才真的能连上，页面会把这条限制和本机局域网 IP 一起标出来。
9. **删除分两档，先选口径再动手**（每张卡右上角 `×`、大图底栏「删除」都进同一个选择框）：
   - **删除** = 只从相册索引拿掉，`runtime/photos.json` 里少一条，本地文件与缩略图都不动；重新扫描会重新出现在时间轴里（把文件放回视野用这个）。
   - **本地删除** = 把原文件移进 macOS 废纸篓 `~/.Trash`（重名自动加序号，绝不覆盖），同时清掉它的缩略图缓存；重新扫描不会再出现。想找回来去「废纸篓」里拖回原目录，再扫一次就回来了。
   - 只允许删扫描目录里的普通文件：目标先按 `realpath` 归一化再比对 `config/photos.json` 的 `dirs`，越界、符号链接借道、非普通文件一律 403；扫描进行中返回 409，等扫完再删。
10. **多选与批量删除**：顶栏「选择」进多选模式（再点或按 `Esc` 退出）。进入后每张卡左上角出现勾选圈，点卡片是勾选、不再打开大图；月份标题右侧出现「全选本月」，底部出现操作条（全选 / 清空 / 已选计数 / 删除 / 本地删除）。
   - 「全选本月」和「全选全部」都走 `GET /api/photos/ids` 拿服务端 id 列表：**没滚动加载出来的照片也一起选中**，不是只选屏幕上看得到的几十张。
   - 批量删除走同两个接口的 `{ids:[...]}` 形式，一次最多 5000 个；本地删除逐张处理，单张失败只记账不中断，返回 `removed` 与 `failed`，页面按结果提示。
   - 选中 ≥5 张时，删除弹层会先亮红字说清「这一批会被移进废纸篓」，避免把整月照片一次挪走还以为是只删索引。
11. **划痕选择**：在图片外的空白处按住拖出一条浅蓝划痕，划痕经过的卡片自动勾选，第一张划过就自动进多选模式。只加不减，一笔能扫一整片；松手后划痕淡出，选中保留。
   - 判命中不是"逐点取 elementFromPoint"，而是把相邻两帧之间的轨迹当成线段和卡片矩形求交（Liang–Barsky），所以鼠标一帧蹦几百像素、手很快地一挥，中间那几张也不会漏；拖动中滚动位置一变就重新采一次矩形，不会错位。
   - 鼠标拖动超过 6px 就开始；触屏要先按住 220ms 再拖（否则当作滚动页面）；已经在选择模式里则直接拖。
   - 从卡片、按钮、筛选条上起手不算划痕（卡片上起手照旧是打开大图），所以不会误触。
12. **图片／视频分开看**：工具栏右侧「全部／图片／视频」分段，各自带全库数量；宽度不够时（手机）落到第二行右侧，和「已加载 x / y」同一行。
   - 切类型会回到「全部月份」并清空已选：月份列表本身按类型统计，留着旧月份会落空；跨类型保留选择容易把看不见的文件一起删掉。
   - 月份 chips、月份标题、「全选本月」全部按当前类型统计；顶部那三个大数字（文件数／月份数／最近拍摄）始终是全库口径，不会因为切到视频就变成「1 个文件」。
   - 当前类型下一个文件都没有时给明确空态（「没有视频，三个目录里暂时没有可播放的视频」），不是一片空白。

### 投屏

> 注意这跟相册的「DLNA 投屏」是两件事：相册那个是把**照片推到电视**；这一间是把**手机整块屏幕投到这台 Mac**。

1. 后端不重写参数，直接调 `~/D盘/bin/scrcpy-mac/投屏`——那份脚本已经把 Windows 那套 `.bat` 的三个毛病踩平了（`--window-aspect-ratio` 在 scrcpy 5.0.1 里根本不存在、`--crop` 的 height=0 会被拒、序列号与分辨率写死换机就错位）。客厅只负责「起哪个预设、什么时候停」。
2. 六个预设：`default` / `full` / `pro` / `crop169` / `铺满` / `视频`。`crop169` 的裁剪几何按 `adb shell wm size` 实测值算，不写死。
3. 进程是 `detached` 起的，日志落在 `runtime/cast.log`，pid 落盘 `runtime/cast.json`；客厅重启后能认回自己起的那一个，也会校验 pid 命令行里确实有 `scrcpy` 才敢杀，避免误伤手动开的窗口或 pid 复用。
4. 设备靠 `adb devices -l` 自动发现；未授权（`unauthorized`）会明确说「请在手机上点允许 USB 调试」，不会含糊地报失败。多设备可在 `POST /api/cast/start` 里传 `serial`。
5. 录屏走 `投屏 录`，默认落到 `~/Movies/scrcpy-<时间戳>.mp4`（`config/cast.json` 的 `recordDir` 可改）。
6. 页面每 3 秒刷一次状态；投屏中会自动跟日志。首页那道门的数字是「已连接设备数」，投屏时会变成「投屏中 · 预设名」。
7. 快捷键 `0` 进投屏（`1`–`9` 已被前面九间占满）。
8. 页内遥控：返回 / 主页 / 多任务 / 电源 / 亮屏 / 息屏 / 音量 ± / 静音 / 转 90° / 转正，共 11 个键，直连 `adb shell input keyevent`，不用伸手碰手机。多设备时所有遥控与截图都跟随「用哪台」下拉框选的序列号。
9. 手机媒体音量可读可设（`GET/POST /api/cast/volume`）：优先 `cmd media_session`，Android 10 以下退回 `settings get system volume_music_*`。
10. 截图墙：`POST /api/cast/shot` 走 `adb exec-out screencap -p` 直接落盘（PNG 可能几 MB，不能走字符串返回），落在 `runtime/cast/shots/`，最多列 18 张，点开可看大图并下载。
11. 启动前会拿 `scrcpy --help` 核一遍要传的 `--opt`，版本不认就直接拦下并把缺哪个写在页面上；`GET /api/cast/doctor` 的「选项支持」一项也是同一份 `--help` 缓存。
12. 失败原因会写进 `runtime/cast.json` 的 `lastError`（消息 + 日志尾巴），下次进页面还看得见，不用蹲日志翻。启动成功会自动清掉。
13. 日志支持 `?filter=important`：滤掉 scrcpy 的 `INFO:` 常规行，只留分隔线、WARN、ERROR 与中文失败提示——一屏 INFO 会把真正失败的那一行冲走。
14. 页内快捷键：`空格` 开始/停止、`S` 截图、`R` 录一份、`B` 返回、`H` 主页。预设与质量档的选择记在 `localStorage`，失效自动回退。

### 清理

1. 两半：**内存**（`vm_stat` + `sysctl vm.swapusage` + `ps` 排行）和**存储**（`df` + `du`）。数字都是现读的，不估算。
2. 内存不造假：macOS 没有「一键清空内存」的开关，这里给的是真实占用排行；能真正释放的只有结束进程。默认发 SIGTERM 让它自己收尾，退不掉可以在确认层里选「强制结束」（SIGKILL，未保存的数据会丢）。系统进程（`launchd`/`WindowServer`/`mds_stores` 这类）与客厅自己受保护，按钮是灰的。
3. 存储只认白名单（`lib/cleanup.mjs` 的 `TARGETS`）：用户缓存、应用日志、Xcode 编译缓存与真机支持包、npm 缓存、废纸篓、客厅自己的缩略图/海报/封面缓存。**前端只能传 id，后端不接受任意路径**；每次还要过两道校验——必须落在 `$HOME` 内、且不能是 Desktop/Documents/Movies/Music/Pictures/Downloads 这六个根目录本身。
4. 删除分口径：缓存类直接删（用的时候自己重建）；废纸篓清空不可恢复；大文件只移进 `~/.Trash`，能拖回来。
5. 体积是 `du -sk` 实测：量不到就写「没量到」，不填 0 假装干净。扫描并发 3、单项 45 秒超时，页面按 `progress` 轮询进度。
6. 大文件：`~/Downloads`、`~/Desktop`、`~/Movies` 三层内超过 300 MB 的，最多列 40 个；路径同样要过 realpath 校验。
7. 清理后不重扫全盘：只重算动过的那几项，30 秒后才在后台校准一次——否则「可清理」会突然掉几 GB，看起来像删了别的东西。
8. 记录写 `runtime/cleanup.json`（保留 30 条，页面显示 20 条）；`summary()` 给首页那道门提供「可清理 GB / 磁盘可用 / 内存百分比」。
9. 进程名不让人猜：后端 `GLOSSARY`（约 50 个系统进程 → 中文名 + 一句用途）、`APP_ZH`（常见应用基名）、`lsappinfo list`（拿「访达」「控制中心」这种真实中文显示名，8 秒缓存）三路取中文，`roleOf()` 再从进程名推断角色（网页渲染 / 图形渲染 / 辅助 / 后台工具…）。页面按「中文名 + 用户」聚合，Chrome 那十几个 Helper 合成一行；副行保留英文原名方便 Google，下面一行永远有一句人话（没有词条的就按角色补）。`zh === name` 说明没翻出来——这条可以直接当覆盖率用。
10. 清理是 job 模式：`POST /clean` 立即回 202 + job，`GET /clean-status` 给进度，页面 600 ms 轮询渲染进度卡（`正在清理 n / m`、当前项、已释放、逐项 ✓/!，完成后原地留成报告并可关掉）。刷新页面会自动接上正在跑的 job；并发再点回 409。

### 提醒

1. 写一句 + 挑个时间，到点弹 macOS 系统通知：`osascript -e 'display notification ...'`，不装第三方工具、不依赖页面。
2. 提醒由客厅服务守着（launchd 常驻），页面关掉、浏览器退出照弹。Mac 睡眠时不响；醒来后 5 分钟内错过的补一条，更早的记成错过，不半夜补昨天的。
3. 四种规则：只一次 / 每天 / 工作日 / 每周（选周几）。`nextAt` 全在服务端算，一次性响过后 `enabled=false` 留在列表里（能看能删），重复的自动滚到下一次。
4. 检查间隔 15 秒（`tickMs`）。一次性提醒的时间过了就不让「打开」，要先改时间。
5. 延后 10 分钟：一次性的直接改时间；重复的不动原规则，临时插一条一次性的顶上（`snoozedFrom` 记着从哪条来的）。
6. 通知会挂在「终端 / 脚本编辑器」名下，第一次用要去 系统设置 → 通知 里允许。页面的「试一下通知」先验一次，失败会把 osascript 的原始报错原样带回来，不装作发出去了。
7. 数据在 `runtime/remind.json`（`{items, log}`；log 留 60 条、页面显示 20 条，可清空）；`summary()` 给首页那道门提供「下一条还有多久 / 今天几条 / 下一条是什么」。

## 端口

| 端口 | 谁在用 |
|---|---|
| 8890 | 客厅，唯一对外入口 |
| 7788 | 磁力搜索（内部） |
| 8801 | 磁力播放器（内部，按需拉起） |
| 8811 | 聆听音乐（内部） |
| 8900 | 请看（内部） |
| 1122 | Reader Web（仅当用户手动打开 Reader 时才存在；客厅不拉起、不依赖） |

音乐原来占 8801，和磁力播放器默认端口撞车，导致「边下边播」起不来。现在音乐固定 8811，8801 留给播放器；磁力搜索的健康判定也兼容了播放器当前的 `{ok,data}` 信封。

## 数据落在哪

```
runtime/
├── book-sources.json        # 书源搜索缓存（自动生成，约 2.9MB）
├── home.json                # 首页待办清单
├── download.json            # 下载任务队列（含已完成记录）
├── library.json             # 影片分组、刮削缓存、播放进度
├── library/posters/         # 豆瓣海报缓存 <id>.jpg
├── notes.json               # 笔记库全部数据
├── calendar.json            # 订阅源、抓取条目、手动追更、未读游标
├── calendar/covers/         # 番剧封面缓存
├── photos.json              # 相片索引（文件、时间、缩略图 id）
└── photos/thumbs/           # 缩略图 <sha1>.jpg
```

`runtime/` 全是运行时数据，删掉不会坏，只是要重新扫/重新抓。用户的影片、照片、书库原始文件一律只读，不写、不移、不删。

### 同一份 runtime 只能有一个进程

客厅启动时会在 `runtime/.instance.lock` 抢一把跨进程锁（`lib/instance_lock.mjs`，`O_EXCL` 创建，文件里记 pid）。抢不到就打印「已在运行」并以 **退出码 78（EX_CONFIG）** 退出，绝不带病起第二个。

为什么必须这样：`lib/json_store.mjs` 保证的只是「单进程内不撕裂、单文件不写半截」。两个进程同时跑时各自握着一份内存 cache，`读 → 改 → 写回` 会互相覆盖——对照实验里 2 个进程各做 100 次读改写，最后只剩约 100 条，丢一半。

想在另一个端口起实验实例，**必须连数据目录一起换**：

```bash
WUWU_RUNTIME_DIR=/tmp/ww-exp PORT=8891 node hub.mjs
```

只换端口不换目录会被锁拦下，这是故意的——那正是会丢数据的用法。崩溃后残留的锁文件不会把服务永久锁死：拿到锁时若里面的 pid 已经不在了，会清掉 stale 锁重新获取。

## 命令

```bash
cd ~/D盘/项目/五五客厅
./hub.sh start       # 启动（已装 launchd 的话由它托管）
./hub.sh status      # 看客厅状态（十三间房都在这一屏）
./hub.sh open        # 起来并打开浏览器
./hub.sh stop
./hub.sh log         # 跟日志
./hub.sh install     # 注册开机自启（com.wuwu.wuwu-living）
./hub.sh uninstall   # 取消开机自启
```

手机在同一个 Wi-Fi 下想看，可以 `./hub.sh stop && node hub.mjs --lan`，然后访问 `http://<Mac 的局域网 IP>:8890`。默认只监听本机。

## 接口

前四间沿用原来的接口（`/api/book/*` 见下），后六间统一在 `/api/<房间>/` 下：

| 房间 | 主要接口 |
|---|---|
| 下载中心 | `GET /api/download/list`、`POST /api/download/add`（`{url}` 或 `{magnet}`）、`/pause`、`/resume`、`/delete`、`/clear-done`、`GET /api/download/detail?id=` |
| 媒体库 | `GET /api/library/list`、`POST /api/library/scan`、`GET /api/library/scan-status`、`GET /api/library/detail?id=`、`GET /api/library/poster?id=`、`GET /api/library/media?path=`、`POST /api/library/progress` |
| 笔记库 | `GET /api/notes/list?q=&source=&tag=&sort=`、`POST /api/notes/create`、`/update`、`/delete`、`/tag/rename`、`GET /api/notes/stats`、`GET /api/notes/export?ids=&q=&tag=` |
| 追更日历 | `GET /api/calendar/overview`、`POST /api/calendar/feed/add`、`/feed/remove`、`/feed/refresh`、`GET /api/calendar/bangumi`、`POST /api/calendar/track/add`、`/track/update`、`/track/remove`、`/seen` |
| 投屏 | `GET /api/cast/state`、`GET /api/cast/devices`、`GET /api/cast/presets`、`POST /api/cast/start`（`{preset,serial,extra}`）、`POST /api/cast/stop`、`POST /api/cast/record`、`GET /api/cast/log?lines=` |
| 相册 | `GET /api/photos/list?month=&kind=image|video&offset=&limit=`（返回 `counts:{all,image,video,months}`）、`POST /api/photos/scan`、`GET /api/photos/scan-status`、`GET /api/photos/thumb?id=`、`GET /api/photos/full?id=`、`GET /api/photos/info?id=`、`GET /api/photos/ids?month=&kind=`（全选用的 id 全量）、`POST /api/photos/remove`（只删索引，`{id}` 或 `{ids}`）、`POST /api/photos/trash`（移到废纸篓，`{id}` 或 `{ids}`）、`POST /api/photos/dlna/discover`、`/dlna/cast` |
| 首页 | `GET /api/home/summary`（天气/待办/下载/在读/追更/全部房间小结一次取全）、`GET/POST /api/home/todos` |
| 清理 | `GET /api/cleanup/state`（内存+磁盘摘要）、`GET /api/cleanup/memory`（组成 + 进程排行）、`GET /api/cleanup/storage`（磁盘 + 清理项 + 分布 + 大文件，扫描中带 `progress`）、`POST /api/cleanup/scan`、`POST /api/cleanup/clean`（`{ids,bigIds}`）、`POST /api/cleanup/kill`（`{pids,force}`）、`GET /api/cleanup/history` |
| 提醒 | `GET /api/remind/list`（列表 + 下一条 + 通知状态）、`POST /api/remind/add`（`{text,kind,at}` 或 `{text,kind,hh,mm,wd}`）、`POST /api/remind/update`（`{id,patch}`）、`POST /api/remind/done`、`POST /api/remind/snooze`（`{id,minutes}`）、`POST /api/remind/del`、`POST /api/remind/test`、`POST /api/remind/log/clear` |
| 书房 | `POST /api/book/search-start`、`GET /api/book/search-status?job=`（**进行中就返回 items**，另有 `revision` / `hits` / `rawHits`，只追加不重排） |
| 视频推荐 | `GET /api/vod/recs`（精选 8 部 + 电影/电视剧/短剧/综艺四区，10 分钟缓存）、`GET /api/vod/img?u=`（海报代理 + 落盘缓存） |
| 下载播放 | `GET /api/download/file?id=`（只允许该任务自己落盘的文件，支持 Range） |
| 媒体库深链 | `GET /api/library/ensure?path=`（未索引的先解析刮削再入库） |

书房接口：`/api/book/info`、`/api/book/ensure`（只探测 Reader 健康状态，不会启动）、`/api/book/search-start`（POST `{q}`）、`/api/book/search-status?job=`、`/api/book/search-books?q=`、`/api/book/shelf`、`/api/book/open`、`/api/book/chapter`、`/api/book/progress`。

## 改东西

- **换路径 / 换内部端口**：改 `config/apps.json` 里的 `dir`、`base`、`port`，`./hub.sh restart` 生效；对外路径是 `path`。
- **改门面**：`public/五五客厅.html`，单文件，CSS/JS 都在里面。
- **加第六、第七间新房**：在 `lib/rooms.mjs` 的 `ROOM_LIST` 加一行（id、名字、主色、页面文件），再写 `lib/<id>.mjs`（导出 `meta`、`handle(ctx)`、`summary()`、可选 `init()`）和 `public/<页面>.html`，主色在 `public/assets/room.css` 里补一条 `body[data-room="<id>"]`。`hub.mjs` 不用动。
- **改书房**：`public/书房.html` + `hub.mjs` 的书房接口。书房末尾有一段独立的「收笔记」脚本，只负责选中的句子→`/api/notes/create`，与阅读逻辑无关，可直接改那一段。
- **改多源搜索**：`lib/book_source_search.mjs` 是搜索/规则解析器；`lib/export_book_sources.py` 从 Reader 数据库导出 `runtime/book-sources.json`。
- **改音乐完整链路**：`~/Doubao/chats/2026-11-16/new-chat-1/聆听音乐网页版/server.mjs` 里的 `kuwoFullUrl()`；`kuwoPlayUrl()` 只作为 11 秒试听回落。

### 改写规则要留意

`REWRITE` 只处理**引号/反引号紧跟**的本地绝对路径（例如 `fetch('/api/x')`、`src="/lib/a.mjs"`、`"/proxy?u="`）：

```js
magnet: ['/api/', '/lib/', '/player', '/favicon.ico']
music:  ['/api/', '/assets/']
vod:    ['/api/', '/hls.min.js', '/proxy']
```

如果哪天某个项目新增了新的根路径请求（比如 `/static/...`），把它加进对应数组，否则浏览器会去 8890 根路径找，得到 404。外部 URL、绝对 http 地址不会被改。

## 文件

```
大肥猪/
├── hub.mjs                  # 单端口服务：客厅页 + 三条转发 + 书房接口 + 新房分发
├── hub.sh                   # 启停 / 自启
├── config/
│   ├── apps.json            # 四个老项目的位置、内部端口、对外路径
│   ├── download.json        # 下载目录、并发、磁力开关
│   ├── library.json         # 影片扫描目录、并发、缓存天数
│   ├── calendar.json        # 订阅源、抓取间隔
│   └── cast.json            # 投屏默认预设、scrcpy/adb 路径、录屏目录
├── lib/
│   ├── rooms.mjs            # 房间注册表 + 分发 + 首页汇总粘合
│   ├── home.mjs             # 首页：天气、待办、聚合
│   ├── download.mjs         # 下载队列（直链 fetch / 磁力 webtorrent）
│   ├── library.mjs + library_parse/douban/media.mjs  # 媒体库：扫描、解析、刮削
│   ├── notes.mjs            # 笔记库：存储、检索、导出
│   ├── calendar.mjs + calendar_feeds.mjs             # 追更日历：RSS 抓取、排期
│   ├── photos.mjs + photos_dlna.mjs                  # 相册：索引、缩略图、DLNA 投屏
│   ├── cast.mjs             # 投屏：调 scrcpy-mac 的「投屏」，管进程与设备
│   ├── reader_query.py      # 只读 Reader 数据库（书源统计/分组）
│   ├── export_book_sources.py
│   └── book_source_search.mjs
├── public/
│   ├── 五五客厅.html         # 首页（十扇门 + 一屏概览 + 舞台）
│   ├── 书房.html             # 书房阅读器（末尾带「收笔记」）
│   ├── 下载中心.html 媒体库.html 笔记库.html 追更日历.html 相册.html 投屏.html
│   └── assets/room.css       # 六间新房共用的公共样式与主色
│       assets/motion.js      # 手感层：按下 45ms 硬切入、松手解析式弹簧（wwSpring）
│       assets/roll.js        # 数字按方向滚动（wwRoll），9→0 仍向上
│       assets/home-v5.css / v5.css  # 首页与舞台皮肤；圆角只有 2 / 3 / 999 三档
├── runtime/                  # 运行时数据（见上）
└── README.md
```

## 排障

**某间房显示「未装好」**：看 `/tmp/wuwu-living.err.log` 里 `[rooms] 加载 xxx 失败`；多半是 `lib/<id>.mjs` 语法错误或 `runtime/<id>.json` 被写坏（写坏会被当空数据处理，不会 500）。改完 `./hub.sh restart`。

**首页有数字但某间房是「—」**：那间房的 `summary()` 抛错或没导出。日志里搜 `summary 失败`。

**下载磁力一直没速度**：先看页面上的节点数。本机 UDP/DHT 受限时磁力会很慢甚至拿不到元数据，这不影响直链下载；页面会如实显示「等待 DHT 节点」而不是假装在跑。

**媒体库刮不到**：豆瓣接口要带 UA 和 `Referer: https://movie.douban.com/`，且中文片名命中率更高。刮削结果缓存 30 天，想重刮删掉 `runtime/library.json` 里对应条目的 `scrapedAt` 或整份删掉重扫。

**相册索引很慢**：首次要生成缩略图（1070 张约几分钟），页面顶部会显示进度；缩略图生成后不再重复。`ffmpeg`/`sips` 缺失会退化为「只有原图、没有缩略图」。

**相册投屏找不到设备**：先确认客厅是不是用 `--lan` 起的（默认只听 127.0.0.1，电视访问不到）；再看电视是否支持 MediaRenderer（很多电视只支持 AirPlay/Miracast，不一定能被 DLNA 发现）。

**追更日历某源一直失败**：页面会写原因。36 氪之类上了 WAF 的站会拦非浏览器请求，属正常，换源即可。

**旧三房顶上多了一条「← 回客厅」**：那就是统一外壳。它只注入、不改三个工程内部；如果某页内容被顶栏压住，改 `public/assets/legacy-shell.css` 里对应房间的让位规则（顶栏高 46px）。

**视频推荐里有的海报是首字方块**：海报走 `/api/vod/img` 代理取图，采集站海报有防盗链或已失效时就会降级成「首字 + 渐变底」，不是坏图；缓存落在 `runtime/vod/posters/`。

**接口偶发 `ERR_HTTP_HEADERS_SENT`**：说明某个处理分支在已经发出响应之后又写了一次。`/tmp/wuwu-living-actions.log` 里会带 `hub.mjs:xxxx` 行号；现在的兜底 404 已经在写之前检查 `res.headersSent`，房间模块返回 `undefined` 也按「已处理」对待。

## 已知边界

1. **音乐完整链路依赖第三方解析 `api.fanxing.life`**，它只负责把酷我 `mobi.kuwo.cn` 的加密地址解出来。第三方接口失效时，播放器会回落到 11 秒试听并明确提示。
2. **手机 App 能免费听，不等于网页直链能免费听**。当前做法是优先找可播的免费替代源，找不到才试听。
3. **磁力下载受本机网络环境影响**：DHT/UDP 被限时只能拿到很少的节点，速度会很低甚至停在「等待 DHT 节点」。直链下载不受影响。
4. **豆瓣刮削依赖公开的 suggest/abstract 接口**，没有 key，命中率取决于片名是否规范；刮不到就显示未匹配，不编数据。
5. **相册投屏要求客厅监听局域网**（`--lan`），且电视要真的支持 DLNA MediaRenderer；否则只给直链与下载。
6. **书房多源搜索覆盖 3,370 条有搜索规则的书源，不是 7,538 条全部**；`reader-searchd` 如已在线约 60–90 秒；未在线时走本地引擎约 7–8 分钟（12 条 worker 并发）。两条链路都有总时限，到点会如实显示「还有源没搜完」，不会把没搜的源算成已搜。结果取决于当时能响应的站点。
7. **笔记库检索是二元组 + 加权打分的轻量实现**，不是倒排索引；万条量级仍然够快，再大要换存储。
